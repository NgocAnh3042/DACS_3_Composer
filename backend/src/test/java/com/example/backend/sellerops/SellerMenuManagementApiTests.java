package com.example.backend.sellerops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.backend.auth.FirebaseTokenVerifier;
import com.example.backend.user.UserAccountRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SellerMenuManagementApiTests {
    private static final String ADMIN = "p2-admin", SELLER = "p2-seller", OTHER = "p2-other", CUSTOMER = "p2-customer", STAFF_USER = "p2-staff";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository userRepo;
    @MockitoBean FirebaseTokenVerifier verifier;

    @BeforeEach
    void seed() {
        userRepo.evictAll();
        for (String tbl : new String[]{
                "dish_option_groups", "options", "option_groups", "store_opening_hours",
                "activity_logs", "vouchers", "dishes", "menu_categories", "platform_categories",
                "store_staff", "stores", "merchants", "users"}) {
            jdbc.update("DELETE FROM " + tbl);
        }
        jdbc.update("""
                INSERT INTO users(id, firebase_uid, name, email, role, status) VALUES
                (1, 'p2-uid-admin', 'Admin', 'admin@test.invalid', 'admin', 'active'),
                (2, 'p2-uid-seller', 'Seller', 'seller@test.invalid', 'seller', 'active'),
                (3, 'p2-uid-other', 'Other', 'other@test.invalid', 'seller', 'active'),
                (4, 'p2-uid-customer', 'Customer', 'customer@test.invalid', 'customer', 'active'),
                (5, 'p2-uid-staff', 'Staff Member', 'staff@test.invalid', 'customer', 'active')
                """);
        jdbc.update("INSERT INTO merchants(id, owner_user_id, brand_name) VALUES(10, 2, 'Quán A'), (20, 3, 'Quán B')");
        jdbc.update("""
                INSERT INTO stores(id, merchant_id, name, open_time, close_time, is_open, status, avg_prep_minutes)
                VALUES(10, 10, 'Quán A', '08:00:00', '22:00:00', TRUE, 'active', 20),
                      (20, 20, 'Quán B', '08:00:00', '22:00:00', TRUE, 'active', 20)
                """);
        jdbc.update("INSERT INTO store_staff(id, store_id, user_id, staff_role, can_manage_orders, can_manage_menu, can_view_finance, can_manage_staff, is_active) VALUES(1, 10, 2, 'owner', TRUE, TRUE, TRUE, TRUE, TRUE)");
        jdbc.update("INSERT INTO menu_categories(id, store_id, name) VALUES(30, 10, 'Món chính'), (40, 20, 'Món chính')");
        jdbc.update("""
                INSERT INTO dishes(id, store_id, menu_category_id, name, description, price, is_available, is_hidden, sort_order)
                VALUES(100, 10, 30, 'Cơm Tấm Sườn', 'Thơm ngon', 45000, TRUE, FALSE, 1),
                      (101, 10, 30, 'Trà Đá', 'Giải khát', 5000, TRUE, FALSE, 2),
                      (200, 20, 40, 'Bún Đậu', 'Quán khác', 40000, TRUE, FALSE, 1)
                """);
        when(verifier.verify(ADMIN)).thenReturn(claims("p2-uid-admin"));
        when(verifier.verify(SELLER)).thenReturn(claims("p2-uid-seller"));
        when(verifier.verify(OTHER)).thenReturn(claims("p2-uid-other"));
        when(verifier.verify(CUSTOMER)).thenReturn(claims("p2-uid-customer"));
        when(verifier.verify(STAFF_USER)).thenReturn(claims("p2-uid-staff"));
    }

    @Test
    void platformCategoriesAdminCrudAndPublicFilter() throws Exception {
        // Non-admin bị từ chối khi tạo
        mvc.perform(post("/api/platform-categories").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content("{\"name\":\"Cơm\"}"))
                .andExpect(status().isForbidden());

        MvcResult res = mvc.perform(post("/api/platform-categories").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"name\":\"Đồ Uống & Trà\",\"sortOrder\":1,\"isActive\":true}"))
                .andExpect(status().isCreated()).andReturn();
        JsonNode created = json.readTree(res.getResponse().getContentAsString());
        String catId = created.get("id").stringValue();
        assertEquals("do-uong-tra", created.at("/data/slug").stringValue());

        // Trùng slug -> 409
        mvc.perform(post("/api/platform-categories").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"name\":\"Đồ Uống Trà\"}"))
                .andExpect(status().isConflict());

        // Tạo danh mục ẩn -> customer chỉ thấy active
        mvc.perform(post("/api/platform-categories").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"name\":\"Danh mục ẩn\",\"isActive\":false}"))
                .andExpect(status().isCreated());
        JsonNode custList = json.readTree(mvc.perform(get("/api/platform-categories").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals(1, custList.size());

        // Update + delete
        mvc.perform(patch("/api/platform-categories/" + catId).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"name\":\"Trà Sữa\",\"iconUrl\":\"https://img.example.test/icon.png\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/platform-categories/" + catId).header("Authorization", "Bearer " + ADMIN))
                .andExpect(status().isOk());
    }

    @Test
    void dishOptionGroupsSaveValidateAndDuplicateDish() throws Exception {
        // minSelect > maxSelect -> 422
        String badPayload = "{\"optionGroups\":[{\"name\":\"Size\",\"minSelect\":2,\"maxSelect\":1,\"options\":[{\"name\":\"Lớn\",\"extraPrice\":5000}]}]}";
        mvc.perform(put("/api/dishes/100/option-groups").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content(badPayload))
                .andExpect(status().isUnprocessableEntity());

        // Quán khác -> 403
        String validPayload = "{\"optionGroups\":[{\"name\":\"Kích cỡ\",\"minSelect\":1,\"maxSelect\":1,\"options\":[{\"name\":\"Vừa\",\"extraPrice\":0,\"available\":true},{\"name\":\"Lớn\",\"extraPrice\":10000,\"available\":true},{\"name\":\"Đặc biệt\",\"extraPrice\":15000,\"available\":false}]}]}";
        mvc.perform(put("/api/dishes/100/option-groups").header("Authorization", "Bearer " + OTHER)
                        .contentType("application/json").content(validPayload))
                .andExpect(status().isForbidden());

        mvc.perform(put("/api/dishes/100/option-groups").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content(validPayload))
                .andExpect(status().isOk());

        // Customer đọc GET không thấy option unavailable, seller includeUnavailable=1 thấy đủ 3
        JsonNode custGroups = json.readTree(mvc.perform(get("/api/dishes/100/option-groups").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals(1, custGroups.size());
        assertEquals(2, custGroups.get(0).get("options").size());

        JsonNode sellerGroups = json.readTree(mvc.perform(get("/api/dishes/100/option-groups?includeUnavailable=1").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals(3, sellerGroups.get(0).get("options").size());

        // Nhân bản món 100 -> tạo bản sao kèm option groups
        MvcResult dupRes = mvc.perform(post("/api/dishes/100/duplicate").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isCreated()).andReturn();
        JsonNode dupJson = json.readTree(dupRes.getResponse().getContentAsString());
        String newDishId = dupJson.get("id").stringValue();
        assertEquals("Cơm Tấm Sườn (Bản sao)", dupJson.get("name").stringValue());

        JsonNode dupGroups = json.readTree(mvc.perform(get("/api/dishes/" + newDishId + "/option-groups?includeUnavailable=1").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals(1, dupGroups.size());
        assertEquals(3, dupGroups.get(0).get("options").size());
    }

    @Test
    void dishesBulkSupportsPauseCategoryHiddenAndSortOrders() throws Exception {
        // Cross-store blocked
        mvc.perform(post("/api/dishes/bulk").header("Authorization", "Bearer " + OTHER)
                        .contentType("application/json").content("{\"restaurantId\":10,\"dishIds\":[100],\"available\":false}"))
                .andExpect(status().isForbidden());

        // Tạm ngưng 30m + đổi category mới
        mvc.perform(post("/api/dishes/bulk").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"restaurantId\":10,\"dishIds\":[100,101],\"pausePreset\":\"30m\",\"category\":\"Món Đặc Sản\"}"))
                .andExpect(status().isOk());
        assertNotNull(jdbc.queryForObject("SELECT paused_until FROM dishes WHERE id = 100", java.sql.Timestamp.class));

        // Đổi sortOrders
        mvc.perform(post("/api/dishes/bulk").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"restaurantId\":10,\"sortOrders\":[{\"id\":100,\"sortOrder\":10},{\"id\":101,\"sortOrder\":5}]}"))
                .andExpect(status().isOk());
        assertEquals(10, jdbc.queryForObject("SELECT sort_order FROM dishes WHERE id = 100", Integer.class));
        assertEquals(5, jdbc.queryForObject("SELECT sort_order FROM dishes WHERE id = 101", Integer.class));
    }

    @Test
    void storeHoursPauseStaffAndMerchantVouchersWorkEndToEnd() throws Exception {
        // 1. Giờ mở cửa (tối thiểu validation)
        mvc.perform(put("/api/stores/mine/hours").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"weeklyHours\":[{\"weekday\":1,\"openTime\":\"20:00\",\"closeTime\":\"08:00\",\"isClosed\":false}]}"))
                .andExpect(status().isUnprocessableEntity());

        mvc.perform(put("/api/stores/mine/hours").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"avgPrepMinutes\":25,\"weeklyHours\":[{\"weekday\":1,\"openTime\":\"07:30\",\"closeTime\":\"21:30\",\"breakStart\":\"14:00\",\"breakEnd\":\"16:00\",\"isClosed\":false}]}"))
                .andExpect(status().isOk());

        JsonNode hours = json.readTree(mvc.perform(get("/api/stores/mine/hours").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals(7, hours.size());
        assertEquals("07:30", hours.get(1).get("openTime").stringValue());
        assertTrue(hours.get(1).get("customConfigured").booleanValue());

        // 2. Tạm nghỉ nhận đơn -> resume -> admin lock check
        JsonNode paused = json.readTree(mvc.perform(post("/api/stores/mine/pause").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content("{\"preset\":\"30m\",\"reason\":\"Quá tải đơn\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("PAUSED", paused.get("operationalStatus").stringValue());
        assertFalse(paused.get("isAcceptingImmediate").booleanValue());

        JsonNode resumed = json.readTree(mvc.perform(post("/api/stores/mine/pause").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content("{\"preset\":\"resume\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("OPEN", resumed.get("operationalStatus").stringValue());
        assertTrue(resumed.get("isAcceptingImmediate").booleanValue());

        // 3. Nhân sự quán + phân quyền chi tiết
        mvc.perform(post("/api/stores/mine/staff").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"email\":\"staff@test.invalid\",\"staffRole\":\"manager\",\"canManageMenu\":true,\"canViewFinance\":false}"))
                .andExpect(status().isOk());

        // Staff có quyền quản lý menu nhưng không tự nâng quyền chính mình
        mvc.perform(post("/api/stores/mine/staff").header("Authorization", "Bearer " + STAFF_USER)
                        .contentType("application/json")
                        .content("{\"email\":\"staff@test.invalid\",\"staffRole\":\"manager\"}"))
                .andExpect(status().isForbidden());

        // Không thể sửa quyền chủ quán
        mvc.perform(post("/api/stores/mine/staff").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"email\":\"seller@test.invalid\",\"staffRole\":\"staff\"}"))
                .andExpect(status().isConflict());

        // 4. Voucher riêng của quán (luôn gắn store_id và funding_source=merchant)
        MvcResult vRes = mvc.perform(post("/api/stores/mine/vouchers").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"code\":\"QUANA20\",\"title\":\"Giảm 20% quán A\",\"type\":\"percentage\",\"value\":20,\"minOrderValue\":50000}"))
                .andExpect(status().isCreated()).andReturn();
        JsonNode vJson = json.readTree(vRes.getResponse().getContentAsString());
        String voucherId = vJson.get("id").stringValue();
        assertEquals("MERCHANT", vJson.at("/data/fundingSource").stringValue());
        assertEquals("10", vJson.at("/data/storeId").stringValue());

        // Quán B không thấy và không sửa được voucher của Quán A
        mvc.perform(patch("/api/stores/mine/vouchers/" + voucherId).header("Authorization", "Bearer " + OTHER)
                        .contentType("application/json").content("{\"status\":\"expired\"}"))
                .andExpect(status().isNotFound());
    }

    private static FirebaseTokenVerifier.FirebaseClaims claims(String uid) {
        return new FirebaseTokenVerifier.FirebaseClaims(uid, Map.of("email", uid + "@test.invalid", "email_verified", true));
    }
}
