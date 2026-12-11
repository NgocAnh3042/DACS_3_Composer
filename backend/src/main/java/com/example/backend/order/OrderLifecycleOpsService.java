package com.example.backend.order;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import com.example.backend.notification.FcmNotificationEvent;
import com.example.backend.review.StoreOperationalHelper;
import com.example.backend.sellerops.StoreCapabilityService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Service xử lý các endpoint vòng đời đơn hàng bổ sung:
 * - POST /api/orders/{id}/handover
 * - PATCH|PUT|POST /api/orders/{id}/prep-time
 * - GET|POST /api/orders/{id}/reorder-preview
 */
@Service
public class OrderLifecycleOpsService {
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;

    public OrderLifecycleOpsService(
            JdbcTemplate jdbc,
            StoreCapabilityService capabilityService,
            ObjectMapper objectMapper,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
        this.objectMapper = objectMapper;
        this.events = events;
    }

    @Transactional
    public Map<String, Object> confirmMerchantHandover(
            FirebasePrincipal actor,
            long orderId,
            Map<String, Object> input) {
        long actorId = requireActorId(actor);
        Map<String, Object> safe = input != null ? input : Map.of();
        int bagCount = safe.get("bagCount") instanceof Number n
                ? Math.max(1, Math.min(20, n.intValue()))
                : Math.max(1, Math.min(20, FinanceHelpers.asInt(safe.get("bagCount")) > 0 ? FinanceHelpers.asInt(safe.get("bagCount")) : 1));
        List<?> checklist = safe.get("checklist") instanceof List<?> list ? list : List.of();
        String submittedCode = FinanceHelpers.str(safe.get("handoverCode")).trim().toUpperCase(Locale.ROOT);

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT o.id, o.code, o.store_id, o.status,
                       o.handover_code, o.handover_bag_count, o.handover_confirmed_at,
                       de.driver_id, dr.user_id AS driver_user_id, du.name AS driver_name
                FROM orders o
                LEFT JOIN deliveries de ON de.order_id = o.id
                LEFT JOIN drivers dr ON dr.id = de.driver_id
                LEFT JOIN users du ON du.id = dr.user_id
                WHERE o.id = ?
                LIMIT 1
                """, orderId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        }
        Map<String, Object> ord = rows.getFirst();
        long storeId = FinanceHelpers.asLong(ord.get("store_id"));
        if (!"admin".equals(actor.databaseRole())
                && !capabilityService.hasCapability(actor, storeId, "canManageOrders")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "STORE_OWNERSHIP_REQUIRED",
                    "Bạn không có quyền xác nhận bàn giao đơn hàng này.");
        }

        String st = FinanceHelpers.str(ord.get("status")).toLowerCase(Locale.ROOT);
        if (!"accepted".equals(st) && !"shipping".equals(st)) {
            throw new ApiException(HttpStatus.CONFLICT, "HANDOVER_INVALID_STATUS",
                    "Chỉ xác nhận bàn giao khi đơn đã sẵn sàng giao hoặc đang bàn giao cho tài xế.");
        }
        if (ord.get("driver_id") == null) {
            throw new ApiException(HttpStatus.CONFLICT, "DRIVER_NOT_ASSIGNED",
                    "Đơn hàng chưa có tài xế nhận chuyến nên chưa thể xác nhận bàn giao.");
        }

        String orderCode = FinanceHelpers.str(ord.get("code"));
        String existingHandoverCode = FinanceHelpers.str(ord.get("handover_code")).trim();
        String expectedCode = !existingHandoverCode.isEmpty()
                ? existingHandoverCode.toUpperCase(Locale.ROOT)
                : defaultHandoverCode(orderCode, orderId);

        if (!submittedCode.isEmpty() && !submittedCode.equals(expectedCode)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "HANDOVER_CODE_MISMATCH",
                    "Mã bàn giao quán–tài xế không khớp. Vui lòng đối chiếu lại mã " + expectedCode + ".");
        }

        String driverName = FinanceHelpers.str(ord.get("driver_name")).trim();
        String confirmedAt = FinanceHelpers.fmtObjDt(ord.get("handover_confirmed_at"));
        if (confirmedAt != null && !confirmedAt.isBlank()) {
            int savedBags = FinanceHelpers.asInt(ord.get("handover_bag_count"));
            return orderedHandoverResponse(true, true, orderId, st, expectedCode,
                    savedBags > 0 ? savedBags : 1, confirmedAt, driverName);
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        String nowStr = FinanceHelpers.fmtDt(now);
        Timestamp nowTs = Timestamp.valueOf(now);
        String checklistJson = null;
        if (!checklist.isEmpty()) {
            try {
                checklistJson = objectMapper.writeValueAsString(checklist);
            } catch (Exception ignored) { }
        }

        jdbc.update("""
                UPDATE orders
                SET handover_code = ?, handover_bag_count = ?, handover_confirmed_at = ?,
                    handover_confirmed_by_user_id = ?, handover_checklist_json = ?, updated_at = ?
                WHERE id = ?
                """, expectedCode, bagCount, nowTs, actorId, checklistJson, nowTs, orderId);

        String displayDriver = driverName.isEmpty() ? "Tài xế" : driverName;
        String note = truncate("Quán đã xác nhận bàn giao " + bagCount + " túi cho tài xế "
                + displayDriver + " (Mã bàn giao " + expectedCode + ")", 500);
        jdbc.update("INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, ?, ?, ?, ?)",
                orderId, st, note, actorId, nowTs);
        jdbc.update("INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, created_at) VALUES (?, ?, 'order', ?, ?, ?)",
                actorId, storeId, "Bàn giao đơn #" + orderCode, note, nowTs);

        return orderedHandoverResponse(true, false, orderId, st, expectedCode, bagCount, nowStr, driverName);
    }

    @Transactional
    public Map<String, Object> updateOrderPrepTime(
            FirebasePrincipal actor,
            long orderId,
            Map<String, Object> input) {
        long actorId = requireActorId(actor);
        Map<String, Object> safe = input != null ? input : Map.of();
        Object rawPrep = safe.get("prepMinutes");
        if (rawPrep == null || !(rawPrep instanceof Number || isNumeric(String.valueOf(rawPrep)))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PREP_MINUTES",
                    "Vui lòng chọn thời gian chuẩn bị hợp lệ (5–120 phút).");
        }
        int prepMinutes = FinanceHelpers.asInt(rawPrep);
        if (prepMinutes < 5 || prepMinutes > 120) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PREP_MINUTES",
                    "Thời gian chuẩn bị phải nằm trong khoảng 5 đến 120 phút.");
        }
        String reason = truncate(FinanceHelpers.str(safe.get("reason")).trim(), 255);

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT o.id, o.code, o.customer_id, o.store_id, o.status
                FROM orders o
                WHERE o.id = ?
                LIMIT 1
                """, orderId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        }
        Map<String, Object> ord = rows.getFirst();
        long storeId = FinanceHelpers.asLong(ord.get("store_id"));
        if (!"admin".equals(actor.databaseRole())
                && !capabilityService.hasCapability(actor, storeId, "canManageOrders")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "STORE_OWNERSHIP_REQUIRED",
                    "Bạn không có quyền điều chỉnh thời gian chuẩn bị đơn hàng này.");
        }
        if (!"processing".equalsIgnoreCase(FinanceHelpers.str(ord.get("status")))) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_PROCESSING",
                    "Chỉ điều chỉnh thời gian chuẩn bị khi đơn đang làm.");
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        LocalDateTime estReady = now.plusMinutes(prepMinutes);
        Timestamp nowTs = Timestamp.valueOf(now);
        Timestamp estTs = Timestamp.valueOf(estReady);
        String estReadyStr = FinanceHelpers.fmtDt(estReady);

        jdbc.update("UPDATE orders SET prep_minutes = ?, estimated_ready_at = ?, updated_at = ? WHERE id = ?",
                prepMinutes, estTs, nowTs, orderId);

        String orderCode = FinanceHelpers.str(ord.get("code"));
        String note = truncate("Quán điều chỉnh thời gian chuẩn bị thêm/còn " + prepMinutes
                + " phút (dự kiến xong lúc " + estReady.format(HH_MM) + ")"
                + (reason.isEmpty() ? "" : ": " + reason), 500);
        jdbc.update("INSERT INTO order_status_logs (order_id, status, note, actor_user_id, created_at) VALUES (?, 'processing', ?, ?, ?)",
                orderId, note, actorId, nowTs);
        jdbc.update("INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, created_at) VALUES (?, ?, 'order', ?, ?, ?)",
                actorId, storeId, "Đổi giờ chuẩn bị đơn #" + orderCode, note, nowTs);

        long customerId = FinanceHelpers.asLong(ord.get("customer_id"));
        if (customerId > 0) {
            events.publishEvent(new FcmNotificationEvent(
                    List.of(customerId),
                    "order_status",
                    "Cập nhật thời gian chuẩn bị đơn #" + orderCode,
                    "Quán dự kiến hoàn tất món lúc " + estReady.format(HH_MM) + ".",
                    orderId));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("orderId", Long.toString(orderId));
        res.put("prepMinutes", prepMinutes);
        res.put("estimatedReadyAt", estReadyStr);
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> previewReorder(FirebasePrincipal actor, long orderId) {
        long actorId = requireActorId(actor);
        List<Map<String, Object>> ordRows = jdbc.queryForList(
                "SELECT id, code, customer_id, store_id, status FROM orders WHERE id = ? LIMIT 1",
                orderId);
        if (ordRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng cũ.");
        }
        Map<String, Object> order = ordRows.getFirst();
        if (!"admin".equals(actor.databaseRole())
                && FinanceHelpers.asLong(order.get("customer_id")) != actorId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_OWNERSHIP_REQUIRED",
                    "Bạn không có quyền đặt lại đơn hàng này.");
        }

        long storeId = FinanceHelpers.asLong(order.get("store_id"));
        List<Map<String, Object>> storeRows = jdbc.queryForList("""
                SELECT id, name, status, deleted_at, is_open, open_time, close_time,
                       avg_prep_minutes, closed_until, closure_reason
                FROM stores
                WHERE id = ?
                LIMIT 1
                """, storeId);
        Map<String, Object> store = storeRows.isEmpty() ? null : storeRows.getFirst();
        boolean storeActive = store != null
                && "active".equalsIgnoreCase(FinanceHelpers.str(store.get("status")))
                && store.get("deleted_at") == null;

        StoreOperationalHelper.OperationalStatus opState = storeActive
                ? StoreOperationalHelper.computeOperationalStatus(
                        jdbc, storeId,
                        FinanceHelpers.str(store.get("status")),
                        FinanceHelpers.asBool(store.get("is_open")),
                        store.get("closed_until") instanceof Timestamp ts ? ts : null,
                        FinanceHelpers.nullableStr(store.get("closure_reason")),
                        FinanceHelpers.str(store.get("open_time")),
                        FinanceHelpers.str(store.get("close_time")))
                : new StoreOperationalHelper.OperationalStatus(
                        "CLOSED", "Quán ngừng hoạt động", false, null, null);

        List<Map<String, Object>> orderItems = jdbc.queryForList(
                "SELECT id, dish_id, dish_name, unit_price, quantity, note FROM order_items WHERE order_id = ? ORDER BY id ASC",
                orderId);

        Map<Long, List<Map<String, Object>>> optsByOrderItem = new HashMap<>();
        if (!orderItems.isEmpty()) {
            List<Long> oiIds = orderItems.stream().map(r -> FinanceHelpers.asLong(r.get("id"))).toList();
            String marks = String.join(",", Collections.nCopies(oiIds.size(), "?"));
            List<Map<String, Object>> oioRows = jdbc.queryForList(
                    "SELECT order_item_id, option_id, option_name, extra_price "
                            + "FROM order_item_options WHERE order_item_id IN (" + marks + ") ORDER BY id ASC",
                    oiIds.toArray());
            for (Map<String, Object> r : oioRows) {
                optsByOrderItem.computeIfAbsent(FinanceHelpers.asLong(r.get("order_item_id")), k -> new ArrayList<>()).add(r);
            }
        }

        Set<Long> dishIdSet = new LinkedHashSet<>();
        for (Map<String, Object> oi : orderItems) {
            long did = FinanceHelpers.asLong(oi.get("dish_id"));
            if (did > 0) dishIdSet.add(did);
        }

        Map<Long, Map<String, Object>> liveDishes = new HashMap<>();
        Map<Long, List<LiveGroup>> liveGroupsByDish = new HashMap<>();
        if (!dishIdSet.isEmpty()) {
            List<Long> dishIds = new ArrayList<>(dishIdSet);
            String marks = String.join(",", Collections.nCopies(dishIds.size(), "?"));
            List<Map<String, Object>> dishRows = jdbc.queryForList(
                    "SELECT d.id, d.store_id, d.name, d.price, d.image_url, d.is_available, d.deleted_at, "
                            + "d.paused_until, d.is_hidden, COALESCE(mc.name, '') AS category_name "
                            + "FROM dishes d LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id "
                            + "WHERE d.id IN (" + marks + ")",
                    dishIds.toArray());
            for (Map<String, Object> dr : dishRows) {
                liveDishes.put(FinanceHelpers.asLong(dr.get("id")), dr);
            }
            liveGroupsByDish = loadLiveOptionGroups(dishIds);
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        List<Map<String, Object>> itemsOut = new ArrayList<>();
        List<String> unavailableNotices = new ArrayList<>();
        List<String> priceChangeNotices = new ArrayList<>();
        int validCount = 0;

        for (Map<String, Object> oi : orderItems) {
            long oiId = FinanceHelpers.asLong(oi.get("id"));
            long did = FinanceHelpers.asLong(oi.get("dish_id"));
            String oldName = FinanceHelpers.str(oi.get("dish_name"));
            double oldUnitPrice = FinanceHelpers.asDouble(oi.get("unit_price"));
            int qty = Math.max(1, FinanceHelpers.asInt(oi.get("quantity")));
            String note = FinanceHelpers.str(oi.get("note"));
            List<Map<String, Object>> oldOpts = optsByOrderItem.getOrDefault(oiId, List.of());

            Map<String, Object> liveDish = did > 0 ? liveDishes.get(did) : null;
            boolean dishPaused = liveDish != null
                    && liveDish.get("paused_until") instanceof Timestamp pTs
                    && pTs.toLocalDateTime().isAfter(now);
            boolean dishHidden = liveDish != null && FinanceHelpers.asBool(liveDish.get("is_hidden"));
            boolean dishOk = liveDish != null
                    && liveDish.get("deleted_at") == null
                    && FinanceHelpers.asLong(liveDish.get("store_id")) == storeId
                    && FinanceHelpers.asBool(liveDish.get("is_available"))
                    && !dishPaused
                    && !dishHidden;

            if (!dishOk) {
                String reason = liveDish == null ? "Món không còn trong thực đơn"
                        : (dishPaused ? "Món đang tạm ngưng bán" : "Món hiện tạm hết");
                unavailableNotices.add(oldName + " (" + reason + ")");
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("dishId", Long.toString(did));
                item.put("name", oldName);
                item.put("imageUrl", liveDish != null ? FinanceHelpers.str(liveDish.get("image_url")) : "");
                item.put("category", liveDish != null ? FinanceHelpers.str(liveDish.get("category_name")) : "");
                item.put("quantity", qty);
                item.put("oldUnitPrice", oldUnitPrice);
                item.put("liveBasePrice", liveDish != null ? FinanceHelpers.asDouble(liveDish.get("price")) : oldUnitPrice);
                item.put("liveUnitPrice", liveDish != null ? FinanceHelpers.asDouble(liveDish.get("price")) : oldUnitPrice);
                item.put("available", false);
                item.put("reason", reason);
                item.put("selectedOptions", List.of());
                item.put("note", note);
                item.put("hasMissingRequiredOptions", false);
                itemsOut.add(item);
                continue;
            }

            List<LiveGroup> liveGroups = liveGroupsByDish.getOrDefault(did, List.of());
            Map<String, LiveOption> liveOptById = new HashMap<>();
            for (LiveGroup g : liveGroups) {
                for (LiveOption o : g.options()) {
                    liveOptById.put(o.id(), o);
                }
            }

            List<Map<String, Object>> resolvedOpts = new ArrayList<>();
            List<String> missingOptNames = new ArrayList<>();
            Set<String> selectedIds = new LinkedHashSet<>();
            double liveExtra = 0.0;
            for (Map<String, Object> oldOpt : oldOpts) {
                String oidKey = oldOpt.get("option_id") != null ? Long.toString(FinanceHelpers.asLong(oldOpt.get("option_id"))) : "";
                LiveOption lo = !oidKey.isEmpty() ? liveOptById.get(oidKey) : null;
                if (lo != null && lo.available()) {
                    liveExtra += lo.extraPrice();
                    selectedIds.add(oidKey);
                    Map<String, Object> ro = new LinkedHashMap<>();
                    ro.put("optionId", oidKey);
                    ro.put("name", lo.name());
                    ro.put("extraPrice", lo.extraPrice());
                    resolvedOpts.add(ro);
                } else {
                    missingOptNames.add(FinanceHelpers.str(oldOpt.get("option_name")));
                }
            }

            boolean missingRequired = false;
            for (LiveGroup g : liveGroups) {
                if (g.minSelect() <= 0) continue;
                int matched = 0;
                for (LiveOption o : g.options()) {
                    if (selectedIds.contains(o.id())) matched++;
                }
                if (matched < g.minSelect()) {
                    missingRequired = true;
                }
            }

            double liveBase = FinanceHelpers.asDouble(liveDish.get("price"));
            double liveUnit = liveBase + liveExtra;
            String liveName = FinanceHelpers.str(liveDish.get("name"));
            if (Math.abs(liveUnit - oldUnitPrice) >= 1.0) {
                priceChangeNotices.add(liveName + ": "
                        + FinanceHelpers.formatVnd(Math.round(oldUnitPrice)) + " -> "
                        + FinanceHelpers.formatVnd(Math.round(liveUnit)));
            }

            String itemReason = null;
            if (!missingOptNames.isEmpty()) {
                itemReason = "Một số tùy chọn cũ đã hết: " + String.join(", ", missingOptNames);
                priceChangeNotices.add(liveName + " (" + itemReason + ")");
            }
            if (missingRequired) {
                itemReason = "Món cần chọn lại tùy chọn bắt buộc trước khi đặt.";
                unavailableNotices.add(liveName + " (cần chọn lại tùy chọn bắt buộc)");
            } else {
                validCount++;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dishId", Long.toString(did));
            item.put("name", liveName);
            item.put("imageUrl", FinanceHelpers.str(liveDish.get("image_url")));
            item.put("category", FinanceHelpers.str(liveDish.get("category_name")));
            item.put("quantity", qty);
            item.put("oldUnitPrice", oldUnitPrice);
            item.put("liveBasePrice", liveBase);
            item.put("liveUnitPrice", liveUnit);
            item.put("available", !missingRequired);
            item.put("reason", itemReason);
            item.put("selectedOptions", resolvedOpts);
            item.put("note", note);
            item.put("hasMissingRequiredOptions", missingRequired);
            itemsOut.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", Long.toString(orderId));
        out.put("orderCode", FinanceHelpers.str(order.get("code")).isEmpty() ? "FH" + orderId : FinanceHelpers.str(order.get("code")));
        out.put("restaurantId", Long.toString(storeId));
        out.put("restaurantName", store != null ? FinanceHelpers.str(store.get("name")) : "Cửa hàng đối tác");
        out.put("restaurantOpen", storeActive && opState.isAcceptingImmediate());
        out.put("operationalStatus", opState.operationalStatus());
        out.put("operationalStatusLabel", opState.operationalStatusLabel());
        out.put("isAcceptingImmediate", opState.isAcceptingImmediate());
        out.put("items", itemsOut);
        out.put("unavailableItems", unavailableNotices);
        out.put("priceChanges", priceChangeNotices);
        out.put("canReorder", validCount > 0);
        return out;
    }

    private Map<Long, List<LiveGroup>> loadLiveOptionGroups(List<Long> dishIds) {
        String marks = String.join(",", Collections.nCopies(dishIds.size(), "?"));
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT dog.dish_id, og.id AS group_id, og.min_select,
                       o.id AS option_id, o.name AS option_name, o.extra_price, o.is_available
                FROM dish_option_groups dog
                JOIN option_groups og ON og.id = dog.option_group_id
                LEFT JOIN options o ON o.option_group_id = og.id AND o.is_available = TRUE
                WHERE dog.dish_id IN (""" + marks + ") ORDER BY dog.sort_order ASC, og.id ASC, o.sort_order ASC",
                dishIds.toArray());

        Map<Long, Map<Long, LiveGroupAcc>> byDish = new HashMap<>();
        for (Map<String, Object> r : rows) {
            long dishId = FinanceHelpers.asLong(r.get("dish_id"));
            long groupId = FinanceHelpers.asLong(r.get("group_id"));
            int minSel = FinanceHelpers.asInt(r.get("min_select"));
            LiveGroupAcc grp = byDish
                    .computeIfAbsent(dishId, k -> new LinkedHashMap<>())
                    .computeIfAbsent(groupId, k -> new LiveGroupAcc(minSel, new ArrayList<>()));
            if (r.get("option_id") != null) {
                grp.options().add(new LiveOption(
                        Long.toString(FinanceHelpers.asLong(r.get("option_id"))),
                        FinanceHelpers.str(r.get("option_name")),
                        FinanceHelpers.asDouble(r.get("extra_price")),
                        FinanceHelpers.asBool(r.get("is_available"))));
            }
        }
        Map<Long, List<LiveGroup>> out = new HashMap<>();
        for (var e : byDish.entrySet()) {
            List<LiveGroup> gs = new ArrayList<>();
            for (LiveGroupAcc acc : e.getValue().values()) {
                gs.add(new LiveGroup(acc.minSelect(), acc.options()));
            }
            out.put(e.getKey(), gs);
        }
        return out;
    }

    private static Map<String, Object> orderedHandoverResponse(
            boolean ok,
            boolean noop,
            long orderId,
            String status,
            String handoverCode,
            int bagCount,
            String confirmedAt,
            String driverName) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", ok);
        res.put("noop", noop);
        res.put("orderId", Long.toString(orderId));
        res.put("status", status.toUpperCase(Locale.ROOT));
        res.put("handoverCode", handoverCode);
        res.put("handoverBagCount", bagCount);
        res.put("handoverConfirmedAt", confirmedAt);
        res.put("driverName", driverName);
        return res;
    }

    private static String defaultHandoverCode(String orderCode, long orderId) {
        String alnum = orderCode.replaceAll("[^A-Za-z0-9]", "");
        String base = alnum.isEmpty() ? Long.toString(orderId) : alnum;
        String tail = base.length() <= 4 ? base : base.substring(base.length() - 4);
        return "BH-" + tail.toUpperCase(Locale.ROOT);
    }

    private static long requireActorId(FirebasePrincipal p) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Yêu cầu đăng nhập.");
        }
        return p.userId();
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isBlank()) return false;
        try {
            Double.parseDouble(s.trim());
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private record LiveOption(String id, String name, double extraPrice, boolean available) { }
    private record LiveGroupAcc(int minSelect, List<LiveOption> options) { }
    private record LiveGroup(int minSelect, List<LiveOption> options) { }
}
