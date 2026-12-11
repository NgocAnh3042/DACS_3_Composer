package com.example.backend.finance;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import java.math.BigDecimal;
import java.math.RoundingMode;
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
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service sổ công nợ, thu hộ COD và đối soát shipper (port ShipperLedgerService.php). */
@Service
public class DriverLedgerService {
    private static final DateTimeFormatter FALLBACK_SUFFIX = DateTimeFormatter.ofPattern("ddHHmm");

    private final JdbcTemplate jdbc;
    private final FinancialEngineService financialEngine;

    public DriverLedgerService(JdbcTemplate jdbc, FinancialEngineService financialEngine) {
        this.jdbc = jdbc;
        this.financialEngine = financialEngine;
    }

    public Map<String, Object> getDriverLedgerReport(FirebasePrincipal p, Long targetDriverId) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        boolean isAdmin = "admin".equals(p.databaseRole());
        if (!isAdmin && !"driver".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ tài khoản shipper hoặc quản trị viên được xem sổ đối soát giao hàng.", "FORBIDDEN");
        }

        long driverId;
        if (!isAdmin) {
            List<Long> drvIds = jdbc.query("SELECT id FROM drivers WHERE user_id = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), p.userId());
            if (drvIds.isEmpty()) {
                return emptyReport();
            }
            driverId = drvIds.getFirst();
        } else {
            driverId = targetDriverId != null ? targetDriverId : 0L;
        }

        String whereClause = driverId > 0 ? "WHERE le.driver_id = ?" : "";
        Object[] args = driverId > 0 ? new Object[]{driverId} : new Object[]{};

        Map<String, Object> sumRow = jdbc.queryForMap("""
                SELECT
                    COUNT(CASE WHEN le.entry_type = 'delivery_earning' THEN 1 END) AS trips,
                    COALESCE(SUM(le.shipping_fee_paid_by_customer), 0) AS gross_fee,
                    COALESCE(SUM(le.driver_earning_amount), 0) AS earn,
                    COALESCE(SUM(CASE WHEN le.entry_type = 'cod_collected' THEN le.cod_collected_amount ELSE 0 END), 0) AS cod_col,
                    COALESCE(SUM(CASE WHEN le.entry_type = 'cod_remittance' THEN ABS(le.driver_payable_delta) ELSE 0 END), 0) AS cod_remit,
                    COALESCE(SUM(le.driver_payable_delta), 0) AS drv_payable,
                    COALESCE(SUM(le.platform_payable_delta), 0) AS plat_payable,
                    COALESCE(SUM(CASE WHEN le.entry_type = 'adjustment' THEN le.platform_payable_delta - le.driver_payable_delta ELSE 0 END), 0) AS adj
                FROM driver_ledger_entries le
                """ + whereClause, args);

        double drvPayable = Math.max(0.0, round2(FinanceHelpers.asDouble(sumRow.get("drv_payable"))));
        double platPayable = Math.max(0.0, round2(FinanceHelpers.asDouble(sumRow.get("plat_payable"))));

        List<Map<String, Object>> entryRows = jdbc.queryForList("""
                SELECT le.*, o.code AS order_code
                FROM driver_ledger_entries le
                LEFT JOIN orders o ON o.id = le.order_id
                """ + whereClause + " ORDER BY le.created_at DESC, le.id DESC LIMIT 100", args);

        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map<String, Object> r : entryRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(r.get("id")));
            item.put("driverId", FinanceHelpers.str(r.get("driver_id")));
            item.put("orderId", FinanceHelpers.nullableStr(r.get("order_id")));
            item.put("orderCode", FinanceHelpers.nullableStr(r.get("order_code")));
            item.put("entryType", FinanceHelpers.upper(r.get("entry_type")));
            item.put("shippingFeeCustomerPaid", FinanceHelpers.asDouble(r.get("shipping_fee_paid_by_customer")));
            item.put("driverEarningAmount", FinanceHelpers.asDouble(r.get("driver_earning_amount")));
            item.put("codCollectedAmount", FinanceHelpers.asDouble(r.get("cod_collected_amount")));
            item.put("driverPayableDelta", FinanceHelpers.asDouble(r.get("driver_payable_delta")));
            item.put("platformPayableDelta", FinanceHelpers.asDouble(r.get("platform_payable_delta")));
            item.put("description", FinanceHelpers.str(r.get("description")));
            item.put("referenceCode", FinanceHelpers.nullableStr(r.get("reference_code")));
            item.put("createdAt", FinanceHelpers.fmtObjDt(r.get("created_at")));
            entries.add(item);
        }

        String pWhere = driverId > 0 ? "WHERE sp.driver_id = ?" : "";
        List<Map<String, Object>> periodRows = jdbc.queryForList("""
                SELECT sp.*, u.name AS driver_name
                FROM settlement_periods sp
                JOIN drivers d ON d.id = sp.driver_id
                JOIN users u ON u.id = d.user_id
                """ + pWhere + " ORDER BY sp.created_at DESC, sp.id DESC LIMIT 50", args);

        List<Map<String, Object>> periods = new ArrayList<>();
        for (Map<String, Object> sp : periodRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(sp.get("id")));
            item.put("driverId", FinanceHelpers.str(sp.get("driver_id")));
            item.put("driverName", FinanceHelpers.str(sp.get("driver_name")));
            item.put("periodCode", FinanceHelpers.str(sp.get("period_code")));
            item.put("periodStart", FinanceHelpers.fmtObjDt(sp.get("period_start")));
            item.put("periodEnd", FinanceHelpers.fmtObjDt(sp.get("period_end")));
            item.put("grossShippingFee", FinanceHelpers.asDouble(sp.get("gross_shipping_fee")));
            item.put("driverEarning", FinanceHelpers.asDouble(sp.get("driver_earning")));
            item.put("codCollected", FinanceHelpers.asDouble(sp.get("cod_collected")));
            item.put("codRemitted", FinanceHelpers.asDouble(sp.get("cod_remitted")));
            item.put("platformPayable", FinanceHelpers.asDouble(sp.get("platform_payable")));
            item.put("driverPayable", FinanceHelpers.asDouble(sp.get("driver_payable")));
            item.put("adjustmentAmount", FinanceHelpers.asDouble(sp.get("adjustment_amount")));
            item.put("status", FinanceHelpers.upper(sp.get("status")));
            item.put("settlementReference", FinanceHelpers.nullableStr(sp.get("settlement_reference")));
            item.put("note", FinanceHelpers.nullableStr(sp.get("note")));
            item.put("settledAt", FinanceHelpers.fmtObjDt(sp.get("settled_at")));
            periods.add(item);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("completedTrips", FinanceHelpers.asInt(sumRow.get("trips")));
        summary.put("shippingFeeCustomerPaid", round2(FinanceHelpers.asDouble(sumRow.get("gross_fee"))));
        summary.put("driverEarning", round2(FinanceHelpers.asDouble(sumRow.get("earn"))));
        summary.put("codCollected", round2(FinanceHelpers.asDouble(sumRow.get("cod_col"))));
        summary.put("codRemitted", round2(FinanceHelpers.asDouble(sumRow.get("cod_remit"))));
        summary.put("driverPayableToPlatform", drvPayable);
        summary.put("platformPayableToDriver", platPayable);
        summary.put("adjustments", round2(FinanceHelpers.asDouble(sumRow.get("adj"))));
        summary.put("netBalance", round2(platPayable - drvPayable));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("entries", entries);
        out.put("settlementPeriods", periods);
        return out;
    }

    @Transactional
    public Map<String, Object> recordAdminReconciliation(
            FirebasePrincipal p,
            Map<String, Object> input,
            String headerIdemKey) {
        if (p == null || !"admin".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ quản trị viên được phép ghi nhận đối soát hoặc điều chỉnh công nợ shipper.", "ADMIN_REQUIRED");
        }
        long driverId = input != null && input.get("driverId") != null ? FinanceHelpers.asLong(input.get("driverId")) : 0L;
        String rawType = input != null && input.get("entryType") != null
                ? String.valueOf(input.get("entryType")).trim().toLowerCase(Locale.ROOT)
                : (input != null && input.get("action") != null
                        ? String.valueOf(input.get("action")).trim().toLowerCase(Locale.ROOT) : "");
        String entryType = switch (rawType) {
            case "remit_cod", "cod_remittance" -> "cod_remittance";
            case "payout_driver", "platform_payout" -> "platform_payout";
            case "incentive", "adjustment" -> "adjustment";
            case "reversal", "reverse" -> "reversal";
            default -> rawType;
        };

        long amountVnd = 0L;
        if (input != null && input.get("amountVnd") != null) amountVnd = FinanceHelpers.asLong(input.get("amountVnd"));
        else if (input != null && input.get("amount") != null) amountVnd = FinanceHelpers.asLong(input.get("amount"));
        String reference = input != null && input.get("referenceCode") != null
                ? String.valueOf(input.get("referenceCode")).trim() : "";
        if (reference.length() > 160) reference = reference.substring(0, 160);
        String description = input != null && input.get("description") != null
                ? String.valueOf(input.get("description")).trim()
                : (input != null && input.get("note") != null ? String.valueOf(input.get("note")).trim() : "");
        if (description.length() > 500) description = description.substring(0, 500);
        String direction = input != null && input.get("direction") != null
                ? String.valueOf(input.get("direction")).trim().toLowerCase(Locale.ROOT) : "credit_driver";
        boolean allowOverpay = input != null && FinanceHelpers.asBool(input.get("allowOverpaymentCredit"));
        Long reversalOfId = (input != null && input.get("reversalOfEntryId") != null)
                ? FinanceHelpers.asLong(input.get("reversalOfEntryId")) : null;

        String idemKey = input != null && input.get("idempotencyKey") != null
                ? String.valueOf(input.get("idempotencyKey")).trim() : "";
        if (idemKey.isEmpty() && headerIdemKey != null) idemKey = headerIdemKey.trim();
        if (idemKey.isEmpty() || idemKey.length() > 120) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Bút toán đối soát shipper bắt buộc có khóa idempotencyKey hợp lệ.", "IDEMPOTENCY_KEY_REQUIRED");
        }
        if (driverId <= 0 || description.length() < 4) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng cung cấp driverId và mô tả đối soát (tối thiểu 4 ký tự).", "INVALID_RECONCILIATION");
        }
        if (!Set.of("cod_remittance", "platform_payout", "adjustment", "reversal").contains(entryType)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Loại bút toán chỉ nhận cod_remittance, platform_payout, adjustment hoặc reversal.",
                    "INVALID_ENTRY_TYPE");
        }
        if (!"reversal".equals(entryType) && amountVnd <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Số tiền bút toán đối soát phải là số nguyên dương (VND).", "INVALID_AMOUNT");
        }
        if (("cod_remittance".equals(entryType) || "platform_payout".equals(entryType)) && reference.length() < 3) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Bút toán nộp COD hoặc chi trả thu nhập cần có mã tham chiếu giao dịch.", "REFERENCE_REQUIRED");
        }

        String payloadHash = FinanceHelpers.sha256Hex(
                driverId + "|" + entryType + "|" + amountVnd + "|" + direction + "|" + (reversalOfId == null ? "" : reversalOfId) + "|" + reference);

        // Lock driver row FIRST before re-checking idempotency_key
        List<Long> drvLock = jdbc.query("SELECT id FROM drivers WHERE id = ? FOR UPDATE",
                (rs, n) -> rs.getLong(1), driverId);
        if (drvLock.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ tài xế.", "DRIVER_NOT_FOUND");
        }

        List<Map<String, Object>> existingList = jdbc.queryForList(
                "SELECT * FROM driver_ledger_entries WHERE idempotency_key = ? LIMIT 1", idemKey);
        if (!existingList.isEmpty()) {
            Map<String, Object> ex = existingList.getFirst();
            if (!payloadHash.equals(FinanceHelpers.str(ex.get("payload_hash")))) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Khóa idempotencyKey đã được gắn với một bút toán đối soát shipper khác.",
                        "IDEMPOTENCY_PAYLOAD_MISMATCH");
            }
            return Map.of("ok", true, "id", FinanceHelpers.str(ex.get("id")), "idempotentReplay", true);
        }

        Map<String, Object> bal = jdbc.queryForMap("""
                SELECT COALESCE(SUM(driver_payable_delta), 0) AS drv_payable,
                       COALESCE(SUM(platform_payable_delta), 0) AS plat_payable
                FROM driver_ledger_entries
                WHERE driver_id = ?
                """, driverId);
        long curDrvPayableVnd = FinanceHelpers.asLong(bal.get("drv_payable"));
        long curPlatPayableVnd = FinanceHelpers.asLong(bal.get("plat_payable"));

        double drvDelta = 0.0;
        double platDelta = 0.0;
        Map<String, Object> origRow = null;

        if ("reversal".equals(entryType)) {
            if (reversalOfId == null || reversalOfId <= 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Vui lòng cung cấp reversalOfEntryId của bút toán gốc cần đảo.", "MISSING_REVERSAL_TARGET");
            }
            List<Map<String, Object>> origRows = jdbc.queryForList(
                    "SELECT * FROM driver_ledger_entries WHERE id = ? AND driver_id = ? FOR UPDATE",
                    reversalOfId, driverId);
            if (origRows.isEmpty() || Set.of("delivery_earning", "cod_collected", "reversal")
                    .contains(FinanceHelpers.str(origRows.getFirst().get("entry_type")))) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Chỉ được phép đảo các bút toán thủ công (cod_remittance, platform_payout, adjustment) chưa bị đảo.",
                        "INVALID_REVERSAL_TARGET");
            }
            origRow = origRows.getFirst();
            List<Long> dupRev = jdbc.query(
                    "SELECT id FROM driver_ledger_entries WHERE reversal_of_entry_id = ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), reversalOfId);
            if (!dupRev.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Bút toán đối soát này đã được đảo trước đó.", "ENTRY_ALREADY_REVERSED");
            }
            drvDelta = -FinanceHelpers.asDouble(origRow.get("driver_payable_delta"));
            platDelta = -FinanceHelpers.asDouble(origRow.get("platform_payable_delta"));
        } else if ("cod_remittance".equals(entryType)) {
            if (!allowOverpay && amountVnd > Math.max(0L, curDrvPayableVnd)) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Số tiền nộp COD (" + FinanceHelpers.formatVnd(amountVnd) + ") vượt quá công nợ COD hiện tại của shipper ("
                                + FinanceHelpers.formatVnd(Math.max(0L, curDrvPayableVnd)) + ").",
                        "OVERPAYMENT_BLOCKED");
            }
            drvDelta = -((double) amountVnd);
        } else if ("platform_payout".equals(entryType)) {
            if (!allowOverpay && amountVnd > Math.max(0L, curPlatPayableVnd)) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Số tiền chi trả (" + FinanceHelpers.formatVnd(amountVnd) + ") vượt quá số dư thu nhập chưa thanh toán của shipper ("
                                + FinanceHelpers.formatVnd(Math.max(0L, curPlatPayableVnd)) + ").",
                        "OVERPAYMENT_BLOCKED");
            }
            platDelta = -((double) amountVnd);
        } else {
            if ("debit_driver".equals(direction)) {
                drvDelta = amountVnd;
            } else {
                platDelta = amountVnd;
            }
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        long periodId = getOrCreateOpenSettlementPeriod(driverId, now);

        long entryId;
        try {
            final double fDrvDelta = drvDelta;
            final double fPlatDelta = platDelta;
            final String fIdem = idemKey;
            final String fDesc = description;
            final String fRef = reference.isEmpty() ? null : reference;
            GeneratedKeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                var ps = con.prepareStatement("""
                        INSERT INTO driver_ledger_entries
                         (driver_id, order_id, settlement_period_id, idempotency_key, payload_hash, reversal_of_entry_id,
                          entry_type, shipping_fee_paid_by_customer, driver_earning_amount, cod_collected_amount,
                          driver_payable_delta, platform_payable_delta, description, reference_code, created_by_user_id, created_at)
                        VALUES (?, NULL, ?, ?, ?, ?, ?, 0, 0, 0, ?, ?, ?, ?, ?, ?)
                        """, new String[]{"id"});
                ps.setLong(1, driverId);
                ps.setLong(2, periodId);
                ps.setString(3, fIdem);
                ps.setString(4, payloadHash);
                if (reversalOfId == null) ps.setNull(5, Types.BIGINT); else ps.setLong(5, reversalOfId);
                ps.setString(6, entryType);
                ps.setBigDecimal(7, BigDecimal.valueOf(fDrvDelta).setScale(2, RoundingMode.HALF_UP));
                ps.setBigDecimal(8, BigDecimal.valueOf(fPlatDelta).setScale(2, RoundingMode.HALF_UP));
                ps.setString(9, fDesc);
                if (fRef == null) ps.setNull(10, Types.VARCHAR); else ps.setString(10, fRef);
                ps.setLong(11, p.userId());
                ps.setTimestamp(12, nowTs);
                return ps;
            }, kh);
            entryId = kh.getKey().longValue();
        } catch (DuplicateKeyException dup) {
            Map<String, Object> race = jdbc.queryForList(
                    "SELECT * FROM driver_ledger_entries WHERE idempotency_key = ? LIMIT 1", idemKey).getFirst();
            if (!payloadHash.equals(FinanceHelpers.str(race.get("payload_hash")))) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Xung đột idempotencyKey đối soát shipper với nội dung khác.", "IDEMPOTENCY_PAYLOAD_MISMATCH");
            }
            return Map.of("ok", true, "id", FinanceHelpers.str(race.get("id")), "idempotentReplay", true);
        }

        recomputeSettlementPeriod(periodId, nowTs);

        String safeRef = reference.isEmpty() ? null : reference;
        if ("cod_remittance".equals(entryType)) {
            financialEngine.insertPlatformEntryOnce(
                    "driver_ledger:" + entryId + ":cod_remit_in",
                    "drv_" + idemKey, payloadHash, null, null, driverId, null, null,
                    "cash_collected_cod_remit", "credit", amountVnd,
                    0L, 0L, amountVnd, 0L, now, safeRef,
                    "Thực thu tiền COD từ shipper #" + driverId + ": " + description, p.userId());
        } else if ("platform_payout".equals(entryType)) {
            financialEngine.insertPlatformEntryOnce(
                    "driver_ledger:" + entryId + ":driver_payout_out",
                    "drv_" + idemKey, payloadHash, null, null, driverId, null, null,
                    "cash_paid_driver", "debit", amountVnd,
                    0L, 0L, 0L, amountVnd, now, safeRef,
                    "Chi trả thu nhập thực tế cho shipper #" + driverId + ": " + description, p.userId());
        } else if ("adjustment".equals(entryType) && platDelta > 0) {
            financialEngine.insertPlatformEntryOnce(
                    "driver_ledger:" + entryId + ":driver_incentive",
                    "drv_" + idemKey, payloadHash, null, null, driverId, null, null,
                    "driver_incentive_cost", "debit", amountVnd,
                    0L, amountVnd, 0L, 0L, now, safeRef,
                    "Thưởng/hỗ trợ shipper #" + driverId + ": " + description, p.userId());
        } else if ("reversal".equals(entryType) && origRow != null) {
            String origType = FinanceHelpers.str(origRow.get("entry_type"));
            long origAmtVnd = Math.round(Math.max(
                    Math.abs(FinanceHelpers.asDouble(origRow.get("driver_payable_delta"))),
                    Math.abs(FinanceHelpers.asDouble(origRow.get("platform_payable_delta")))));
            if ("cod_remittance".equals(origType)) {
                financialEngine.insertPlatformEntryOnce(
                        "driver_ledger:" + entryId + ":cod_remit_reversal",
                        null, null, null, null, driverId, null, null,
                        "cash_collected_cod_remit", "debit", origAmtVnd,
                        0L, 0L, -origAmtVnd, 0L, now, safeRef,
                        "Đảo bút toán nộp COD #" + reversalOfId + ": " + description, p.userId());
            } else if ("platform_payout".equals(origType)) {
                financialEngine.insertPlatformEntryOnce(
                        "driver_ledger:" + entryId + ":driver_payout_reversal",
                        null, null, null, null, driverId, null, null,
                        "cash_paid_driver", "credit", origAmtVnd,
                        0L, 0L, 0L, -origAmtVnd, now, safeRef,
                        "Đảo bút toán chi trả shipper #" + reversalOfId + ": " + description, p.userId());
            } else if ("adjustment".equals(origType) && FinanceHelpers.asDouble(origRow.get("platform_payable_delta")) > 0) {
                financialEngine.insertPlatformEntryOnce(
                        "driver_ledger:" + entryId + ":driver_incentive_reversal",
                        null, null, null, null, driverId, null, null,
                        "driver_incentive_cost", "credit", origAmtVnd,
                        0L, -origAmtVnd, 0L, 0L, now, safeRef,
                        "Đảo bút toán thưởng/hỗ trợ shipper #" + reversalOfId + ": " + description, p.userId());
            }
        }

        financialEngine.writeAuditLog(
                p.userId(), "admin", "driver_reconciliation_" + entryType,
                "driver_ledger_entry", Long.toString(entryId), null, null, description,
                Map.of("driverPayableBeforeVnd", curDrvPayableVnd, "platformPayableBeforeVnd", curPlatPayableVnd),
                Map.of("driverPayableDelta", drvDelta, "platformPayableDelta", platDelta, "referenceCode", reference),
                now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("id", Long.toString(entryId));
        out.put("idempotentReplay", false);
        out.put("driverPayableAfterVnd", Math.max(0L, curDrvPayableVnd + Math.round(drvDelta)));
        out.put("platformPayableAfterVnd", Math.max(0L, curPlatPayableVnd + Math.round(platDelta)));
        return out;
    }

    private long getOrCreateOpenSettlementPeriod(long driverId, LocalDateTime now) {
        LocalDate date = now.toLocalDate();
        String code = FinanceHelpers.isoWeekPeriodCode(date);
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id, status FROM settlement_periods WHERE driver_id = ? AND period_code = ? LIMIT 1 FOR UPDATE",
                driverId, code);
        if (!found.isEmpty()) {
            if ("open".equals(FinanceHelpers.str(found.getFirst().get("status")))) {
                return FinanceHelpers.asLong(found.getFirst().get("id"));
            }
            code = code + "-R" + now.format(FALLBACK_SUFFIX);
        }
        LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate sunday = date.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        Timestamp pStart = Timestamp.valueOf(monday.atStartOfDay());
        Timestamp pEnd = Timestamp.valueOf(sunday.atTime(23, 59, 59));
        Timestamp nowTs = Timestamp.valueOf(now);
        final String finalCode = code;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO settlement_periods
                     (driver_id, period_code, period_start, period_end, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'open', ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, driverId);
            ps.setString(2, finalCode);
            ps.setTimestamp(3, pStart);
            ps.setTimestamp(4, pEnd);
            ps.setTimestamp(5, nowTs);
            ps.setTimestamp(6, nowTs);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    private void recomputeSettlementPeriod(long periodId, Timestamp nowTs) {
        Map<String, Object> t = jdbc.queryForMap("""
                SELECT
                    COALESCE(SUM(shipping_fee_paid_by_customer), 0) AS gross_fee,
                    COALESCE(SUM(driver_earning_amount), 0) AS driver_earn,
                    COALESCE(SUM(CASE WHEN entry_type = 'cod_collected' THEN cod_collected_amount ELSE 0 END), 0) AS cod_col,
                    COALESCE(SUM(CASE WHEN entry_type = 'cod_remittance' THEN ABS(driver_payable_delta) ELSE 0 END), 0) AS cod_remit,
                    COALESCE(SUM(platform_payable_delta), 0) AS plat_payable,
                    COALESCE(SUM(driver_payable_delta), 0) AS drv_payable,
                    COALESCE(SUM(CASE WHEN entry_type = 'adjustment' THEN platform_payable_delta - driver_payable_delta ELSE 0 END), 0) AS adj
                FROM driver_ledger_entries
                WHERE settlement_period_id = ?
                """, periodId);
        jdbc.update("""
                UPDATE settlement_periods
                SET gross_shipping_fee = ?, driver_earning = ?, cod_collected = ?, cod_remitted = ?,
                    platform_payable = ?, driver_payable = ?, adjustment_amount = ?, updated_at = ?
                WHERE id = ?
                """,
                round2(FinanceHelpers.asDouble(t.get("gross_fee"))),
                round2(FinanceHelpers.asDouble(t.get("driver_earn"))),
                round2(FinanceHelpers.asDouble(t.get("cod_col"))),
                round2(FinanceHelpers.asDouble(t.get("cod_remit"))),
                Math.max(0.0, round2(FinanceHelpers.asDouble(t.get("plat_payable")))),
                Math.max(0.0, round2(FinanceHelpers.asDouble(t.get("drv_payable")))),
                round2(FinanceHelpers.asDouble(t.get("adj"))),
                nowTs, periodId);
    }

    private static Map<String, Object> emptyReport() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("completedTrips", 0);
        summary.put("shippingFeeCustomerPaid", 0.0);
        summary.put("driverEarning", 0.0);
        summary.put("codCollected", 0.0);
        summary.put("codRemitted", 0.0);
        summary.put("driverPayableToPlatform", 0.0);
        summary.put("platformPayableToDriver", 0.0);
        summary.put("adjustments", 0.0);
        summary.put("netBalance", 0.0);
        return Map.of("summary", summary, "entries", List.of(), "settlementPeriods", List.of());
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
