package com.example.backend.sellerops;

import com.example.backend.ai.AiLlmClient;
import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.finance.FinanceHelpers;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service trợ lý vận hành quán ăn (port MerchantCopilotService.php):
 * - GET /api/stores/mine/copilot
 * - POST /api/stores/mine/copilot và /api/stores/mine/copilot/reply-draft
 */
@Service
public class MerchantCopilotService {
    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;
    private final AiLlmClient llmClient;

    public MerchantCopilotService(
            JdbcTemplate jdbc,
            StoreCapabilityService capabilityService,
            AiLlmClient llmClient) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
        this.llmClient = llmClient;
    }

    public Map<String, Object> getStoreCopilotReport(FirebasePrincipal actor, long storeId) {
        boolean canOrders = capabilityService.hasCapability(actor, storeId, "canManageOrders");
        boolean canStore = capabilityService.hasCapability(actor, storeId, "canManageStore");
        boolean canMenu = capabilityService.hasCapability(actor, storeId, "canManageMenu");
        if (!canOrders && !canStore && !canMenu) {
            throw new ApiException(HttpStatus.FORBIDDEN, "STORE_FORBIDDEN",
                    "Bạn không có quyền truy cập trợ lý vận hành của cửa hàng này.");
        }

        List<Map<String, Object>> storeRows = jdbc.queryForList(
                "SELECT id, name, rating_avg, rating_count, avg_prep_minutes FROM stores WHERE id = ? LIMIT 1",
                storeId);
        if (storeRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "STORE_NOT_FOUND", "Không tìm thấy cửa hàng.");
        }
        Map<String, Object> store = storeRows.getFirst();
        String storeName = FinanceHelpers.str(store.get("name"));

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp sinceTs = Timestamp.valueOf(now.minusDays(30));

        // 1. Phân tích đơn hàng 30 ngày gần nhất
        List<Map<String, Object>> orders = jdbc.queryForList("""
                SELECT id, status, subtotal, cancel_reason, placed_at
                FROM orders
                WHERE store_id = ? AND placed_at >= ?
                ORDER BY placed_at DESC
                LIMIT 1000
                """, storeId, sinceTs);

        int totalOrders = orders.size();
        int completedOrders = 0;
        int cancelledOrders = 0;
        double grossRevenue = 0.0;
        Map<Integer, Integer> hourBuckets = new LinkedHashMap<>();
        Map<String, Integer> cancelReasonCounts = new LinkedHashMap<>();

        for (Map<String, Object> o : orders) {
            String st = FinanceHelpers.str(o.get("status")).toLowerCase(Locale.ROOT);
            if ("completed".equals(st)) {
                completedOrders++;
                grossRevenue += FinanceHelpers.asDouble(o.get("subtotal"));
            } else if ("cancelled".equals(st)) {
                cancelledOrders++;
                String reason = FinanceHelpers.str(o.get("cancel_reason")).trim();
                if (reason.isEmpty()) reason = "Không ghi lý do";
                cancelReasonCounts.merge(reason, 1, Integer::sum);
            }
            if (o.get("placed_at") instanceof Timestamp ts) {
                int hour = ts.toLocalDateTime().getHour();
                hourBuckets.merge(hour, 1, Integer::sum);
            }
        }

        List<Map<String, Object>> peakHours = hourBuckets.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(3)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    int h = e.getKey();
                    m.put("hour", h);
                    m.put("windowLabel", String.format(Locale.ROOT, "%02d:00 – %02d:00", h, (h + 1) % 24));
                    m.put("orderCount", e.getValue());
                    return m;
                })
                .toList();

        List<Map<String, Object>> topCancelReasons = cancelReasonCounts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(3)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("reason", e.getKey());
                    m.put("count", e.getValue());
                    return m;
                })
                .toList();

        // 2. Sức khỏe thực đơn: món tạm hết & món đánh giá thấp (GROUP BY chuẩn ONLY_FULL_GROUP_BY)
        List<Map<String, Object>> outRows = jdbc.queryForList(
                "SELECT id, name, price FROM dishes WHERE store_id = ? AND deleted_at IS NULL AND is_available = 0 ORDER BY id DESC LIMIT 10",
                storeId);
        List<Map<String, Object>> outOfStockDishes = outRows.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dishId", Long.toString(FinanceHelpers.asLong(r.get("id"))));
            m.put("name", FinanceHelpers.str(r.get("name")));
            m.put("price", FinanceHelpers.asDouble(r.get("price")));
            return m;
        }).toList();

        List<Map<String, Object>> lowRatedRows = jdbc.queryForList("""
                SELECT d.id, d.name, AVG(dr.rating) AS avg_rating, COUNT(dr.id) AS rev_count
                FROM dish_reviews dr
                JOIN dishes d ON d.id = dr.dish_id
                WHERE d.store_id = ? AND d.deleted_at IS NULL
                GROUP BY d.id, d.name
                HAVING AVG(dr.rating) <= 3.5
                ORDER BY avg_rating ASC, rev_count DESC
                LIMIT 5
                """, storeId);
        List<Map<String, Object>> lowRatedDishes = lowRatedRows.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dishId", Long.toString(FinanceHelpers.asLong(r.get("id"))));
            m.put("name", FinanceHelpers.str(r.get("name")));
            m.put("avgRating", Math.round(FinanceHelpers.asDouble(r.get("avg_rating")) * 10.0) / 10.0);
            m.put("reviewCount", FinanceHelpers.asInt(r.get("rev_count")));
            return m;
        }).toList();

        // 3. Đánh giá chưa phản hồi & mẫu trả lời
        List<Map<String, Object>> revRows = jdbc.queryForList("""
                SELECT r.id, r.order_id, r.store_rating, r.comment, r.created_at, u.name AS customer_name
                FROM reviews r
                JOIN users u ON u.id = r.customer_id
                WHERE r.store_id = ?
                  AND (r.seller_reply IS NULL OR TRIM(r.seller_reply) = '')
                  AND r.moderation_status = 'visible'
                ORDER BY r.store_rating ASC, r.created_at DESC
                LIMIT 8
                """, storeId);
        List<Map<String, Object>> unansweredReviews = new ArrayList<>();
        for (Map<String, Object> rv : revRows) {
            int rating = Math.max(1, Math.min(5, FinanceHelpers.asInt(rv.get("store_rating"))));
            String custName = FinanceHelpers.str(rv.get("customer_name")).trim();
            if (custName.isEmpty()) custName = "Quý khách";
            String comment = FinanceHelpers.str(rv.get("comment")).trim();
            List<Map<String, String>> drafts = buildReplyDrafts(storeName, custName, rating, comment, "");

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("reviewId", Long.toString(FinanceHelpers.asLong(rv.get("id"))));
            item.put("orderId", rv.get("order_id") != null ? Long.toString(FinanceHelpers.asLong(rv.get("order_id"))) : "");
            item.put("customerName", custName);
            item.put("rating", rating);
            item.put("comment", comment);
            item.put("createdAt", FinanceHelpers.fmtObjDt(rv.get("created_at")));
            item.put("suggestedReply", drafts.getFirst().get("text"));
            item.put("draftOptions", drafts);
            unansweredReviews.add(item);
        }

        // 4. Đề xuất vận hành thực tế từ số liệu thật
        double cancelRate = totalOrders > 0 ? Math.round((cancelledOrders * 1000.0) / totalOrders) / 10.0 : 0.0;
        double completionRate = totalOrders > 0 ? Math.round((completedOrders * 1000.0) / totalOrders) / 10.0 : 0.0;
        List<Map<String, Object>> insights = new ArrayList<>();

        if (!peakHours.isEmpty()) {
            Map<String, Object> topPeak = peakHours.getFirst();
            int avgPrep = FinanceHelpers.asInt(store.get("avg_prep_minutes"));
            if (avgPrep <= 0) avgPrep = 20;
            insights.add(insight(
                    "info",
                    "Khung giờ cao điểm: " + topPeak.get("windowLabel"),
                    "Quán ghi nhận " + topPeak.get("orderCount") + " đơn trong khung giờ này (30 ngày qua). Nên sơ chế sẵn nguyên liệu trước 20 phút để giữ thời gian chuẩn bị dưới " + avgPrep + " phút.",
                    "schedule"));
        }
        if (cancelRate >= 10.0 && cancelledOrders >= 2) {
            String topReason = !topCancelReasons.isEmpty()
                    ? String.valueOf(topCancelReasons.getFirst().get("reason"))
                    : "quá tải/hết món";
            insights.add(insight(
                    "warning",
                    "Tỷ lệ hủy đơn ở mức " + cancelRate + "% (" + cancelledOrders + "/" + totalOrders + " đơn)",
                    "Lý do phổ biến nhất: \"" + topReason + "\". Hãy dùng nút Tạm ngừng 30 phút hoặc tắt nhanh món hết trong tab Thực đơn để giảm đơn bị hủy.",
                    "orders"));
        }
        if (!lowRatedDishes.isEmpty()) {
            Map<String, Object> worst = lowRatedDishes.getFirst();
            insights.add(insight(
                    "warning",
                    "Món cần cải thiện chất lượng: " + worst.get("name") + " (" + worst.get("avgRating") + "★)",
                    "Món nhận " + worst.get("reviewCount") + " đánh giá thấp. Nên kiểm tra lại định lượng, đóng gói nóng/nguội hoặc ghi chú tùy chọn món.",
                    "menu"));
        }
        if (!outOfStockDishes.isEmpty()) {
            insights.add(insight(
                    "info",
                    outOfStockDishes.size() + " món đang ở trạng thái Hết món",
                    "Kiểm tra lại các món như \"" + outOfStockDishes.getFirst().get("name") + "\" để mở bán lại ngay khi nhập đủ nguyên liệu, tránh hụt doanh thu.",
                    "menu"));
        }
        if (!unansweredReviews.isEmpty()) {
            long lowUnans = unansweredReviews.stream()
                    .filter(r -> FinanceHelpers.asInt(r.get("rating")) <= 3)
                    .count();
            insights.add(insight(
                    lowUnans > 0 ? "warning" : "success",
                    unansweredReviews.size() + " đánh giá khách hàng chưa phản hồi",
                    lowUnans > 0
                            ? "Có " + lowUnans + " đánh giá 1–3 sao cần phản hồi sớm để giữ uy tín quán. Chọn nhanh mẫu phản hồi gợi ý ngay bên dưới."
                            : "Phản hồi nhanh lời khen của khách giúp tăng tỷ lệ quay lại đặt món.",
                    "reviews"));
        }
        if (insights.isEmpty()) {
            insights.add(insight(
                    "success",
                    "Vận hành cửa hàng đang ổn định",
                    "Chưa phát hiện cảnh báo bất thường về hủy đơn, hết món hay đánh giá thấp. Có thể tạo thêm Voucher riêng của quán để đẩy đơn khung giờ thấp điểm.",
                    "vouchers"));
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalOrders30d", totalOrders);
        kpis.put("completedOrders30d", completedOrders);
        kpis.put("cancelledOrders30d", cancelledOrders);
        kpis.put("completionRatePercent", completionRate);
        kpis.put("cancelRatePercent", cancelRate);
        kpis.put("grossRevenue30dVnd", Math.round(grossRevenue));
        kpis.put("storeRatingAvg", Math.round(FinanceHelpers.asDouble(store.get("rating_avg")) * 10.0) / 10.0);
        kpis.put("storeRatingCount", FinanceHelpers.asInt(store.get("rating_count")));
        kpis.put("outOfStockCount", outOfStockDishes.size());
        kpis.put("unansweredReviewsCount", unansweredReviews.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("storeName", storeName);
        out.put("windowDays", 30);
        out.put("generatedAt", FinanceHelpers.fmtDt(now));
        out.put("kpis", kpis);
        out.put("peakHours", peakHours);
        out.put("topCancelReasons", topCancelReasons);
        out.put("lowRatedDishes", lowRatedDishes);
        out.put("outOfStockDishes", outOfStockDishes);
        out.put("insights", insights);
        out.put("unansweredReviews", unansweredReviews);
        return out;
    }

    public Map<String, Object> generateReplyDrafts(FirebasePrincipal actor, long storeId, Map<String, Object> input) {
        boolean canStore = capabilityService.hasCapability(actor, storeId, "canManageStore");
        boolean canOrders = capabilityService.hasCapability(actor, storeId, "canManageOrders");
        if (!canStore && !canOrders) {
            throw new ApiException(HttpStatus.FORBIDDEN, "STORE_FORBIDDEN",
                    "Bạn không có quyền tạo mẫu phản hồi cho cửa hàng này.");
        }
        List<String> names = jdbc.query("SELECT name FROM stores WHERE id = ? LIMIT 1",
                (rs, n) -> rs.getString("name"), storeId);
        String storeName = names.isEmpty() || names.getFirst() == null ? "Quán" : names.getFirst();

        Map<String, Object> safe = input != null ? input : Map.of();
        String customerName = FinanceHelpers.str(safe.get("customerName")).trim();
        if (customerName.isEmpty()) customerName = "Quý khách";
        int rawRating = FinanceHelpers.asInt(safe.get("rating"));
        int rating = Math.max(1, Math.min(5, rawRating > 0 ? rawRating : 5));
        String comment = FinanceHelpers.str(safe.get("comment")).trim();
        String dishName = FinanceHelpers.str(safe.get("dishName")).trim();

        boolean useLlm = Boolean.TRUE.equals(safe.get("useLlm"))
                || "llm".equalsIgnoreCase(FinanceHelpers.str(safe.get("mode")));
        if (useLlm) {
            if (!llmClient.isConfigured()) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "provider_unconfigured",
                        "Tính năng gợi ý phản hồi AI chưa được cấu hình khóa API trên máy chủ.");
            }
            List<Map<String, String>> llmDrafts = callLlmReplyDrafts(storeName, customerName, rating, comment, dishName);
            return Map.of("drafts", llmDrafts, "source", "llm");
        }

        return Map.of("drafts", buildReplyDrafts(storeName, customerName, rating, comment, dishName));
    }

    private List<Map<String, String>> callLlmReplyDrafts(
            String storeName,
            String customerName,
            int rating,
            String comment,
            String dishName) {
        String sys = "Bạn là trợ lý chăm sóc khách hàng của quán ăn trên FoodHub. "
                + "Hãy viết đúng 3 mẫu câu trả lời đánh giá bằng tiếng Việt lịch sự, ngắn gọn, phù hợp số sao.";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("storeName", storeName);
        payload.put("customerName", customerName);
        payload.put("rating", rating);
        payload.put("comment", comment);
        payload.put("dishName", dishName);

        Map<String, Object> itemSchema = new LinkedHashMap<>();
        itemSchema.put("type", "object");
        itemSchema.put("additionalProperties", false);
        itemSchema.put("properties", Map.of(
                "tone", Map.of("type", "string"),
                "text", Map.of("type", "string")));
        itemSchema.put("required", List.of("tone", "text"));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("drafts", Map.of("type", "array", "items", itemSchema)));
        schema.put("required", List.of("drafts"));

        AiLlmClient.LlmResult res = llmClient.generateJson(sys, payload, schema, 900);
        Object rawDrafts = res.json() != null ? res.json().get("drafts") : null;
        List<Map<String, String>> out = new ArrayList<>();
        if (rawDrafts instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    String tone = FinanceHelpers.str(m.get("tone")).trim();
                    String text = FinanceHelpers.str(m.get("text")).trim();
                    if (!tone.isEmpty() && !text.isEmpty()) {
                        out.add(Map.of("tone", tone, "text", text));
                    }
                }
            }
        }
        return out.isEmpty() ? buildReplyDrafts(storeName, customerName, rating, comment, dishName) : out;
    }

    public static List<Map<String, String>> buildReplyDrafts(
            String storeName,
            String customerName,
            int rating,
            String comment,
            String dishName) {
        String who = !customerName.isEmpty() ? customerName : "anh/chị";
        String dishRef = !dishName.isEmpty() ? " món " + dishName : "";
        String lower = comment.toLowerCase(Locale.ROOT);
        boolean mentionsLate = lower.contains("chậm") || lower.contains("lâu") || lower.contains("trễ");
        boolean mentionsCold = lower.contains("nguội") || lower.contains("đổ") || lower.contains("đóng gói");
        boolean mentionsTaste = lower.contains("mặn") || lower.contains("nhạt") || lower.contains("ngọt") || lower.contains("cay");

        if (rating <= 3) {
            String issueFix;
            if (mentionsLate) {
                issueFix = "rút ngắn thời gian chuẩn bị bếp vào khung giờ cao điểm";
            } else if (mentionsCold) {
                issueFix = "cải thiện quy cách đóng gói giữ nhiệt và chống tràn kỹ hơn";
            } else if (mentionsTaste) {
                issueFix = "điều chỉnh lại công thức nêm nếm để vừa khẩu vị hơn";
            } else {
                issueFix = "kiểm tra kỹ lại chất lượng món và khâu đóng gói trước khi bàn giao";
            }
            return List.of(
                    Map.of("tone", "Xin lỗi chân thành",
                            "text", "Chào " + who + ", " + storeName + " thành thật xin lỗi vì trải nghiệm chưa trọn vẹn với"
                                    + dishRef + ". Quán đã ghi nhận góp ý của bạn và sẽ " + issueFix
                                    + " ngay hôm nay. Rất mong có cơ hội phục vụ bạn tốt hơn ở đơn sau!"),
                    Map.of("tone", "Ngắn gọn & Cầu thị",
                            "text", "Cảm ơn " + who + " đã góp ý thẳng thắn cho " + storeName
                                    + ". Quán xin rút kinh nghiệm và " + issueFix + ". Mong bạn tiếp tục ủng hộ quán nhé!"),
                    Map.of("tone", "Hỗ trợ trực tiếp",
                            "text", "Chào " + who + ", " + storeName
                                    + " rất tiếc về sự bất tiện lần này. Nếu đơn hàng có vấn đề cần hỗ trợ thêm, bạn nhắn tin trực tiếp cho quán qua mục Tin nhắn để quán chăm sóc chu đáo hơn nhé!"));
        }

        return List.of(
                Map.of("tone", "Thân thiện",
                        "text", "Cảm ơn " + who + " đã ủng hộ" + dishRef + " và chấm " + rating + " sao cho "
                                + storeName + "! Sự hài lòng của bạn là động lực để bếp luôn giữ món nóng ngon mỗi ngày. Hẹn gặp lại bạn ở đơn tiếp theo nhé!"),
                Map.of("tone", "Lịch sự & Ngắn gọn",
                        "text", storeName + " chân thành cảm ơn đánh giá " + rating + " sao từ " + who
                                + ". Rất vui vì bạn hài lòng và mong sớm được phục vụ bạn lần nữa!"),
                Map.of("tone", "Gợi ý ưu đãi",
                        "text", "Cảm ơn " + who + " rất nhiều vì lời khen dành cho " + storeName
                                + "! Đừng quên theo dõi các mã voucher của quán trên FoodHub cho những lần đặt món tiếp theo nhé!"));
    }

    private static Map<String, Object> insight(String severity, String title, String detail, String actionType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("severity", severity);
        m.put("title", title);
        m.put("detail", detail);
        m.put("actionType", actionType);
        return m;
    }
}
