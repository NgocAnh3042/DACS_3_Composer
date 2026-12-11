package com.example.backend.ai;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service điều phối trợ lý AI gợi ý món, hỏi đáp từ DB thật và đặt món nháp (/api/ai/meal-advisor).
 */
@Service
public class MealAdvisorService {
    private static final long MAX_BUDGET_VND = 10_000_000L;
    private static final long MIN_BUDGET_VND = 1_000L;
    private static final long DEFAULT_DELIVERY_FEE_VND = 15_000L;
    private static final int MAX_PER_MIN = 4;
    private static final int MAX_PER_HOUR = 20;

    private final JdbcTemplate jdbc;
    private final AiPreferencesService preferencesService;
    private final AiQualityService qualityService;
    private final AiOrderDraftService draftService;
    private final AiLlmClient llmClient;
    private final FoodVisionMatcherService visionMatcher;
    private final Map<Long, Deque<Long>> rateWindows = new ConcurrentHashMap<>();

    public MealAdvisorService(
            JdbcTemplate jdbc,
            AiPreferencesService preferencesService,
            AiQualityService qualityService,
            AiOrderDraftService draftService,
            AiLlmClient llmClient,
            FoodVisionMatcherService visionMatcher) {
        this.jdbc = jdbc;
        this.preferencesService = preferencesService;
        this.qualityService = qualityService;
        this.draftService = draftService;
        this.llmClient = llmClient;
        this.visionMatcher = visionMatcher;
    }

    public AdvisorResult advise(FirebasePrincipal principal, Map<String, Object> body) {
        long startNs = System.nanoTime();
        long userId = requireCustomer(principal);
        Map<String, Object> input = body != null ? body : Map.of();

        @SuppressWarnings("unchecked")
        Map<String, Object> orderingAction = input.get("orderingAction") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : null;

        String message = AiHelpers.str(input.get("message"), "").trim();
        if (orderingAction == null && (message.isEmpty() || message.length() > 500)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_message", "Tin nhắn cần từ 1 đến 500 ký tự.");
        }

        long budget = MAX_BUDGET_VND;
        if (input.get("budget") != null) {
            budget = AiHelpers.asLong(input.get("budget"), -1L);
            if (budget < MIN_BUDGET_VND || budget > MAX_BUDGET_VND) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_budget", "Ngân sách phải nằm trong khoảng 1.000đ đến 10.000.000đ.");
            }
        }

        String budgetScope = AiHelpers.str(input.get("budgetScope"), "food").trim().toLowerCase(Locale.ROOT);
        if (!"food".equals(budgetScope) && !"total".equals(budgetScope)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_budget_scope", "budgetScope phải là food hoặc total.");
        }

        String imageUrl = FinanceHelpers.nullableStr(input.get("imageUrl"));
        if (imageUrl != null && !FoodVisionMatcherService.isAllowedImageUrl(imageUrl)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_image_url", "imageUrl không hợp lệ.");
        }

        checkRateLimit(userId);

        String convId = AiHelpers.str(input.get("conversationId"), "default");
        String messageId = "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        double providerMs = 0.0;
        int promptTokens = 0;
        int completionTokens = 0;
        int totalTokens = 0;
        String source = "llm";
        String branch = "recommend";
        String modelUsed = "";
        boolean retrievalHit = false;
        String fallbackReason = null;
        int providerCalls = 0;
        String taskOutcome = "success";
        boolean providerError = false;

        try {
            if (orderingAction != null) {
                branch = "ordering";
                source = "ordering_state_machine";
                Map<String, Object> data = handleOrderingAction(principal, convId, orderingAction, budget, budgetScope, messageId);
                return new AdvisorResult(data, elapsedMs(startNs), 0.0);
            }

            // Nhánh hỏi đáp grounded từ DB (đơn hàng, voucher, FAQ) khi không đính kèm ảnh
            if (imageUrl == null) {
                Map<String, Object> grounded = tryGroundedSupport(userId, message, budget, budgetScope, messageId);
                if (grounded != null) {
                    branch = "support";
                    source = AiHelpers.str(grounded.get("source"), "support_db");
                    retrievalHit = true;
                    return new AdvisorResult(grounded, elapsedMs(startNs), 0.0);
                }
            }

            // Nhánh gợi ý món ăn theo catalog thật + personalization + LLM
            Map<String, Object> prefPrompt = preferencesService.approvedForPrompt(userId);
            long dishCeiling = "total".equals(budgetScope)
                    ? Math.max(0L, budget - DEFAULT_DELIVERY_FEE_VND)
                    : budget;
            List<Map<String, Object>> candidates = loadCandidateDishes(dishCeiling, prefPrompt);
            List<Map<String, Object>> matched = rankLocalCandidates(candidates, message, dishCeiling);
            retrievalHit = !matched.isEmpty();

            if (imageUrl != null) {
                branch = "vision";
                if (!llmClient.isConfigured()) {
                    source = "fallback";
                    taskOutcome = "fallback";
                    fallbackReason = "vision_unconfigured";
                    List<Map<String, Object>> fbRecs = buildFallbackRecommendations(matched, budgetScope);
                    String fbMsg = fbRecs.isEmpty()
                            ? "Tính năng nhận diện ảnh hiện chưa bật khóa AI và thực đơn chưa có món khớp từ khóa của bạn."
                            : "Tính năng nhận diện ảnh hiện đang tạm bảo trì, mình gợi ý theo ghi chú của bạn từ thực đơn hiện có:";
                    Map<String, Object> out = buildBaseAdvice(
                            fbMsg, message, budget, budgetScope, candidates.size() < 5,
                            fbRecs, source, "recommend", messageId);
                    return new AdvisorResult(out, elapsedMs(startNs), 0.0);
                }
                long visStart = System.nanoTime();
                try {
                    providerCalls = 1;
                    FoodVisionMatcherService.VisionMatchOutcome outcome =
                            visionMatcher.analyzeAndMatch(imageUrl, message, budget, budgetScope, dishCeiling);
                    providerMs = elapsedMs(visStart);
                    if (outcome.llmResult() != null) {
                        modelUsed = outcome.llmResult().model();
                        promptTokens = outcome.llmResult().promptTokens();
                        completionTokens = outcome.llmResult().completionTokens();
                        totalTokens = outcome.llmResult().totalTokens();
                    }
                    source = outcome.source();
                    retrievalHit = !outcome.recommendations().isEmpty();
                    Map<String, Object> out = buildBaseAdvice(
                            outcome.message(), outcome.preferences(), budget, budgetScope,
                            outcome.catalogLimited(), outcome.recommendations(),
                            outcome.source(), outcome.kind(), messageId);
                    out.put("visionAnalysis", outcome.visionAnalysis());
                    return new AdvisorResult(out, elapsedMs(startNs), providerMs);
                } catch (ApiException ex) {
                    providerMs = elapsedMs(visStart);
                    providerError = true;
                    fallbackReason = ex.getCode();
                    List<Map<String, Object>> fbRecs = buildFallbackRecommendations(matched, budgetScope);
                    source = "fallback";
                    taskOutcome = "fallback";
                    String fbMsg = fbRecs.isEmpty()
                            ? "Không thể phân tích ảnh lúc này và hiện chưa có món phù hợp ngân sách bạn chọn. Bạn thử nhắn tên món hoặc tăng ngân sách nhé."
                            : "AI nhận diện ảnh đang tạm gián đoạn, mình gợi ý nhanh theo ghi chú của bạn:";
                    Map<String, Object> out = buildBaseAdvice(
                            fbMsg, message, budget, budgetScope, candidates.size() < 5,
                            fbRecs, source, "recommend", messageId);
                    out.put("warning", "Vision fallback (" + ex.getCode() + ")");
                    return new AdvisorResult(out, elapsedMs(startNs), providerMs);
                }
            }

            if (!llmClient.isConfigured()) {
                providerError = true;
                taskOutcome = "error";
                fallbackReason = "provider_unconfigured";
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_unconfigured", "Trợ lý AI chưa được cấu hình khóa API trên máy chủ.");
            }

            List<Map<String, Object>> llmPool = matched.size() >= 6
                    ? matched.subList(0, Math.min(25, matched.size()))
                    : candidates.subList(0, Math.min(25, candidates.size()));

            List<Map<String, Object>> recommendations = new ArrayList<>();
            String adviceText;
            if (llmPool.isEmpty()) {
                adviceText = "Hiện chưa tìm thấy món nào phù hợp trong mức ngân sách "
                        + FinanceHelpers.formatVnd(budget) + ". Bạn thử tăng ngân sách hoặc bỏ bớt điều kiện lọc nhé.";
                source = "catalog_empty";
            } else {
                long llmStart = System.nanoTime();
                try {
                    providerCalls = 1;
                    AiLlmClient.LlmResult llm = callRecommendationLlm(message, imageUrl, budget, budgetScope, prefPrompt, llmPool);
                    providerMs = elapsedMs(llmStart);
                    modelUsed = llm.model();
                    promptTokens = llm.promptTokens();
                    completionTokens = llm.completionTokens();
                    totalTokens = llm.totalTokens();
                    recommendations = reconcileRecommendations(llm.json(), llmPool, budgetScope);
                    adviceText = AiHelpers.str(llm.json().get("message"),
                            "Mình đã chọn một số món phù hợp với yêu cầu của bạn:");
                    if (recommendations.isEmpty() && !matched.isEmpty()) {
                        recommendations = buildFallbackRecommendations(matched, budgetScope);
                        source = "fallback";
                        fallbackReason = "empty_reconcile";
                    }
                } catch (ApiException ex) {
                    providerMs = elapsedMs(llmStart);
                    providerError = true;
                    fallbackReason = ex.getCode();
                    if (!matched.isEmpty()) {
                        recommendations = buildFallbackRecommendations(matched, budgetScope);
                        source = "fallback";
                        taskOutcome = "fallback";
                        adviceText = "Mình gợi ý nhanh các món phù hợp nhất từ thực đơn hiện có:";
                    } else {
                        taskOutcome = "error";
                        throw ex;
                    }
                }
            }

            if (imageUrl != null && !recommendations.isEmpty()) {
                adviceText = "Mình ghi nhận ảnh bạn gửi và gợi ý các món gần nhất trong thực đơn: " + adviceText;
            }

            Map<String, Object> out = buildBaseAdvice(
                    adviceText, message, budget, budgetScope, candidates.size() < 5,
                    recommendations, source, "recommend", messageId);
            return new AdvisorResult(out, elapsedMs(startNs), providerMs);
        } finally {
            qualityService.recordMetric(new AiQualityService.MetricEvent(
                    System.currentTimeMillis() / 1000L,
                    elapsedMs(startNs),
                    providerMs,
                    promptTokens,
                    completionTokens,
                    totalTokens,
                    source,
                    branch,
                    modelUsed,
                    retrievalHit,
                    fallbackReason,
                    providerCalls,
                    orderingAction != null ? 1 : 0,
                    taskOutcome,
                    providerError,
                    false,
                    AiQualityService.PROMPT_VERSION));
        }
    }

    private Map<String, Object> handleOrderingAction(
            FirebasePrincipal principal,
            String convId,
            Map<String, Object> action,
            long budget,
            String budgetScope,
            String messageId) {
        String type = AiHelpers.str(action.get("type"), "").trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_ordering_action", "orderingAction.type là bắt buộc.");
        }

        Map<String, Object> stateEnv;
        String msg;
        String kind = "order_draft";
        Map<String, Object> createdOrder = null;
        Map<String, Object> storeConflict = null;

        switch (type) {
            case "create_draft", "reorder" -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("conversationId", convId);
                payload.put("dishId", action.get("dishId"));
                payload.put("quantity", action.get("quantity"));
                payload.put("note", action.get("note"));
                payload.put("optionNames", action.get("optionNames"));
                payload.put("scheduledFor", action.get("scheduledFor"));
                payload.put("replaceStore", Boolean.TRUE.equals(action.get("replaceStore")));
                payload.put("reorderLast", "reorder".equals(type));

                AiOrderDraftService.DraftActionResult res = draftService.createOrAddDraft(principal, payload);
                stateEnv = res.data();
                if (res.status() == HttpStatus.CONFLICT) {
                    kind = "store_conflict";
                    @SuppressWarnings("unchecked")
                    Map<String, Object> sc = stateEnv.get("storeConflict") instanceof Map<?, ?> m
                            ? (Map<String, Object>) m : null;
                    storeConflict = sc;
                    msg = res.error() != null ? res.error() : "Giỏ nháp đang có món của quán khác.";
                } else {
                    msg = "reorder".equals(type)
                            ? "Mình đã tạo lại giỏ nháp từ đơn gần nhất của bạn."
                            : "Mình đã thêm món vào giỏ nháp và tính sẵn báo giá cho bạn.";
                }
            }
            case "add_item", "update_item", "remove_item", "set_address", "set_voucher", "set_payment", "set_note", "set_schedule" -> {
                String draftId = FinanceHelpers.nullableStr(action.get("draftId"));
                if (draftId == null) {
                    Map<String, Object> activeEnv = draftService.getActiveEnvelope(principal, convId);
                    if (activeEnv.get("draft") instanceof Map<?, ?> dm) {
                        draftId = FinanceHelpers.nullableStr(dm.get("draftId"));
                    }
                }
                if (draftId == null && "add_item".equals(type)) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("conversationId", convId);
                    payload.put("dishId", action.get("dishId"));
                    payload.put("quantity", action.get("quantity"));
                    payload.put("note", action.get("note"));
                    payload.put("optionNames", action.get("optionNames"));
                    AiOrderDraftService.DraftActionResult res = draftService.createOrAddDraft(principal, payload);
                    stateEnv = res.data();
                    msg = "Mình đã tạo giỏ nháp với món bạn chọn.";
                    break;
                }
                if (draftId == null) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "draft_not_found", "Hiện chưa có giỏ nháp nào để cập nhật.");
                }
                Map<String, Object> patch = buildPatchPayload(type, action);
                stateEnv = draftService.patchDraft(principal, draftId, patch);
                msg = "Đã cập nhật giỏ nháp và làm mới báo giá.";
            }
            case "confirm_order" -> {
                String draftId = FinanceHelpers.nullableStr(action.get("draftId"));
                if (draftId == null) {
                    Map<String, Object> activeEnv = draftService.getActiveEnvelope(principal, convId);
                    if (activeEnv.get("draft") instanceof Map<?, ?> dm) {
                        draftId = FinanceHelpers.nullableStr(dm.get("draftId"));
                    }
                }
                if (draftId == null) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "draft_not_found", "Không tìm thấy giỏ nháp để xác nhận.");
                }
                Map<String, Object> confirmPayload = new LinkedHashMap<>();
                confirmPayload.put("confirmed", true);
                confirmPayload.put("quoteId", action.get("quoteId"));
                confirmPayload.put("confirmationToken", action.get("confirmationToken"));
                confirmPayload.put("idempotencyKey", action.get("idempotencyKey") != null
                        ? action.get("idempotencyKey") : "ai_" + UUID.randomUUID());
                confirmPayload.put("expectedTotalVnd", action.get("expectedTotalVnd"));

                Map<String, Object> confirmed = draftService.confirmDraft(principal, draftId, confirmPayload);
                @SuppressWarnings("unchecked")
                Map<String, Object> ord = confirmed.get("createdOrder") instanceof Map<?, ?> m
                        ? (Map<String, Object>) m : null;
                createdOrder = ord;
                stateEnv = Map.of(
                        "draft", confirmed.get("draft"),
                        "readyToConfirm", false);
                kind = "order_confirmed";
                msg = "Đặt đơn thành công! Bạn có thể theo dõi trạng thái đơn ngay trong mục Đơn hàng.";
            }
            case "cancel_draft" -> {
                String draftId = FinanceHelpers.nullableStr(action.get("draftId"));
                if (draftId == null) {
                    Map<String, Object> activeEnv = draftService.getActiveEnvelope(principal, convId);
                    if (activeEnv.get("draft") instanceof Map<?, ?> dm) {
                        draftId = FinanceHelpers.nullableStr(dm.get("draftId"));
                    }
                }
                if (draftId != null) {
                    draftService.cancelDraft(principal, draftId);
                }
                stateEnv = Map.of("readyToConfirm", false);
                kind = "draft_cancelled";
                msg = "Đã hủy giỏ nháp hiện tại.";
            }
            default -> throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_ordering_action", "orderingAction.type không được hỗ trợ: " + type);
        }

        Map<String, Object> out = buildBaseAdvice(
                msg, "", budget, budgetScope, false, List.of(), "ordering_state_machine", kind, messageId);
        out.put("orderDraft", stateEnv.get("draft"));
        out.put("orderQuote", stateEnv.get("quote"));
        out.put("availableAddresses", stateEnv.getOrDefault("availableAddresses", List.of()));
        out.put("availableVouchers", stateEnv.getOrDefault("availableVouchers", List.of()));
        out.put("bestVoucher", stateEnv.get("bestVoucher"));
        out.put("readyToConfirm", Boolean.TRUE.equals(stateEnv.get("readyToConfirm")));
        out.put("blockingReason", stateEnv.get("blockingReason"));
        out.put("createdOrder", createdOrder);
        out.put("storeConflict", storeConflict);
        return out;
    }

    private Map<String, Object> buildPatchPayload(String type, Map<String, Object> action) {
        Map<String, Object> patch = new LinkedHashMap<>();
        switch (type) {
            case "add_item" -> {
                Map<String, Object> add = new LinkedHashMap<>();
                add.put("dishId", action.get("dishId"));
                add.put("quantity", action.get("quantity"));
                add.put("note", action.get("note"));
                add.put("optionNames", action.get("optionNames"));
                patch.put("addItem", add);
            }
            case "update_item" -> {
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("lineId", action.get("lineId"));
                upd.put("dishId", action.get("dishId"));
                upd.put("quantity", action.get("quantity"));
                upd.put("note", action.get("note"));
                patch.put("updateItem", upd);
            }
            case "remove_item" -> {
                Map<String, Object> rem = new LinkedHashMap<>();
                rem.put("lineId", action.get("lineId"));
                rem.put("dishId", action.get("dishId"));
                patch.put("removeItem", rem);
            }
            case "set_address" -> patch.put("addressId", action.get("addressId"));
            case "set_voucher" -> {
                if (action.get("voucherCode") != null) {
                    patch.put("voucherCode", action.get("voucherCode"));
                }
                if (action.get("autoBest") != null) {
                    patch.put("autoBestVoucher", action.get("autoBest"));
                }
            }
            case "set_payment" -> patch.put("paymentMethod", action.get("paymentMethod"));
            case "set_note" -> patch.put("customerNote", action.get("note"));
            case "set_schedule" -> patch.put("scheduledFor", action.get("scheduledFor"));
            default -> { }
        }
        return patch;
    }

    private Map<String, Object> tryGroundedSupport(
            long userId,
            String message,
            long budget,
            String budgetScope,
            String messageId) {
        String folded = foldVietnamese(message);
        if (containsAny(folded, "don hang", "don cua toi", "trang thai don", "shipper", "giao toi dau", "kiem tra don")) {
            List<Map<String, Object>> orders = jdbc.queryForList(
                    "SELECT o.id, o.code, o.status, o.total_amount, s.name AS store_name, o.created_at "
                            + "FROM orders o LEFT JOIN stores s ON s.id = o.store_id "
                            + "WHERE o.customer_id = ? ORDER BY o.id DESC LIMIT 1",
                    userId);
            String msg;
            if (orders.isEmpty()) {
                msg = "Hiện bạn chưa có đơn hàng nào trên hệ thống. Bạn muốn mình gợi ý món ngon để đặt đơn đầu tiên không?";
            } else {
                Map<String, Object> o = orders.getFirst();
                long total = Math.round(AiHelpers.asDouble(o.get("total_amount"), 0));
                msg = "Đơn gần nhất #" + AiHelpers.str(o.get("code"), String.valueOf(o.get("id")))
                        + " tại " + AiHelpers.str(o.get("store_name"), "quán")
                        + " hiện đang ở trạng thái " + translateOrderStatus(AiHelpers.str(o.get("status"), ""))
                        + " với tổng tiền " + FinanceHelpers.formatVnd(total) + ".";
            }
            return buildBaseAdvice(msg, message, budget, budgetScope, false, List.of(), "support_db", "support", messageId);
        }

        if (containsAny(folded, "voucher", "khuyen mai", "ma giam", "uu dai", "freeship")) {
            String nowSql = LocalDateTime.now(FinanceHelpers.VN_ZONE).format(FinanceHelpers.SQL_DT);
            List<Map<String, Object>> vouchers = jdbc.queryForList(
                    "SELECT code, title, discount_type, discount_value, min_order_amount "
                            + "FROM vouchers WHERE is_active = 1 "
                            + "AND (starts_at IS NULL OR starts_at <= ?) "
                            + "AND (ends_at IS NULL OR ends_at >= ?) "
                            + "ORDER BY min_order_amount ASC LIMIT 5",
                    nowSql, nowSql);
            String msg;
            if (vouchers.isEmpty()) {
                msg = "Hiện tại chưa có mã ưu đãi nào đang mở. Mình sẽ báo ngay khi có chương trình mới nhé!";
            } else {
                StringBuilder sb = new StringBuilder("Các mã ưu đãi đang hoạt động hiện nay:\n");
                for (Map<String, Object> v : vouchers) {
                    long minOrd = Math.round(AiHelpers.asDouble(v.get("min_order_amount"), 0));
                    sb.append("- ").append(AiHelpers.str(v.get("code"), ""))
                            .append(": ").append(AiHelpers.str(v.get("title"), "Ưu đãi"))
                            .append(" (đơn từ ").append(FinanceHelpers.formatVnd(minOrd)).append(")\n");
                }
                msg = sb.toString().trim();
            }
            return buildBaseAdvice(msg, message, budget, budgetScope, false, List.of(), "support_db", "support", messageId);
        }

        if (containsAny(folded, "payos", "thanh toan online", "huy don nhu the nao", "lien he ho tro")) {
            String msg = "Bạn có thể thanh toán bằng tiền mặt (COD) hoặc PayOS qua mã QR ngân hàng. "
                    + "Đơn hàng có thể hủy trực tiếp khi còn ở trạng thái Chờ xác nhận hoặc Chờ thanh toán.";
            return buildBaseAdvice(msg, message, budget, budgetScope, false, List.of(), "support_faq", "support", messageId);
        }

        return null;
    }

    private AiLlmClient.LlmResult callRecommendationLlm(
            String message,
            String imageUrl,
            long budget,
            String budgetScope,
            Map<String, Object> prefPrompt,
            List<Map<String, Object>> pool) {
        String systemPrompt = "Bạn là trợ lý gợi ý món ăn thân thiện của FoodHub (tiếng Việt). "
                + "CHỈ được chọn món có `dishId` nằm đúng trong danh sách candidates do hệ thống cung cấp; "
                + "TUYỆT ĐỐI không bịa tên món, không bịa giá, không đổi storeId. "
                + "Trả JSON khớp schema với 1-5 món phù hợp nhất và lời giải thích ngắn gọn tự nhiên.";

        List<Map<String, Object>> slimCandidates = new ArrayList<>();
        for (Map<String, Object> d : pool) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("dishId", String.valueOf(d.get("id")));
            c.put("name", AiHelpers.str(d.get("name"), ""));
            c.put("priceVnd", Math.round(AiHelpers.asDouble(d.get("price"), 0)));
            c.put("category", AiHelpers.str(d.get("category"), ""));
            c.put("storeName", AiHelpers.str(d.get("store_name"), ""));
            slimCandidates.add(c);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("userMessage", message);
        payload.put("budgetVnd", budget);
        payload.put("budgetScope", budgetScope);
        payload.put("hasImage", imageUrl != null);
        if (prefPrompt != null && !prefPrompt.isEmpty()) {
            payload.put("userPreferences", prefPrompt);
        }
        payload.put("candidates", slimCandidates);

        Map<String, Object> recItemSchema = new LinkedHashMap<>();
        recItemSchema.put("type", "object");
        recItemSchema.put("additionalProperties", false);
        recItemSchema.put("properties", Map.of(
                "dishId", Map.of("type", "string"),
                "reason", Map.of("type", "string")));
        recItemSchema.put("required", List.of("dishId", "reason"));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of(
                "message", Map.of("type", "string"),
                "recommendations", Map.of("type", "array", "items", recItemSchema)));
        schema.put("required", List.of("message", "recommendations"));

        return llmClient.generateJson(systemPrompt, payload, schema, 1600);
    }

    private List<Map<String, Object>> reconcileRecommendations(
            Map<String, Object> llmJson,
            List<Map<String, Object>> pool,
            String budgetScope) {
        Map<String, Map<String, Object>> byId = new HashMap<>();
        for (Map<String, Object> d : pool) {
            byId.put(String.valueOf(d.get("id")), d);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Object recsRaw = llmJson != null ? llmJson.get("recommendations") : null;
        if (recsRaw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> rm)) continue;
                String dishId = AiHelpers.str(rm.get("dishId"), "").trim();
                Map<String, Object> dbDish = byId.get(dishId);
                if (dbDish == null || !seen.add(dishId)) continue;
                String reason = AiHelpers.str(rm.get("reason"), "Phù hợp với nhu cầu và ngân sách của bạn.");
                out.add(toMealRecommendation(dbDish, reason, budgetScope, 95 - out.size() * 5));
                if (out.size() >= 5) break;
            }
        }
        return out;
    }

    private List<Map<String, Object>> buildFallbackRecommendations(List<Map<String, Object>> matched, String budgetScope) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : matched) {
            out.add(toMealRecommendation(d, "Món đang bán tại " + AiHelpers.str(d.get("store_name"), "quán"), budgetScope, 80));
            if (out.size() >= 5) break;
        }
        return out;
    }

    private Map<String, Object> toMealRecommendation(Map<String, Object> d, String reason, String budgetScope, int score) {
        double price = AiHelpers.asDouble(d.get("price"), 0);
        double estTotal = "total".equals(budgetScope) ? price + DEFAULT_DELIVERY_FEE_VND : price;

        Map<String, Object> dishDto = new LinkedHashMap<>();
        dishDto.put("id", String.valueOf(d.get("id")));
        dishDto.put("name", AiHelpers.str(d.get("name"), ""));
        dishDto.put("price", price);
        dishDto.put("imageUrl", AiHelpers.str(d.get("image_url"), ""));
        dishDto.put("description", AiHelpers.str(d.get("description"), ""));
        dishDto.put("category", AiHelpers.str(d.get("category"), ""));
        dishDto.put("available", FinanceHelpers.asBool(d.get("is_available")));
        dishDto.put("restaurantId", String.valueOf(d.get("store_id")));

        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("dish", dishDto);
        rec.put("restaurantName", AiHelpers.str(d.get("store_name"), ""));
        rec.put("reason", reason);
        rec.put("estimatedTotal", estTotal);
        rec.put("matchScore", score);
        rec.put("matchTier", score >= 85 ? "exact" : "good");
        return rec;
    }

    private List<Map<String, Object>> loadCandidateDishes(long ceiling, Map<String, Object> prefPrompt) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT d.id, d.store_id, d.name, d.price, d.image_url, d.description, COALESCE(mc.name, '') AS category, d.is_available, s.name AS store_name "
                        + "FROM dishes d JOIN stores s ON s.id = d.store_id "
                        + "LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id "
                        + "WHERE d.deleted_at IS NULL AND s.deleted_at IS NULL AND d.is_available = 1 AND d.price <= ? "
                        + "ORDER BY d.id DESC LIMIT 120",
                ceiling);

        Object fpRaw = prefPrompt != null ? prefPrompt.get("foodPreferences") : null;
        List<String> disliked = extractStringList(fpRaw instanceof Map<?, ?> fpMap
                ? fpMap.get("dislikedIngredients")
                : (prefPrompt != null ? prefPrompt.get("dislikedIngredients") : null));
        if (disliked.isEmpty()) {
            return rows;
        }
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String hay = foldVietnamese(AiHelpers.str(r.get("name"), "") + " " + AiHelpers.str(r.get("description"), ""));
            boolean hasDisliked = false;
            for (String bad : disliked) {
                String badFolded = foldVietnamese(bad);
                if (!badFolded.isEmpty() && hay.contains(badFolded)) {
                    hasDisliked = true;
                    break;
                }
            }
            if (!hasDisliked) {
                filtered.add(r);
            }
        }
        return filtered;
    }

    private List<Map<String, Object>> rankLocalCandidates(List<Map<String, Object>> candidates, String message, long ceiling) {
        String foldedMsg = foldVietnamese(message);
        String[] rawTokens = foldedMsg.split("\\s+");
        List<String> tokens = new ArrayList<>();
        Set<String> stopWords = Set.of("toi", "muon", "an", "mon", "goi", "y", "cho", "minh", "co", "khong", "duoi", "tam", "khoang", "gia", "re", "ngon");
        for (String t : rawTokens) {
            if (t.length() >= 2 && !stopWords.contains(t) && !t.matches("\\d+k?")) {
                tokens.add(t);
            }
        }
        List<ScoredDish> scored = new ArrayList<>();
        for (Map<String, Object> d : candidates) {
            double price = AiHelpers.asDouble(d.get("price"), 0);
            if (price > ceiling) continue;
            String hay = foldVietnamese(AiHelpers.str(d.get("name"), "") + " "
                    + AiHelpers.str(d.get("category"), "") + " "
                    + AiHelpers.str(d.get("description"), ""));
            int score = 0;
            for (String tok : tokens) {
                if (hay.contains(tok)) score += 10;
            }
            scored.add(new ScoredDish(d, score));
        }
        scored.sort((a, b) -> Integer.compare(b.score(), a.score()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ScoredDish s : scored) {
            out.add(s.dish());
        }
        return out;
    }

    private Map<String, Object> buildBaseAdvice(
            String message,
            String preferences,
            long budget,
            String budgetScope,
            boolean catalogLimited,
            List<Map<String, Object>> recommendations,
            String source,
            String kind,
            String messageId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", message);
        out.put("preferences", preferences);
        out.put("budget", (double) budget);
        out.put("budgetScope", budgetScope);
        out.put("deliveryFee", (double) DEFAULT_DELIVERY_FEE_VND);
        out.put("catalogLimited", catalogLimited);
        out.put("recommendations", recommendations);
        out.put("source", source);
        out.put("hasMore", false);
        out.put("kind", kind);
        out.put("readyToConfirm", false);
        out.put("availableAddresses", List.of());
        out.put("availableVouchers", List.of());
        out.put("messageId", messageId);
        out.put("promptVersion", AiQualityService.PROMPT_VERSION);
        return out;
    }

    void clearRateLimitsForTest() {
        rateWindows.clear();
    }

    private void checkRateLimit(long userId) {
        long nowMs = System.currentTimeMillis();
        Deque<Long> q = rateWindows.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (q) {
            long oneHourAgo = nowMs - 3_600_000L;
            while (!q.isEmpty() && q.peekFirst() < oneHourAgo) {
                q.pollFirst();
            }
            long oneMinAgo = nowMs - 60_000L;
            int lastMinCount = 0;
            for (long ts : q) {
                if (ts >= oneMinAgo) lastMinCount++;
            }
            if (lastMinCount >= MAX_PER_MIN || q.size() >= MAX_PER_HOUR) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Bạn gửi yêu cầu quá nhanh. Vui lòng chờ ít giây rồi thử lại.");
            }
            q.addLast(nowMs);
        }
    }

    private static long requireCustomer(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthenticated", "Chưa đăng nhập.");
        }
        String androidRole = principal.androidRole() != null ? principal.androidRole() : "";
        String dbRole = principal.databaseRole() != null ? principal.databaseRole() : "";
        if (!"customer".equalsIgnoreCase(dbRole) && !"user".equalsIgnoreCase(androidRole)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Chỉ khách hàng mới sử dụng trợ lý AI.");
        }
        return principal.userId();
    }

    private static String foldVietnamese(String s) {
        if (s == null) return "";
        String norm = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replace('đ', 'd')
                .replace('Đ', 'D');
        return norm.toLowerCase(Locale.ROOT).trim();
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static List<String> extractStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !o.toString().isBlank()) out.add(o.toString().trim());
            }
        }
        return out;
    }

    private static String translateOrderStatus(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "pending_payment" -> "Chờ thanh toán";
            case "pending" -> "Chờ quán xác nhận";
            case "processing" -> "Quán đang chuẩn bị";
            case "accepted" -> "Quán đã xong, chờ tài xế";
            case "shipping" -> "Đang giao hàng";
            case "completed", "delivered" -> "Hoàn tất";
            case "cancelled" -> "Đã hủy";
            default -> raw;
        };
    }

    private static double elapsedMs(long startNs) {
        return Math.round(((System.nanoTime() - startNs) / 1_000_000.0) * 100.0) / 100.0;
    }

    private record ScoredDish(Map<String, Object> dish, int score) { }

    /** Kết quả tư vấn kèm thông số đo Server-Timing. */
    public record AdvisorResult(Map<String, Object> data, double totalMs, double providerMs) { }
}
