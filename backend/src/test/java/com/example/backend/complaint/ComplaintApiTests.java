package com.example.backend.complaint;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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
class ComplaintApiTests {
    private static final String CUSTOMER = "cust-token", OTHER_CUST = "other-cust-token",
            SELLER = "seller-token", DRIVER = "driver-token", ADMIN = "admin-token";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository users;
    @MockitoBean FirebaseTokenVerifier verifier;

    @BeforeEach
    void seed() {
        users.evictAll();
        for (String table : new String[] {
                "refund_request_logs", "refund_requests", "complaint_logs", "complaints",
                "notifications", "messages", "conversation_participants", "conversations",
                "orders", "stores", "merchants", "users"
        }) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO users(id,firebase_uid,name,email,phone,role,status) VALUES"
                + "(1,'uid-admin','Admin CSKH','admin@test.invalid','0900','admin','active'),"
                + "(2,'uid-cust','Khách A','cust@test.invalid','0901','customer','active'),"
                + "(3,'uid-other-cust','Khách B','other@test.invalid','0902','customer','active'),"
                + "(4,'uid-seller','Chủ quán','seller@test.invalid','0903','seller','active'),"
                + "(5,'uid-driver','Tài xế','driver@test.invalid','0904','driver','active')");
        jdbc.update("INSERT INTO merchants(id,owner_user_id,brand_name) VALUES(10,4,'Bếp Xanh')");
        jdbc.update("INSERT INTO stores(id,merchant_id,name,address_line,is_open,status) VALUES(10,10,'Bếp Xanh','1 Đường A',TRUE,'active')");
        jdbc.update("INSERT INTO orders(id,code,customer_id,store_id,status,receiver_name,receiver_phone,delivery_address,subtotal,delivery_fee,total_amount,payment_method,payment_status) VALUES"
                + "(2001,'FH2001',2,10,'completed','Khách A','0901','Addr',100000,15000,115000,'payos','paid')");

        when(verifier.verify(CUSTOMER)).thenReturn(claims("uid-cust"));
        when(verifier.verify(OTHER_CUST)).thenReturn(claims("uid-other-cust"));
        when(verifier.verify(SELLER)).thenReturn(claims("uid-seller"));
        when(verifier.verify(DRIVER)).thenReturn(claims("uid-driver"));
        when(verifier.verify(ADMIN)).thenReturn(claims("uid-admin"));
    }

    @Test
    void customerCreatesIdempotentComplaintAndAdminResolvesWithRefundRequest() throws Exception {
        String body = """
                {
                  "orderId": 2001,
                  "category": "missing_item",
                  "title": "Thiếu ly trà sữa",
                  "description": "Đơn hàng có 2 ly nhưng khi nhận chỉ thấy 1 ly.",
                  "images": ["https://cdn.example.test/proof1.jpg"],
                  "idempotencyKey": "idem-complaint-1"
                }
                """;
        MvcResult first = mvc.perform(post("/api/complaints").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode fNode = json.readTree(first.getResponse().getContentAsString());
        String id = fNode.get("id").stringValue();
        assertEquals("OPEN", fNode.at("/data/status").stringValue());
        assertNotNull(fNode.at("/data/conversationId").stringValue());

        mvc.perform(post("/api/complaints").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM complaints", Integer.class));
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id=1 AND type='complaint'", Integer.class) >= 1);

        mvc.perform(get("/api/complaints/" + id).header("Authorization", "Bearer " + OTHER_CUST))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/complaints").header("Authorization", "Bearer " + DRIVER))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/complaints").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"action\":\"assign\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_REVIEW"));

        mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"action\":\"respond\",\"message\":\"Chúng tôi đang kiểm tra với quán\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESPONDED"));

        mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"action\":\"resolve\",\"resolutionType\":\"refund_requested\",\"message\":\"Xác nhận thiếu món, chuyển hoàn tiền\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"))
                .andExpect(jsonPath("$.data.resolutionType").value("REFUND_REQUESTED"));

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM refund_requests WHERE order_id=2001", Integer.class));
    }

    @Test
    void customerReopenIsCappedAtTwoTimesAndCloseIsIdempotent() throws Exception {
        MvcResult res = mvc.perform(post("/api/complaints").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json")
                        .content("{\"orderId\":2001,\"category\":\"food_quality\",\"description\":\"Đồ ăn bị nguội khi giao tới\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String id = json.readTree(res.getResponse().getContentAsString()).get("id").stringValue();

        mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"action\":\"close\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CLOSED"));

        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + CUSTOMER)
                            .contentType("application/json").content("{\"action\":\"reopen\",\"message\":\"Vẫn chưa giải quyết xong lần " + attempt + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("REOPENED"));
            mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + ADMIN)
                            .contentType("application/json").content("{\"action\":\"resolve\",\"message\":\"Đã xử lý lại lần " + attempt + "\",\"closeImmediately\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CLOSED"));
        }

        mvc.perform(patch("/api/complaints/" + id).header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"action\":\"reopen\",\"message\":\"Mở lại lần thứ 3 phải bị chặn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REOPEN_LIMIT_REACHED"));
    }

    private FirebaseTokenVerifier.FirebaseClaims claims(String uid) {
        return new FirebaseTokenVerifier.FirebaseClaims(uid, Map.of("email", uid + "@test.invalid"));
    }
}
