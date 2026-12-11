package com.example.backend.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.backend.auth.FirebaseTokenVerifier;
import com.example.backend.finance.FinanceHelpers;
import com.example.backend.notification.FcmClient;
import com.example.backend.user.UserAccountRepository;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foodhubaitest;MODE=MySQL;DATABASE_TO_LOWER=TRUE")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AiApiTests {
    private static final String CUST_TOKEN = "ai-cust-token";
    private static final String CUST2_TOKEN = "ai-cust2-token";
    private static final String ADMIN_TOKEN = "ai-admin-token";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository userRepo;
    @Autowired MealAdvisorService mealAdvisorService;
    @MockitoBean FirebaseTokenVerifier verifier;
    @MockitoBean AiLlmClient llmClient;
    @MockitoBean FcmClient fcmClient;

    @BeforeEach
    void seed() {
        userRepo.evictAll();
        mealAdvisorService.clearRateLimitsForTest();
        for (String tbl : new String[]{
                "ai_order_idempotency", "ai_order_quotes", "ai_order_drafts", "ai_feedback", "user_ai_preferences",
                "financial_audit_logs", "platform_financial_entries", "order_financial_snapshots",
                "notifications", "order_vouchers", "order_status_logs", "order_item_options", "order_items",
                "payments", "deliveries", "orders", "dish_option_groups", "options", "option_groups",
                "vouchers", "dishes", "menu_categories", "stores", "merchants",
                "store_commission_agreements", "fee_policy_versions", "user_addresses", "users"}) {
            jdbc.update("DELETE FROM " + tbl);
        }
        for (String tbl : new String[]{"orders", "order_items", "order_status_logs", "ai_order_drafts", "ai_order_quotes"}) {
            jdbc.execute("ALTER TABLE " + tbl + " ALTER COLUMN id RESTART WITH 1");
        }

        jdbc.update("""
                INSERT INTO users(id, firebase_uid, name, email, phone, role, status) VALUES
                (1, 'ai-uid-admin', 'Admin AI', 'admin@ai.test', '0900', 'admin', 'active'),
                (2, 'ai-uid-seller', 'Seller AI', 'seller@ai.test', '0901', 'seller', 'active'),
                (3, 'ai-uid-cust', 'Khách AI', 'cust@ai.test', '0902', 'customer', 'active'),
                (4, 'ai-uid-cust2', 'Khách 2', 'cust2@ai.test', '0903', 'customer', 'active')
                """);

        jdbc.update("INSERT INTO merchants(id, owner_user_id, brand_name) VALUES(10, 2, 'Bếp AI')");
        jdbc.update("""
                INSERT INTO stores(id, merchant_id, name, address_line, latitude, longitude, is_open, status, avg_prep_minutes) VALUES
                (10, 10, 'Phở Ngon Hà Nội', '12 Lý Tự Trọng, Q1', 10.7769, 106.7009, TRUE, 'active', 15),
                (11, 10, 'Cơm Tấm Sài Gòn', '34 Lê Lợi, Q1', 10.7750, 106.7020, TRUE, 'active', 12)
                """);
        jdbc.update("INSERT INTO menu_categories(id, store_id, name) VALUES(1, 10, 'Món nước'), (2, 11, 'Cơm')");
        jdbc.update("""
                INSERT INTO dishes(id, store_id, menu_category_id, name, description, price, is_available) VALUES
                (101, 10, 1, 'Phở Bò Tái', 'Nước dùng đậm đà ít béo', 55000, TRUE),
                (102, 10, 1, 'Bún Bò Huế Cay', 'Nhiều hành ớt cay nồng', 60000, TRUE),
                (201, 11, 2, 'Cơm Tấm Sườn Bì', 'Sườn nướng than hoa', 48000, TRUE)
                """);
        jdbc.update("INSERT INTO option_groups(id, store_id, name, min_select, max_select) VALUES(1, 10, 'Topping', 0, 2)");
        jdbc.update("INSERT INTO options(id, option_group_id, name, extra_price, is_available) VALUES(501, 1, 'Thêm trứng chần', 10000, TRUE)");
        jdbc.update("INSERT INTO dish_option_groups(dish_id, option_group_id, sort_order) VALUES(101, 1, 1)");

        jdbc.update("""
                INSERT INTO user_addresses(id, user_id, label, receiver_name, receiver_phone, address_line, latitude, longitude, is_default)
                VALUES(70, 3, 'Nhà riêng', 'Minh Anh', '0902123456', '88 Đồng Khởi, Q1', 10.7765, 106.7030, TRUE)
                """);

        Timestamp startTs = Timestamp.valueOf(LocalDateTime.now(FinanceHelpers.VN_ZONE).minusDays(1));
        Timestamp endTs = Timestamp.valueOf(LocalDateTime.now(FinanceHelpers.VN_ZONE).plusDays(7));
        jdbc.update("""
                INSERT INTO vouchers(id, store_id, funding_source, code, title, discount_type, discount_value, max_discount, min_order_amount, starts_at, ends_at, is_active)
                VALUES(301, NULL, 'platform', 'GIAM15K', 'Giảm 15k cho đơn từ 50k', 'fixed', 15000, 15000, 50000, ?, ?, TRUE)
                """, startTs, endTs);

        jdbc.update("""
                INSERT INTO fee_policy_versions(id, policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps, status, effective_from)
                VALUES(1, 'STD_AI', 'Chính sách chuẩn', 1500, 2000, 8500, 'active', ?)
                """, startTs);

        when(verifier.verify(CUST_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ai-uid-cust", Map.of("email", "cust@ai.test", "email_verified", true)));
        when(verifier.verify(CUST2_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ai-uid-cust2", Map.of("email", "cust2@ai.test", "email_verified", true)));
        when(verifier.verify(ADMIN_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ai-uid-admin", Map.of("email", "admin@ai.test", "email_verified", true)));
        when(llmClient.isConfigured()).thenReturn(true);
    }

    @Test
    void preferencesConsentUpdateAndFieldDeletionWork() throws Exception {
        mvc.perform(get("/api/ai/preferences").header("Authorization", "Bearer " + CUST_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.personalizationEnabled").value(false));

        mvc.perform(put("/api/ai/preferences/consent")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"personalizationEnabled\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.personalizationEnabled").value(true));

        mvc.perform(put("/api/ai/preferences")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "preferredPronoun": "bạn",
                                  "communicationStyle": "concise",
                                  "foodPreferences": {
                                    "dislikedIngredients": ["hành", "ớt"]
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preferredPronoun").value("bạn"))
                .andExpect(jsonPath("$.data.foodPreferences.dislikedIngredients[0]").value("hành"));

        mvc.perform(delete("/api/ai/preferences/dislikedIngredients")
                        .header("Authorization", "Bearer " + CUST_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.foodPreferences.dislikedIngredients").isEmpty());
    }

    @Test
    void feedbackDuplicateReturnsConflictAndMetricsRequireAdmin() throws Exception {
        String fbBody = """
                {
                  "conversationId": "conv-1",
                  "messageId": "msg-100",
                  "rating": "positive"
                }
                """;
        mvc.perform(post("/api/ai/feedback")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fbBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.feedbackId").isNotEmpty())
                .andExpect(jsonPath("$.data.rating").value("positive"));

        mvc.perform(post("/api/ai/feedback")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fbBody))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/ai/metrics").header("Authorization", "Bearer " + CUST_TOKEN))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/ai/metrics?days=7").header("Authorization", "Bearer " + ADMIN_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.feedback.positive").value(1));
    }

    @Test
    void orderDraftStoreConflictQuoteConfirmAndIdempotentReplayWork() throws Exception {
        // 1. Tạo draft món Phở Bò Tái + topping Trứng chần (55k + 10k = 65k, đủ đk GIAM15K)
        MvcResult createRes = mvc.perform(post("/api/ai/order-drafts")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "conversationId": "conv-draft",
                                  "dishId": 101,
                                  "quantity": 1,
                                  "optionIds": [501]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.draft.state").value("AWAITING_FINAL_CONFIRMATION"))
                .andExpect(jsonPath("$.data.quote.subtotal").value(65000))
                .andExpect(jsonPath("$.data.quote.serviceFee").value(2000))
                .andExpect(jsonPath("$.data.quote.appliedVoucher.code").value("GIAM15K"))
                .andExpect(jsonPath("$.data.readyToConfirm").value(true))
                .andReturn();

        JsonNode createdData = json.readTree(createRes.getResponse().getContentAsString()).path("data");
        String draftId = createdData.path("draft").path("draftId").asString();
        String quoteId = createdData.path("quote").path("quoteId").asString();
        String confirmationToken = createdData.path("quote").path("confirmationToken").asString();
        assertFalse(confirmationToken.isBlank());

        // 2. Thêm món từ quán khác (store 11) không kèm replaceStore -> 409 store_conflict
        mvc.perform(post("/api/ai/order-drafts")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"conv-draft\",\"dishId\":201,\"quantity\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("store_conflict"))
                .andExpect(jsonPath("$.data.requiresStoreSwitch").value(true))
                .andExpect(jsonPath("$.data.storeConflict.targetStoreName").value("Cơm Tấm Sài Gòn"));

        // 3. Xác nhận đặt đơn thật kèm idempotencyKey
        String confirmBody = """
                {
                  "confirmed": true,
                  "quoteId": "%s",
                  "confirmationToken": "%s",
                  "idempotencyKey": "idem-ai-order-001"
                }
                """.formatted(quoteId, confirmationToken);

        MvcResult confirm1 = mvc.perform(post("/api/ai/order-drafts/" + draftId + "/confirm")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.ok").value(true))
                .andExpect(jsonPath("$.data.order.restaurantId").value("10"))
                .andReturn();

        String firstOrderId = json.readTree(confirm1.getResponse().getContentAsString())
                .path("data").path("order").path("id").asString();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));

        // 4. Gửi lại đúng idempotencyKey -> trả kết quả cũ, không tạo thêm đơn thứ 2
        MvcResult confirm2 = mvc.perform(post("/api/ai/order-drafts/" + draftId + "/confirm")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(confirmBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.ok").value(true))
                .andReturn();
        assertEquals(firstOrderId, json.readTree(confirm2.getResponse().getContentAsString())
                .path("data").path("order").path("id").asString());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test
    void mealAdvisorValidationSupportLlmUnconfiguredAndOrderingActionWork() throws Exception {
        // 1. Validation 422 khi tin nhắn rỗng
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\": \"   \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid_message"));

        // 2. Grounded DB support: hỏi voucher đang có
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\": \"Có voucher khuyến mãi nào hôm nay không?\"}"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Server-Timing"))
                .andExpect(jsonPath("$.data.source").value("support_db"))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("GIAM15K")));

        // 3. Mock LLM gợi ý món thật từ DB
        when(llmClient.generateJson(anyString(), any(), any(), anyInt()))
                .thenReturn(new AiLlmClient.LlmResult(
                        Map.of(
                                "message", "Bạn thử Phở Bò Tái nóng hổi cho bữa trưa nhé!",
                                "recommendations", List.of(Map.of(
                                        "dishId", "101",
                                        "reason", "Đúng tầm giá 55.000đ và nước dùng thanh nhẹ"))),
                        "mock-groq", 120, 45, 165));

        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "conversationId": "conv-adv",
                                  "message": "Gợi ý món nước dưới 60k",
                                  "budget": 60000,
                                  "budgetScope": "food"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().exists("Server-Timing"))
                .andExpect(jsonPath("$.data.source").value("llm"))
                .andExpect(jsonPath("$.data.recommendations[0].dish.id").value("101"))
                .andExpect(jsonPath("$.data.recommendations[0].dish.name").value("Phở Bò Tái"));

        // 4. OrderingAction qua meal-advisor (khách 2 để không chạm rate limit 4/phút của khách 1)
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "conversationId": "conv-act",
                                  "message": "Đặt cho mình 1 Phở Bò Tái",
                                  "orderingAction": {
                                    "type": "create_draft",
                                    "dishId": "101",
                                    "quantity": 1
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("order_draft"))
                .andExpect(jsonPath("$.data.orderDraft.items[0].dishId").value("101"));

        // 5. Khi thiếu key AI (không có ảnh) -> trả 503 provider_unconfigured
        when(llmClient.isConfigured()).thenReturn(false);
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\": \"Trưa nay ăn gì ngon?\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("provider_unconfigured"));
    }

    @Test
    void mealAdvisorVisionMatchNonFoodSsrfAndUnconfiguredFallbackWork() throws Exception {
        // 1. Chặn URL SSRF
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "message": "Tìm món giống ảnh",
                                  "imageUrl": "https://localhost/secret.png"
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid_image_url"));

        // 2. Vision nhận diện món ăn (isFood = true) -> trả visionAnalysis + món tương đồng
        when(llmClient.analyzeImageJson(anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new AiLlmClient.LlmResult(
                        Map.ofEntries(
                                Map.entry("isFood", true),
                                Map.entry("confidence", 0.92),
                                Map.entry("imageQuality", "clear"),
                                Map.entry("dishName", "Phở bò tái"),
                                Map.entry("dishFamily", "pho"),
                                Map.entry("category", "Món nước"),
                                Map.entry("mainProtein", "bo"),
                                Map.entry("cookingMethod", "nuoc"),
                                Map.entry("ingredients", List.of("bánh phở", "thịt bò")),
                                Map.entry("flavorProfile", List.of("đậm đà", "thanh ngọt")),
                                Map.entry("searchKeywords", List.of("phở bò", "phở tái")),
                                Map.entry("visualSummary", "Tô phở bò nóng hổi nhiều hành lá")),
                        "qwen/qwen3.8-27b", 80, 50, 130));

        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "message": "Tìm món giống ảnh này",
                                  "imageUrl": "https://res.cloudinary.com/demo/image/upload/pho.jpg",
                                  "budget": 100000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("vision_ai"))
                .andExpect(jsonPath("$.data.kind").value("visual_match"))
                .andExpect(jsonPath("$.data.visionAnalysis.isFood").value(true))
                .andExpect(jsonPath("$.data.visionAnalysis.dishFamily").value("pho"))
                .andExpect(jsonPath("$.data.recommendations[0].dish.id").value("101"));

        // 3. Vision nhận diện ảnh không phải đồ ăn (isFood = false)
        when(llmClient.analyzeImageJson(anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new AiLlmClient.LlmResult(
                        Map.of("isFood", false, "confidence", 0.9, "visualSummary", "Ảnh phong cảnh"),
                        "qwen/qwen3.8-27b", 40, 20, 60));

        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "message": "Tìm món giống ảnh",
                                  "imageUrl": "https://res.cloudinary.com/demo/image/upload/tree.jpg"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("visual_non_food"))
                .andExpect(jsonPath("$.data.recommendations").isEmpty());

        // 4. Thiếu key AI nhưng có imageUrl -> fallback về gợi ý theo text
        when(llmClient.isConfigured()).thenReturn(false);
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "message": "Tìm phở bò giúp mình",
                                  "imageUrl": "https://res.cloudinary.com/demo/image/upload/pho.jpg"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("fallback"))
                .andExpect(jsonPath("$.data.recommendations[0].dish.id").value("101"));

        // 5. Vision provider trả lỗi (vd sai model 404 / timeout) -> không trả 500, fallback theo text kèm warning
        mealAdvisorService.clearRateLimitsForTest();
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.analyzeImageJson(anyString(), anyString(), anyString(), anyInt()))
                .thenThrow(new com.example.backend.api.ApiException(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                        "vision_http_404",
                        "Model not found"));
        mvc.perform(post("/api/ai/meal-advisor")
                        .header("Authorization", "Bearer " + CUST2_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "message": "Tìm phở bò giúp mình",
                                  "imageUrl": "https://res.cloudinary.com/demo/image/upload/pho.jpg"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("fallback"))
                .andExpect(jsonPath("$.data.warning").value("Vision fallback (vision_http_404)"))
                .andExpect(jsonPath("$.data.recommendations[0].dish.id").value("101"));
    }
}
