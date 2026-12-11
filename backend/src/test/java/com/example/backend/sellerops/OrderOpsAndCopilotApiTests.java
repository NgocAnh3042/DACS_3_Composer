package com.example.backend.sellerops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.backend.ai.AiLlmClient;
import com.example.backend.auth.FirebaseTokenVerifier;
import com.example.backend.finance.FinanceHelpers;
import com.example.backend.notification.FcmClient;
import com.example.backend.notification.FcmSendResult;
import com.example.backend.user.UserAccountRepository;
import java.sql.Timestamp;
import java.time.LocalDateTime;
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

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foodhubops2test;MODE=MySQL;DATABASE_TO_LOWER=TRUE")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderOpsAndCopilotApiTests {
    private static final String CUST_TOKEN = "ops2-cust";
    private static final String OTHER_TOKEN = "ops2-other";
    private static final String SELLER_TOKEN = "ops2-seller";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserAccountRepository userRepo;
    @MockitoBean FirebaseTokenVerifier verifier;
    @MockitoBean FcmClient fcmClient;
    @MockitoBean AiLlmClient llmClient;

    @BeforeEach
    void seed() {
        userRepo.evictAll();
        for (String tbl : new String[]{
                "user_device_tokens", "activity_logs", "order_status_logs", "order_item_options",
                "order_items", "deliveries", "orders", "dish_reviews", "reviews",
                "dish_option_groups", "options", "option_groups", "dishes", "menu_categories",
                "store_staff", "stores", "merchants", "drivers", "users"}) {
            jdbc.update("DELETE FROM " + tbl);
        }

        jdbc.update("""
                INSERT INTO users(id, firebase_uid, name, email, phone, role, status) VALUES
                (1, 'ops2-uid-seller', 'Chủ Quán', 'seller@ops2.test', '0901', 'seller', 'active'),
                (2, 'ops2-uid-cust', 'Minh Khách', 'cust@ops2.test', '0902', 'customer', 'active'),
                (3, 'ops2-uid-other', 'Khách Khác', 'other@ops2.test', '0903', 'customer', 'active'),
                (4, 'ops2-uid-drv', 'Tài Xế Hùng', 'drv@ops2.test', '0904', 'driver', 'active')
                """);
        jdbc.update("INSERT INTO merchants(id, owner_user_id, brand_name) VALUES(10, 1, 'Bếp Ngon')");
        jdbc.update("""
                INSERT INTO stores(id, merchant_id, name, address_line, is_open, status, rating_avg, rating_count, avg_prep_minutes)
                VALUES(10, 10, 'Bếp Ngon Q1', '123 Lê Lợi', TRUE, 'active', 4.6, 12, 15)
                """);
        jdbc.update("INSERT INTO store_staff(id, store_id, user_id, staff_role, can_manage_orders, can_manage_menu, is_active) VALUES(1, 10, 1, 'owner', TRUE, TRUE, TRUE)");
        jdbc.update("INSERT INTO drivers(id, user_id, vehicle_type, work_status) VALUES(50, 4, 'bike', 'busy')");
        jdbc.update("INSERT INTO menu_categories(id, store_id, name) VALUES(1, 10, 'Món chính')");
        jdbc.update("""
                INSERT INTO dishes(id, store_id, menu_category_id, name, price, is_available) VALUES
                (101, 10, 1, 'Cơm Gà Xối Mỡ', 45000, TRUE),
                (102, 10, 1, 'Trà Đào Cam Sả', 25000, FALSE)
                """);

        Timestamp nowTs = Timestamp.valueOf(LocalDateTime.now(FinanceHelpers.VN_ZONE));
        jdbc.update("""
                INSERT INTO orders(id, code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address,
                                   subtotal, delivery_fee, service_fee, discount_amount, total_amount, payment_method, payment_status, placed_at)
                VALUES
                (500, 'FH5001', 2, 10, 'processing', 'Minh Khách', '0902', 'Q1', 45000, 15000, 0, 0, 60000, 'cash', 'pending', ?),
                (501, 'FH5002', 2, 10, 'accepted', 'Minh Khách', '0902', 'Q1', 45000, 15000, 0, 0, 60000, 'cash', 'pending', ?),
                (502, 'FH5003', 2, 10, 'completed', 'Minh Khách', '0902', 'Q1', 70000, 15000, 0, 0, 85000, 'cash', 'paid', ?)
                """, nowTs, nowTs, nowTs);
        jdbc.update("INSERT INTO deliveries(id, order_id, driver_id, status, delivery_fee, driver_earning) VALUES(1, 501, 50, 'accepted', 15000, 12750)");
        jdbc.update("""
                INSERT INTO order_items(id, order_id, dish_id, dish_name, unit_price, quantity, line_total) VALUES
                (1, 502, 101, 'Cơm Gà Xối Mỡ', 40000, 1, 40000),
                (2, 502, 102, 'Trà Đào Cam Sả', 25000, 1, 25000)
                """);
        jdbc.update("INSERT INTO reviews(id, order_id, customer_id, store_id, store_rating, comment, moderation_status) VALUES(90, 502, 2, 10, 3, 'Giao hơi chậm một chút', 'visible')");
        jdbc.update("INSERT INTO dish_reviews(id, order_id, dish_id, store_id, customer_id, rating, comment) VALUES(91, 502, 102, 10, 2, 3, 'Hơi ngọt')");
        jdbc.update("INSERT INTO user_device_tokens(user_id, fcm_token, platform) VALUES(2, 'fcm-tok-1', 'android')");

        when(verifier.verify(CUST_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ops2-uid-cust", Map.of("email", "cust@ops2.test", "email_verified", true)));
        when(verifier.verify(OTHER_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ops2-uid-other", Map.of("email", "other@ops2.test", "email_verified", true)));
        when(verifier.verify(SELLER_TOKEN)).thenReturn(new FirebaseTokenVerifier.FirebaseClaims("ops2-uid-seller", Map.of("email", "seller@ops2.test", "email_verified", true)));
        when(fcmClient.send(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(FcmSendResult.SENT);
        when(llmClient.isConfigured()).thenReturn(false);
    }

    @Test
    void prepTimeAndHandoverWorkAndValidateProperly() throws Exception {
        // Prep time: invalid 422
        mvc.perform(patch("/api/orders/500/prep-time")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prepMinutes\": 2}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_PREP_MINUTES"));

        // Prep time: valid on processing order
        mvc.perform(patch("/api/orders/500/prep-time")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prepMinutes\": 25, \"reason\": \"Đông khách\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.prepMinutes").value(25));

        // Handover: invalid status 409 on processing order 500
        mvc.perform(post("/api/orders/500/handover")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HANDOVER_INVALID_STATUS"));

        // Handover: success on accepted order 501 + idempotent replay
        mvc.perform(post("/api/orders/501/handover")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bagCount\": 2, \"handoverCode\": \"BH-5002\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.noop").value(false))
                .andExpect(jsonPath("$.handoverCode").value("BH-5002"))
                .andExpect(jsonPath("$.handoverBagCount").value(2));

        mvc.perform(post("/api/orders/501/handover")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.noop").value(true));
    }

    @Test
    void reorderPreviewChecksOwnershipAndReportsLiveChanges() throws Exception {
        mvc.perform(get("/api/orders/502/reorder-preview").header("Authorization", "Bearer " + OTHER_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORDER_OWNERSHIP_REQUIRED"));

        mvc.perform(post("/api/orders/502/reorder-preview").header("Authorization", "Bearer " + CUST_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canReorder").value(true))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].available").value(true))
                .andExpect(jsonPath("$.data.items[1].available").value(false))
                .andExpect(jsonPath("$.data.priceChanges.length()").value(1));
    }

    @Test
    void copilotReportReplyDraftAndCompatibilityEndpointsWork() throws Exception {
        mvc.perform(get("/api/stores/mine/copilot").header("Authorization", "Bearer " + SELLER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kpis.totalOrders30d").value(3))
                .andExpect(jsonPath("$.data.outOfStockDishes[0].dishId").value("102"))
                .andExpect(jsonPath("$.data.lowRatedDishes[0].dishId").value("102"))
                .andExpect(jsonPath("$.data.unansweredReviews[0].reviewId").value("90"));

        // Deterministic drafts work even without AI key
        mvc.perform(post("/api/stores/mine/copilot/reply-draft")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\": \"Minh\", \"rating\": 3, \"comment\": \"Giao hơi chậm\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.drafts.length()").value(3));

        // Explicit LLM mode without key returns 503 provider_unconfigured
        mvc.perform(post("/api/stores/mine/copilot")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"useLlm\": true, \"rating\": 5}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("provider_unconfigured"));

        // Compatibility endpoints: POST /api/reviews/{id}/reply & POST /api/notifications/test
        mvc.perform(post("/api/reviews/90/reply")
                        .header("Authorization", "Bearer " + SELLER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reply\": \"Cảm ơn bạn đã góp ý, quán sẽ rút kinh nghiệm ạ!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        mvc.perform(post("/api/notifications/test")
                        .header("Authorization", "Bearer " + CUST_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.data.sent").value(1));
    }
}
