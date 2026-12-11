package com.example.backend.finance;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.StoreCapabilityService;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service công nợ & kỳ đối soát nhà hàng (port MerchantSettlementService.php):
 * - Chu kỳ đối soát tuần (merchant_settlement_periods), sổ cái nhà hàng (merchant_ledger_entries).
 * - Chi trả đối soát có hỗ trợ trả một phần, tất toán và đảo bút toán (merchant_payouts).
 * - Dashboard tài chính cho quán (/stores/mine/finance, /settlements, /settlement-inquiries).
 */
@Service
public class MerchantSettlementService {
    private static final DateTimeFormatter FALLBACK_SUFFIX = DateTimeFormatter.ofPattern("ddHHmm");
    private static final Random RNG = new Random();

    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;
    private final FinancialEngineService financialEngine;

    public MerchantSettlementService(
            JdbcTemplate jdbc,
            StoreCapabilityService capabilityService,
            FinancialEngineService financialEngine) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
        this.financialEngine = financialEngine;
    }

    public long getOrCreateOpenPeriod(long storeId, LocalDateTime now) {
        LocalDate date = now.toLocalDate();
        String periodCode = FinanceHelpers.isoWeekPeriodCode(date);
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id, status FROM merchant_settlement_periods WHERE store_id = ? AND period_code = ? LIMIT 1 FOR UPDATE",
                storeId, periodCode);
        if (!found.isEmpty()) {
            if ("open".equals(FinanceHelpers.str(found.getFirst().get("status")))) {
                return FinanceHelpers.asLong(found.getFirst().get("id"));
            }
            periodCode = periodCode + "-R" + now.format(FALLBACK_SUFFIX) + "-" + (10 + RNG.nextInt(90));
        }
        LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate sunday = date.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        Timestamp pStart = Timestamp.valueOf(monday.atStartOfDay());
        Timestamp pEnd = Timestamp.valueOf(sunday.atTime(23, 59, 59));
        Timestamp nowTs = Timestamp.valueOf(now);
        final String code = periodCode;

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO merchant_settlement_periods
                     (store_id, period_code, period_start, period_end, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'open', ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, storeId);
            ps.setString(2, code);
            ps.setTimestamp(3, pStart);
            ps.setTimestamp(4, pEnd);
            ps.setTimestamp(5, nowTs);
            ps.setTimestamp(6, nowTs);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public Map<String, Object> recomputePeriodTotals(long periodId, LocalDateTime now) {
        Map<String, Object> agg = jdbc.queryForMap("""
                SELECT
                    COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN items_gross_vnd ELSE 0 END), 0) AS items_gross,
                    COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN merchant_discount_vnd ELSE 0 END), 0) AS merch_disc,
                    COALESCE(SUM(commission_vnd), 0) AS comm_vnd,
                    COALESCE(SUM(CASE WHEN entry_type = 'refund_chargeback' THEN ABS(payable_delta_vnd) ELSE 0 END), 0) AS refund_ded,
                    COALESCE(SUM(CASE WHEN entry_type IN ('manual_adjustment', 'reversal') THEN payable_delta_vnd ELSE 0 END), 0) AS adj_vnd,
                    COALESCE(SUM(payable_delta_vnd), 0) AS net_payable
                FROM merchant_ledger_entries
                WHERE settlement_period_id = ?
                """, periodId);

        Long paidObj = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount_vnd), 0) FROM merchant_payouts WHERE settlement_period_id = ? AND status IN ('recorded_paid', 'reversed')",
                Long.class, periodId);
        long paidVnd = paidObj != null ? paidObj : 0L;
        long netPayableVnd = FinanceHelpers.asLong(agg.get("net_payable"));
        long remainingVnd = Math.max(0L, netPayableVnd - paidVnd);

        List<String> statuses = jdbc.query(
                "SELECT status FROM merchant_settlement_periods WHERE id = ? LIMIT 1",
                (rs, n) -> rs.getString(1), periodId);
        String curStatus = statuses.isEmpty() ? "open" : statuses.getFirst();
        String nextStatus = curStatus;
        if (!"open".equals(curStatus)) {
            if (paidVnd <= 0) nextStatus = "closed_pending_payout";
            else if (remainingVnd == 0 && netPayableVnd > 0) nextStatus = "paid";
            else nextStatus = "partially_paid";
        }

        Timestamp nowTs = Timestamp.valueOf(now);
        jdbc.update("""
                UPDATE merchant_settlement_periods
                SET items_gross_vnd = ?, merchant_discount_vnd = ?, commission_vnd = ?,
                    refund_deduction_vnd = ?, adjustment_vnd = ?, net_payable_vnd = ?,
                    paid_amount_vnd = ?, remaining_payable_vnd = ?, status = ?, updated_at = ?
                WHERE id = ?
                """,
                FinanceHelpers.asLong(agg.get("items_gross")),
                FinanceHelpers.asLong(agg.get("merch_disc")),
                FinanceHelpers.asLong(agg.get("comm_vnd")),
                FinanceHelpers.asLong(agg.get("refund_ded")),
                FinanceHelpers.asLong(agg.get("adj_vnd")),
                netPayableVnd, paidVnd, remainingVnd, nextStatus, nowTs, periodId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("netPayableVnd", netPayableVnd);
        out.put("paidAmountVnd", paidVnd);
        out.put("remainingPayableVnd", remainingVnd);
        out.put("status", nextStatus);
        return out;
    }

    public void recordRefundChargebackOnce(
            long storeId,
            long orderId,
            long refundRequestId,
            String orderCode,
            long merchantBorneVnd,
            long commissionReversedVnd,
            String referenceCode,
            long actorUserId,
            LocalDateTime now) {
        if (merchantBorneVnd <= 0) return;
        String eventKey = "refund:" + refundRequestId + ":merchant_chargeback";
        List<Long> chk = jdbc.query(
                "SELECT id FROM merchant_ledger_entries WHERE event_key = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), eventKey);
        if (!chk.isEmpty()) return;

        LocalDateTime eff = now != null ? now : FinanceHelpers.nowVn();
        Timestamp effTs = Timestamp.valueOf(eff);
        long periodId = getOrCreateOpenPeriod(storeId, eff);

        jdbc.update("""
                INSERT INTO merchant_ledger_entries
                 (store_id, order_id, settlement_period_id, event_key, entry_type,
                  items_gross_vnd, merchant_discount_vnd, commission_vnd, payable_delta_vnd,
                  reference_code, description, effective_at, created_by_user_id, created_at)
                VALUES (?, ?, ?, ?, 'refund_chargeback', 0, 0, ?, ?, ?, ?, ?, ?, ?)
                """,
                storeId, orderId, periodId, eventKey,
                -commissionReversedVnd, -merchantBorneVnd,
                referenceCode, "Khấu trừ hoàn tiền nhà hàng chịu cho đơn #" + orderCode,
                effTs, actorUserId, effTs);
        recomputePeriodTotals(periodId, eff);
    }

    @Transactional
    public Map<String, Object> createOrCloseSettlementPeriod(FirebasePrincipal p, Map<String, Object> input) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên được lập và chốt kỳ đối soát nhà hàng.");
        long storeId = input != null && input.get("storeId") != null ? FinanceHelpers.asLong(input.get("storeId")) : 0L;
        long periodId = input != null && input.get("periodId") != null ? FinanceHelpers.asLong(input.get("periodId")) : 0L;
        String note = input != null && input.get("note") != null
                ? String.valueOf(input.get("note")).trim() : "Chốt kỳ đối soát chờ thanh toán";
        if (note.length() > 500) note = note.substring(0, 500);

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        Map<String, Object> period;
        if (periodId > 0) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM merchant_settlement_periods WHERE id = ? FOR UPDATE", periodId);
            if (rows.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND,
                        "Không tìm thấy kỳ đối soát nhà hàng.", "PERIOD_NOT_FOUND");
            }
            period = rows.getFirst();
            storeId = FinanceHelpers.asLong(period.get("store_id"));
        } else {
            if (storeId <= 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Vui lòng chọn nhà hàng để lập kỳ đối soát.", "INVALID_STORE_ID");
            }
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM merchant_settlement_periods WHERE store_id = ? AND status = 'open' ORDER BY id ASC LIMIT 1 FOR UPDATE",
                    storeId);
            if (rows.isEmpty()) {
                long newPid = getOrCreateOpenPeriod(storeId, now);
                period = jdbc.queryForList("SELECT * FROM merchant_settlement_periods WHERE id = ? FOR UPDATE", newPid).getFirst();
            } else {
                period = rows.getFirst();
            }
            periodId = FinanceHelpers.asLong(period.get("id"));
        }

        String curStatus = FinanceHelpers.str(period.get("status"));
        if (!"open".equals(curStatus)) {
            return Map.of("ok", true, "noop", true, "periodId", Long.toString(periodId), "status", curStatus.toUpperCase(Locale.ROOT));
        }

        jdbc.update("""
                UPDATE merchant_ledger_entries
                SET settlement_period_id = ?
                WHERE store_id = ? AND settlement_period_id IS NULL AND effective_at <= ?
                """, periodId, storeId, period.get("period_end"));

        jdbc.update("""
                UPDATE merchant_settlement_periods
                SET status = 'closed_pending_payout', closed_by_user_id = ?, closed_at = ?, note = ?, updated_at = ?
                WHERE id = ?
                """, p.userId(), nowTs, note, nowTs, periodId);

        Map<String, Object> totals = recomputePeriodTotals(periodId, now);

        financialEngine.writeAuditLog(p.userId(), "admin", "close_merchant_settlement_period",
                "merchant_settlement_period", Long.toString(periodId), storeId, null, note,
                Map.of("status", "open"),
                Map.of("status", totals.get("status"), "netPayableVnd", totals.get("netPayableVnd"),
                        "remainingPayableVnd", totals.get("remainingPayableVnd")),
                now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("periodId", Long.toString(periodId));
        out.put("status", FinanceHelpers.upper(totals.get("status")));
        out.put("netPayableVnd", totals.get("netPayableVnd"));
        out.put("paidAmountVnd", totals.get("paidAmountVnd"));
        out.put("remainingPayableVnd", totals.get("remainingPayableVnd"));
        return out;
    }

    @Transactional
    public Map<String, Object> recordOrReverseMerchantPayout(
            FirebasePrincipal p,
            long periodId,
            Map<String, Object> input,
            String headerIdemKey) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên được phép ghi nhận chi trả đối soát nhà hàng.");

        String rawAction = input != null && input.get("action") != null
                ? String.valueOf(input.get("action")).trim().toLowerCase(Locale.ROOT)
                : (input != null && input.get("payoutType") != null
                        ? String.valueOf(input.get("payoutType")).trim().toLowerCase(Locale.ROOT) : "payout");
        boolean isReverse = "reverse".equals(rawAction) || "reversal".equals(rawAction);
        String action = isReverse ? "reverse" : "payout";

        String idemKey = input != null && input.get("idempotencyKey") != null
                ? String.valueOf(input.get("idempotencyKey")).trim() : "";
        if (idemKey.isEmpty() && headerIdemKey != null) idemKey = headerIdemKey.trim();
        if (idemKey.isEmpty() || idemKey.length() > 120) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Thao tác chi trả đối soát bắt buộc có idempotencyKey hợp lệ.", "IDEMPOTENCY_KEY_REQUIRED");
        }

        String reference = input != null && input.get("referenceCode") != null ? String.valueOf(input.get("referenceCode")).trim() : "";
        if (reference.length() > 180) reference = reference.substring(0, 180);
        String proofNote = input != null && input.get("note") != null
                ? String.valueOf(input.get("note")).trim()
                : (input != null && input.get("proofNote") != null ? String.valueOf(input.get("proofNote")).trim() : "");
        if (proofNote.length() > 500) proofNote = proofNote.substring(0, 500);
        String payoutMethod = input != null && input.get("payoutMethod") != null
                ? String.valueOf(input.get("payoutMethod")).trim() : "bank_transfer_manual";
        if (payoutMethod.length() > 40) payoutMethod = payoutMethod.substring(0, 40);

        long amountVnd = 0L;
        if (input != null && input.get("amountVnd") != null) amountVnd = FinanceHelpers.asLong(input.get("amountVnd"));
        else if (input != null && input.get("amount") != null) amountVnd = FinanceHelpers.asLong(input.get("amount"));
        Long reversalOfId = (input != null && input.get("reversalOfPayoutId") != null)
                ? FinanceHelpers.asLong(input.get("reversalOfPayoutId")) : null;

        if (reference.length() < 3 || proofNote.length() < 3) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Bắt buộc nhập Mã tham chiếu giao dịch chuyển khoản và Ghi chú chứng từ.", "PAYOUT_PROOF_REQUIRED");
        }

        String payloadHash = FinanceHelpers.sha256Hex(
                periodId + "|" + action + "|" + amountVnd + "|" + (reversalOfId == null ? "" : reversalOfId) + "|" + reference);

        // Lock period row BEFORE re-checking idempotency
        List<Map<String, Object>> periodRows = jdbc.queryForList(
                "SELECT * FROM merchant_settlement_periods WHERE id = ? FOR UPDATE", periodId);
        if (periodRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Không tìm thấy kỳ đối soát nhà hàng.", "PERIOD_NOT_FOUND");
        }
        Map<String, Object> period = periodRows.getFirst();
        long storeId = FinanceHelpers.asLong(period.get("store_id"));

        List<Map<String, Object>> existingList = jdbc.queryForList(
                "SELECT * FROM merchant_payouts WHERE idempotency_key = ? LIMIT 1", idemKey);
        if (!existingList.isEmpty()) {
            Map<String, Object> ex = existingList.getFirst();
            if (!payloadHash.equals(FinanceHelpers.str(ex.get("payload_hash")))) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Khóa idempotencyKey đã được dùng cho một nội dung chi trả khác.", "IDEMPOTENCY_PAYLOAD_MISMATCH");
            }
            return buildPayoutReplayResponse(period, FinanceHelpers.asLong(ex.get("id")));
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        if ("open".equals(FinanceHelpers.str(period.get("status"))) && !isReverse) {
            jdbc.update("UPDATE merchant_settlement_periods SET status = 'closed_pending_payout', closed_by_user_id = ?, closed_at = ? WHERE id = ?",
                    p.userId(), nowTs, periodId);
        }
        Map<String, Object> totalsNow = recomputePeriodTotals(periodId, now);
        long remainingNow = FinanceHelpers.asLong(totalsNow.get("remainingPayableVnd"));

        long payoutId;
        if (isReverse) {
            if (reversalOfId == null || reversalOfId <= 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Vui lòng chọn bút toán chi trả gốc cần đảo.", "MISSING_REVERSAL_TARGET");
            }
            List<Map<String, Object>> origRows = jdbc.queryForList(
                    "SELECT * FROM merchant_payouts WHERE id = ? AND settlement_period_id = ? FOR UPDATE",
                    reversalOfId, periodId);
            if (origRows.isEmpty() || FinanceHelpers.asLong(origRows.getFirst().get("amount_vnd")) <= 0) {
                throw new ApiException(HttpStatus.NOT_FOUND,
                        "Không tìm thấy giao dịch chi trả gốc hợp lệ để đảo.", "ORIGINAL_PAYOUT_NOT_FOUND");
            }
            List<Long> dupRev = jdbc.query(
                    "SELECT id FROM merchant_payouts WHERE reversal_of_payout_id = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), reversalOfId);
            if (!dupRev.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Giao dịch chi trả này đã được đảo trước đó.", "PAYOUT_ALREADY_REVERSED");
            }
            long signedAmount = -FinanceHelpers.asLong(origRows.getFirst().get("amount_vnd"));
            payoutId = insertPayoutRow(storeId, periodId, idemKey, payloadHash, reversalOfId,
                    signedAmount, payoutMethod, reference, proofNote, "reversed", nowTs, p.userId());

            List<Long> origCashIds = jdbc.query(
                    "SELECT id FROM platform_financial_entries WHERE event_key = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), "merchant_payout:" + reversalOfId + ":cash_out");
            Long origCashId = origCashIds.isEmpty() ? null : origCashIds.getFirst();

            financialEngine.insertPlatformEntryOnce(
                    "merchant_payout:" + payoutId + ":cash_out_reversal",
                    "plat_" + idemKey, payloadHash, null, storeId, null, null, origCashId,
                    "cash_paid_merchant", "credit", Math.abs(signedAmount),
                    0L, 0L, 0L, signedAmount, now, reference,
                    "Đảo bút toán chi trả nhà hàng #" + reversalOfId + ": " + proofNote, p.userId());
        } else {
            if (amountVnd <= 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Số tiền chi trả phải lớn hơn 0 VND.", "INVALID_PAYOUT_AMOUNT");
            }
            if (amountVnd > remainingNow) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Số tiền chi trả (" + FinanceHelpers.formatVnd(amountVnd) + ") vượt quá công nợ còn phải trả của kỳ ("
                                + FinanceHelpers.formatVnd(remainingNow) + ").",
                        "PAYOUT_EXCEEDS_REMAINING");
            }
            try {
                payoutId = insertPayoutRow(storeId, periodId, idemKey, payloadHash, null,
                        amountVnd, payoutMethod, reference, proofNote, "recorded_paid", nowTs, p.userId());
            } catch (DuplicateKeyException dup) {
                Map<String, Object> race = jdbc.queryForList(
                        "SELECT * FROM merchant_payouts WHERE idempotency_key = ? LIMIT 1", idemKey).getFirst();
                if (!payloadHash.equals(FinanceHelpers.str(race.get("payload_hash")))) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "Xung đột idempotencyKey với nội dung khác.", "IDEMPOTENCY_PAYLOAD_MISMATCH");
                }
                return buildPayoutReplayResponse(period, FinanceHelpers.asLong(race.get("id")));
            }
            financialEngine.insertPlatformEntryOnce(
                    "merchant_payout:" + payoutId + ":cash_out",
                    "plat_" + idemKey, payloadHash, null, storeId, null, null, null,
                    "cash_paid_merchant", "debit", amountVnd,
                    0L, 0L, 0L, amountVnd, now, reference,
                    "Ghi nhận chuyển khoản đối soát nhà hàng kỳ " + FinanceHelpers.str(period.get("period_code")) + " (Mã GD: " + reference + ")",
                    p.userId());
        }

        Map<String, Object> updatedTotals = recomputePeriodTotals(periodId, now);
        Map<String, Object> auditAfter = new LinkedHashMap<>(updatedTotals);
        auditAfter.put("referenceCode", reference);
        auditAfter.put("payoutMethod", payoutMethod);
        financialEngine.writeAuditLog(p.userId(), "admin",
                isReverse ? "reverse_merchant_payout" : "record_merchant_payout",
                "merchant_payout", Long.toString(payoutId), storeId, null, proofNote,
                totalsNow, auditAfter, now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("idempotentReplay", false);
        out.put("payoutId", Long.toString(payoutId));
        out.put("periodStatus", FinanceHelpers.upper(updatedTotals.get("status")));
        out.put("paidAmountVnd", updatedTotals.get("paidAmountVnd"));
        out.put("remainingPayableVnd", updatedTotals.get("remainingPayableVnd"));
        return out;
    }

    public Map<String, Object> listSettlements(FirebasePrincipal p, Long storeFilter, String statusFilter, int limit, int offset, Long forcedStoreId) {
        boolean isAdmin = p != null && "admin".equals(p.databaseRole());
        if (!isAdmin && forcedStoreId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ quản trị viên được xem đối soát toàn bộ nhà hàng.", "ADMIN_REQUIRED");
        }
        if (forcedStoreId != null && !isAdmin && !capabilityService.canManageStore(p, forcedStoreId, List.of("owner", "manager"))) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền xem đối soát của cửa hàng này.", "STORE_FORBIDDEN");
        }

        long effectiveStore = forcedStoreId != null ? forcedStoreId : (storeFilter != null ? storeFilter : 0L);
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        where.add("1=1");
        if (effectiveStore > 0) {
            where.add("msp.store_id = ?");
            params.add(effectiveStore);
        }
        if (statusFilter != null && !statusFilter.isBlank() && !"all".equalsIgnoreCase(statusFilter)) {
            where.add("msp.status = ?");
            params.add(statusFilter.trim().toLowerCase(Locale.ROOT));
        }
        String whereSql = String.join(" AND ", where);

        Map<String, Object> sumRow = jdbc.queryForMap("""
                SELECT
                    COALESCE(SUM(msp.items_gross_vnd), 0) AS items_gross,
                    COALESCE(SUM(msp.merchant_discount_vnd), 0) AS merch_disc,
                    COALESCE(SUM(msp.commission_vnd), 0) AS comm_vnd,
                    COALESCE(SUM(msp.refund_deduction_vnd), 0) AS refund_ded,
                    COALESCE(SUM(msp.adjustment_vnd), 0) AS adj_vnd,
                    COALESCE(SUM(msp.net_payable_vnd), 0) AS net_payable,
                    COALESCE(SUM(msp.paid_amount_vnd), 0) AS paid_vnd,
                    COALESCE(SUM(msp.remaining_payable_vnd), 0) AS rem_vnd
                FROM merchant_settlement_periods msp
                WHERE \s""" + whereSql, params.toArray());

        int safeLimit = Math.max(1, Math.min(100, limit));
        int safeOffset = Math.max(0, offset);
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeLimit);
        pageParams.add(safeOffset);

        List<Map<String, Object>> periodRows = jdbc.queryForList("""
                SELECT msp.*, s.name AS store_name
                FROM merchant_settlement_periods msp
                JOIN stores s ON s.id = msp.store_id
                WHERE \s""" + whereSql + """
                 ORDER BY msp.created_at DESC, msp.id DESC
                LIMIT ? OFFSET ?
                """, pageParams.toArray());

        List<Map<String, Object>> periods = new ArrayList<>();
        List<Long> periodIds = new ArrayList<>();
        for (Map<String, Object> r : periodRows) {
            long pid = FinanceHelpers.asLong(r.get("id"));
            periodIds.add(pid);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", Long.toString(pid));
            item.put("storeId", FinanceHelpers.str(r.get("store_id")));
            item.put("storeName", FinanceHelpers.str(r.get("store_name")));
            item.put("periodCode", FinanceHelpers.str(r.get("period_code")));
            item.put("periodStart", FinanceHelpers.fmtObjDt(r.get("period_start")));
            item.put("periodEnd", FinanceHelpers.fmtObjDt(r.get("period_end")));
            item.put("itemsGrossVnd", FinanceHelpers.asLong(r.get("items_gross_vnd")));
            item.put("merchantDiscountVnd", FinanceHelpers.asLong(r.get("merchant_discount_vnd")));
            item.put("commissionVnd", FinanceHelpers.asLong(r.get("commission_vnd")));
            item.put("refundDeductionVnd", FinanceHelpers.asLong(r.get("refund_deduction_vnd")));
            item.put("adjustmentVnd", FinanceHelpers.asLong(r.get("adjustment_vnd")));
            item.put("netPayableVnd", FinanceHelpers.asLong(r.get("net_payable_vnd")));
            item.put("paidAmountVnd", FinanceHelpers.asLong(r.get("paid_amount_vnd")));
            item.put("remainingPayableVnd", FinanceHelpers.asLong(r.get("remaining_payable_vnd")));
            item.put("status", FinanceHelpers.upper(r.get("status")));
            item.put("note", FinanceHelpers.nullableStr(r.get("note")));
            item.put("closedAt", FinanceHelpers.fmtObjDt(r.get("closed_at")));
            periods.add(item);
        }

        List<Map<String, Object>> payouts = new ArrayList<>();
        if (!periodIds.isEmpty()) {
            String marks = periodIds.stream().map(id -> "?").collect(Collectors.joining(","));
            List<Map<String, Object>> poRows = jdbc.queryForList("""
                    SELECT mp.*, s.name AS store_name
                    FROM merchant_payouts mp
                    JOIN stores s ON s.id = mp.store_id
                    WHERE mp.settlement_period_id IN (""" + marks + ") ORDER BY mp.paid_at DESC, mp.id DESC",
                    periodIds.toArray());
            for (Map<String, Object> po : poRows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", FinanceHelpers.str(po.get("id")));
                item.put("periodId", FinanceHelpers.str(po.get("settlement_period_id")));
                item.put("storeId", FinanceHelpers.str(po.get("store_id")));
                item.put("storeName", FinanceHelpers.str(po.get("store_name")));
                item.put("amountVnd", FinanceHelpers.asLong(po.get("amount_vnd")));
                item.put("payoutMethod", FinanceHelpers.str(po.get("payout_method")));
                item.put("referenceCode", FinanceHelpers.str(po.get("reference_code")));
                item.put("proofNote", FinanceHelpers.str(po.get("proof_note")));
                item.put("status", FinanceHelpers.upper(po.get("status")));
                item.put("reversalOfPayoutId", FinanceHelpers.nullableStr(po.get("reversal_of_payout_id")));
                item.put("paidAt", FinanceHelpers.fmtObjDt(po.get("paid_at")));
                payouts.add(item);
            }
        }

        List<Map<String, Object>> storeBalances = new ArrayList<>();
        List<Map<String, Object>> inquiries = new ArrayList<>();
        if (isAdmin) {
            List<Map<String, Object>> sbRows = jdbc.queryForList("""
                    SELECT s.id AS store_id, s.name AS store_name,
                           COALESCE(SUM(msp.items_gross_vnd), 0) AS items_gross,
                           COALESCE(SUM(msp.commission_vnd), 0) AS comm_vnd,
                           COALESCE(SUM(msp.net_payable_vnd), 0) AS earned_net,
                           COALESCE(SUM(msp.paid_amount_vnd), 0) AS paid_net,
                           COALESCE(SUM(msp.remaining_payable_vnd), 0) AS unpaid_net
                    FROM stores s
                    LEFT JOIN merchant_settlement_periods msp ON msp.store_id = s.id
                    WHERE s.deleted_at IS NULL
                    GROUP BY s.id, s.name
                    ORDER BY unpaid_net DESC, s.id ASC
                    """);
            for (Map<String, Object> sb : sbRows) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("storeId", FinanceHelpers.str(sb.get("store_id")));
                row.put("storeName", FinanceHelpers.str(sb.get("store_name")));
                row.put("itemsGrossVnd", FinanceHelpers.asLong(sb.get("items_gross")));
                row.put("commissionVnd", FinanceHelpers.asLong(sb.get("comm_vnd")));
                row.put("totalEarnedNetVnd", FinanceHelpers.asLong(sb.get("earned_net")));
                row.put("totalPaidNetVnd", FinanceHelpers.asLong(sb.get("paid_net")));
                row.put("unpaidBalanceVnd", FinanceHelpers.asLong(sb.get("unpaid_net")));
                storeBalances.add(row);
            }

            List<Map<String, Object>> iqRows = jdbc.queryForList("""
                    SELECT msi.*, s.name AS store_name, u.name AS creator_name
                    FROM merchant_settlement_inquiries msi
                    JOIN stores s ON s.id = msi.store_id
                    LEFT JOIN users u ON u.id = msi.created_by_user_id
                    ORDER BY msi.created_at DESC LIMIT 50
                    """);
            for (Map<String, Object> iq : iqRows) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", FinanceHelpers.str(iq.get("id")));
                row.put("storeId", FinanceHelpers.str(iq.get("store_id")));
                row.put("storeName", FinanceHelpers.str(iq.get("store_name")));
                row.put("settlementPeriodId", FinanceHelpers.nullableStr(iq.get("settlement_period_id")));
                row.put("subject", FinanceHelpers.str(iq.get("subject")));
                row.put("message", FinanceHelpers.str(iq.get("message")));
                row.put("status", FinanceHelpers.upper(iq.get("status")));
                row.put("adminReply", FinanceHelpers.nullableStr(iq.get("admin_reply")));
                row.put("createdByName", FinanceHelpers.str(iq.get("creator_name")));
                row.put("createdAt", FinanceHelpers.fmtObjDt(iq.get("created_at")));
                inquiries.add(row);
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("itemsGrossVnd", FinanceHelpers.asLong(sumRow.get("items_gross")));
        summary.put("merchantDiscountVnd", FinanceHelpers.asLong(sumRow.get("merch_disc")));
        summary.put("commissionVnd", FinanceHelpers.asLong(sumRow.get("comm_vnd")));
        summary.put("refundDeductionVnd", FinanceHelpers.asLong(sumRow.get("refund_ded")));
        summary.put("adjustmentVnd", FinanceHelpers.asLong(sumRow.get("adj_vnd")));
        summary.put("totalNetPayableVnd", FinanceHelpers.asLong(sumRow.get("net_payable")));
        summary.put("totalPaidVnd", FinanceHelpers.asLong(sumRow.get("paid_vnd")));
        summary.put("totalRemainingPayableVnd", FinanceHelpers.asLong(sumRow.get("rem_vnd")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("storeBalances", storeBalances);
        out.put("periods", periods);
        out.put("payouts", payouts);
        out.put("inquiries", inquiries);
        out.put("pagination", Map.of("limit", safeLimit, "offset", safeOffset));
        return out;
    }

    public Map<String, Object> getStoreFinanceOverview(FirebasePrincipal p, long storeId, String from, String to) {
        capabilityService.requireCapability(p, storeId, "canViewFinance",
                "STORE_FORBIDDEN", "Bạn không có quyền xem dữ liệu tài chính của cửa hàng này.");

        FinancialEngineService.EffectivePolicy activePolicy = financialEngine.resolveEffectivePolicy(storeId, FinanceHelpers.nowVn());
        Map<String, Object> settlementBundle = listSettlements(p, storeId, null, 30, 0, storeId);

        LocalDate fromDate = parseDateOnly(from);
        LocalDate toDate = parseDateOnly(to);
        LocalDate today = LocalDate.now(FinanceHelpers.VN_ZONE);

        Map<String, Object> todaySummary = computeStoreWindowSummary(storeId, today, today);
        Map<String, Object> periodSummary = computeStoreWindowSummary(storeId, fromDate, toDate);

        List<String> eWhere = new ArrayList<>();
        List<Object> eParams = new ArrayList<>();
        eWhere.add("mle.store_id = ?");
        eParams.add(storeId);
        if (fromDate != null) {
            eWhere.add("mle.effective_at >= ?");
            eParams.add(Timestamp.valueOf(fromDate.atStartOfDay()));
        }
        if (toDate != null) {
            eWhere.add("mle.effective_at <= ?");
            eParams.add(Timestamp.valueOf(toDate.atTime(23, 59, 59)));
        }

        List<Map<String, Object>> entryRows = jdbc.queryForList("""
                SELECT mle.*, o.code AS order_code
                FROM merchant_ledger_entries mle
                LEFT JOIN orders o ON o.id = mle.order_id
                WHERE \s""" + String.join(" AND ", eWhere) + """
                 ORDER BY mle.effective_at DESC, mle.id DESC
                LIMIT 80
                """, eParams.toArray());
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map<String, Object> e : entryRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(e.get("id")));
            item.put("orderId", FinanceHelpers.nullableStr(e.get("order_id")));
            item.put("orderCode", FinanceHelpers.nullableStr(e.get("order_code")));
            item.put("entryType", FinanceHelpers.upper(e.get("entry_type")));
            item.put("itemsGrossVnd", FinanceHelpers.asLong(e.get("items_gross_vnd")));
            item.put("merchantDiscountVnd", FinanceHelpers.asLong(e.get("merchant_discount_vnd")));
            item.put("commissionVnd", FinanceHelpers.asLong(e.get("commission_vnd")));
            item.put("payableDeltaVnd", FinanceHelpers.asLong(e.get("payable_delta_vnd")));
            item.put("description", FinanceHelpers.str(e.get("description")));
            item.put("effectiveAt", FinanceHelpers.fmtObjDt(e.get("effective_at")));
            entries.add(item);
        }

        List<Map<String, Object>> iqRows = jdbc.queryForList(
                "SELECT * FROM merchant_settlement_inquiries WHERE store_id = ? ORDER BY created_at DESC LIMIT 20",
                storeId);
        List<Map<String, Object>> inquiries = new ArrayList<>();
        for (Map<String, Object> iq : iqRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(iq.get("id")));
            item.put("periodId", FinanceHelpers.nullableStr(iq.get("settlement_period_id")));
            item.put("orderId", FinanceHelpers.nullableStr(iq.get("order_id")));
            item.put("subject", FinanceHelpers.str(iq.get("subject")));
            item.put("message", FinanceHelpers.str(iq.get("message")));
            item.put("status", FinanceHelpers.upper(iq.get("status")));
            item.put("adminReply", FinanceHelpers.nullableStr(iq.get("admin_reply")));
            item.put("createdAt", FinanceHelpers.fmtObjDt(iq.get("created_at")));
            inquiries.add(item);
        }

        Integer pendAgr = jdbc.queryForObject(
                "SELECT COUNT(*) FROM store_commission_agreements WHERE store_id = ? AND status = 'pending_confirmation'",
                Integer.class, storeId);

        Map<String, Object> activePolicyMap = new LinkedHashMap<>();
        activePolicyMap.put("policyCode", activePolicy.feePolicyCode());
        activePolicyMap.put("storeAgreementCode", activePolicy.storeAgreementCode());
        activePolicyMap.put("commissionRateBps", activePolicy.commissionRateBps());
        activePolicyMap.put("commissionRatePercent", Math.round(activePolicy.commissionRateBps()) / 100.0);
        activePolicyMap.put("customerServiceFeeVnd", activePolicy.customerServiceFeeVnd());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("storeId", Long.toString(storeId));
        out.put("activePolicy", activePolicyMap);
        out.put("summary", settlementBundle.get("summary"));
        out.put("todaySummary", todaySummary);
        out.put("periodSummary", periodSummary);
        out.put("pendingAgreementsCount", pendAgr != null ? pendAgr : 0);
        out.put("legacyUnallocatedOrdersCount", periodSummary.get("legacyUnallocatedOrdersCount"));
        out.put("legacyUnallocatedSubtotalVnd", periodSummary.get("legacyUnallocatedSubtotalVnd"));
        out.put("periods", settlementBundle.get("periods"));
        out.put("payouts", settlementBundle.get("payouts"));
        out.put("recentEntries", entries);
        out.put("inquiries", inquiries);
        return out;
    }

    @Transactional
    public Map<String, Object> createSettlementInquiry(FirebasePrincipal p, long storeId, Map<String, Object> input) {
        capabilityService.requireCapability(p, storeId, "canViewFinance",
                "STORE_FORBIDDEN", "Bạn không có quyền gửi yêu cầu đối chiếu công nợ.");
        String subject = input != null && input.get("subject") != null ? String.valueOf(input.get("subject")).trim() : "";
        String message = input != null && input.get("message") != null ? String.valueOf(input.get("message")).trim() : "";
        if (subject.length() > 200) subject = subject.substring(0, 200);
        if (message.length() > 2000) message = message.substring(0, 2000);
        if (subject.length() < 3 || message.length() < 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập tiêu đề và nội dung cần kiểm tra chênh lệch đối soát.", "INVALID_INQUIRY");
        }
        Long periodId = (input.get("periodId") != null && !String.valueOf(input.get("periodId")).isBlank())
                ? FinanceHelpers.asLong(input.get("periodId")) : null;
        Long orderId = (input.get("orderId") != null && !String.valueOf(input.get("orderId")).isBlank())
                ? FinanceHelpers.asLong(input.get("orderId")) : null;
        String idemKey = (input.get("idempotencyKey") != null && !String.valueOf(input.get("idempotencyKey")).isBlank())
                ? String.valueOf(input.get("idempotencyKey")).trim() : null;
        if (idemKey != null && idemKey.length() > 120) idemKey = idemKey.substring(0, 120);

        if (idemKey != null) {
            List<Long> ex = jdbc.query(
                    "SELECT id FROM merchant_settlement_inquiries WHERE store_id = ? AND idempotency_key = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), storeId, idemKey);
            if (!ex.isEmpty()) {
                return Map.of("ok", true, "id", Long.toString(ex.getFirst()), "idempotentReplay", true);
            }
        }

        Timestamp nowTs = Timestamp.valueOf(FinanceHelpers.nowVn());
        final String finalSub = subject;
        final String finalMsg = message;
        final String finalIdem = idemKey;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO merchant_settlement_inquiries
                     (store_id, settlement_period_id, order_id, created_by_user_id, idempotency_key, subject, message, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'open', ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, storeId);
            if (periodId == null) ps.setNull(2, Types.BIGINT); else ps.setLong(2, periodId);
            if (orderId == null) ps.setNull(3, Types.BIGINT); else ps.setLong(3, orderId);
            ps.setLong(4, p.userId());
            if (finalIdem == null) ps.setNull(5, Types.VARCHAR); else ps.setString(5, finalIdem);
            ps.setString(6, finalSub);
            ps.setString(7, finalMsg);
            ps.setTimestamp(8, nowTs);
            ps.setTimestamp(9, nowTs);
            return ps;
        }, kh);
        return Map.of("ok", true, "id", Long.toString(kh.getKey().longValue()), "idempotentReplay", false);
    }

    private Map<String, Object> computeStoreWindowSummary(long storeId, LocalDate fromDate, LocalDate toDate) {
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        where.add("store_id = ?");
        params.add(storeId);
        if (fromDate != null) {
            where.add("effective_at >= ?");
            params.add(Timestamp.valueOf(fromDate.atStartOfDay()));
        }
        if (toDate != null) {
            where.add("effective_at <= ?");
            params.add(Timestamp.valueOf(toDate.atTime(23, 59, 59)));
        }
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT
                    COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN items_gross_vnd ELSE 0 END), 0) AS items_gross,
                    COALESCE(SUM(CASE WHEN entry_type = 'order_receivable' THEN merchant_discount_vnd ELSE 0 END), 0) AS merch_disc,
                    COALESCE(SUM(commission_vnd), 0) AS comm_vnd,
                    COALESCE(SUM(CASE WHEN entry_type = 'refund_chargeback' THEN ABS(payable_delta_vnd) ELSE 0 END), 0) AS refund_ded,
                    COALESCE(SUM(CASE WHEN entry_type IN ('manual_adjustment', 'reversal') THEN payable_delta_vnd ELSE 0 END), 0) AS adj_vnd,
                    COALESCE(SUM(payable_delta_vnd), 0) AS net_payable,
                    COUNT(DISTINCT CASE WHEN entry_type = 'order_receivable' THEN order_id END) AS completed_cnt
                FROM merchant_ledger_entries
                WHERE \s""" + String.join(" AND ", where), params.toArray());

        List<String> lw = new ArrayList<>();
        List<Object> lp = new ArrayList<>();
        lw.add("o.store_id = ? AND o.status = 'completed' AND ofs.id IS NULL");
        lp.add(storeId);
        if (fromDate != null) {
            lw.add("COALESCE(o.delivered_at, o.updated_at, o.placed_at) >= ?");
            lp.add(Timestamp.valueOf(fromDate.atStartOfDay()));
        }
        if (toDate != null) {
            lw.add("COALESCE(o.delivered_at, o.updated_at, o.placed_at) <= ?");
            lp.add(Timestamp.valueOf(toDate.atTime(23, 59, 59)));
        }
        Map<String, Object> lg = jdbc.queryForMap("""
                SELECT COUNT(*) AS cnt, COALESCE(SUM(o.subtotal), 0) AS gmv
                FROM orders o
                LEFT JOIN order_financial_snapshots ofs ON ofs.order_id = o.id
                WHERE \s""" + String.join(" AND ", lw), lp.toArray());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", fromDate != null ? fromDate.toString() : null);
        out.put("to", toDate != null ? toDate.toString() : null);
        out.put("itemsGrossVnd", FinanceHelpers.asLong(row.get("items_gross")));
        out.put("merchantDiscountVnd", FinanceHelpers.asLong(row.get("merch_disc")));
        out.put("commissionVnd", FinanceHelpers.asLong(row.get("comm_vnd")));
        out.put("refundDeductionVnd", FinanceHelpers.asLong(row.get("refund_ded")));
        out.put("adjustmentVnd", FinanceHelpers.asLong(row.get("adj_vnd")));
        out.put("netPayableVnd", FinanceHelpers.asLong(row.get("net_payable")));
        out.put("completedOrdersCount", FinanceHelpers.asInt(row.get("completed_cnt")));
        out.put("legacyUnallocatedOrdersCount", FinanceHelpers.asInt(lg.get("cnt")));
        out.put("legacyUnallocatedSubtotalVnd", FinanceHelpers.asLong(lg.get("gmv")));
        return out;
    }

    private long insertPayoutRow(
            long storeId, long periodId, String idemKey, String payloadHash, Long reversalOfId,
            long amountVnd, String payoutMethod, String reference, String proofNote,
            String status, Timestamp nowTs, long actorId) {
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO merchant_payouts
                     (store_id, settlement_period_id, idempotency_key, payload_hash, reversal_of_payout_id,
                      amount_vnd, payout_method, reference_code, proof_note, status, paid_at, recorded_by_user_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, storeId);
            ps.setLong(2, periodId);
            ps.setString(3, idemKey);
            ps.setString(4, payloadHash);
            if (reversalOfId == null) ps.setNull(5, Types.BIGINT); else ps.setLong(5, reversalOfId);
            ps.setLong(6, amountVnd);
            ps.setString(7, payoutMethod);
            ps.setString(8, reference);
            ps.setString(9, proofNote);
            ps.setString(10, status);
            ps.setTimestamp(11, nowTs);
            ps.setLong(12, actorId);
            ps.setTimestamp(13, nowTs);
            ps.setTimestamp(14, nowTs);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    private static Map<String, Object> buildPayoutReplayResponse(Map<String, Object> period, long payoutId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("idempotentReplay", true);
        out.put("payoutId", Long.toString(payoutId));
        out.put("periodStatus", FinanceHelpers.upper(period.get("status")));
        out.put("paidAmountVnd", FinanceHelpers.asLong(period.get("paid_amount_vnd")));
        out.put("remainingPayableVnd", FinanceHelpers.asLong(period.get("remaining_payable_vnd")));
        return out;
    }

    private static LocalDate parseDateOnly(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim();
        if (clean.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            return LocalDate.parse(clean);
        }
        return null;
    }
}
