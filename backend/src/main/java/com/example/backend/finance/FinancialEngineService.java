package com.example.backend.finance;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Lõi kế toán và quản trị chính sách tài chính nền tảng (port FinancialEngineService.php):
 * - Giải quyết chính sách phí + thỏa thuận hoa hồng theo thời điểm hiệu lực.
 * - Ghi sổ cái nền tảng bất biến theo event_key (insertPlatformEntryOnce).
 * - Phân bổ chi phí/đảo phí hoàn tiền (recordVerifiedRefundAllocation).
 * - Cập nhật chi phí cổng thanh toán thực tế + nhật ký kiểm toán (financial_audit_logs).
 */
@Service
public class FinancialEngineService {
    public static final int PROPOSED_COMMISSION_BPS = 1000;
    public static final long PROPOSED_SERVICE_FEE_VND = 2000L;
    public static final int DEFAULT_DRIVER_PAYOUT_BPS = 8500;
    private static final SecureRandom RNG = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final MerchantSettlementService merchantSettlementService;

    public FinancialEngineService(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            @Lazy MerchantSettlementService merchantSettlementService) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.merchantSettlementService = merchantSettlementService;
    }

    public record EffectivePolicy(
            Long feePolicyId,
            String feePolicyCode,
            String title,
            Long storeAgreementId,
            String storeAgreementCode,
            int commissionRateBps,
            long customerServiceFeeVnd,
            int driverPayoutRateBps,
            String taxMode,
            int taxRateBps,
            String roundingMode) { }

    @Transactional
    public void ensureSeedPolicies() {
        Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM fee_policy_versions", Integer.class);
        if (cnt != null && cnt > 0) {
            return;
        }
        String todayStart = LocalDate.now(FinanceHelpers.VN_ZONE).toString() + " 00:00:00";
        jdbc.update("""
                INSERT INTO fee_policy_versions
                    (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps,
                     tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason, is_locked)
                VALUES
                    ('BASELINE_NO_FEE', 'Chính sách nền trước khi bật thu phí (0% hoa hồng, 0đ phí dịch vụ, 85% tài xế)', 0, 0, ?, 'none', 0, 'HALF_UP_VND', 'active', ?, 'Mặc định tương thích trước khi Admin phê duyệt bật thu phí', TRUE),
                    ('FH_STD_2026_V1', 'Chính sách phí chuẩn FoodHub đề xuất (10% hoa hồng quán, 2.000đ phí dịch vụ, 85% tài xế)', ?, ?, ?, 'none', 0, 'HALF_UP_VND', 'pending_approval', ?, 'Chính sách đề xuất ban đầu chờ Admin xác nhận áp dụng', FALSE)
                """,
                DEFAULT_DRIVER_PAYOUT_BPS, Timestamp.valueOf("2026-01-01 00:00:00"),
                PROPOSED_COMMISSION_BPS, PROPOSED_SERVICE_FEE_VND, DEFAULT_DRIVER_PAYOUT_BPS,
                Timestamp.valueOf(todayStart));
    }

    public EffectivePolicy resolveEffectivePolicy(long storeId, LocalDateTime atLdt) {
        ensureSeedPolicies();
        LocalDateTime at = atLdt != null ? atLdt : FinanceHelpers.nowVn();
        Timestamp atTs = Timestamp.valueOf(at);

        Long feePolicyId = null;
        String feePolicyCode = "BASELINE_NO_FEE";
        String title = "Chính sách nền (0% hoa hồng, 0đ phí dịch vụ)";
        Long storeAgreementId = null;
        String storeAgreementCode = null;
        int commissionBps = 0;
        long serviceFeeVnd = 0L;
        int driverBps = DEFAULT_DRIVER_PAYOUT_BPS;
        String taxMode = "none";
        int taxBps = 0;
        String roundingMode = "HALF_UP_VND";

        List<Map<String, Object>> policies = jdbc.queryForList("""
                SELECT * FROM fee_policy_versions
                WHERE status = 'active'
                  AND effective_from <= ?
                  AND (effective_to IS NULL OR effective_to >= ?)
                ORDER BY effective_from DESC, id DESC
                LIMIT 1
                """, atTs, atTs);
        if (!policies.isEmpty()) {
            Map<String, Object> p = policies.getFirst();
            feePolicyId = FinanceHelpers.asLong(p.get("id"));
            feePolicyCode = FinanceHelpers.str(p.get("policy_code"));
            title = FinanceHelpers.str(p.get("title"));
            commissionBps = FinanceHelpers.asInt(p.get("commission_rate_bps"));
            serviceFeeVnd = FinanceHelpers.asLong(p.get("customer_service_fee_vnd"));
            driverBps = FinanceHelpers.asInt(p.get("driver_payout_rate_bps"));
            taxMode = FinanceHelpers.str(p.get("tax_mode"));
            taxBps = FinanceHelpers.asInt(p.get("tax_rate_bps"));
            roundingMode = FinanceHelpers.str(p.get("rounding_mode"));
        }

        if (storeId > 0) {
            List<Map<String, Object>> agrs = jdbc.queryForList("""
                    SELECT * FROM store_commission_agreements
                    WHERE store_id = ?
                      AND status = 'active'
                      AND merchant_confirmed_at IS NOT NULL
                      AND admin_approved_at IS NOT NULL
                      AND effective_from <= ?
                      AND (effective_to IS NULL OR effective_to >= ?)
                    ORDER BY effective_from DESC, id DESC
                    LIMIT 1
                    """, storeId, atTs, atTs);
            if (!agrs.isEmpty()) {
                Map<String, Object> a = agrs.getFirst();
                storeAgreementId = FinanceHelpers.asLong(a.get("id"));
                storeAgreementCode = FinanceHelpers.str(a.get("agreement_code"));
                commissionBps = FinanceHelpers.asInt(a.get("commission_rate_bps"));
                if (a.get("custom_service_fee_vnd") != null) {
                    serviceFeeVnd = FinanceHelpers.asLong(a.get("custom_service_fee_vnd"));
                }
            }
        }

        return new EffectivePolicy(feePolicyId, feePolicyCode, title, storeAgreementId, storeAgreementCode,
                commissionBps, serviceFeeVnd, driverBps, taxMode, taxBps, roundingMode);
    }

    public Long insertPlatformEntryOnce(
            String eventKey,
            String idempotencyKey,
            String payloadHash,
            Long orderId,
            Long storeId,
            Long driverId,
            Long refundRequestId,
            Long reversalOfEntryId,
            String entryCategory,
            String direction,
            long amountVnd,
            long signedRevenueVnd,
            long signedCostVnd,
            long signedCashInVnd,
            long signedCashOutVnd,
            LocalDateTime effectiveAt,
            String referenceCode,
            String description,
            Long createdByUserId) {
        if (eventKey == null || eventKey.isBlank()) {
            return null;
        }
        List<Long> existing = jdbc.query(
                "SELECT id FROM platform_financial_entries WHERE event_key = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), eventKey);
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }
        Timestamp effTs = Timestamp.valueOf(effectiveAt != null ? effectiveAt : FinanceHelpers.nowVn());
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO platform_financial_entries
                     (event_key, idempotency_key, payload_hash, order_id, store_id, driver_id, refund_request_id,
                      reversal_of_entry_id, entry_category, direction, amount_vnd,
                      signed_revenue_vnd, signed_cost_vnd, signed_cash_in_vnd, signed_cash_out_vnd,
                      effective_at, reference_code, description, created_by_user_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setString(1, eventKey);
            setNullableStr(ps, 2, idempotencyKey);
            setNullableStr(ps, 3, payloadHash);
            setNullableLong(ps, 4, orderId);
            setNullableLong(ps, 5, storeId);
            setNullableLong(ps, 6, driverId);
            setNullableLong(ps, 7, refundRequestId);
            setNullableLong(ps, 8, reversalOfEntryId);
            ps.setString(9, entryCategory);
            ps.setString(10, direction);
            ps.setLong(11, amountVnd);
            ps.setLong(12, signedRevenueVnd);
            ps.setLong(13, signedCostVnd);
            ps.setLong(14, signedCashInVnd);
            ps.setLong(15, signedCashOutVnd);
            ps.setTimestamp(16, effTs);
            setNullableStr(ps, 17, referenceCode);
            ps.setString(18, description != null ? description : "");
            setNullableLong(ps, 19, createdByUserId);
            ps.setTimestamp(20, effTs);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public void writeAuditLog(
            Long actorUserId,
            String actorRole,
            String actionType,
            String entityType,
            String entityId,
            Long storeId,
            Long orderId,
            String reason,
            Object beforeObj,
            Object afterObj,
            LocalDateTime now) {
        String safeReason = reason == null ? "" : reason;
        if (safeReason.length() > 500) safeReason = safeReason.substring(0, 500);
        String beforeJson = toJsonSafe(beforeObj);
        String afterJson = toJsonSafe(afterObj);
        Timestamp ts = Timestamp.valueOf(now != null ? now : FinanceHelpers.nowVn());
        jdbc.update("""
                INSERT INTO financial_audit_logs
                 (actor_user_id, actor_role, action_type, entity_type, entity_id, store_id, order_id, reason, before_json, after_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, actorUserId, actorRole, actionType, entityType, entityId, storeId, orderId, safeReason, beforeJson, afterJson, ts);
    }

    public Map<String, Object> recordVerifiedRefundAllocation(
            long refundRequestId,
            long orderId,
            String orderCode,
            long storeId,
            long refundAmountVnd,
            String orderStatus,
            Map<String, Object> allocationInput,
            String referenceCode,
            long actorUserId,
            LocalDateTime now) {
        LocalDateTime effective = now != null ? now : FinanceHelpers.nowVn();

        Double paidObj = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM payments WHERE order_id = ? AND status IN ('paid', 'refunded')",
                Double.class, orderId);
        long paidTotalVnd = paidObj != null ? Math.round(paidObj) : 0L;

        Double prevObj = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM refund_requests WHERE order_id = ? AND status = 'refunded' AND id <> ?",
                Double.class, orderId, refundRequestId);
        long alreadyRefundedVnd = prevObj != null ? Math.round(prevObj) : 0L;
        long maxRefundableVnd = Math.max(0L, paidTotalVnd - alreadyRefundedVnd);

        if (refundAmountVnd <= 0 || refundAmountVnd > maxRefundableVnd) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Số tiền hoàn (" + FinanceHelpers.formatVnd(refundAmountVnd) + ") vượt quá số tiền tối đa còn có thể hoàn của đơn ("
                            + FinanceHelpers.formatVnd(maxRefundableVnd) + ").",
                    "REFUND_EXCEEDS_PAID_AMOUNT");
        }

        boolean isFullRefund = (refundAmountVnd + alreadyRefundedVnd) >= paidTotalVnd;
        String scope = isFullRefund ? "full" : "partial";

        insertPlatformEntryOnce(
                "refund:" + refundRequestId + ":cash_out",
                null, null, orderId, storeId, null, refundRequestId, null,
                "cash_paid_refund", "debit", refundAmountVnd,
                0L, 0L, 0L, refundAmountVnd, effective, referenceCode,
                "Hoàn tiền thực tế cho khách đơn #" + orderCode + " (Mã GD: " + referenceCode + ")",
                actorUserId);

        long merchantBorneVnd = 0L;
        long platformBorneVnd = 0L;
        long driverBorneVnd = 0L;
        long commissionReversedVnd = 0L;
        long serviceFeeReversedVnd = 0L;

        List<Map<String, Object>> snapRows = jdbc.queryForList(
                "SELECT * FROM order_financial_snapshots WHERE order_id = ? FOR UPDATE", orderId);
        if (!snapRows.isEmpty()) {
            Map<String, Object> snap = snapRows.getFirst();
            String recogState = FinanceHelpers.str(snap.get("recognition_state")).toLowerCase(Locale.ROOT);
            if ("recognized_completed".equals(recogState) || "partially_refunded".equals(recogState)) {
                String rawBearer = allocationInput != null && allocationInput.get("bearer") != null
                        ? String.valueOf(allocationInput.get("bearer")).trim().toLowerCase(Locale.ROOT)
                        : (isFullRefund ? "proportional" : "platform");
                long snapCustPayable = Math.max(1L, FinanceHelpers.asLong(snap.get("customer_payable_vnd")));
                long snapMerchPayable = FinanceHelpers.asLong(snap.get("merchant_payable_vnd"));
                long snapComm = FinanceHelpers.asLong(snap.get("merchant_commission_vnd"));
                long snapSvc = FinanceHelpers.asLong(snap.get("customer_service_fee_gross_vnd"));

                boolean hasExplicit = allocationInput != null
                        && (allocationInput.get("merchantBorneVnd") != null || allocationInput.get("platformBorneVnd") != null);
                if (hasExplicit) {
                    merchantBorneVnd = Math.max(0L, Math.min(snapMerchPayable, FinanceHelpers.asLong(allocationInput.get("merchantBorneVnd"))));
                    commissionReversedVnd = Math.max(0L, Math.min(snapComm, FinanceHelpers.asLong(allocationInput.get("commissionReversedVnd"))));
                    serviceFeeReversedVnd = Math.max(0L, Math.min(snapSvc, FinanceHelpers.asLong(allocationInput.get("serviceFeeReversedVnd"))));
                    platformBorneVnd = Math.max(0L, refundAmountVnd - merchantBorneVnd - commissionReversedVnd - serviceFeeReversedVnd);
                } else if ("merchant".equals(rawBearer)) {
                    int ratioBps = (int) Math.min(10000L, Math.round((refundAmountVnd * 10000.0) / snapCustPayable));
                    commissionReversedVnd = FinanceHelpers.roundBpsLong(snapComm, ratioBps, "HALF_UP_VND");
                    merchantBorneVnd = Math.min(snapMerchPayable, Math.max(0L, refundAmountVnd - commissionReversedVnd));
                    platformBorneVnd = Math.max(0L, refundAmountVnd - merchantBorneVnd - commissionReversedVnd);
                } else if ("proportional".equals(rawBearer) && isFullRefund) {
                    merchantBorneVnd = Math.min(refundAmountVnd, snapMerchPayable);
                    long rem = refundAmountVnd - merchantBorneVnd;
                    commissionReversedVnd = Math.min(rem, snapComm);
                    rem -= commissionReversedVnd;
                    serviceFeeReversedVnd = Math.min(rem, snapSvc);
                    rem -= serviceFeeReversedVnd;
                    platformBorneVnd = Math.max(0L, rem);
                } else {
                    platformBorneVnd = refundAmountVnd;
                }

                long totalRevReversed = commissionReversedVnd + serviceFeeReversedVnd;
                if (totalRevReversed > 0) {
                    insertPlatformEntryOnce(
                            "refund:" + refundRequestId + ":fee_reversal",
                            null, null, orderId, storeId, null, refundRequestId, null,
                            "fee_reversal", "debit", totalRevReversed,
                            -totalRevReversed, 0L, 0L, 0L, effective, referenceCode,
                            "Đảo thu phí do hoàn tiền đơn #" + orderCode, actorUserId);
                }
                if (platformBorneVnd > 0) {
                    insertPlatformEntryOnce(
                            "refund:" + refundRequestId + ":platform_refund_cost",
                            null, null, orderId, storeId, null, refundRequestId, null,
                            "platform_refund_cost", "debit", platformBorneVnd,
                            0L, platformBorneVnd, 0L, 0L, effective, referenceCode,
                            "Chi phí bồi hoàn FoodHub chịu cho đơn #" + orderCode, actorUserId);
                }
                if (merchantBorneVnd > 0) {
                    merchantSettlementService.recordRefundChargebackOnce(
                            storeId, orderId, refundRequestId, orderCode,
                            merchantBorneVnd, commissionReversedVnd, referenceCode, actorUserId, effective);
                }

                String nextState = isFullRefund ? "fully_refunded" : "partially_refunded";
                jdbc.update("UPDATE order_financial_snapshots SET recognition_state = ?, updated_at = ? WHERE id = ?",
                        nextState, Timestamp.valueOf(effective), FinanceHelpers.asLong(snap.get("id")));
            }
        }

        jdbc.update("""
                UPDATE refund_requests
                SET refund_scope = ?, merchant_borne_vnd = ?, platform_borne_vnd = ?, driver_borne_vnd = ?,
                    commission_reversed_vnd = ?, service_fee_reversed_vnd = ?
                WHERE id = ?
                """, scope, merchantBorneVnd, platformBorneVnd, driverBorneVnd,
                commissionReversedVnd, serviceFeeReversedVnd, refundRequestId);

        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("refundAmountVnd", refundAmountVnd);
        auditAfter.put("merchantBorneVnd", merchantBorneVnd);
        auditAfter.put("platformBorneVnd", platformBorneVnd);
        auditAfter.put("commissionReversedVnd", commissionReversedVnd);
        auditAfter.put("serviceFeeReversedVnd", serviceFeeReversedVnd);
        auditAfter.put("referenceCode", referenceCode);
        writeAuditLog(actorUserId, "admin", "refund_allocated", "refund_request", Long.toString(refundRequestId),
                storeId, orderId, "Phân bổ hoàn tiền đơn #" + orderCode + " (" + scope + ")", null, auditAfter, effective);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("refundScope", scope.toUpperCase(Locale.ROOT));
        summary.put("merchantBorneVnd", merchantBorneVnd);
        summary.put("platformBorneVnd", platformBorneVnd);
        summary.put("commissionReversedVnd", commissionReversedVnd);
        summary.put("serviceFeeReversedVnd", serviceFeeReversedVnd);
        return summary;
    }

    @Transactional
    public Map<String, Object> updateOrderPaymentProcessingCost(
            FirebasePrincipal p,
            long orderId,
            long costVnd,
            String reason,
            String referenceCode) {
        if (p == null || !"admin".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ quản trị viên được cập nhật chi phí xử lý thanh toán.", "ADMIN_REQUIRED");
        }
        if (costVnd < 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Chi phí xử lý thanh toán không được âm.", "INVALID_COST_AMOUNT");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.length() > 500) cleanReason = cleanReason.substring(0, 500);
        if (cleanReason.length() < 3) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập lý do/nguồn đối soát phí cổng thanh toán.", "REASON_REQUIRED");
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        List<Map<String, Object>> snaps = jdbc.queryForList(
                "SELECT * FROM order_financial_snapshots WHERE order_id = ? FOR UPDATE", orderId);
        if (snaps.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Đơn hàng lịch sử chưa có snapshot tài chính để ghi nhận phí thanh toán.", "SNAPSHOT_NOT_FOUND");
        }
        Map<String, Object> snap = snaps.getFirst();
        String prevStatus = FinanceHelpers.str(snap.get("payment_cost_status"));
        long prevCost = snap.get("payment_processing_cost_vnd") != null
                ? FinanceHelpers.asLong(snap.get("payment_processing_cost_vnd")) : 0L;
        long provMargin = FinanceHelpers.asLong(snap.get("provisional_contribution_margin_vnd"));
        long finalMargin = provMargin - costVnd;
        long snapId = FinanceHelpers.asLong(snap.get("id"));
        long storeId = FinanceHelpers.asLong(snap.get("store_id"));

        jdbc.update("""
                UPDATE order_financial_snapshots
                SET payment_cost_status = 'known',
                    payment_processing_cost_vnd = ?,
                    final_contribution_margin_vnd = ?,
                    updated_at = ?
                WHERE id = ?
                """, costVnd, finalMargin, nowTs, snapId);

        String recogState = FinanceHelpers.str(snap.get("recognition_state"));
        if (Set.of("recognized_completed", "partially_refunded", "fully_refunded").contains(recogState)) {
            long delta = costVnd - ("known".equals(prevStatus) ? prevCost : 0L);
            if (delta != 0) {
                String eventKey = "unknown".equals(prevStatus)
                        ? "order:" + orderId + ":cost_payment_gateway"
                        : "order:" + orderId + ":cost_payment_gateway_adj:" + randomHex6();
                insertPlatformEntryOnce(
                        eventKey, null, null, orderId, storeId, null, null, null,
                        "payment_processing_cost",
                        delta > 0 ? "debit" : "credit",
                        Math.abs(delta), 0L, delta, 0L, 0L, now,
                        referenceCode, "Đối soát phí cổng thanh toán đơn #" + orderId + ": " + cleanReason,
                        p.userId());
            }
        }

        writeAuditLog(p.userId(), "admin", "update_payment_processing_cost", "order_financial_snapshot",
                Long.toString(orderId), storeId, orderId, cleanReason,
                Map.of("paymentCostStatus", prevStatus,
                        "paymentProcessingCostVnd", snap.get("payment_processing_cost_vnd") == null ? "" : snap.get("payment_processing_cost_vnd")),
                Map.of("paymentCostStatus", "known", "paymentProcessingCostVnd", costVnd, "finalContributionMarginVnd", finalMargin),
                now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("orderId", Long.toString(orderId));
        out.put("paymentCostStatus", "KNOWN");
        out.put("paymentProcessingCostVnd", costVnd);
        out.put("provisionalContributionMarginVnd", provMargin);
        out.put("finalContributionMarginVnd", finalMargin);
        return out;
    }

    private String toJsonSafe(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return String.valueOf(obj);
        }
    }

    private static String randomHex6() {
        byte[] bytes = new byte[6];
        RNG.nextBytes(bytes);
        return java.util.HexFormat.of().formatHex(bytes);
    }

    private static void setNullableStr(java.sql.PreparedStatement ps, int idx, String val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.VARCHAR); else ps.setString(idx, val);
    }

    private static void setNullableLong(java.sql.PreparedStatement ps, int idx, Long val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.BIGINT); else ps.setLong(idx, val);
    }
}
