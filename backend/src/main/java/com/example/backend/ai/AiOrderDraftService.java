package com.example.backend.ai;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import com.example.backend.finance.FinancialEngineService;
import com.example.backend.order.OrderDtos;
import com.example.backend.order.OrderWorkflowService;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Service quản lý giỏ nháp đặt món qua trợ lý AI (/api/ai/order-drafts/*) và xác nhận đơn an toàn.
 */
@Service
public class AiOrderDraftService {
    private static final int DRAFT_TTL_MINUTES = 120;
    private static final int QUOTE_TTL_MINUTES = 10;
    private static final long DEFAULT_DELIVERY_FEE_VND = 15_000L;
    private static final DateTimeFormatter ISO_VN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'+07:00'");
    private static final SecureRandom RNG = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final FinancialEngineService financialEngine;
    private final OrderWorkflowService orderWorkflowService;

    public AiOrderDraftService(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            FinancialEngineService financialEngine,
            OrderWorkflowService orderWorkflowService) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.financialEngine = financialEngine;
        this.orderWorkflowService = orderWorkflowService;
    }

    public Map<String, Object> getActiveEnvelope(FirebasePrincipal principal, String conversationId) {
        long userId = requireCustomer(principal);
        Map<String, Object> draftRow = findActiveDraftRow(userId, normalizeConversationId(conversationId));
        if (draftRow == null) {
            return buildEmptyEnvelope();
        }
        return buildDraftStateEnvelope(userId, draftRow, null);
    }

    @Transactional
    public DraftActionResult createOrAddDraft(FirebasePrincipal principal, Map<String, Object> body) {
        long userId = requireCustomer(principal);
        Map<String, Object> input = body != null ? body : Map.of();
        String convId = normalizeConversationId(FinanceHelpers.nullableStr(input.get("conversationId")));
        boolean reorderLast = Boolean.TRUE.equals(input.get("reorderLast"));
        boolean replaceStore = Boolean.TRUE.equals(input.get("replaceStore"));

        if (reorderLast) {
            return handleReorderLast(userId, convId, replaceStore);
        }

        long dishId = parsePositiveLong(input.get("dishId"), "dishId");
        int qty = clampQuantity(AiHelpers.asInt(input.get("quantity"), 1));
        String note = sanitizeNote(FinanceHelpers.nullableStr(input.get("note")), 200);
        List<Long> optionIds = parseLongList(input.get("optionIds"));
        List<String> optionNames = parseStringList(input.get("optionNames"));
        String scheduledFor = parseScheduledFor(FinanceHelpers.nullableStr(input.get("scheduledFor")));

        Map<String, Object> dish = loadDishWithStore(dishId);
        long targetStoreId = AiHelpers.asLong(dish.get("store_id"), 0L);
        String targetStoreName = AiHelpers.str(dish.get("store_name"), "Quán ăn");

        Map<String, Object> active = findActiveDraftRow(userId, convId);
        if (active != null) {
            long currentStoreId = AiHelpers.asLong(active.get("store_id"), 0L);
            if (currentStoreId > 0 && currentStoreId != targetStoreId && !replaceStore) {
                Map<String, Object> currentStore = loadStoreRow(currentStoreId);
                String currentStoreName = currentStore != null
                        ? AiHelpers.str(currentStore.get("name"), "Quán hiện tại")
                        : "Quán hiện tại";
                Map<String, Object> conflict = new LinkedHashMap<>();
                conflict.put("currentStoreName", currentStoreName);
                conflict.put("targetStoreName", targetStoreName);
                conflict.put("targetDishId", String.valueOf(dishId));
                conflict.put("quantity", qty);

                Map<String, Object> data = new LinkedHashMap<>();
                data.put("ok", false);
                data.put("requiresStoreSwitch", true);
                data.put("storeConflict", conflict);
                return new DraftActionResult(HttpStatus.CONFLICT, data,
                        "Giỏ nháp đang có món của " + currentStoreName + ". Bạn muốn đổi sang " + targetStoreName + " không?",
                        "store_conflict");
            }
            if (currentStoreId > 0 && currentStoreId != targetStoreId) {
                cancelDraftRow(AiHelpers.asLong(active.get("id"), 0L));
                active = null;
            }
        }

        List<Map<String, Object>> selectedOptions = resolveDishOptions(dishId, optionIds, optionNames);
        Map<String, Object> line = buildDraftLine(dish, qty, selectedOptions, note);

        if (active == null) {
            Long defaultAddrId = findDefaultAddressId(userId);
            String draftUid = "dr_" + randomHex(16);
            LocalDateTime now = nowVn();
            LocalDateTime expiresAt = now.plusMinutes(DRAFT_TTL_MINUTES);
            List<Map<String, Object>> items = List.of(line);
            String itemsJson = writeJson(items);

            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO ai_order_drafts "
                                + "(draft_uid, user_id, conversation_id, store_id, state, items_json, address_id, "
                                + "voucher_auto, payment_method, scheduled_for, customer_note, version, expires_at, created_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)",
                        new String[]{"id"});
                ps.setString(1, draftUid);
                ps.setLong(2, userId);
                ps.setString(3, convId);
                ps.setLong(4, targetStoreId);
                ps.setString(5, "BUILDING_ITEMS");
                ps.setString(6, itemsJson);
                if (defaultAddrId != null) ps.setLong(7, defaultAddrId); else ps.setNull(7, java.sql.Types.BIGINT);
                ps.setBoolean(8, true);
                ps.setString(9, "cash");
                if (scheduledFor != null) ps.setString(10, scheduledFor); else ps.setNull(10, java.sql.Types.TIMESTAMP);
                ps.setString(11, "");
                ps.setString(12, expiresAt.format(FinanceHelpers.SQL_DT));
                ps.setString(13, now.format(FinanceHelpers.SQL_DT));
                ps.setString(14, now.format(FinanceHelpers.SQL_DT));
                return ps;
            }, kh);
            long id = kh.getKey() != null ? kh.getKey().longValue() : 0L;
            Map<String, Object> saved = loadDraftById(id, userId);
            Map<String, Object> quote = computeAndPersistQuote(userId, saved, List.of());
            saved = loadDraftById(id, userId);
            Map<String, Object> env = buildDraftStateEnvelope(userId, saved, quote);
            env.put("ok", true);
            return new DraftActionResult(HttpStatus.CREATED, env, null, null);
        }

        List<Map<String, Object>> items = parseItemsJson(FinanceHelpers.nullableStr(active.get("items_json")));
        items = mergeLineItem(items, line);
        String nextScheduled = scheduledFor != null ? scheduledFor : timestampStr(active.get("scheduled_for"));
        updateDraftItemsAndMeta(AiHelpers.asLong(active.get("id"), 0L), items,
                AiHelpers.nullableLong(active.get("address_id")),
                FinanceHelpers.nullableStr(active.get("voucher_code")),
                FinanceHelpers.asBool(active.get("voucher_auto")),
                AiHelpers.str(active.get("payment_method"), "cash"),
                AiHelpers.str(active.get("customer_note"), ""),
                nextScheduled);
        Map<String, Object> refreshed = loadDraftById(AiHelpers.asLong(active.get("id"), 0L), userId);
        Map<String, Object> quote = computeAndPersistQuote(userId, refreshed, List.of());
        refreshed = loadDraftById(AiHelpers.asLong(active.get("id"), 0L), userId);
        Map<String, Object> env = buildDraftStateEnvelope(userId, refreshed, quote);
        env.put("ok", true);
        return new DraftActionResult(HttpStatus.OK, env, null, null);
    }

    @Transactional
    public Map<String, Object> patchDraft(FirebasePrincipal principal, String draftUid, Map<String, Object> body) {
        long userId = requireCustomer(principal);
        Map<String, Object> draft = requireActiveDraftByUid(userId, draftUid);
        Map<String, Object> input = body != null ? body : Map.of();

        long draftId = AiHelpers.asLong(draft.get("id"), 0L);
        long storeId = AiHelpers.asLong(draft.get("store_id"), 0L);
        List<Map<String, Object>> items = parseItemsJson(FinanceHelpers.nullableStr(draft.get("items_json")));

        if (input.get("addItem") instanceof Map<?, ?> addRaw) {
            long addDishId = parsePositiveLong(addRaw.get("dishId"), "dishId");
            Map<String, Object> dish = loadDishWithStore(addDishId);
            if (AiHelpers.asLong(dish.get("store_id"), 0L) != storeId) {
                throw new ApiException(HttpStatus.CONFLICT, "store_conflict", "Món thêm mới thuộc quán khác. Hãy tạo giỏ nháp mới hoặc chọn món cùng quán.");
            }
            int qty = clampQuantity(AiHelpers.asInt(addRaw.get("quantity"), 1));
            String note = sanitizeNote(FinanceHelpers.nullableStr(addRaw.get("note")), 200);
            List<Map<String, Object>> opts = resolveDishOptions(addDishId,
                    parseLongList(addRaw.get("optionIds")), parseStringList(addRaw.get("optionNames")));
            items = mergeLineItem(items, buildDraftLine(dish, qty, opts, note));
        }

        if (input.get("updateItem") instanceof Map<?, ?> updRaw) {
            String targetLineId = FinanceHelpers.nullableStr(updRaw.get("lineId"));
            long targetDishId = AiHelpers.asLong(updRaw.get("dishId"), 0L);
            Integer newQty = updRaw.containsKey("quantity") && updRaw.get("quantity") != null
                    ? AiHelpers.asInt(updRaw.get("quantity"), 1) : null;
            String newNote = updRaw.containsKey("note")
                    ? sanitizeNote(FinanceHelpers.nullableStr(updRaw.get("note")), 200) : null;
            boolean updated = false;
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> it : items) {
                boolean match = (targetLineId != null && targetLineId.equals(AiHelpers.str(it.get("lineId"), "")))
                        || (targetLineId == null && targetDishId > 0
                        && String.valueOf(targetDishId).equals(AiHelpers.str(it.get("dishId"), "")));
                if (!match) {
                    next.add(it);
                    continue;
                }
                updated = true;
                int finalQty = newQty != null ? newQty : AiHelpers.asInt(it.get("quantity"), 1);
                if (finalQty <= 0) {
                    continue;
                }
                finalQty = clampQuantity(finalQty);
                long unit = AiHelpers.asLong(it.get("unitPriceVnd"), 0L);
                long optExtra = AiHelpers.asLong(it.get("optionsExtraVnd"), 0L);
                Map<String, Object> copy = new LinkedHashMap<>(it);
                copy.put("quantity", finalQty);
                copy.put("lineTotalVnd", (unit + optExtra) * finalQty);
                if (newNote != null) {
                    copy.put("note", newNote);
                }
                next.add(copy);
            }
            if (!updated) {
                throw new ApiException(HttpStatus.NOT_FOUND, "item_not_found", "Không tìm thấy món cần cập nhật trong giỏ nháp.");
            }
            items = next;
        }

        if (input.get("removeItem") instanceof Map<?, ?> remRaw) {
            String targetLineId = FinanceHelpers.nullableStr(remRaw.get("lineId"));
            long targetDishId = AiHelpers.asLong(remRaw.get("dishId"), 0L);
            items.removeIf(it -> (targetLineId != null && targetLineId.equals(AiHelpers.str(it.get("lineId"), "")))
                    || (targetLineId == null && targetDishId > 0
                    && String.valueOf(targetDishId).equals(AiHelpers.str(it.get("dishId"), ""))));
        }

        if (items.isEmpty()) {
            cancelDraftRow(draftId);
            Map<String, Object> env = buildEmptyEnvelope();
            env.put("ok", true);
            env.put("cancelled", true);
            return env;
        }

        Long addressId = AiHelpers.nullableLong(draft.get("address_id"));
        if (input.containsKey("addressId")) {
            Long reqAddr = parsePositiveLongOrNull(input.get("addressId"));
            if (reqAddr != null) {
                requireUserAddress(userId, reqAddr);
            }
            addressId = reqAddr;
        }

        String voucherCode = FinanceHelpers.nullableStr(draft.get("voucher_code"));
        boolean voucherAuto = FinanceHelpers.asBool(draft.get("voucher_auto"));
        if (input.containsKey("autoBestVoucher")) {
            voucherAuto = Boolean.TRUE.equals(input.get("autoBestVoucher"));
            if (voucherAuto) {
                voucherCode = null;
            }
        }
        if (input.containsKey("voucherCode")) {
            String vc = FinanceHelpers.nullableStr(input.get("voucherCode"));
            voucherCode = vc != null ? vc.toUpperCase(Locale.ROOT) : null;
            voucherAuto = voucherCode == null;
        }

        String paymentMethod = normalizePaymentMethod(
                input.containsKey("paymentMethod")
                        ? FinanceHelpers.nullableStr(input.get("paymentMethod"))
                        : AiHelpers.str(draft.get("payment_method"), "cash"));

        String customerNote = input.containsKey("customerNote")
                ? sanitizeNote(FinanceHelpers.nullableStr(input.get("customerNote")), 400)
                : AiHelpers.str(draft.get("customer_note"), "");

        String scheduledFor = input.containsKey("scheduledFor")
                ? parseScheduledFor(FinanceHelpers.nullableStr(input.get("scheduledFor")))
                : timestampStr(draft.get("scheduled_for"));

        updateDraftItemsAndMeta(draftId, items, addressId, voucherCode, voucherAuto, paymentMethod, customerNote, scheduledFor);
        Map<String, Object> refreshed = loadDraftById(draftId, userId);
        Map<String, Object> quote = computeAndPersistQuote(userId, refreshed, List.of());
        refreshed = loadDraftById(draftId, userId);
        Map<String, Object> env = buildDraftStateEnvelope(userId, refreshed, quote);
        env.put("ok", true);
        return env;
    }

    @Transactional
    public Map<String, Object> quoteDraft(FirebasePrincipal principal, String draftUid) {
        long userId = requireCustomer(principal);
        Map<String, Object> draft = requireActiveDraftByUid(userId, draftUid);
        Map<String, Object> quote = computeAndPersistQuote(userId, draft, List.of());
        Map<String, Object> refreshed = loadDraftById(AiHelpers.asLong(draft.get("id"), 0L), userId);
        Map<String, Object> env = buildDraftStateEnvelope(userId, refreshed, quote);
        env.put("ok", true);
        return env;
    }

    @Transactional
    public Map<String, Object> confirmDraft(FirebasePrincipal principal, String draftUid, Map<String, Object> body) {
        long userId = requireCustomer(principal);
        Map<String, Object> input = body != null ? body : Map.of();
        if (!Boolean.TRUE.equals(input.get("confirmed"))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "confirmation_required", "Cần xác nhận rõ ràng trước khi tạo đơn thật.");
        }
        String quoteId = FinanceHelpers.nullableStr(input.get("quoteId"));
        String token = FinanceHelpers.nullableStr(input.get("confirmationToken"));
        String idempotencyKey = FinanceHelpers.nullableStr(input.get("idempotencyKey"));
        if (quoteId == null || token == null || idempotencyKey == null || idempotencyKey.length() < 6) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_confirm_payload", "Thiếu quoteId, confirmationToken hoặc idempotencyKey.");
        }

        // Kiểm tra idempotency trước
        List<Map<String, Object>> idemRows = jdbc.queryForList(
                "SELECT * FROM ai_order_idempotency WHERE user_id = ? AND idempotency_key = ? LIMIT 1",
                userId, idempotencyKey);
        if (!idemRows.isEmpty()) {
            Map<String, Object> existing = idemRows.getFirst();
            String idemStatus = AiHelpers.str(existing.get("status"), "");
            String respJson = FinanceHelpers.nullableStr(existing.get("response_json"));
            if ("completed".equalsIgnoreCase(idemStatus) && respJson != null) {
                try {
                    return objectMapper.readValue(respJson, new TypeReference<>() { });
                } catch (Exception ignored) { }
            }
            throw new ApiException(HttpStatus.CONFLICT, "idempotency_conflict", "Yêu cầu xác nhận đơn đang được xử lý.");
        }

        Map<String, Object> draft = requireActiveDraftByUid(userId, draftUid);
        long draftId = AiHelpers.asLong(draft.get("id"), 0L);

        List<Map<String, Object>> quoteRows = jdbc.queryForList(
                "SELECT * FROM ai_order_quotes WHERE quote_uid = ? AND draft_id = ? AND user_id = ? LIMIT 1",
                quoteId, draftId, userId);
        if (quoteRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "quote_not_found", "Không tìm thấy báo giá đơn nháp.");
        }
        Map<String, Object> quoteRow = quoteRows.getFirst();
        if (!"active".equalsIgnoreCase(AiHelpers.str(quoteRow.get("status"), ""))) {
            throw new ApiException(HttpStatus.CONFLICT, "quote_consumed", "Báo giá đã được sử dụng hoặc hết hiệu lực.");
        }
        if (!token.equals(AiHelpers.str(quoteRow.get("confirmation_token"), ""))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "invalid_confirmation_token", "Mã xác nhận báo giá không hợp lệ.");
        }
        int draftVersion = AiHelpers.asInt(draft.get("version"), 1);
        int quoteVersion = AiHelpers.asInt(quoteRow.get("draft_version"), -1);
        if (draftVersion != quoteVersion) {
            throw new ApiException(HttpStatus.CONFLICT, "stale_quote", "Giỏ nháp đã thay đổi, vui lòng báo giá lại.");
        }
        LocalDateTime qExpires = parseDbTimestamp(quoteRow.get("expires_at"));
        if (qExpires != null && qExpires.isBefore(nowVn())) {
            jdbc.update("UPDATE ai_order_quotes SET status = 'expired' WHERE id = ?", quoteRow.get("id"));
            throw new ApiException(HttpStatus.CONFLICT, "quote_expired", "Báo giá đã hết hạn, vui lòng tạo báo giá mới.");
        }

        // Ghi nhận bản ghi idempotency processing
        try {
            String nowSql = nowVn().format(FinanceHelpers.SQL_DT);
            jdbc.update(
                    "INSERT INTO ai_order_idempotency (user_id, idempotency_key, draft_uid, quote_uid, status, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, 'processing', ?, ?)",
                    userId, idempotencyKey, draftUid, quoteId, nowSql, nowSql);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "idempotency_conflict", "Yêu cầu xác nhận trùng lặp.");
        }

        long storeId = AiHelpers.asLong(draft.get("store_id"), 0L);
        long addressId = AiHelpers.asLong(quoteRow.get("address_id"), 0L);
        Map<String, Object> address = requireUserAddress(userId, addressId);
        List<Map<String, Object>> items = parseItemsJson(FinanceHelpers.nullableStr(draft.get("items_json")));
        List<OrderDtos.ItemRequest> orderItems = new ArrayList<>();
        for (Map<String, Object> it : items) {
            long did = parsePositiveLong(it.get("dishId"), "dishId");
            int q = clampQuantity(AiHelpers.asInt(it.get("quantity"), 1));
            List<Long> optIds = new ArrayList<>();
            if (it.get("selectedOptions") instanceof List<?> opts) {
                for (Object o : opts) {
                    if (o instanceof Map<?, ?> om) {
                        Long oid = parsePositiveLongOrNull(om.get("optionId"));
                        if (oid != null) optIds.add(oid);
                    }
                }
            }
            orderItems.add(new OrderDtos.ItemRequest(did, q, optIds));
        }

        String paymentMethod = normalizePaymentMethod(AiHelpers.str(quoteRow.get("payment_method"), "cash"));
        Long voucherId = AiHelpers.nullableLong(quoteRow.get("voucher_id"));
        String voucherCode = FinanceHelpers.nullableStr(quoteRow.get("voucher_code"));
        String customerName = AiHelpers.str(address.get("receiver_name"), "Khách hàng");
        String customerPhone = AiHelpers.str(address.get("receiver_phone"), "");
        String customerAddress = AiHelpers.str(address.get("address_line"), "");
        BigDecimal lat = asBigDecimal(address.get("latitude"));
        BigDecimal lng = asBigDecimal(address.get("longitude"));
        String note = AiHelpers.str(draft.get("customer_note"), "");

        OrderDtos.CreateRequest createReq = new OrderDtos.CreateRequest(
                storeId, orderItems, customerName, customerPhone, customerAddress,
                lat, lng, note, paymentMethod, voucherId, voucherCode);

        // Kiểm tra giá thật từ OrderWorkflowService trước khi tạo đơn
        OrderDtos.QuoteView liveQuote = orderWorkflowService.quote(principal, createReq);
        long quotedTotal = AiHelpers.asLong(quoteRow.get("total_vnd"), 0L);
        long liveTotal = liveQuote.totalPrice().longValue();
        Long expectedTotal = input.get("expectedTotalVnd") != null ? AiHelpers.asLong(input.get("expectedTotalVnd"), quotedTotal) : null;
        if ((expectedTotal != null && Math.abs(expectedTotal - liveTotal) > 100L)
                || Math.abs(quotedTotal - liveTotal) > 5_000L) {
            // Làm mới báo giá nếu giá vừa thay đổi
            computeAndPersistQuote(userId, draft, List.of("Giá hoặc phí giao hàng vừa cập nhật theo quán."));
            jdbc.update("DELETE FROM ai_order_idempotency WHERE user_id = ? AND idempotency_key = ?", userId, idempotencyKey);
            throw new ApiException(HttpStatus.CONFLICT, "price_changed", "Giá món hoặc voucher vừa thay đổi. Hệ thống đã cập nhật báo giá mới.");
        }

        OrderWorkflowService.CreateResponse created = orderWorkflowService.create(principal, createReq);
        long createdOrderId = Long.parseLong(created.id());

        String scheduledFor = timestampStr(draft.get("scheduled_for"));
        if (scheduledFor != null) {
            jdbc.update("UPDATE orders SET scheduled_for = ? WHERE id = ?", scheduledFor, createdOrderId);
        }

        String nowSql = nowVn().format(FinanceHelpers.SQL_DT);
        jdbc.update("UPDATE ai_order_quotes SET status = 'confirmed', confirmed_at = ? WHERE id = ?",
                nowSql, quoteRow.get("id"));
        jdbc.update("UPDATE ai_order_drafts SET state = 'CONFIRMED', submitted_order_id = ?, updated_at = ? WHERE id = ?",
                createdOrderId, nowSql, draftId);

        Map<String, Object> orderSummary = loadCreatedOrderSummary(createdOrderId, storeId, liveQuote,
                paymentMethod, customerAddress, customerName, customerPhone, scheduledFor);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("order", orderSummary);
        response.put("createdOrder", orderSummary);
        response.put("draft", formatDraft(loadDraftById(draftId, userId)));
        response.put("quoteId", quoteId);

        String serialized = writeJson(response);
        jdbc.update(
                "UPDATE ai_order_idempotency SET order_id = ?, status = 'completed', response_json = ?, updated_at = ? "
                        + "WHERE user_id = ? AND idempotency_key = ?",
                createdOrderId, serialized, nowSql, userId, idempotencyKey);
        return response;
    }

    @Transactional
    public Map<String, Object> cancelDraft(FirebasePrincipal principal, String draftUid) {
        long userId = requireCustomer(principal);
        Map<String, Object> draft = requireActiveDraftByUid(userId, draftUid);
        cancelDraftRow(AiHelpers.asLong(draft.get("id"), 0L));
        return Map.of("ok", true, "draftId", draftUid, "state", "CANCELLED");
    }

    // ---- Helper xử lý luồng đặt lại (reorder) và nội bộ ----

    private DraftActionResult handleReorderLast(long userId, String convId, boolean replaceStore) {
        List<Map<String, Object>> orders = jdbc.queryForList(
                "SELECT id, store_id FROM orders WHERE customer_id = ? AND status IN ('completed','delivered') "
                        + "ORDER BY id DESC LIMIT 1",
                userId);
        if (orders.isEmpty()) {
            orders = jdbc.queryForList(
                    "SELECT id, store_id FROM orders WHERE customer_id = ? AND status <> 'cancelled' ORDER BY id DESC LIMIT 1",
                    userId);
        }
        if (orders.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "no_past_order", "Bạn chưa có đơn hàng trước đó để đặt lại.");
        }
        Map<String, Object> lastOrder = orders.getFirst();
        long orderId = AiHelpers.asLong(lastOrder.get("id"), 0L);
        long storeId = AiHelpers.asLong(lastOrder.get("store_id"), 0L);
        List<Map<String, Object>> orderItems = jdbc.queryForList(
                "SELECT oi.dish_id, oi.quantity, d.name, d.price, d.image_url, COALESCE(mc.name, '') AS category, d.is_available, s.name AS store_name "
                        + "FROM order_items oi "
                        + "JOIN dishes d ON d.id = oi.dish_id "
                        + "LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id "
                        + "JOIN stores s ON s.id = d.store_id "
                        + "WHERE oi.order_id = ? AND d.deleted_at IS NULL",
                orderId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : orderItems) {
            if (!FinanceHelpers.asBool(row.get("is_available"))) continue;
            Map<String, Object> dishMap = new LinkedHashMap<>(row);
            dishMap.put("id", row.get("dish_id"));
            dishMap.put("store_id", storeId);
            items.add(buildDraftLine(dishMap, clampQuantity(AiHelpers.asInt(row.get("quantity"), 1)), List.of(), ""));
        }
        if (items.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "reorder_unavailable", "Các món trong đơn cũ hiện tạm ngừng bán.");
        }
        Map<String, Object> active = findActiveDraftRow(userId, convId);
        if (active != null && AiHelpers.asLong(active.get("store_id"), 0L) != storeId && !replaceStore) {
            Map<String, Object> currStore = loadStoreRow(AiHelpers.asLong(active.get("store_id"), 0L));
            Map<String, Object> targetStore = loadStoreRow(storeId);
            Map<String, Object> conflict = new LinkedHashMap<>();
            conflict.put("currentStoreName", currStore != null ? AiHelpers.str(currStore.get("name"), "Quán hiện tại") : "Quán hiện tại");
            conflict.put("targetStoreName", targetStore != null ? AiHelpers.str(targetStore.get("name"), "Quán trước") : "Quán trước");
            conflict.put("targetDishId", String.valueOf(items.getFirst().get("dishId")));
            conflict.put("quantity", items.getFirst().get("quantity"));
            return new DraftActionResult(HttpStatus.CONFLICT,
                    Map.of("ok", false, "requiresStoreSwitch", true, "storeConflict", conflict),
                    "Giỏ nháp đang có món của quán khác.", "store_conflict");
        }
        if (active != null) {
            cancelDraftRow(AiHelpers.asLong(active.get("id"), 0L));
        }

        Long defaultAddrId = findDefaultAddressId(userId);
        String draftUid = "dr_" + randomHex(16);
        LocalDateTime now = nowVn();
        String itemsJson = writeJson(items);
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO ai_order_drafts "
                            + "(draft_uid, user_id, conversation_id, store_id, state, items_json, address_id, "
                            + "voucher_auto, payment_method, customer_note, reordered_from_order_id, version, expires_at, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, 'BUILDING_ITEMS', ?, ?, ?, 'cash', '', ?, 1, ?, ?, ?)",
                    new String[]{"id"});
            ps.setString(1, draftUid);
            ps.setLong(2, userId);
            ps.setString(3, convId);
            ps.setLong(4, storeId);
            ps.setString(5, itemsJson);
            if (defaultAddrId != null) ps.setLong(6, defaultAddrId); else ps.setNull(6, java.sql.Types.BIGINT);
            ps.setBoolean(7, true);
            ps.setLong(8, orderId);
            ps.setString(9, now.plusMinutes(DRAFT_TTL_MINUTES).format(FinanceHelpers.SQL_DT));
            ps.setString(10, now.format(FinanceHelpers.SQL_DT));
            ps.setString(11, now.format(FinanceHelpers.SQL_DT));
            return ps;
        }, kh);
        long id = kh.getKey() != null ? kh.getKey().longValue() : 0L;
        Map<String, Object> saved = loadDraftById(id, userId);
        Map<String, Object> quote = computeAndPersistQuote(userId, saved, List.of());
        saved = loadDraftById(id, userId);
        Map<String, Object> env = buildDraftStateEnvelope(userId, saved, quote);
        env.put("ok", true);
        return new DraftActionResult(HttpStatus.CREATED, env, null, null);
    }

    private Map<String, Object> computeAndPersistQuote(long userId, Map<String, Object> draft, List<String> extraWarnings) {
        long draftId = AiHelpers.asLong(draft.get("id"), 0L);
        String draftUid = AiHelpers.str(draft.get("draft_uid"), "");
        long storeId = AiHelpers.asLong(draft.get("store_id"), 0L);
        int draftVersion = AiHelpers.asInt(draft.get("version"), 1);
        List<Map<String, Object>> items = parseItemsJson(FinanceHelpers.nullableStr(draft.get("items_json")));
        Map<String, Object> store = loadStoreRow(storeId);
        if (store == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "store_not_found", "Không tìm thấy thông tin quán.");
        }

        // Tính lại subtotal từ giá hiện hành trong DB
        long subtotal = 0L;
        List<Map<String, Object>> repricedItems = new ArrayList<>();
        List<String> warnings = new ArrayList<>(extraWarnings);
        for (Map<String, Object> it : items) {
            long dishId = parsePositiveLong(it.get("dishId"), "dishId");
            int qty = clampQuantity(AiHelpers.asInt(it.get("quantity"), 1));
            Map<String, Object> dishRow = loadDishWithStore(dishId);
            long unitPrice = Math.round(AiHelpers.asDouble(dishRow.get("price"), 0));
            long optExtra = 0L;
            if (it.get("selectedOptions") instanceof List<?> opts) {
                for (Object o : opts) {
                    if (o instanceof Map<?, ?> om) {
                        optExtra += AiHelpers.asLong(om.get("extraPriceVnd"), 0L);
                    }
                }
            }
            long lineTotal = (unitPrice + optExtra) * qty;
            subtotal += lineTotal;
            Map<String, Object> copy = new LinkedHashMap<>(it);
            copy.put("unitPriceVnd", unitPrice);
            copy.put("optionsExtraVnd", optExtra);
            copy.put("lineTotalVnd", lineTotal);
            repricedItems.add(copy);
        }

        List<Map<String, Object>> addresses = loadUserAddresses(userId);
        Map<String, Object> selectedAddress = null;
        Long addrId = AiHelpers.nullableLong(draft.get("address_id"));
        if (addrId != null) {
            for (Map<String, Object> a : addresses) {
                if (addrId.equals(AiHelpers.nullableLong(a.get("id")))) {
                    selectedAddress = a;
                    break;
                }
            }
        }
        if (selectedAddress == null && !addresses.isEmpty()) {
            selectedAddress = addresses.getFirst();
            addrId = AiHelpers.nullableLong(selectedAddress.get("id"));
        }

        long deliveryFee = DEFAULT_DELIVERY_FEE_VND;
        Double distanceKm = null;
        if (selectedAddress != null && store.get("latitude") != null && store.get("longitude") != null
                && selectedAddress.get("latitude") != null && selectedAddress.get("longitude") != null) {
            distanceKm = haversineKm(
                    AiHelpers.asDouble(store.get("latitude"), 0),
                    AiHelpers.asDouble(store.get("longitude"), 0),
                    AiHelpers.asDouble(selectedAddress.get("latitude"), 0),
                    AiHelpers.asDouble(selectedAddress.get("longitude"), 0));
            if (distanceKm > 3.0) {
                deliveryFee = DEFAULT_DELIVERY_FEE_VND + Math.max(1L, (long) Math.ceil(distanceKm - 3.0)) * 10_000L;
            }
        }

        FinancialEngineService.EffectivePolicy policy = financialEngine.resolveEffectivePolicy(storeId, nowVn());
        long serviceFee = policy.customerServiceFeeVnd();

        List<Map<String, Object>> voucherOptions = loadAvailableVouchers(userId, storeId, subtotal, deliveryFee);
        boolean autoBest = FinanceHelpers.asBool(draft.get("voucher_auto"));
        String requestedCode = FinanceHelpers.nullableStr(draft.get("voucher_code"));
        Map<String, Object> appliedVoucher = null;
        if (requestedCode != null) {
            for (Map<String, Object> v : voucherOptions) {
                if (requestedCode.equalsIgnoreCase(AiHelpers.str(v.get("code"), ""))
                        && Boolean.TRUE.equals(v.get("eligible"))) {
                    appliedVoucher = v;
                    break;
                }
            }
            if (appliedVoucher == null) {
                warnings.add("Mã ưu đãi " + requestedCode + " chưa đủ điều kiện áp dụng cho đơn này.");
            }
        } else if (autoBest) {
            for (Map<String, Object> v : voucherOptions) {
                if (Boolean.TRUE.equals(v.get("eligible"))) {
                    if (appliedVoucher == null
                            || AiHelpers.asLong(v.get("actualDiscountVnd"), 0L)
                            > AiHelpers.asLong(appliedVoucher.get("actualDiscountVnd"), 0L)) {
                        appliedVoucher = v;
                    }
                }
            }
        }

        long foodDiscount = appliedVoucher != null ? AiHelpers.asLong(appliedVoucher.get("foodDiscountVnd"), 0L) : 0L;
        long deliveryDiscount = appliedVoucher != null ? AiHelpers.asLong(appliedVoucher.get("deliveryDiscountVnd"), 0L) : 0L;
        long discount = foodDiscount + deliveryDiscount;
        long total = Math.max(0L, subtotal + deliveryFee + serviceFee - discount);

        int prepMin = AiHelpers.asInt(store.get("avg_prep_minutes"), 15);
        int travelMin = distanceKm != null ? Math.max(8, (int) Math.round(distanceKm * 4.5)) : 12;
        int pickupMin = 5;
        int etaMin = prepMin + pickupMin + travelMin;
        int etaMax = etaMin + 10;

        Map<String, Object> etaMap = new LinkedHashMap<>();
        etaMap.put("available", true);
        etaMap.put("min", etaMin);
        etaMap.put("max", etaMax);
        etaMap.put("prepMinutes", prepMin);
        etaMap.put("pickupMinutes", pickupMin);
        etaMap.put("travelMinutes", travelMin);
        etaMap.put("distanceKm", distanceKm != null ? Math.round(distanceKm * 100.0) / 100.0 : null);
        etaMap.put("displayText", etaMin + " - " + etaMax + " phút");

        String paymentMethod = normalizePaymentMethod(AiHelpers.str(draft.get("payment_method"), "cash"));
        if (selectedAddress == null) {
            warnings.add("Vui lòng chọn hoặc thêm địa chỉ giao hàng để xác nhận đặt đơn.");
        }

        LocalDateTime now = nowVn();
        LocalDateTime expiresAt = now.plusMinutes(QUOTE_TTL_MINUTES);
        String quoteUid = "qt_" + randomHex(16);
        String confirmationToken = randomHex(64);
        boolean canConfirmNow = selectedAddress != null && !repricedItems.isEmpty();

        Map<String, Object> quoteView = new LinkedHashMap<>();
        quoteView.put("quoteId", quoteUid);
        quoteView.put("draftId", draftUid);
        quoteView.put("draftVersion", draftVersion);
        quoteView.put("currency", "VND");
        quoteView.put("restaurantId", String.valueOf(storeId));
        quoteView.put("restaurantName", AiHelpers.str(store.get("name"), ""));
        quoteView.put("restaurantAddress", AiHelpers.str(store.get("address_line"), ""));
        quoteView.put("items", repricedItems);
        quoteView.put("subtotal", subtotal);
        quoteView.put("deliveryFee", deliveryFee);
        quoteView.put("discount", discount);
        quoteView.put("foodDiscount", foodDiscount);
        quoteView.put("deliveryDiscount", deliveryDiscount);
        quoteView.put("serviceFee", serviceFee);
        quoteView.put("tax", 0L);
        quoteView.put("total", total);
        quoteView.put("appliedVoucher", appliedVoucher);
        quoteView.put("address", selectedAddress != null ? formatAddressOption(selectedAddress) : null);
        quoteView.put("paymentMethod", "payos".equals(paymentMethod) ? "PAYOS" : "COD");
        quoteView.put("customerNote", AiHelpers.str(draft.get("customer_note"), ""));
        quoteView.put("scheduledFor", isoStr(draft.get("scheduled_for")));
        quoteView.put("availableScheduleSlots", buildScheduleSlots(now));
        quoteView.put("reorderedFromOrderId", FinanceHelpers.nullableStr(draft.get("reordered_from_order_id")));
        quoteView.put("estimatedDeliveryMinutes", etaMap);
        quoteView.put("expiresAt", expiresAt.format(ISO_VN));
        quoteView.put("expiresInSeconds", QUOTE_TTL_MINUTES * 60);
        quoteView.put("confirmationToken", canConfirmNow ? confirmationToken : null);
        quoteView.put("warnings", warnings);
        quoteView.put("requiresConfirmation", true);
        quoteView.put("canConfirmNow", canConfirmNow);

        if (selectedAddress != null && addrId != null) {
            jdbc.update("UPDATE ai_order_quotes SET status = 'superseded' WHERE draft_id = ? AND status = 'active'", draftId);
            String payloadJson = writeJson(quoteView);
            Long voucherId = appliedVoucher != null ? parsePositiveLongOrNull(appliedVoucher.get("id")) : null;
            String appliedCode = appliedVoucher != null ? FinanceHelpers.nullableStr(appliedVoucher.get("code")) : null;
            long finalAddrId = addrId;

            final long finalSubtotal = subtotal;
            final long finalDeliveryFee = deliveryFee;
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO ai_order_quotes "
                                + "(quote_uid, draft_id, user_id, draft_version, store_id, address_id, voucher_id, voucher_code, "
                                + "payment_method, scheduled_for, subtotal_vnd, delivery_fee_vnd, discount_vnd, delivery_discount_vnd, "
                                + "service_fee_vnd, tax_vnd, total_vnd, eta_min_minutes, eta_max_minutes, quote_payload_json, "
                                + "confirmation_token, status, expires_at, created_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'active', ?, ?)",
                        new String[]{"id"});
                ps.setString(1, quoteUid);
                ps.setLong(2, draftId);
                ps.setLong(3, userId);
                ps.setInt(4, draftVersion);
                ps.setLong(5, storeId);
                ps.setLong(6, finalAddrId);
                if (voucherId != null) ps.setLong(7, voucherId); else ps.setNull(7, java.sql.Types.BIGINT);
                if (appliedCode != null) ps.setString(8, appliedCode); else ps.setNull(8, java.sql.Types.VARCHAR);
                ps.setString(9, paymentMethod);
                String sched = timestampStr(draft.get("scheduled_for"));
                if (sched != null) ps.setString(10, sched); else ps.setNull(10, java.sql.Types.TIMESTAMP);
                ps.setLong(11, finalSubtotal);
                ps.setLong(12, finalDeliveryFee);
                ps.setLong(13, discount);
                ps.setLong(14, deliveryDiscount);
                ps.setLong(15, serviceFee);
                ps.setLong(16, total);
                ps.setInt(17, etaMin);
                ps.setInt(18, etaMax);
                ps.setString(19, payloadJson);
                ps.setString(20, confirmationToken);
                ps.setString(21, expiresAt.format(FinanceHelpers.SQL_DT));
                ps.setString(22, now.format(FinanceHelpers.SQL_DT));
                return ps;
            }, kh);
            jdbc.update(
                    "UPDATE ai_order_drafts SET address_id = ?, state = 'AWAITING_FINAL_CONFIRMATION', active_quote_id = ?, updated_at = ? WHERE id = ?",
                    finalAddrId, quoteUid, now.format(FinanceHelpers.SQL_DT), draftId);
        } else {
            jdbc.update("UPDATE ai_order_drafts SET state = 'NEED_ADDRESS', active_quote_id = NULL, updated_at = ? WHERE id = ?",
                    now.format(FinanceHelpers.SQL_DT), draftId);
        }
        return quoteView;
    }

    private Map<String, Object> buildDraftStateEnvelope(long userId, Map<String, Object> draftRow, Map<String, Object> quoteOverride) {
        long storeId = AiHelpers.asLong(draftRow.get("store_id"), 0L);
        List<Map<String, Object>> addresses = loadUserAddresses(userId);
        List<Map<String, Object>> formattedAddresses = new ArrayList<>();
        for (Map<String, Object> a : addresses) {
            formattedAddresses.add(formatAddressOption(a));
        }

        Map<String, Object> quote = quoteOverride;
        if (quote == null) {
            String activeQuoteId = FinanceHelpers.nullableStr(draftRow.get("active_quote_id"));
            if (activeQuoteId != null) {
                List<Map<String, Object>> qRows = jdbc.queryForList(
                        "SELECT * FROM ai_order_quotes WHERE quote_uid = ? AND user_id = ? AND status = 'active' LIMIT 1",
                        activeQuoteId, userId);
                if (!qRows.isEmpty()) {
                    String json = FinanceHelpers.nullableStr(qRows.getFirst().get("quote_payload_json"));
                    if (json != null) {
                        try {
                            quote = objectMapper.readValue(json, new TypeReference<>() { });
                        } catch (Exception ignored) { }
                    }
                }
            }
            if (quote == null) {
                quote = computeAndPersistQuote(userId, draftRow, List.of());
                draftRow = loadDraftById(AiHelpers.asLong(draftRow.get("id"), 0L), userId);
            }
        }

        long subtotal = quote != null ? AiHelpers.asLong(quote.get("subtotal"), 0L) : 0L;
        long deliveryFee = quote != null ? AiHelpers.asLong(quote.get("deliveryFee"), DEFAULT_DELIVERY_FEE_VND) : DEFAULT_DELIVERY_FEE_VND;
        List<Map<String, Object>> vouchers = loadAvailableVouchers(userId, storeId, subtotal, deliveryFee);
        Map<String, Object> bestVoucher = null;
        for (Map<String, Object> v : vouchers) {
            if (Boolean.TRUE.equals(v.get("eligible"))
                    && (bestVoucher == null || AiHelpers.asLong(v.get("actualDiscountVnd"), 0L)
                    > AiHelpers.asLong(bestVoucher.get("actualDiscountVnd"), 0L))) {
                bestVoucher = v;
            }
        }

        boolean ready = quote != null && Boolean.TRUE.equals(quote.get("canConfirmNow"));
        String blockingReason = null;
        if (!ready) {
            blockingReason = addresses.isEmpty() ? "missing_address" : "quote_required";
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draft", formatDraft(draftRow));
        out.put("quote", quote);
        out.put("availableAddresses", formattedAddresses);
        out.put("availableVouchers", vouchers);
        out.put("bestVoucher", bestVoucher);
        out.put("readyToConfirm", ready);
        out.put("blockingReason", blockingReason);
        return out;
    }

    private Map<String, Object> buildEmptyEnvelope() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draft", null);
        out.put("quote", null);
        out.put("availableAddresses", List.of());
        out.put("availableVouchers", List.of());
        out.put("bestVoucher", null);
        out.put("readyToConfirm", false);
        out.put("blockingReason", "no_active_draft");
        return out;
    }

    private Map<String, Object> formatDraft(Map<String, Object> r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("draftId", AiHelpers.str(r.get("draft_uid"), ""));
        d.put("conversationId", AiHelpers.str(r.get("conversation_id"), "default"));
        d.put("storeId", FinanceHelpers.nullableStr(r.get("store_id")));
        d.put("state", AiHelpers.str(r.get("state"), "IDLE"));
        d.put("items", parseItemsJson(FinanceHelpers.nullableStr(r.get("items_json"))));
        d.put("addressId", FinanceHelpers.nullableStr(r.get("address_id")));
        d.put("voucherCode", FinanceHelpers.nullableStr(r.get("voucher_code")));
        d.put("voucherAuto", FinanceHelpers.asBool(r.get("voucher_auto")));
        d.put("paymentMethod", AiHelpers.str(r.get("payment_method"), "cash"));
        d.put("customerNote", AiHelpers.str(r.get("customer_note"), ""));
        d.put("scheduledFor", isoStr(r.get("scheduled_for")));
        d.put("reorderedFromOrderId", FinanceHelpers.nullableStr(r.get("reordered_from_order_id")));
        d.put("version", AiHelpers.asInt(r.get("version"), 1));
        d.put("activeQuoteId", FinanceHelpers.nullableStr(r.get("active_quote_id")));
        d.put("submittedOrderId", FinanceHelpers.nullableStr(r.get("submitted_order_id")));
        d.put("expiresAt", isoStr(r.get("expires_at")));
        return d;
    }

    private List<Map<String, Object>> loadAvailableVouchers(long userId, long storeId, long subtotal, long deliveryFee) {
        LocalDateTime now = nowVn();
        String nowSql = now.format(FinanceHelpers.SQL_DT);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, code, title, description, discount_type, discount_value, max_discount, "
                        + "min_order_amount, usage_limit, used_count, store_id, funding_source "
                        + "FROM vouchers WHERE is_active = 1 "
                        + "AND (store_id IS NULL OR store_id = ?) "
                        + "AND (starts_at IS NULL OR starts_at <= ?) "
                        + "AND (ends_at IS NULL OR ends_at >= ?) "
                        + "ORDER BY min_order_amount ASC, id DESC LIMIT 20",
                storeId, nowSql, nowSql);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            long voucherId = AiHelpers.asLong(r.get("id"), 0L);
            long minOrder = Math.round(AiHelpers.asDouble(r.get("min_order_amount"), 0));
            Integer totalQty = r.get("usage_limit") != null ? AiHelpers.asInt(r.get("usage_limit"), 0) : null;
            int usedQty = AiHelpers.asInt(r.get("used_count"), 0);

            String ineligible = null;
            if (totalQty != null && usedQty >= totalQty) {
                ineligible = "Voucher đã hết lượt sử dụng";
            }
            if (ineligible == null && subtotal < minOrder) {
                long need = minOrder - subtotal;
                ineligible = "Cần thêm " + FinanceHelpers.formatVnd(need);
            }

            String type = AiHelpers.str(r.get("discount_type"), "fixed").toLowerCase(Locale.ROOT);
            double value = AiHelpers.asDouble(r.get("discount_value"), 0);
            Long maxDisc = r.get("max_discount") != null
                    ? Math.round(AiHelpers.asDouble(r.get("max_discount"), 0)) : null;

            long foodDisc = 0L;
            long delivDisc = 0L;
            if (ineligible == null) {
                switch (type) {
                    case "percent" -> {
                        long raw = Math.round(subtotal * (value / 100.0));
                        foodDisc = maxDisc != null ? Math.min(raw, maxDisc) : raw;
                        foodDisc = Math.min(foodDisc, subtotal);
                    }
                    case "free_shipping" -> {
                        long cap = value > 0 ? Math.round(value) : deliveryFee;
                        delivDisc = Math.min(deliveryFee, cap);
                    }
                    default -> foodDisc = Math.min(subtotal, Math.round(value));
                }
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(voucherId));
            item.put("code", AiHelpers.str(r.get("code"), ""));
            item.put("title", AiHelpers.str(r.get("title"), AiHelpers.str(r.get("code"), "")));
            item.put("description", AiHelpers.str(r.get("description"), ""));
            item.put("discountType", type);
            item.put("discountValue", value);
            item.put("maxDiscountVnd", maxDisc);
            item.put("minOrderVnd", minOrder);
            item.put("foodDiscountVnd", foodDisc);
            item.put("deliveryDiscountVnd", delivDisc);
            item.put("actualDiscountVnd", foodDisc + delivDisc);
            item.put("eligible", ineligible == null);
            item.put("ineligibleReason", ineligible);
            out.add(item);
        }
        return out;
    }

    private Map<String, Object> loadDishWithStore(long dishId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT d.id, d.store_id, d.name, d.price, d.image_url, COALESCE(mc.name, '') AS category, d.is_available, s.name AS store_name "
                        + "FROM dishes d JOIN stores s ON s.id = d.store_id "
                        + "LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id "
                        + "WHERE d.id = ? AND d.deleted_at IS NULL AND s.deleted_at IS NULL LIMIT 1",
                dishId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "dish_not_found", "Không tìm thấy món ăn.");
        }
        Map<String, Object> dish = rows.getFirst();
        if (!FinanceHelpers.asBool(dish.get("is_available"))) {
            throw new ApiException(HttpStatus.CONFLICT, "dish_unavailable", "Món ăn hiện tạm hết hàng.");
        }
        return dish;
    }

    private List<Map<String, Object>> resolveDishOptions(long dishId, List<Long> optionIds, List<String> optionNames) {
        if (optionIds.isEmpty() && optionNames.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> allOpts = jdbc.queryForList(
                "SELECT o.id, o.option_group_id, og.name AS group_name, o.name, o.extra_price "
                        + "FROM options o JOIN option_groups og ON og.id = o.option_group_id "
                        + "JOIN dish_option_groups dog ON dog.option_group_id = og.id "
                        + "WHERE dog.dish_id = ? AND o.is_available = 1 ORDER BY dog.sort_order ASC, o.sort_order ASC",
                dishId);
        List<Map<String, Object>> selected = new ArrayList<>();
        for (Map<String, Object> o : allOpts) {
            long oid = AiHelpers.asLong(o.get("id"), 0L);
            String name = AiHelpers.str(o.get("name"), "");
            boolean matched = optionIds.contains(oid)
                    || optionNames.stream().anyMatch(n -> n.equalsIgnoreCase(name)
                    || name.toLowerCase(Locale.ROOT).contains(n.toLowerCase(Locale.ROOT)));
            if (matched) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("optionId", String.valueOf(oid));
                item.put("groupId", String.valueOf(AiHelpers.asLong(o.get("option_group_id"), 0L)));
                item.put("groupName", AiHelpers.str(o.get("group_name"), ""));
                item.put("name", name);
                item.put("extraPriceVnd", Math.round(AiHelpers.asDouble(o.get("extra_price"), 0)));
                selected.add(item);
            }
        }
        return selected;
    }

    private Map<String, Object> buildDraftLine(
            Map<String, Object> dish,
            int quantity,
            List<Map<String, Object>> selectedOptions,
            String note) {
        long unitPrice = Math.round(AiHelpers.asDouble(dish.get("price"), 0));
        long optExtra = 0L;
        for (Map<String, Object> o : selectedOptions) {
            optExtra += AiHelpers.asLong(o.get("extraPriceVnd"), 0L);
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("lineId", "ln_" + randomHex(8));
        line.put("dishId", String.valueOf(AiHelpers.asLong(dish.get("id"), 0L)));
        line.put("restaurantId", String.valueOf(AiHelpers.asLong(dish.get("store_id"), 0L)));
        line.put("restaurantName", AiHelpers.str(dish.get("store_name"), ""));
        line.put("name", AiHelpers.str(dish.get("name"), ""));
        line.put("imageUrl", AiHelpers.str(dish.get("image_url"), ""));
        line.put("category", AiHelpers.str(dish.get("category"), ""));
        line.put("quantity", quantity);
        line.put("unitPriceVnd", unitPrice);
        line.put("selectedOptions", selectedOptions);
        line.put("optionsExtraVnd", optExtra);
        line.put("lineTotalVnd", (unitPrice + optExtra) * quantity);
        line.put("note", note != null ? note : "");
        return line;
    }

    private List<Map<String, Object>> mergeLineItem(List<Map<String, Object>> current, Map<String, Object> newLine) {
        List<Map<String, Object>> next = new ArrayList<>(current);
        String targetDishId = AiHelpers.str(newLine.get("dishId"), "");
        String targetOpts = writeJson(newLine.get("selectedOptions"));
        for (int i = 0; i < next.size(); i++) {
            Map<String, Object> it = next.get(i);
            if (targetDishId.equals(AiHelpers.str(it.get("dishId"), ""))
                    && targetOpts.equals(writeJson(it.get("selectedOptions")))
                    && AiHelpers.str(newLine.get("note"), "").equals(AiHelpers.str(it.get("note"), ""))) {
                int mergedQty = clampQuantity(
                        AiHelpers.asInt(it.get("quantity"), 1) + AiHelpers.asInt(newLine.get("quantity"), 1));
                long unit = AiHelpers.asLong(it.get("unitPriceVnd"), 0L);
                long extra = AiHelpers.asLong(it.get("optionsExtraVnd"), 0L);
                Map<String, Object> copy = new LinkedHashMap<>(it);
                copy.put("quantity", mergedQty);
                copy.put("lineTotalVnd", (unit + extra) * mergedQty);
                next.set(i, copy);
                return next;
            }
        }
        next.add(newLine);
        return next;
    }

    private void updateDraftItemsAndMeta(
            long draftId,
            List<Map<String, Object>> items,
            Long addressId,
            String voucherCode,
            boolean voucherAuto,
            String paymentMethod,
            String customerNote,
            String scheduledFor) {
        LocalDateTime now = nowVn();
        jdbc.update(
                "UPDATE ai_order_drafts SET items_json = ?, address_id = ?, voucher_code = ?, voucher_auto = ?, "
                        + "payment_method = ?, customer_note = ?, scheduled_for = ?, version = version + 1, "
                        + "expires_at = ?, updated_at = ? WHERE id = ?",
                writeJson(items), addressId, voucherCode, voucherAuto, paymentMethod,
                customerNote, scheduledFor,
                now.plusMinutes(DRAFT_TTL_MINUTES).format(FinanceHelpers.SQL_DT),
                now.format(FinanceHelpers.SQL_DT),
                draftId);
    }

    private Map<String, Object> findActiveDraftRow(long userId, String conversationId) {
        String nowSql = nowVn().format(FinanceHelpers.SQL_DT);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM ai_order_drafts "
                        + "WHERE user_id = ? AND conversation_id = ? "
                        + "AND state NOT IN ('CONFIRMED','CANCELLED','EXPIRED') AND expires_at > ? "
                        + "ORDER BY id DESC LIMIT 1",
                userId, conversationId, nowSql);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<String, Object> requireActiveDraftByUid(long userId, String draftUid) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM ai_order_drafts WHERE draft_uid = ? AND user_id = ? LIMIT 1",
                draftUid, userId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "draft_not_found", "Không tìm thấy giỏ nháp.");
        }
        Map<String, Object> r = rows.getFirst();
        String state = AiHelpers.str(r.get("state"), "");
        if ("CONFIRMED".equalsIgnoreCase(state) || "CANCELLED".equalsIgnoreCase(state)) {
            throw new ApiException(HttpStatus.CONFLICT, "draft_closed", "Giỏ nháp đã kết thúc.");
        }
        LocalDateTime exp = parseDbTimestamp(r.get("expires_at"));
        if (exp != null && exp.isBefore(nowVn())) {
            jdbc.update("UPDATE ai_order_drafts SET state = 'EXPIRED' WHERE id = ?", r.get("id"));
            throw new ApiException(HttpStatus.CONFLICT, "draft_expired", "Giỏ nháp đã hết hạn.");
        }
        return r;
    }

    private Map<String, Object> loadDraftById(long id, long userId) {
        return jdbc.queryForMap("SELECT * FROM ai_order_drafts WHERE id = ? AND user_id = ?", id, userId);
    }

    private void cancelDraftRow(long draftId) {
        String nowSql = nowVn().format(FinanceHelpers.SQL_DT);
        jdbc.update("UPDATE ai_order_drafts SET state = 'CANCELLED', updated_at = ? WHERE id = ?", nowSql, draftId);
        jdbc.update("UPDATE ai_order_quotes SET status = 'superseded' WHERE draft_id = ? AND status = 'active'", draftId);
    }

    private Map<String, Object> loadStoreRow(long storeId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, address_line, latitude, longitude, avg_prep_minutes FROM stores WHERE id = ? AND deleted_at IS NULL LIMIT 1",
                storeId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private List<Map<String, Object>> loadUserAddresses(long userId) {
        return jdbc.queryForList(
                "SELECT id, label, receiver_name, receiver_phone, address_line, latitude, longitude, is_default "
                        + "FROM user_addresses WHERE user_id = ? ORDER BY is_default DESC, id DESC LIMIT 15",
                userId);
    }

    private Long findDefaultAddressId(long userId) {
        List<Map<String, Object>> rows = loadUserAddresses(userId);
        return rows.isEmpty() ? null : AiHelpers.nullableLong(rows.getFirst().get("id"));
    }

    private Map<String, Object> requireUserAddress(long userId, long addressId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, label, receiver_name, receiver_phone, address_line, latitude, longitude, is_default "
                        + "FROM user_addresses WHERE id = ? AND user_id = ? LIMIT 1",
                addressId, userId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "address_not_found", "Không tìm thấy địa chỉ giao hàng.");
        }
        return rows.getFirst();
    }

    private Map<String, Object> formatAddressOption(Map<String, Object> a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(AiHelpers.asLong(a.get("id"), 0L)));
        m.put("label", AiHelpers.str(a.get("label"), "Địa chỉ"));
        m.put("receiverName", AiHelpers.str(a.get("receiver_name"), ""));
        m.put("receiverPhone", AiHelpers.str(a.get("receiver_phone"), ""));
        m.put("addressLine", AiHelpers.str(a.get("address_line"), ""));
        m.put("latitude", a.get("latitude") != null ? AiHelpers.asDouble(a.get("latitude"), 0) : null);
        m.put("longitude", a.get("longitude") != null ? AiHelpers.asDouble(a.get("longitude"), 0) : null);
        m.put("isDefault", FinanceHelpers.asBool(a.get("is_default")));
        return m;
    }

    private Map<String, Object> loadCreatedOrderSummary(
            long orderId,
            long storeId,
            OrderDtos.QuoteView quote,
            String paymentMethod,
            String addressLine,
            String receiverName,
            String receiverPhone,
            String scheduledFor) {
        Map<String, Object> store = loadStoreRow(storeId);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT code, status, payment_status FROM orders WHERE id = ? LIMIT 1", orderId);
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.getFirst();
        boolean isPayos = "payos".equalsIgnoreCase(paymentMethod);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(orderId));
        out.put("code", AiHelpers.str(row.get("code"), "FH" + orderId));
        out.put("status", AiHelpers.str(row.get("status"), isPayos ? "PENDING_PAYMENT" : "PENDING"));
        out.put("paymentMethod", isPayos ? "PAYOS" : "COD");
        out.put("paymentStatus", AiHelpers.str(row.get("payment_status"), "PENDING"));
        out.put("subtotalVnd", quote.subtotal().longValue());
        out.put("deliveryFeeVnd", quote.shippingFee().longValue());
        out.put("serviceFeeVnd", quote.serviceFee().longValue());
        out.put("discountVnd", quote.discountAmount().longValue());
        out.put("totalVnd", quote.totalPrice().longValue());
        out.put("restaurantId", String.valueOf(storeId));
        out.put("restaurantName", store != null ? AiHelpers.str(store.get("name"), "") : "");
        out.put("deliveryAddress", addressLine);
        out.put("receiverName", receiverName);
        out.put("receiverPhone", receiverPhone);
        out.put("scheduledFor", scheduledFor != null ? scheduledFor : null);
        out.put("requiresOnlinePayment", isPayos);
        return out;
    }

    private List<Map<String, Object>> buildScheduleSlots(LocalDateTime now) {
        List<Map<String, Object>> slots = new ArrayList<>();
        LocalDateTime base = now.plusMinutes(45).withSecond(0).withNano(0);
        int minute = base.getMinute();
        int aligned = ((minute + 14) / 15) * 15;
        if (aligned >= 60) {
            base = base.plusHours(1).withMinute(0);
        } else {
            base = base.withMinute(aligned);
        }
        DateTimeFormatter lblFmt = DateTimeFormatter.ofPattern("HH:mm dd/MM");
        for (int i = 0; i < 4; i++) {
            LocalDateTime slot = base.plusMinutes(i * 30L);
            slots.add(Map.of(
                    "iso", slot.format(ISO_VN),
                    "label", slot.format(lblFmt)));
        }
        return slots;
    }

    private static long requireCustomer(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthenticated", "Chưa đăng nhập.");
        }
        String androidRole = principal.androidRole() != null ? principal.androidRole() : "";
        String dbRole = principal.databaseRole() != null ? principal.databaseRole() : "";
        if (!"customer".equalsIgnoreCase(dbRole) && !"user".equalsIgnoreCase(androidRole)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Chỉ khách hàng mới dùng được giỏ nháp AI.");
        }
        return principal.userId();
    }

    private static String normalizeConversationId(String raw) {
        if (raw == null || raw.isBlank()) return "default";
        String clean = raw.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return clean.length() > 64 ? clean.substring(0, 64) : clean;
    }

    private static String normalizePaymentMethod(String raw) {
        if (raw == null || raw.isBlank()) return "cash";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("payos".equals(lower) || "online".equals(lower)) return "payos";
        if ("cod".equals(lower) || "cash".equals(lower)) return "cash";
        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_payment_method", "Phương thức thanh toán chỉ hỗ trợ cash hoặc payos.");
    }

    private static String parseScheduledFor(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Timestamp dt = FinanceHelpers.parseTimestamp(raw);
            if (dt == null) throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_schedule", "Thời gian hẹn giao không hợp lệ.");
            return dt.toLocalDateTime().format(FinanceHelpers.SQL_DT);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_schedule", "Thời gian hẹn giao không hợp lệ.");
        }
    }

    private static int clampQuantity(int q) {
        if (q < 1) return 1;
        return Math.min(q, 20);
    }

    private static long parsePositiveLong(Object val, String field) {
        Long parsed = parsePositiveLongOrNull(val);
        if (parsed == null || parsed <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "validation_failed", field + " không hợp lệ.");
        }
        return parsed;
    }

    private static Long parsePositiveLongOrNull(Object val) {
        if (val == null) return null;
        if (val instanceof Number n) return n.longValue() > 0 ? n.longValue() : null;
        try {
            long v = Long.parseLong(val.toString().trim());
            return v > 0 ? v : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<Long> parseLongList(Object raw) {
        List<Long> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                Long v = parsePositiveLongOrNull(o);
                if (v != null) out.add(v);
            }
        }
        return out;
    }

    private static List<String> parseStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !o.toString().isBlank()) {
                    out.add(o.toString().trim());
                }
            }
        }
        return out;
    }

    private static String sanitizeNote(String s, int max) {
        if (s == null) return "";
        String clean = s.trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    private List<Map<String, Object>> parseItemsJson(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("Không thể tuần tự hóa JSON giỏ nháp.", ex);
        }
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static BigDecimal asBigDecimal(Object val) {
        if (val == null) return null;
        try {
            return new BigDecimal(val.toString().trim());
        } catch (Exception ex) {
            return null;
        }
    }

    private static LocalDateTime nowVn() {
        return LocalDateTime.now(FinanceHelpers.VN_ZONE);
    }

    private static LocalDateTime parseDbTimestamp(Object val) {
        if (val instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        String s = FinanceHelpers.nullableStr(val);
        if (s == null) return null;
        try {
            return LocalDateTime.parse(s.substring(0, 19).replace('T', ' '), FinanceHelpers.SQL_DT);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String timestampStr(Object val) {
        LocalDateTime dt = parseDbTimestamp(val);
        return dt != null ? dt.format(FinanceHelpers.SQL_DT) : null;
    }

    private static String isoStr(Object val) {
        LocalDateTime dt = parseDbTimestamp(val);
        return dt != null ? dt.format(ISO_VN) : null;
    }

    private static String randomHex(int length) {
        byte[] bytes = new byte[(length + 1) / 2];
        RNG.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.substring(0, length);
    }

    /** Kết quả thao tác tạo/cập nhật draft (hỗ trợ cả 409 storeConflict kèm payload). */
    public record DraftActionResult(HttpStatus status, Map<String, Object> data, String error, String code) { }
}
