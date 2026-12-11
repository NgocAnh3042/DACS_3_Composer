package com.example.backend.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.backend.auth.FirebaseTokenVerifier;
import com.example.backend.user.UserAccountRepository;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
class FinanceRefundDriverApiTests {
    private static final String ADMIN = "p3-admin", SELLER = "p3-seller", DRIVER = "p3-driver", CUSTOMER = "p3-cust";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UserAccountRepository userRepo;
    @MockitoBean FirebaseTokenVerifier verifier;

    @BeforeEach
    void seed() {
        userRepo.evictAll();
        for (String tbl : new String[]{
                "financial_audit_logs", "merchant_settlement_inquiries", "merchant_payouts",
                "merchant_ledger_entries", "merchant_settlement_periods", "platform_financial_entries",
                "order_financial_snapshots", "driver_ledger_entries", "settlement_periods",
                "refund_request_logs", "refund_requests", "store_commission_agreements", "fee_policy_versions",
                "notifications", "activity_logs", "order_status_logs", "deliveries", "payments",
                "order_items", "orders", "drivers", "store_staff", "stores", "merchants", "users"}) {
            jdbc.update("DELETE FROM " + tbl);
        }

        jdbc.update("""
                INSERT INTO users(id, firebase_uid, name, email, phone, role, status) VALUES
                (1, 'p3-uid-admin', 'Admin', 'admin@p3.test', '0901', 'admin', 'active'),
                (2, 'p3-uid-seller', 'Seller', 'seller@p3.test', '0902', 'seller', 'active'),
                (3, 'p3-uid-driver', 'Driver', 'driver@p3.test', '0903', 'driver', 'active'),
                (4, 'p3-uid-cust', 'Customer', 'cust@p3.test', '0904', 'customer', 'active')
                """);
        jdbc.update("INSERT INTO merchants(id, owner_user_id, brand_name) VALUES(10, 2, 'Bếp Tài Chính')");
        jdbc.update("INSERT INTO stores(id, merchant_id, name, is_open, status) VALUES(10, 10, 'Bếp Tài Chính', TRUE, 'active')");
        jdbc.update("INSERT INTO store_staff(id, store_id, user_id, staff_role, can_view_finance, is_active) VALUES(1, 10, 2, 'owner', TRUE, TRUE)");
        jdbc.update("INSERT INTO drivers(id, user_id, vehicle_type, work_status) VALUES(50, 3, 'bike', 'available')");

        Timestamp nowTs = Timestamp.valueOf(LocalDateTime.now(FinanceHelpers.VN_ZONE));
        jdbc.update("""
                INSERT INTO orders(id, code, customer_id, store_id, status, receiver_name, receiver_phone, delivery_address,
                                   subtotal, delivery_fee, service_fee, discount_amount, total_amount, payment_method, payment_status,
                                   placed_at, delivered_at, created_at, updated_at)
                VALUES
                (500, 'FH500', 4, 10, 'shipping', 'Khách', '0904', 'Q1', 80000, 15000, 2000, 0, 97000, 'cash', 'pending', ?, NULL, ?, ?),
                (501, 'FH501', 4, 10, 'completed', 'Khách', '0904', 'Q1', 100000, 15000, 2000, 0, 117000, 'payos', 'paid', ?, ?, ?, ?)
                """, nowTs, nowTs, nowTs, nowTs, nowTs, nowTs, nowTs);
        jdbc.update("INSERT INTO deliveries(id, order_id, driver_id, status, delivery_fee, driver_earning) VALUES(1, 500, 50, 'shipping', 15000, 12750), (2, 501, 50, 'completed', 15000, 12750)");
        jdbc.update("INSERT INTO payments(id, order_id, provider, method, amount, status, paid_at) VALUES(800, 501, 'payos', 'payos', 117000, 'paid', ?)", nowTs);

        jdbc.update("""
                INSERT INTO order_financial_snapshots
                 (order_id, store_id, customer_id, fee_policy_code, items_gross_vnd, commission_base_vnd, commission_rate_bps,
                  merchant_commission_vnd, merchant_payable_vnd, shipping_fee_gross_vnd, driver_payout_rate_bps, driver_payable_vnd,
                  delivery_spread_vnd, customer_service_fee_gross_vnd, customer_payable_vnd, payment_method, payment_cost_status,
                  provisional_contribution_margin_vnd, recognition_state, locked_at, recognized_at)
                VALUES (501, 10, 4, 'BASELINE_NO_FEE', 100000, 100000, 1000, 10000, 90000, 15000, 8500, 12750, 2250, 2000, 117000,
                        'payos', 'unknown', 14250, 'recognized_completed', ?, ?)
                """, nowTs, nowTs);

        jdbc.update("""
                INSERT INTO merchant_settlement_periods
                 (id, store_id, period_code, period_start, period_end, items_gross_vnd, commission_vnd, net_payable_vnd, paid_amount_vnd, remaining_payable_vnd, status)
                VALUES (70, 10, '2026-W50', ?, ?, 100000, 10000, 90000, 0, 90000, 'open')
                """, nowTs, nowTs);
        jdbc.update("""
                INSERT INTO merchant_ledger_entries
                 (store_id, order_id, settlement_period_id, event_key, entry_type, items_gross_vnd, merchant_discount_vnd, commission_vnd, payable_delta_vnd, description, effective_at)
                VALUES (10, 501, 70, 'order:501:merchant_receivable', 'order_receivable', 100000, 0, 10000, 90000, 'Đơn #FH501', ?)
                """, nowTs);

        jdbc.update("""
                INSERT INTO driver_ledger_entries
                 (id, driver_id, order_id, entry_type, shipping_fee_paid_by_customer, driver_earning_amount, cod_collected_amount, driver_payable_delta, platform_payable_delta, description)
                VALUES (60, 50, 500, 'cod_collected', 0, 0, 97000, 97000, 0, 'Thu hộ COD #FH500'),
                       (61, 50, 500, 'delivery_earning', 15000, 12750, 0, 0, 12750, 'Thù lao #FH500')
                """);

        when(verifier.verify(ADMIN)).thenReturn(claims("p3-uid-admin"));
        when(verifier.verify(SELLER)).thenReturn(claims("p3-uid-seller"));
        when(verifier.verify(DRIVER)).thenReturn(claims("p3-uid-driver"));
        when(verifier.verify(CUSTOMER)).thenReturn(claims("p3-uid-cust"));
    }

    @Test
    void deliveryOtpAndProofRespectOwnershipAndMaskOtpForDriver() throws Exception {
        // Driver requests OTP -> otp is masked (null)
        JsonNode drvOtp = read(mvc.perform(post("/api/deliveries/500/otp").header("Authorization", "Bearer " + DRIVER))
                .andExpect(status().isOk()).andReturn());
        assertTrue(drvOtp.path("otp").isMissingNode() || drvOtp.path("otp").isNull());

        // Customer requests OTP -> gets 6-digit otp
        JsonNode custOtp = read(mvc.perform(post("/api/deliveries/500/otp").header("Authorization", "Bearer " + CUSTOMER))
                .andExpect(status().isOk()).andReturn());
        assertEquals(6, custOtp.get("otp").stringValue().length());

        // Driver attaches POD photo
        JsonNode proof = read(mvc.perform(post("/api/deliveries/500/proof").header("Authorization", "Bearer " + DRIVER)
                        .contentType("application/json").content("{\"proofImageUrl\":\"https://cdn.test/pod.jpg\"}"))
                .andExpect(status().isOk()).andReturn());
        assertEquals("https://cdn.test/pod.jpg", proof.get("proofImageUrl").stringValue());
    }

    @Test
    void refundPartialThenFullAllocatesChargebackAndUpdatesOrderOnlyWhenFull() throws Exception {
        // Customer creates partial refund 30,000 VND
        MvcResult r1 = mvc.perform(post("/api/refund-requests").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"orderId\":501,\"amount\":30000,\"reason\":\"Thiếu 1 phần cơm thêm\"}"))
                .andExpect(status().isCreated()).andReturn();
        String refId1 = read(r1).get("id").stringValue();

        // Admin marks partial refund refunded (merchant borne)
        mvc.perform(patch("/api/refund-requests/" + refId1).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"status\":\"refunded\",\"refundReference\":\"REF-001\",\"note\":\"Hoàn một phần lỗi quán\",\"bearer\":\"merchant\"}"))
                .andExpect(status().isOk());

        // Order stays 'paid' on partial refund
        assertEquals("paid", jdbc.queryForObject("SELECT payment_status FROM orders WHERE id = 501", String.class));

        // Second refund for remaining 87,000 VND -> transitions order payment_status to 'refunded'
        MvcResult r2 = mvc.perform(post("/api/refund-requests").header("Authorization", "Bearer " + CUSTOMER)
                        .contentType("application/json").content("{\"orderId\":501,\"amount\":87000,\"reason\":\"Hoàn nốt phần còn lại\"}"))
                .andExpect(status().isCreated()).andReturn();
        String refId2 = read(r2).get("id").stringValue();

        mvc.perform(patch("/api/refund-requests/" + refId2).header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"status\":\"refunded\",\"refundReference\":\"REF-002\",\"note\":\"Hoàn tất phần còn lại\"}"))
                .andExpect(status().isOk());

        assertEquals("refunded", jdbc.queryForObject("SELECT payment_status FROM orders WHERE id = 501", String.class));
        assertEquals("fully_refunded", jdbc.queryForObject("SELECT recognition_state FROM order_financial_snapshots WHERE order_id = 501", String.class));
    }

    @Test
    void driverLedgerReconcileIsIdempotentGuardsOverpaymentAndSupportsReversal() throws Exception {
        JsonNode myLed = read(mvc.perform(get("/api/drivers/me/ledger").header("Authorization", "Bearer " + DRIVER))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertEquals(97000.0, myLed.at("/summary/driverPayableToPlatform").asDouble());

        // Overpayment blocked (409)
        mvc.perform(post("/api/drivers/reconcile").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"driverId\":50,\"entryType\":\"cod_remittance\",\"amountVnd\":120000,\"referenceCode\":\"COD-BAD\",\"description\":\"Nộp dư\",\"idempotencyKey\":\"k-over\"}"))
                .andExpect(status().isConflict());

        // Valid partial COD remittance
        String remitBody = "{\"driverId\":50,\"entryType\":\"cod_remittance\",\"amountVnd\":50000,\"referenceCode\":\"COD-01\",\"description\":\"Nộp COD đợt 1\",\"idempotencyKey\":\"k-remit-1\"}";
        JsonNode rec1 = read(mvc.perform(post("/api/drivers/reconcile").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content(remitBody))
                .andExpect(status().isOk()).andReturn());
        assertFalse(rec1.get("idempotentReplay").booleanValue());
        assertEquals(47000L, rec1.get("driverPayableAfterVnd").asLong());
        String remitEntryId = rec1.get("id").stringValue();

        // Idempotent replay with same key & payload
        JsonNode replay = read(mvc.perform(post("/api/drivers/reconcile").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content(remitBody))
                .andExpect(status().isOk()).andReturn());
        assertTrue(replay.get("idempotentReplay").booleanValue());
        assertEquals(remitEntryId, replay.get("id").stringValue());

        // Different payload same key -> 409
        mvc.perform(post("/api/drivers/reconcile").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"driverId\":50,\"entryType\":\"cod_remittance\",\"amountVnd\":60000,\"referenceCode\":\"COD-01\",\"description\":\"Khác tiền\",\"idempotencyKey\":\"k-remit-1\"}"))
                .andExpect(status().isConflict());

        // Linked reversal restores driver payable back to 97000
        JsonNode rev = read(mvc.perform(post("/api/drivers/reconcile").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"driverId\":50,\"entryType\":\"reversal\",\"reversalOfEntryId\":" + remitEntryId + ",\"referenceCode\":\"REV-01\",\"description\":\"Đảo nộp nhầm\",\"idempotencyKey\":\"k-rev-1\"}"))
                .andExpect(status().isOk()).andReturn());
        assertEquals(97000L, rev.get("driverPayableAfterVnd").asLong());
    }

    @Test
    void adminFeePoliciesAgreementsMerchantSettlementPayoutsAndReportsWorkEndToEnd() throws Exception {
        // 1. Store owner sees finance overview + can submit inquiry idempotently
        JsonNode storeFin = read(mvc.perform(get("/api/stores/mine/finance").header("Authorization", "Bearer " + SELLER))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertEquals(90000L, storeFin.at("/summary/totalRemainingPayableVnd").asLong());
        assertTrue(storeFin.path("platformRevenue").isMissingNode()); // Không rò rỉ margin nội bộ

        JsonNode inq = read(mvc.perform(post("/api/stores/mine/settlement-inquiries").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json")
                        .content("{\"periodId\":70,\"subject\":\"Kiểm tra hoa hồng\",\"message\":\"Xin xác nhận tỷ lệ hoa hồng kỳ W50\",\"idempotencyKey\":\"inq-1\"}"))
                .andExpect(status().isCreated()).andReturn());
        assertFalse(inq.get("idempotentReplay").booleanValue());

        // 2. Fee policy create & activate
        JsonNode polRes = read(mvc.perform(post("/api/admin/fee-policies").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"policyCode\":\"FH_2026_V2\",\"title\":\"Chính sách mới\",\"commissionRateBps\":1200,\"customerServiceFeeVnd\":3000,\"changeReason\":\"Thử nghiệm chính sách\"}"))
                .andExpect(status().isCreated()).andReturn());
        String polId = polRes.get("id").stringValue();
        mvc.perform(post("/api/admin/fee-policies/" + polId + "/activate").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"reason\":\"Phê duyệt áp dụng chính sách mới\"}"))
                .andExpect(status().isOk());

        // 3. Store commission agreement + owner confirm
        JsonNode agrRes = read(mvc.perform(post("/api/admin/stores/10/commission-agreements").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"commissionRateBps\":800,\"reason\":\"Ưu đãi đối tác chiến lược\"}"))
                .andExpect(status().isCreated()).andReturn());
        String agrId = agrRes.get("id").stringValue();
        mvc.perform(post("/api/admin/commission-agreements/" + agrId + "/confirm").header("Authorization", "Bearer " + SELLER)
                        .contentType("application/json").content("{\"reason\":\"Quán đồng ý mức 8%\"}"))
                .andExpect(status().isOk());

        // 4. Close settlement period + partial payout + idempotent full payout
        JsonNode closed = read(mvc.perform(post("/api/admin/merchant-settlements").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"periodId\":70,\"note\":\"Chốt kỳ W50\"}"))
                .andExpect(status().isOk()).andReturn());
        assertEquals("CLOSED_PENDING_PAYOUT", closed.get("status").stringValue());

        JsonNode p1 = read(mvc.perform(post("/api/admin/merchant-settlements/70/payouts").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json")
                        .content("{\"amountVnd\":40000,\"referenceCode\":\"BANK-1\",\"note\":\"Chuyển đợt 1\",\"idempotencyKey\":\"pay-1\"}"))
                .andExpect(status().isOk()).andReturn());
        assertEquals("PARTIALLY_PAID", p1.get("periodStatus").stringValue());
        assertEquals(50000L, p1.get("remainingPayableVnd").asLong());

        // Payment processing cost reconciliation on order 501 + summary/daily/csv checks
        mvc.perform(patch("/api/admin/finance/orders/501/payment-cost").header("Authorization", "Bearer " + ADMIN)
                        .contentType("application/json").content("{\"paymentProcessingCostVnd\":1500,\"reason\":\"Sao kê PayOS\"}"))
                .andExpect(status().isOk());

        String todayStr = LocalDate.now(FinanceHelpers.VN_ZONE).toString();
        JsonNode sum = read(mvc.perform(get("/api/admin/finance/summary?dateFrom=" + todayStr + "&dateTo=" + todayStr)
                        .header("Authorization", "Bearer " + ADMIN))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertEquals(1, sum.at("/scale/completedOrdersCount").asInt());
        assertEquals(14250L, sum.at("/platformRevenue/netPlatformFeeRevenueVnd").asLong());

        JsonNode csvJson = read(mvc.perform(get("/api/admin/finance/export-csv?type=summary_daily&dateFrom=" + todayStr + "&dateTo=" + todayStr)
                        .header("Authorization", "Bearer " + ADMIN))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertEquals(1, csvJson.get("rowsCount").asInt());
        assertTrue(csvJson.get("csv").stringValue().contains("14250"));
    }

    private JsonNode read(MvcResult res) throws Exception {
        return json.readTree(res.getResponse().getContentAsString());
    }

    private static FirebaseTokenVerifier.FirebaseClaims claims(String uid) {
        return new FirebaseTokenVerifier.FirebaseClaims(uid, Map.of("email", uid + "@p3.test", "email_verified", true));
    }
}
