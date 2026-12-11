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
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service quản trị tài chính nền tảng & đối soát (port AdminFinanceService.php):
 * - Phiên bản chính sách phí & thỏa thuận hoa hồng theo cửa hàng.
 * - Tổng hợp báo cáo doanh thu/chi phí/dòng tiền & chuỗi theo ngày (+07:00).
 * - Chi tiết tài chính đơn hàng theo vai trò & xuất báo cáo CSV UTF-8 BOM.
 */
@Service
public class AdminFinanceService {
    private static final DateTimeFormatter CODE_SUFFIX = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final DateTimeFormatter COMPACT_SUFFIX = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Random RNG = new Random();

    private final JdbcTemplate jdbc;
    private final FinancialEngineService financialEngine;
    private final MerchantSettlementService settlementService;
    private final StoreCapabilityService capabilityService;

    public AdminFinanceService(
            JdbcTemplate jdbc,
            FinancialEngineService financialEngine,
            MerchantSettlementService settlementService,
            StoreCapabilityService capabilityService) {
        this.jdbc = jdbc;
        this.financialEngine = financialEngine;
        this.settlementService = settlementService;
        this.capabilityService = capabilityService;
    }

    // =========================================================================
    // 1. FEE POLICIES & STORE COMMISSION AGREEMENTS
    // =========================================================================

    public List<Map<String, Object>> listFeePolicies(FirebasePrincipal p) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.");
        financialEngine.ensureSeedPolicies();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT fp.*, u1.name AS creator_name, u2.name AS approver_name
                FROM fee_policy_versions fp
                LEFT JOIN users u1 ON u1.id = fp.created_by_user_id
                LEFT JOIN users u2 ON u2.id = fp.approved_by_user_id
                ORDER BY fp.id DESC
                """);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int commBps = FinanceHelpers.asInt(r.get("commission_rate_bps"));
            int drvBps = FinanceHelpers.asInt(r.get("driver_payout_rate_bps"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(r.get("id")));
            item.put("policyCode", FinanceHelpers.str(r.get("policy_code")));
            item.put("title", FinanceHelpers.str(r.get("title")));
            item.put("commissionRateBps", commBps);
            item.put("commissionRatePercent", Math.round(commBps) / 100.0);
            item.put("customerServiceFeeVnd", FinanceHelpers.asLong(r.get("customer_service_fee_vnd")));
            item.put("driverPayoutRateBps", drvBps);
            item.put("driverPayoutRatePercent", Math.round(drvBps) / 100.0);
            item.put("taxMode", FinanceHelpers.upper(r.get("tax_mode")));
            item.put("taxRateBps", FinanceHelpers.asInt(r.get("tax_rate_bps")));
            item.put("roundingMode", FinanceHelpers.str(r.get("rounding_mode")));
            item.put("status", FinanceHelpers.upper(r.get("status")));
            item.put("effectiveFrom", FinanceHelpers.fmtObjDt(r.get("effective_from")));
            item.put("effectiveTo", FinanceHelpers.fmtObjDt(r.get("effective_to")));
            item.put("changeReason", FinanceHelpers.str(r.get("change_reason")));
            item.put("isLocked", FinanceHelpers.asBool(r.get("is_locked")));
            item.put("createdByName", r.get("creator_name") != null ? String.valueOf(r.get("creator_name")) : "Hệ thống");
            item.put("approvedByName", FinanceHelpers.nullableStr(r.get("approved_by_name")));
            item.put("approvedAt", FinanceHelpers.fmtObjDt(r.get("approved_at")));
            item.put("createdAt", FinanceHelpers.fmtObjDt(r.get("created_at")));
            out.add(item);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createFeePolicy(FirebasePrincipal p, Map<String, Object> input) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.");
        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);

        String rawCode = input != null && input.get("policyCode") != null
                ? String.valueOf(input.get("policyCode")).trim()
                : ("FH_POL_" + now.format(CODE_SUFFIX));
        String code = rawCode.replaceAll("[^A-Za-z0-9_.-]", "_").toUpperCase(Locale.ROOT);
        String title = input != null && input.get("title") != null ? String.valueOf(input.get("title")).trim() : "";
        if (title.length() > 180) title = title.substring(0, 180);

        int commBps = -1;
        if (input != null && input.get("commissionRateBps") != null) commBps = FinanceHelpers.asInt(input.get("commissionRateBps"));
        else if (input != null && input.get("merchantCommissionBps") != null) commBps = FinanceHelpers.asInt(input.get("merchantCommissionBps"));
        else if (input != null && input.get("commissionPercent") != null) commBps = (int) Math.round(FinanceHelpers.asDouble(input.get("commissionPercent")) * 100.0);

        long svcFeeVnd = -1L;
        if (input != null && input.get("customerServiceFeeVnd") != null) svcFeeVnd = FinanceHelpers.asLong(input.get("customerServiceFeeVnd"));
        else if (input != null && input.get("customerServiceFeeFlatVnd") != null) svcFeeVnd = FinanceHelpers.asLong(input.get("customerServiceFeeFlatVnd"));

        int drvBps = FinancialEngineService.DEFAULT_DRIVER_PAYOUT_BPS;
        if (input != null && input.get("driverPayoutRateBps") != null) drvBps = FinanceHelpers.asInt(input.get("driverPayoutRateBps"));
        else if (input != null && input.get("driverPayoutBps") != null) drvBps = FinanceHelpers.asInt(input.get("driverPayoutBps"));
        else if (input != null && input.get("driverPayoutPercent") != null) drvBps = (int) Math.round(FinanceHelpers.asDouble(input.get("driverPayoutPercent")) * 100.0);

        String taxMode = input != null && input.get("taxMode") != null
                ? String.valueOf(input.get("taxMode")).trim().toLowerCase(Locale.ROOT) : "none";
        int taxRateBps = input != null && input.get("taxRateBps") != null
                ? Math.max(0, Math.min(3000, FinanceHelpers.asInt(input.get("taxRateBps")))) : 0;
        String effRaw = input != null && input.get("effectiveFrom") != null
                ? String.valueOf(input.get("effectiveFrom")).trim() : FinanceHelpers.fmtDt(now);
        Timestamp effTs = FinanceHelpers.parseTimestamp(effRaw);
        String reason = input != null && input.get("changeReason") != null
                ? String.valueOf(input.get("changeReason")).trim()
                : (input != null && input.get("reason") != null ? String.valueOf(input.get("reason")).trim() : "");
        if (reason.length() > 500) reason = reason.substring(0, 500);
        boolean activateImmediately = input != null && (FinanceHelpers.asBool(input.get("activateImmediately"))
                || "active".equalsIgnoreCase(FinanceHelpers.str(input.get("status")).trim()));

        if (title.length() < 3 || reason.length() < 4) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập tên phiên bản chính sách và lý do thay đổi rõ ràng.", "INVALID_POLICY_META");
        }
        if (commBps < 0 || commBps > 5000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Tỷ lệ hoa hồng nhà hàng phải nằm trong khoảng 0% đến 50% (0..5000 bps).", "INVALID_COMMISSION_RATE");
        }
        if (svcFeeVnd < 0 || svcFeeVnd > 100000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Phí dịch vụ khách hàng phải từ 0đ đến 100.000đ.", "INVALID_SERVICE_FEE");
        }
        if (drvBps < 0 || drvBps > 10000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Tỷ lệ chi trả shipper phải từ 0% đến 100% (0..10000 bps).", "INVALID_DRIVER_PAYOUT_RATE");
        }
        if (!Set.of("none", "exclusive", "inclusive").contains(taxMode) || effTs == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Chế độ thuế hoặc thời điểm hiệu lực không hợp lệ.", "INVALID_POLICY_TIMING_OR_TAX");
        }

        List<Long> dup = jdbc.query("SELECT id FROM fee_policy_versions WHERE policy_code = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), code);
        if (!dup.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Mã phiên bản chính sách " + code + " đã tồn tại. Không sửa đè phiên bản cũ — hãy tạo mã phiên bản mới.",
                    "POLICY_CODE_EXISTS");
        }

        final String fTitle = title, fTax = taxMode, fReason = reason;
        final int fComm = commBps, fDrv = drvBps, fTaxBps = taxRateBps;
        final long fSvc = svcFeeVnd;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO fee_policy_versions
                     (policy_code, title, commission_rate_bps, customer_service_fee_vnd, driver_payout_rate_bps,
                      tax_mode, tax_rate_bps, rounding_mode, status, effective_from, change_reason,
                      created_by_user_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'HALF_UP_VND', 'pending_approval', ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setString(1, code);
            ps.setString(2, fTitle);
            ps.setInt(3, fComm);
            ps.setLong(4, fSvc);
            ps.setInt(5, fDrv);
            ps.setString(6, fTax);
            ps.setInt(7, fTaxBps);
            ps.setTimestamp(8, effTs);
            ps.setString(9, fReason);
            ps.setLong(10, p.userId());
            ps.setTimestamp(11, nowTs);
            ps.setTimestamp(12, nowTs);
            return ps;
        }, kh);
        long newId = kh.getKey().longValue();

        financialEngine.writeAuditLog(p.userId(), "admin", "create_fee_policy_version",
                "fee_policy_version", Long.toString(newId), null, null, reason, null,
                Map.of("policyCode", code, "commissionRateBps", commBps, "customerServiceFeeVnd", svcFeeVnd,
                        "driverPayoutRateBps", drvBps, "effectiveFrom", effTs.toLocalDateTime().format(FinanceHelpers.SQL_DT)),
                now);

        if (activateImmediately) {
            return activateFeePolicy(p, newId, Map.of("reason", reason, "effectiveFrom", FinanceHelpers.fmtObjDt(effTs)));
        }
        return Map.of("ok", true, "id", Long.toString(newId), "policyCode", code, "status", "PENDING_APPROVAL");
    }

    @Transactional
    public Map<String, Object> activateFeePolicy(FirebasePrincipal p, long policyId, Map<String, Object> input) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.");
        String reason = input != null && input.get("reason") != null ? String.valueOf(input.get("reason")).trim() : "";
        if (reason.length() > 500) reason = reason.substring(0, 500);
        if (reason.length() < 4) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Bắt buộc nhập lý do phê duyệt kích hoạt chính sách phí.", "APPROVAL_REASON_REQUIRED");
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM fee_policy_versions WHERE id = ? FOR UPDATE", policyId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy phiên bản chính sách phí.", "POLICY_NOT_FOUND");
        }
        Map<String, Object> pol = rows.getFirst();
        String curStatus = FinanceHelpers.str(pol.get("status"));
        if ("active".equals(curStatus)) {
            return Map.of("ok", true, "noop", true, "id", Long.toString(policyId), "status", "ACTIVE");
        }
        if ("superseded".equals(curStatus) || "archived".equals(curStatus)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Không được bật lại trực tiếp chính sách lịch sử đã đóng. Hãy tạo phiên bản mới.",
                    "HISTORICAL_POLICY_IMMUTABLE");
        }

        Timestamp effFromTs = (input != null && input.get("effectiveFrom") != null
                && FinanceHelpers.parseTimestamp(String.valueOf(input.get("effectiveFrom"))) != null)
                ? FinanceHelpers.parseTimestamp(String.valueOf(input.get("effectiveFrom")))
                : (Timestamp) pol.get("effective_from");
        if (effFromTs == null) effFromTs = nowTs;

        if (!effFromTs.toLocalDateTime().isAfter(now)) {
            jdbc.update("""
                    UPDATE fee_policy_versions
                    SET status = 'superseded', effective_to = COALESCE(effective_to, ?), updated_at = ?
                    WHERE status = 'active' AND id <> ?
                    """, effFromTs, nowTs, policyId);
        } else {
            jdbc.update("""
                    UPDATE fee_policy_versions
                    SET effective_to = ?, updated_at = ?
                    WHERE status = 'active' AND id <> ? AND (effective_to IS NULL OR effective_to > ?)
                    """, effFromTs, nowTs, policyId, effFromTs);
        }

        jdbc.update("""
                UPDATE fee_policy_versions
                SET status = 'active', effective_from = ?, approved_by_user_id = ?, approved_at = ?, is_locked = TRUE, updated_at = ?
                WHERE id = ?
                """, effFromTs, p.userId(), nowTs, nowTs, policyId);

        String policyCode = FinanceHelpers.str(pol.get("policy_code"));
        String effStr = FinanceHelpers.fmtObjDt(effFromTs);
        financialEngine.writeAuditLog(p.userId(), "admin", "activate_fee_policy_version",
                "fee_policy_version", Long.toString(policyId), null, null, reason,
                Map.of("status", curStatus),
                Map.of("status", "active", "effectiveFrom", effStr, "policyCode", policyCode),
                now);

        return Map.of("ok", true, "id", Long.toString(policyId), "policyCode", policyCode,
                "status", "ACTIVE", "effectiveFrom", effStr);
    }

    public List<Map<String, Object>> listStoreAgreements(FirebasePrincipal p, long storeId) {
        boolean isAdmin = p != null && "admin".equals(p.databaseRole());
        if (!isAdmin && !capabilityService.canManageStore(p, storeId, List.of("owner", "manager"))) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền xem thỏa thuận hoa hồng của cửa hàng này.", "FORBIDDEN");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM store_commission_agreements WHERE store_id = ? ORDER BY id DESC", storeId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int commBps = FinanceHelpers.asInt(r.get("commission_rate_bps"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(r.get("id")));
            item.put("storeId", FinanceHelpers.str(r.get("store_id")));
            item.put("agreementCode", FinanceHelpers.str(r.get("agreement_code")));
            item.put("commissionRateBps", commBps);
            item.put("commissionRatePercent", Math.round(commBps) / 100.0);
            item.put("customServiceFeeVnd", r.get("custom_service_fee_vnd") != null ? FinanceHelpers.asLong(r.get("custom_service_fee_vnd")) : null);
            item.put("status", FinanceHelpers.upper(r.get("status")));
            item.put("effectiveFrom", FinanceHelpers.fmtObjDt(r.get("effective_from")));
            item.put("effectiveTo", FinanceHelpers.fmtObjDt(r.get("effective_to")));
            item.put("merchantConfirmedAt", FinanceHelpers.fmtObjDt(r.get("merchant_confirmed_at")));
            item.put("adminApprovedAt", FinanceHelpers.fmtObjDt(r.get("admin_approved_at")));
            item.put("reason", FinanceHelpers.str(r.get("reason")));
            item.put("isLocked", FinanceHelpers.asBool(r.get("is_locked")));
            out.add(item);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createStoreAgreement(FirebasePrincipal p, long storeId, Map<String, Object> input) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.");
        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);

        int commBps = -1;
        if (input != null && input.get("commissionRateBps") != null) commBps = FinanceHelpers.asInt(input.get("commissionRateBps"));
        else if (input != null && input.get("commissionBps") != null) commBps = FinanceHelpers.asInt(input.get("commissionBps"));
        else if (input != null && input.get("commissionPercent") != null) commBps = (int) Math.round(FinanceHelpers.asDouble(input.get("commissionPercent")) * 100.0);

        Long customSvc = (input != null && input.get("customServiceFeeVnd") != null && !String.valueOf(input.get("customServiceFeeVnd")).isBlank())
                ? Math.max(0L, FinanceHelpers.asLong(input.get("customServiceFeeVnd"))) : null;
        String effRaw = input != null && input.get("effectiveFrom") != null
                ? String.valueOf(input.get("effectiveFrom")).trim() : FinanceHelpers.fmtDt(now);
        Timestamp effTs = FinanceHelpers.parseTimestamp(effRaw);
        String reason = input != null && input.get("reason") != null
                ? String.valueOf(input.get("reason")).trim()
                : (input != null && input.get("note") != null ? String.valueOf(input.get("note")).trim() : "");
        if (reason.length() > 500) reason = reason.substring(0, 500);
        String codeInput = input != null && input.get("agreementCode") != null
                ? String.valueOf(input.get("agreementCode")).trim()
                : (input != null && input.get("contractReference") != null ? String.valueOf(input.get("contractReference")).trim() : "");

        if (storeId <= 0 || commBps < 0 || commBps > 5000 || effTs == null || reason.length() < 4) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập cửa hàng, tỷ lệ hoa hồng (0..5000 bps), ngày hiệu lực và lý do.",
                    "INVALID_STORE_AGREEMENT");
        }
        String code = (!codeInput.isEmpty() ? codeInput : ("SCA_S" + storeId + "_" + now.format(COMPACT_SUFFIX) + "_" + (10 + RNG.nextInt(90))))
                .toUpperCase(Locale.ROOT);

        final int fComm = commBps;
        final String fReason = reason;
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO store_commission_agreements
                     (store_id, agreement_code, commission_rate_bps, custom_service_fee_vnd, status,
                      effective_from, admin_approved_by_user_id, admin_approved_at, reason, created_by_user_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'pending_confirmation', ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, storeId);
            ps.setString(2, code);
            ps.setInt(3, fComm);
            if (customSvc == null) ps.setNull(4, Types.BIGINT); else ps.setLong(4, customSvc);
            ps.setTimestamp(5, effTs);
            ps.setLong(6, p.userId());
            ps.setTimestamp(7, nowTs);
            ps.setString(8, fReason);
            ps.setLong(9, p.userId());
            ps.setTimestamp(10, nowTs);
            ps.setTimestamp(11, nowTs);
            return ps;
        }, kh);
        long newId = kh.getKey().longValue();

        financialEngine.writeAuditLog(p.userId(), "admin", "create_store_commission_agreement",
                "store_commission_agreement", Long.toString(newId), storeId, null, reason, null,
                Map.of("agreementCode", code, "commissionRateBps", commBps, "status", "pending_confirmation"), now);

        return Map.of("ok", true, "id", Long.toString(newId), "agreementCode", code, "status", "PENDING_CONFIRMATION");
    }

    @Transactional
    public Map<String, Object> confirmStoreAgreement(FirebasePrincipal p, long agreementId, Map<String, Object> input) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM store_commission_agreements WHERE id = ? LIMIT 1", agreementId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thỏa thuận hoa hồng.", "AGREEMENT_NOT_FOUND");
        }
        Map<String, Object> agr = rows.getFirst();
        long storeId = FinanceHelpers.asLong(agr.get("store_id"));
        boolean isAdmin = p != null && "admin".equals(p.databaseRole());
        boolean isStoreOwner = capabilityService.canManageStore(p, storeId, List.of("owner"));
        if (!isAdmin && !isStoreOwner) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ chủ cửa hàng hoặc quản trị viên được xác nhận thỏa thuận hoa hồng.", "FORBIDDEN");
        }
        String reason = input != null && input.get("reason") != null
                ? String.valueOf(input.get("reason")).trim() : "Xác nhận áp dụng thỏa thuận hoa hồng";
        if (reason.length() > 500) reason = reason.substring(0, 500);
        if (isAdmin && !isStoreOwner && reason.length() < 5) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Admin xác nhận thay mặt biên bản giấy cần ghi rõ mã biên bản/lý do xác nhận.",
                    "CONFIRM_PROOF_REQUIRED");
        }

        LocalDateTime now = FinanceHelpers.nowVn();
        Timestamp nowTs = Timestamp.valueOf(now);
        Object effFrom = agr.get("effective_from");

        jdbc.update("""
                UPDATE store_commission_agreements
                SET status = 'superseded', effective_to = COALESCE(effective_to, ?), updated_at = ?
                WHERE store_id = ? AND status = 'active' AND id <> ?
                """, effFrom, nowTs, storeId, agreementId);

        jdbc.update("""
                UPDATE store_commission_agreements
                SET status = 'active',
                    merchant_confirmed_by_user_id = COALESCE(merchant_confirmed_by_user_id, ?),
                    merchant_confirmed_at = COALESCE(merchant_confirmed_at, ?),
                    admin_approved_by_user_id = COALESCE(admin_approved_by_user_id, ?),
                    admin_approved_at = COALESCE(admin_approved_at, ?),
                    is_locked = TRUE,
                    updated_at = ?
                WHERE id = ?
                """, p.userId(), nowTs, p.userId(), nowTs, nowTs, agreementId);

        financialEngine.writeAuditLog(p.userId(), p.databaseRole(), "confirm_store_commission_agreement",
                "store_commission_agreement", Long.toString(agreementId), storeId, null, reason,
                Map.of("status", FinanceHelpers.str(agr.get("status"))), Map.of("status", "active"), now);

        return Map.of("ok", true, "id", Long.toString(agreementId), "status", "ACTIVE");
    }

    // =========================================================================
    // 2. SUMMARY, DAILY SERIES & CSV EXPORT
    // =========================================================================

    public Map<String, Object> getSummary(FirebasePrincipal p, Map<String, String> query) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên mới có quyền xem báo cáo tài chính nền tảng.");
        DateWindow window = resolveDateWindow(query);
        AggregatedReport current = buildAggregatedReport(window, query);
        DayBucket t = current.totals();

        Double growthFeeRevenuePercent = null;
        long comparisonCurrentFeeRevVnd = 0L;
        long comparisonPreviousFeeRevVnd = 0L;
        if (window.observedDays() > 0) {
            int limit = Math.min(window.observedDays(), current.daily().size());
            for (int i = 0; i < limit; i++) {
                comparisonCurrentFeeRevVnd += FinanceHelpers.asLong(current.daily().get(i).get("netPlatformFeeRevenueVnd"));
            }
            DateWindow prevWindow = new DateWindow(
                    window.period(), window.prevStart(), window.prevObservedEnd(),
                    window.totalDays(), window.observedDays(), window.prevStart(), window.prevObservedEnd());
            AggregatedReport prevRep = buildAggregatedReport(prevWindow, query);
            comparisonPreviousFeeRevVnd = prevRep.totals().netPlatformFeeRevenueVnd;
            if (comparisonPreviousFeeRevVnd > 0) {
                growthFeeRevenuePercent = Math.round(((comparisonCurrentFeeRevVnd - comparisonPreviousFeeRevVnd) * 10000.0) / comparisonPreviousFeeRevVnd) / 100.0;
            }
        }

        long storeId = parsePositiveLong(query.get("storeId"));
        Long merchUnpaidObj = storeId > 0
                ? jdbc.queryForObject("SELECT COALESCE(SUM(remaining_payable_vnd), 0) FROM merchant_settlement_periods WHERE store_id = ?", Long.class, storeId)
                : jdbc.queryForObject("SELECT COALESCE(SUM(remaining_payable_vnd), 0) FROM merchant_settlement_periods", Long.class);
        long merchantUnpaidPayableVnd = merchUnpaidObj != null ? merchUnpaidObj : 0L;

        long driverUnpaidPayableVnd = 0L;
        long driverUnremittedCodVnd = 0L;
        if (storeId == 0) {
            List<Map<String, Object>> drvRows = jdbc.queryForList("""
                    SELECT driver_id,
                           COALESCE(SUM(driver_payable_delta), 0) AS drv_pay,
                           COALESCE(SUM(platform_payable_delta), 0) AS plat_pay
                    FROM driver_ledger_entries
                    GROUP BY driver_id
                    """);
            for (Map<String, Object> dr : drvRows) {
                driverUnremittedCodVnd += Math.max(0L, FinanceHelpers.asLong(dr.get("drv_pay")));
                driverUnpaidPayableVnd += Math.max(0L, FinanceHelpers.asLong(dr.get("plat_pay")));
            }
        }

        Double pendRefObj = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM refund_requests WHERE status IN ('pending_review', 'approved')",
                Double.class);
        long pendingRefundsVnd = pendRefObj != null ? Math.round(pendRefObj) : 0L;

        long completedCnt = t.completedOrdersCount;
        long avgCompletedOrderVnd = completedCnt > 0 ? t.completedOrderValueVnd / completedCnt : 0L;
        long provisionalMarginPerOrderVnd = completedCnt > 0 ? t.provisionalContributionMarginVnd / completedCnt : 0L;
        Integer takeRateBps = t.itemsGrossVnd > 0 ? (int) Math.round((t.netPlatformFeeRevenueVnd * 10000.0) / t.itemsGrossVnd) : null;

        List<Map<String, Object>> pdRows = jdbc.queryForList("""
                SELECT s.id AS store_id, s.name AS partner_name, COALESCE(SUM(msp.remaining_payable_vnd), 0) AS remaining_vnd
                FROM merchant_settlement_periods msp
                JOIN stores s ON s.id = msp.store_id
                GROUP BY s.id, s.name
                HAVING COALESCE(SUM(msp.remaining_payable_vnd), 0) > 0
                ORDER BY remaining_vnd DESC
                LIMIT 8
                """);
        List<Map<String, Object>> partnerDebts = new ArrayList<>();
        for (Map<String, Object> pd : pdRows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("partnerType", "MERCHANT_PAYABLE");
            row.put("partnerId", FinanceHelpers.str(pd.get("store_id")));
            row.put("partnerName", FinanceHelpers.str(pd.get("partner_name")));
            row.put("amountVnd", FinanceHelpers.asLong(pd.get("remaining_vnd")));
            partnerDebts.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timezone", "Asia/Ho_Chi_Minh (+07:00)");
        out.put("reportDisclaimer", "Báo cáo quản trị tài chính nội bộ FoodHub (không phải báo cáo kế toán/thuế pháp định; không suy diễn số dư ngân hàng khi chưa đối soát sao kê).");

        Map<String, Object> winMap = new LinkedHashMap<>();
        winMap.put("period", window.period().toUpperCase(Locale.ROOT));
        winMap.put("startDate", window.startDate().toString());
        winMap.put("endDate", window.endDate().toString());
        winMap.put("observedDays", window.observedDays());
        out.put("window", winMap);

        Map<String, Object> scale = new LinkedHashMap<>();
        scale.put("itemsGrossVnd", t.itemsGrossVnd);
        scale.put("completedOrderValueVnd", t.completedOrderValueVnd);
        scale.put("completedOrdersCount", completedCnt);
        scale.put("averageCompletedOrderVnd", avgCompletedOrderVnd);
        scale.put("merchantFundedDiscountVnd", t.merchantFundedDiscountVnd);
        out.put("scale", scale);

        Map<String, Object> platRev = new LinkedHashMap<>();
        platRev.put("merchantCommissionVnd", t.merchantCommissionVnd);
        platRev.put("customerServiceFeeVnd", t.customerServiceFeeVnd);
        platRev.put("shippingFeeGrossCustomerPaidVnd", t.shippingFeeGrossVnd);
        platRev.put("driverPayoutLockedOnOrdersVnd", t.driverPayableOrdersVnd);
        platRev.put("deliverySpreadVnd", t.deliverySpreadVnd);
        platRev.put("feeReversalsVnd", t.feeReversalsVnd);
        platRev.put("netPlatformFeeRevenueVnd", t.netPlatformFeeRevenueVnd);
        platRev.put("comparisonCurrentVnd", comparisonCurrentFeeRevVnd);
        platRev.put("comparisonPreviousVnd", comparisonPreviousFeeRevVnd);
        platRev.put("growthPercent", growthFeeRevenuePercent);
        out.put("platformRevenue", platRev);

        Map<String, Object> costs = new LinkedHashMap<>();
        costs.put("platformPromoCostVnd", t.platformPromoCostVnd);
        costs.put("knownPaymentProcessingCostVnd", t.knownPaymentProcessingCostVnd);
        costs.put("paymentProcessingCostStatus", t.unknownPaymentCostOrderCount > 0 ? "PARTIALLY_UNKNOWN" : "ALL_KNOWN");
        costs.put("driverIncentiveCostVnd", t.driverIncentiveCostVnd);
        costs.put("platformRefundCostVnd", t.platformRefundCostVnd);
        costs.put("otherVariableCostVnd", t.otherVariableCostVnd);
        costs.put("totalKnownVariableCostVnd", t.totalKnownCostVnd);
        out.put("costs", costs);

        Map<String, Object> eff = new LinkedHashMap<>();
        eff.put("provisionalContributionMarginVnd", t.provisionalContributionMarginVnd);
        eff.put("finalContributionMarginVnd", current.finalContributionMarginVnd());
        eff.put("provisionalMarginPerOrderVnd", provisionalMarginPerOrderVnd);
        eff.put("takeRateOnItemsGrossBps", takeRateBps);
        eff.put("takeRatePercent", takeRateBps != null ? Math.round(takeRateBps) / 100.0 : null);
        eff.put("takeRateDenominatorLabel", "itemsGrossVnd (Tổng giá trị món trước giảm giá)");
        eff.put("incompleteFinancialDataOrdersCount", t.legacyUnallocatedCount + t.unknownPaymentCostOrderCount);
        eff.put("legacyUnallocatedCompletedCount", t.legacyUnallocatedCount);
        eff.put("legacyUnallocatedGmvVnd", t.legacyUnallocatedGmvVnd);
        eff.put("unknownPaymentCostOrderCount", t.unknownPaymentCostOrderCount);
        out.put("efficiency", eff);

        Map<String, Object> wc = new LinkedHashMap<>();
        wc.put("merchantUnpaidPayableVnd", merchantUnpaidPayableVnd);
        wc.put("driverUnpaidPayableVnd", driverUnpaidPayableVnd);
        wc.put("driverUnremittedCodReceivableVnd", driverUnremittedCodVnd);
        wc.put("pendingRefundObligationVnd", pendingRefundsVnd);
        wc.put("actualCashCollectedInPeriodVnd", t.actualCashInVnd);
        wc.put("actualCashDisbursedInPeriodVnd", t.actualCashOutVnd);
        wc.put("reconciliationGapVnd", driverUnremittedCodVnd + pendingRefundsVnd);
        out.put("workingCapitalAndCashFlow", wc);

        out.put("partnerDebts", partnerDebts);
        return out;
    }

    public Map<String, Object> getDailySeries(FirebasePrincipal p, Map<String, String> query) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên mới có quyền xem báo cáo tài chính nền tảng.");
        DateWindow window = resolveDateWindow(query);
        AggregatedReport rep = buildAggregatedReport(window, query);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("window", Map.of(
                "period", window.period().toUpperCase(Locale.ROOT),
                "startDate", window.startDate().toString(),
                "endDate", window.endDate().toString()));
        out.put("daily", rep.daily());
        return out;
    }

    public Map<String, Object> exportCsv(FirebasePrincipal p, Map<String, String> query) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên nền tảng được phép truy cập chức năng tài chính quản trị.");
        String type = query.getOrDefault("type", "orders").trim().toLowerCase(Locale.ROOT);
        DateWindow window = resolveDateWindow(query);
        StringBuilder sb = new StringBuilder("\uFEFF");
        int rowsCount = 0;
        String filename;
        String range = window.startDate() + "_" + window.endDate();

        if ("summary_daily".equals(type)) {
            appendCsvRow(sb, List.of(
                    "Ngay", "SoDonHoanTat", "TienMonGross_VND", "TongGiaTriDonHoanTat_VND",
                    "HoaHongQuan_VND", "PhiDichVuKhach_VND", "PhiShipKhachTra_VND", "PhaiTraShipper_VND",
                    "ChenhLechShip_VND", "DaoThuPhi_VND", "ThuPhiRongFoodHub_VND",
                    "ChiPhiVoucherFoodHub_VND", "PhiCongThanhToanDaBiet_VND", "ThuongShipper_VND",
                    "ChiPhiHoanTienFoodHub_VND", "LaiDongGopTamTinh_VND", "TienThucThu_VND", "TienThucChi_VND"));
            AggregatedReport rep = buildAggregatedReport(window, query);
            for (Map<String, Object> d : rep.daily()) {
                appendCsvRow(sb, List.of(
                        d.get("date"), d.get("completedOrdersCount"), d.get("itemsGrossVnd"), d.get("completedOrderValueVnd"),
                        d.get("merchantCommissionVnd"), d.get("customerServiceFeeVnd"), d.get("shippingFeeGrossVnd"), d.get("driverPayableOrdersVnd"),
                        d.get("deliverySpreadVnd"), d.get("feeReversalsVnd"), d.get("netPlatformFeeRevenueVnd"),
                        d.get("platformPromoCostVnd"), d.get("knownPaymentProcessingCostVnd"), d.get("driverIncentiveCostVnd"),
                        d.get("platformRefundCostVnd"), d.get("provisionalContributionMarginVnd"), d.get("actualCashInVnd"), d.get("actualCashOutVnd")));
                rowsCount++;
            }
            filename = "foodhub_tong_hop_ngay_" + range + ".csv";
        } else if ("driver_ledger".equals(type)) {
            appendCsvRow(sb, List.of(
                    "EntryID", "DriverID", "OrderID", "LoaiButToan", "PhiShipKhachTra_VND",
                    "ThuLaoShipper_VND", "CODThuHo_VND", "DeltaPhaiThuCOD_VND", "DeltaPhaiTraShipper_VND",
                    "MaThamChieu", "MoTa", "ThoiGian"));
            List<Map<String, Object>> dlRows = jdbc.queryForList(
                    "SELECT * FROM driver_ledger_entries WHERE created_at BETWEEN ? AND ? ORDER BY id DESC LIMIT 2000",
                    Timestamp.valueOf(window.startDate().atStartOfDay()),
                    Timestamp.valueOf(window.endDate().atTime(23, 59, 59)));
            for (Map<String, Object> dl : dlRows) {
                appendCsvRow(sb, List.of(
                        dl.get("id"), dl.get("driver_id"), FinanceHelpers.str(dl.get("order_id")), dl.get("entry_type"),
                        dl.get("shipping_fee_paid_by_customer"), dl.get("driver_earning_amount"), dl.get("cod_collected_amount"),
                        dl.get("driver_payable_delta"), dl.get("platform_payable_delta"),
                        FinanceHelpers.str(dl.get("reference_code")), dl.get("description"), FinanceHelpers.fmtObjDt(dl.get("created_at"))));
                rowsCount++;
            }
            filename = "foodhub_so_cong_no_shipper_" + range + ".csv";
        } else if ("merchant_settlements".equals(type)) {
            appendCsvRow(sb, List.of(
                    "MaKy", "MaQuan", "TenQuan", "TuNgay", "DenNgay", "TienMonGross_VND",
                    "GiamGiaQuan_VND", "HoaHongFoodHub_VND", "KhauTruHoanTien_VND",
                    "PhaiTraRong_VND", "DaChiTra_VND", "ConPhaiTra_VND", "TrangThai"));
            Map<String, Object> bundle = settlementService.listSettlements(p, null, query.get("status"), 500, 0, null);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> periods = (List<Map<String, Object>>) bundle.get("periods");
            for (Map<String, Object> per : periods) {
                appendCsvRow(sb, List.of(
                        per.get("periodCode"), per.get("storeId"), per.get("storeName"), per.get("periodStart"), per.get("periodEnd"),
                        per.get("itemsGrossVnd"), per.get("merchantDiscountVnd"), per.get("commissionVnd"), per.get("refundDeductionVnd"),
                        per.get("netPayableVnd"), per.get("paidAmountVnd"), per.get("remainingPayableVnd"), per.get("status")));
                rowsCount++;
            }
            filename = "foodhub_doi_soat_nha_hang_" + range + ".csv";
        } else {
            appendCsvRow(sb, List.of(
                    "OrderID", "MaDon", "TenQuan", "PhuongThuc", "TrangThaiGhiNhan", "NgayHoanTat",
                    "ChinhSachPhi", "TienMonGross_VND", "GiamGiaQuan_VND", "VoucherFoodHub_VND",
                    "CoSoHoaHong_VND", "HoaHong_VND", "PhaiTraQuan_VND", "PhiShipKhachTra_VND",
                    "PhaiTraShipper_VND", "ChenhLechShip_VND", "PhiDichVu_VND", "KhachPhaiTra_VND",
                    "TrangThaiPhiThanhToan", "PhiThanhToan_VND", "LaiDongGopTamTinh_VND", "LaiDongGopChot_VND"));
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT ofs.*, o.code AS order_code, s.name AS store_name
                    FROM order_financial_snapshots ofs
                    JOIN orders o ON o.id = ofs.order_id
                    JOIN stores s ON s.id = ofs.store_id
                    WHERE COALESCE(ofs.recognized_at, ofs.locked_at) BETWEEN ? AND ?
                    ORDER BY ofs.order_id DESC
                    LIMIT 2000
                    """, Timestamp.valueOf(window.startDate().atStartOfDay()),
                    Timestamp.valueOf(window.endDate().atTime(23, 59, 59)));
            for (Map<String, Object> r : rows) {
                long merchDisc = FinanceHelpers.asLong(r.get("merchant_funded_item_discount_vnd"))
                        + FinanceHelpers.asLong(r.get("merchant_funded_shipping_discount_vnd"));
                appendCsvRow(sb, List.of(
                        r.get("order_id"), r.get("order_code"), r.get("store_name"), r.get("payment_method"),
                        r.get("recognition_state"), FinanceHelpers.str(FinanceHelpers.fmtObjDt(r.get("recognized_at"))),
                        r.get("fee_policy_code"), r.get("items_gross_vnd"), merchDisc,
                        r.get("platform_funded_discount_vnd"), r.get("commission_base_vnd"), r.get("merchant_commission_vnd"),
                        r.get("merchant_payable_vnd"), r.get("shipping_fee_gross_vnd"), r.get("driver_payable_vnd"),
                        r.get("delivery_spread_vnd"), r.get("customer_service_fee_gross_vnd"), r.get("customer_payable_vnd"),
                        r.get("payment_cost_status"),
                        r.get("payment_processing_cost_vnd") != null ? r.get("payment_processing_cost_vnd") : "UNKNOWN",
                        r.get("provisional_contribution_margin_vnd"),
                        r.get("final_contribution_margin_vnd") != null ? r.get("final_contribution_margin_vnd") : "PROVISIONAL"));
                rowsCount++;
            }
            filename = "foodhub_phan_bo_tai_chinh_don_" + range + ".csv";
        }

        String csvContent = sb.toString();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("filename", filename);
        out.put("mimeType", "text/csv;charset=utf-8");
        out.put("rowsCount", rowsCount);
        out.put("csv", csvContent);
        out.put("csvContent", csvContent);
        return out;
    }

    // =========================================================================
    // 3. ROLE-SCOPED ORDER FINANCIAL DETAIL
    // =========================================================================

    public Map<String, Object> getOrderFinancialDetail(FirebasePrincipal p, long orderId) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        List<Map<String, Object>> ordRows = jdbc.queryForList("""
                SELECT o.*, s.name AS store_name, de.driver_id, dr.user_id AS driver_user_id
                FROM orders o
                JOIN stores s ON s.id = o.store_id
                LEFT JOIN deliveries de ON de.order_id = o.id
                LEFT JOIN drivers dr ON dr.id = de.driver_id
                WHERE o.id = ? LIMIT 1
                """, orderId);
        if (ordRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn hàng.", "ORDER_NOT_FOUND");
        }
        Map<String, Object> ord = ordRows.getFirst();
        String role = p.databaseRole();
        long storeId = FinanceHelpers.asLong(ord.get("store_id"));
        Long driverUserId = ord.get("driver_user_id") != null ? FinanceHelpers.asLong(ord.get("driver_user_id")) : null;

        boolean isAdmin = "admin".equals(role);
        boolean isStoreManager = "seller".equals(role) && capabilityService.canManageStore(p, storeId, List.of("owner", "manager"));
        boolean isAssignedDriver = "driver".equals(role) && driverUserId != null && driverUserId.equals(p.userId());
        boolean isCustomer = "customer".equals(role) && FinanceHelpers.asLong(ord.get("customer_id")) == p.userId();

        if (!isAdmin && !isStoreManager && !isAssignedDriver && !isCustomer) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền xem thông tin tài chính của đơn hàng này.", "FORBIDDEN");
        }

        List<Map<String, Object>> snapRows = jdbc.queryForList(
                "SELECT * FROM order_financial_snapshots WHERE order_id = ? LIMIT 1", orderId);
        String orderCode = FinanceHelpers.str(ord.get("code"));
        String orderStatus = FinanceHelpers.upper(ord.get("status"));

        if (snapRows.isEmpty()) {
            Map<String, Object> leg = new LinkedHashMap<>();
            leg.put("orderId", Long.toString(orderId));
            leg.put("orderCode", orderCode);
            leg.put("status", orderStatus);
            leg.put("allocationStatus", "LEGACY_UNALLOCATED");
            leg.put("message", "Đơn hàng lịch sử được tạo trước khi áp dụng bộ snapshot phân bổ phí (không tự suy diễn hoa hồng lịch sử).");
            leg.put("customerPayableVnd", FinanceHelpers.asLong(ord.get("total_amount")));
            return leg;
        }
        Map<String, Object> snap = snapRows.getFirst();

        if (isStoreManager && !isAdmin) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("orderId", Long.toString(orderId));
            res.put("orderCode", orderCode);
            res.put("status", orderStatus);
            res.put("allocationStatus", FinanceHelpers.upper(snap.get("recognition_state")));
            res.put("feePolicyCode", FinanceHelpers.str(snap.get("fee_policy_code")));
            res.put("itemsGrossVnd", FinanceHelpers.asLong(snap.get("items_gross_vnd")));
            res.put("merchantFundedDiscountVnd",
                    FinanceHelpers.asLong(snap.get("merchant_funded_item_discount_vnd"))
                            + FinanceHelpers.asLong(snap.get("merchant_funded_shipping_discount_vnd")));
            res.put("commissionBaseVnd", FinanceHelpers.asLong(snap.get("commission_base_vnd")));
            res.put("commissionRateBps", FinanceHelpers.asInt(snap.get("commission_rate_bps")));
            res.put("merchantCommissionVnd", FinanceHelpers.asLong(snap.get("merchant_commission_vnd")));
            res.put("merchantPayableVnd", FinanceHelpers.asLong(snap.get("merchant_payable_vnd")));
            return res;
        }

        if (isAssignedDriver && !isAdmin) {
            String pm = FinanceHelpers.str(snap.get("payment_method"));
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("orderId", Long.toString(orderId));
            res.put("orderCode", orderCode);
            res.put("status", orderStatus);
            res.put("paymentMethod", FinanceHelpers.upper(pm));
            res.put("shippingFeeGrossVnd", FinanceHelpers.asLong(snap.get("shipping_fee_gross_vnd")));
            res.put("driverPayoutRateBps", FinanceHelpers.asInt(snap.get("driver_payout_rate_bps")));
            res.put("driverPayableVnd", FinanceHelpers.asLong(snap.get("driver_payable_vnd")));
            res.put("codToCollectVnd", "cash".equalsIgnoreCase(pm) ? FinanceHelpers.asLong(snap.get("customer_payable_vnd")) : 0L);
            return res;
        }

        if (isCustomer && !isAdmin) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("orderId", Long.toString(orderId));
            res.put("orderCode", orderCode);
            res.put("status", orderStatus);
            res.put("itemsGrossVnd", FinanceHelpers.asLong(snap.get("items_gross_vnd")));
            res.put("shippingFeeGrossVnd", FinanceHelpers.asLong(snap.get("shipping_fee_gross_vnd")));
            res.put("customerServiceFeeGrossVnd", FinanceHelpers.asLong(snap.get("customer_service_fee_gross_vnd")));
            res.put("totalDiscountVnd",
                    FinanceHelpers.asLong(snap.get("merchant_funded_item_discount_vnd"))
                            + FinanceHelpers.asLong(snap.get("merchant_funded_shipping_discount_vnd"))
                            + FinanceHelpers.asLong(snap.get("platform_funded_discount_vnd")));
            res.put("taxAmountVnd", FinanceHelpers.asLong(snap.get("tax_amount_vnd")));
            res.put("customerPayableVnd", FinanceHelpers.asLong(snap.get("customer_payable_vnd")));
            return res;
        }

        Double paidActualObj = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM payments WHERE order_id = ? AND status IN ('paid', 'refunded')",
                Double.class, orderId);
        long customerPaidActualVnd = paidActualObj != null ? Math.round(paidActualObj) : 0L;

        List<Map<String, Object>> rfRows = jdbc.queryForList(
                "SELECT * FROM refund_requests WHERE order_id = ? ORDER BY id DESC", orderId);
        List<Map<String, Object>> refunds = new ArrayList<>();
        for (Map<String, Object> rf : rfRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(rf.get("id")));
            item.put("amountVnd", FinanceHelpers.asLong(rf.get("amount")));
            item.put("status", FinanceHelpers.upper(rf.get("status")));
            item.put("refundScope", FinanceHelpers.upper(rf.get("refund_scope") != null ? rf.get("refund_scope") : "full"));
            item.put("merchantBorneVnd", FinanceHelpers.asLong(rf.get("merchant_borne_vnd")));
            item.put("platformBorneVnd", FinanceHelpers.asLong(rf.get("platform_borne_vnd")));
            item.put("commissionReversedVnd", FinanceHelpers.asLong(rf.get("commission_reversed_vnd")));
            item.put("serviceFeeReversedVnd", FinanceHelpers.asLong(rf.get("service_fee_reversed_vnd")));
            item.put("refundReference", FinanceHelpers.nullableStr(rf.get("refund_reference")));
            refunds.add(item);
        }

        List<Map<String, Object>> leRows = jdbc.queryForList(
                "SELECT * FROM platform_financial_entries WHERE order_id = ? ORDER BY id ASC", orderId);
        List<Map<String, Object>> ledgerHistory = new ArrayList<>();
        for (Map<String, Object> le : leRows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", FinanceHelpers.str(le.get("id")));
            item.put("category", FinanceHelpers.upper(le.get("entry_category")));
            item.put("direction", FinanceHelpers.upper(le.get("direction")));
            item.put("amountVnd", FinanceHelpers.asLong(le.get("amount_vnd")));
            item.put("effectiveAt", FinanceHelpers.fmtObjDt(le.get("effective_at")));
            item.put("referenceCode", FinanceHelpers.nullableStr(le.get("reference_code")));
            item.put("description", FinanceHelpers.str(le.get("description")));
            ledgerHistory.add(item);
        }

        List<Map<String, Object>> msRows = jdbc.queryForList("""
                SELECT msp.period_code, msp.status
                FROM merchant_ledger_entries mle
                JOIN merchant_settlement_periods msp ON msp.id = mle.settlement_period_id
                WHERE mle.order_id = ? AND mle.entry_type = 'order_receivable'
                LIMIT 1
                """, orderId);
        String merchantSettleStatus = msRows.isEmpty()
                ? "UNALLOCATED"
                : FinanceHelpers.upper(msRows.getFirst().get("status")) + " (" + FinanceHelpers.str(msRows.getFirst().get("period_code")) + ")";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", Long.toString(orderId));
        out.put("orderCode", orderCode);
        out.put("storeId", Long.toString(storeId));
        out.put("storeName", FinanceHelpers.str(ord.get("store_name")));
        out.put("orderStatus", orderStatus);
        out.put("paymentMethod", FinanceHelpers.upper(snap.get("payment_method")));
        out.put("recognitionState", FinanceHelpers.upper(snap.get("recognition_state")));
        out.put("feePolicyCode", FinanceHelpers.str(snap.get("fee_policy_code")));
        out.put("lockedAt", FinanceHelpers.fmtObjDt(snap.get("locked_at")));
        out.put("recognizedAt", FinanceHelpers.fmtObjDt(snap.get("recognized_at")));
        out.put("customerPayableVnd", FinanceHelpers.asLong(snap.get("customer_payable_vnd")));
        out.put("customerPaidActualVnd", customerPaidActualVnd);
        out.put("itemsGrossVnd", FinanceHelpers.asLong(snap.get("items_gross_vnd")));
        out.put("merchantFundedItemDiscountVnd", FinanceHelpers.asLong(snap.get("merchant_funded_item_discount_vnd")));
        out.put("merchantFundedShippingDiscountVnd", FinanceHelpers.asLong(snap.get("merchant_funded_shipping_discount_vnd")));
        out.put("platformItemDiscountVnd", FinanceHelpers.asLong(snap.get("platform_item_discount_vnd")));
        out.put("platformShippingDiscountVnd", FinanceHelpers.asLong(snap.get("platform_shipping_discount_vnd")));
        out.put("platformServiceFeeDiscountVnd", FinanceHelpers.asLong(snap.get("platform_service_fee_discount_vnd")));
        out.put("platformFundedDiscountVnd", FinanceHelpers.asLong(snap.get("platform_funded_discount_vnd")));
        out.put("voucherCode", FinanceHelpers.nullableStr(snap.get("voucher_code")));
        out.put("voucherFundingSource", FinanceHelpers.upper(snap.get("voucher_funding_source")));
        out.put("commissionBaseVnd", FinanceHelpers.asLong(snap.get("commission_base_vnd")));
        out.put("commissionRateBps", FinanceHelpers.asInt(snap.get("commission_rate_bps")));
        out.put("merchantCommissionVnd", FinanceHelpers.asLong(snap.get("merchant_commission_vnd")));
        out.put("merchantPayableVnd", FinanceHelpers.asLong(snap.get("merchant_payable_vnd")));
        out.put("shippingFeeGrossVnd", FinanceHelpers.asLong(snap.get("shipping_fee_gross_vnd")));
        out.put("driverPayoutRateBps", FinanceHelpers.asInt(snap.get("driver_payout_rate_bps")));
        out.put("driverPayableVnd", FinanceHelpers.asLong(snap.get("driver_payable_vnd")));
        out.put("deliverySpreadVnd", FinanceHelpers.asLong(snap.get("delivery_spread_vnd")));
        out.put("customerServiceFeeGrossVnd", FinanceHelpers.asLong(snap.get("customer_service_fee_gross_vnd")));
        out.put("taxMode", FinanceHelpers.upper(snap.get("tax_mode")));
        out.put("taxAmountVnd", FinanceHelpers.asLong(snap.get("tax_amount_vnd")));
        out.put("paymentCostStatus", FinanceHelpers.upper(snap.get("payment_cost_status")));
        out.put("paymentProcessingCostVnd", snap.get("payment_processing_cost_vnd") != null ? FinanceHelpers.asLong(snap.get("payment_processing_cost_vnd")) : null);
        out.put("provisionalContributionMarginVnd", FinanceHelpers.asLong(snap.get("provisional_contribution_margin_vnd")));
        out.put("finalContributionMarginVnd", snap.get("final_contribution_margin_vnd") != null ? FinanceHelpers.asLong(snap.get("final_contribution_margin_vnd")) : null);
        out.put("balanceCheckDeltaVnd", FinanceHelpers.asLong(snap.get("balance_check_delta_vnd")));
        out.put("merchantSettlementStatus", merchantSettleStatus);
        out.put("refunds", refunds);
        out.put("ledgerHistory", ledgerHistory);
        return out;
    }

    // =========================================================================
    // INTERNAL AGGREGATION HELPERS
    // =========================================================================

    private record DateWindow(
            String period,
            LocalDate startDate,
            LocalDate endDate,
            int totalDays,
            int observedDays,
            LocalDate prevStart,
            LocalDate prevObservedEnd) { }

    private record AggregatedReport(
            DayBucket totals,
            Long finalContributionMarginVnd,
            List<Map<String, Object>> daily) { }

    private static final class DayBucket {
        final String date;
        long completedOrdersCount;
        long itemsGrossVnd;
        long completedOrderValueVnd;
        long merchantFundedDiscountVnd;
        long merchantCommissionVnd;
        long customerServiceFeeVnd;
        long shippingFeeGrossVnd;
        long driverPayableOrdersVnd;
        long deliverySpreadVnd;
        long feeReversalsVnd;
        long netPlatformFeeRevenueVnd;
        long platformPromoCostVnd;
        long knownPaymentProcessingCostVnd;
        long driverIncentiveCostVnd;
        long platformRefundCostVnd;
        long otherVariableCostVnd;
        long totalKnownCostVnd;
        long provisionalContributionMarginVnd;
        long unknownPaymentCostOrderCount;
        long merchantReceivableEarnedVnd;
        long actualCashInVnd;
        long actualCashOutVnd;
        long legacyUnallocatedCount;
        long legacyUnallocatedGmvVnd;

        DayBucket(String date) {
            this.date = date;
        }

        void add(DayBucket o) {
            completedOrdersCount += o.completedOrdersCount;
            itemsGrossVnd += o.itemsGrossVnd;
            completedOrderValueVnd += o.completedOrderValueVnd;
            merchantFundedDiscountVnd += o.merchantFundedDiscountVnd;
            merchantCommissionVnd += o.merchantCommissionVnd;
            customerServiceFeeVnd += o.customerServiceFeeVnd;
            shippingFeeGrossVnd += o.shippingFeeGrossVnd;
            driverPayableOrdersVnd += o.driverPayableOrdersVnd;
            deliverySpreadVnd += o.deliverySpreadVnd;
            feeReversalsVnd += o.feeReversalsVnd;
            netPlatformFeeRevenueVnd += o.netPlatformFeeRevenueVnd;
            platformPromoCostVnd += o.platformPromoCostVnd;
            knownPaymentProcessingCostVnd += o.knownPaymentProcessingCostVnd;
            driverIncentiveCostVnd += o.driverIncentiveCostVnd;
            platformRefundCostVnd += o.platformRefundCostVnd;
            otherVariableCostVnd += o.otherVariableCostVnd;
            totalKnownCostVnd += o.totalKnownCostVnd;
            provisionalContributionMarginVnd += o.provisionalContributionMarginVnd;
            unknownPaymentCostOrderCount += o.unknownPaymentCostOrderCount;
            merchantReceivableEarnedVnd += o.merchantReceivableEarnedVnd;
            actualCashInVnd += o.actualCashInVnd;
            actualCashOutVnd += o.actualCashOutVnd;
            legacyUnallocatedCount += o.legacyUnallocatedCount;
            legacyUnallocatedGmvVnd += o.legacyUnallocatedGmvVnd;
        }

        Map<String, Object> toMap(Long finalMargin) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", date);
            m.put("completedOrdersCount", completedOrdersCount);
            m.put("itemsGrossVnd", itemsGrossVnd);
            m.put("completedOrderValueVnd", completedOrderValueVnd);
            m.put("merchantFundedDiscountVnd", merchantFundedDiscountVnd);
            m.put("merchantCommissionVnd", merchantCommissionVnd);
            m.put("customerServiceFeeVnd", customerServiceFeeVnd);
            m.put("shippingFeeGrossVnd", shippingFeeGrossVnd);
            m.put("driverPayableOrdersVnd", driverPayableOrdersVnd);
            m.put("deliverySpreadVnd", deliverySpreadVnd);
            m.put("feeReversalsVnd", feeReversalsVnd);
            m.put("netPlatformFeeRevenueVnd", netPlatformFeeRevenueVnd);
            m.put("platformPromoCostVnd", platformPromoCostVnd);
            m.put("knownPaymentProcessingCostVnd", knownPaymentProcessingCostVnd);
            m.put("driverIncentiveCostVnd", driverIncentiveCostVnd);
            m.put("platformRefundCostVnd", platformRefundCostVnd);
            m.put("otherVariableCostVnd", otherVariableCostVnd);
            m.put("totalKnownCostVnd", totalKnownCostVnd);
            m.put("provisionalContributionMarginVnd", provisionalContributionMarginVnd);
            m.put("finalContributionMarginVnd", finalMargin);
            m.put("unknownPaymentCostOrderCount", unknownPaymentCostOrderCount);
            m.put("merchantReceivableEarnedVnd", merchantReceivableEarnedVnd);
            m.put("actualCashInVnd", actualCashInVnd);
            m.put("actualCashOutVnd", actualCashOutVnd);
            m.put("legacyUnallocatedCount", legacyUnallocatedCount);
            m.put("legacyUnallocatedGmvVnd", legacyUnallocatedGmvVnd);
            return m;
        }
    }

    private DateWindow resolveDateWindow(Map<String, String> query) {
        LocalDate today = LocalDate.now(FinanceHelpers.VN_ZONE);
        String period = query.getOrDefault("period", "week").trim().toLowerCase(Locale.ROOT);
        String rawFrom = query.containsKey("dateFrom") ? query.get("dateFrom") : query.get("startDate");
        String rawTo = query.containsKey("dateTo") ? query.get("dateTo") : query.get("endDate");

        LocalDate startDate;
        LocalDate endDate;
        if (rawFrom != null && !rawFrom.isBlank() && rawTo != null && !rawTo.isBlank()) {
            Timestamp tsFrom = FinanceHelpers.parseTimestamp(rawFrom);
            Timestamp tsTo = FinanceHelpers.parseTimestamp(rawTo);
            if (tsFrom == null || tsTo == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Khoảng thời gian lọc báo cáo không hợp lệ.", "INVALID_DATE_RANGE");
            }
            startDate = tsFrom.toLocalDateTime().toLocalDate();
            endDate = tsTo.toLocalDateTime().toLocalDate();
            if (startDate.isAfter(endDate)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Khoảng thời gian lọc báo cáo không hợp lệ.", "INVALID_DATE_RANGE");
            }
        } else {
            LocalDate anchor = today;
            if (query.get("anchorDate") != null && !query.get("anchorDate").isBlank()) {
                Timestamp tsA = FinanceHelpers.parseTimestamp(query.get("anchorDate"));
                if (tsA != null) anchor = tsA.toLocalDateTime().toLocalDate();
            }
            if ("day".equals(period)) {
                startDate = anchor;
                endDate = anchor;
            } else if ("month".equals(period)) {
                startDate = anchor.withDayOfMonth(1);
                endDate = anchor.withDayOfMonth(anchor.lengthOfMonth());
            } else {
                startDate = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                endDate = startDate.plusDays(6);
            }
        }

        int totalDays = (int) ChronoUnit.DAYS.between(startDate, endDate) + 1;
        if (totalDays < 1 || totalDays > 366) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Khoảng thời gian báo cáo tối đa 366 ngày.", "DATE_RANGE_TOO_LARGE");
        }
        LocalDate observedEnd = endDate.isBefore(today) ? endDate : today;
        int observedDays = observedEnd.isBefore(startDate) ? 0 : (int) ChronoUnit.DAYS.between(startDate, observedEnd) + 1;
        LocalDate prevStart = startDate.minusDays(totalDays);
        LocalDate prevObservedEnd = observedDays > 0 ? prevStart.plusDays(observedDays - 1L) : prevStart;

        return new DateWindow(period, startDate, endDate, totalDays, observedDays, prevStart, prevObservedEnd);
    }

    private AggregatedReport buildAggregatedReport(DateWindow window, Map<String, String> query) {
        long storeId = parsePositiveLong(query.get("storeId"));
        String rawPm = query.getOrDefault("paymentMethod", "").trim().toLowerCase(Locale.ROOT);
        String payMethod = switch (rawPm) {
            case "cod", "cash" -> "cash";
            case "online", "payos" -> "payos";
            default -> "";
        };
        String settleStatus = query.getOrDefault("settlementStatus", "").trim().toLowerCase(Locale.ROOT);

        Map<String, DayBucket> daysMap = new TreeMap<>();
        for (LocalDate cur = window.startDate(); !cur.isAfter(window.endDate()); cur = cur.plusDays(1)) {
            daysMap.put(cur.toString(), new DayBucket(cur.toString()));
        }

        Timestamp startTs = Timestamp.valueOf(window.startDate().atStartOfDay());
        Timestamp endTs = Timestamp.valueOf(window.endDate().atTime(23, 59, 59));

        // 1. Order Financial Snapshots
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        where.add("ofs.recognition_state IN ('recognized_completed', 'partially_refunded', 'fully_refunded')");
        where.add("ofs.recognized_at BETWEEN ? AND ?");
        params.add(startTs);
        params.add(endTs);
        String joinSettle = "";
        if (storeId > 0) {
            where.add("ofs.store_id = ?");
            params.add(storeId);
        }
        if (!payMethod.isEmpty()) {
            where.add("ofs.payment_method = ?");
            params.add(payMethod);
        }
        if (!settleStatus.isEmpty() && !"all".equals(settleStatus)) {
            joinSettle = " JOIN merchant_ledger_entries mle_f ON mle_f.order_id = ofs.order_id AND mle_f.entry_type = 'order_receivable' "
                    + "JOIN merchant_settlement_periods msp_f ON msp_f.id = mle_f.settlement_period_id ";
            if ("unsettled".equals(settleStatus)) {
                where.add("msp_f.status IN ('open', 'closed_pending_payout', 'partially_paid')");
            } else if ("settled".equals(settleStatus)) {
                where.add("msp_f.status = 'paid'");
            } else {
                where.add("msp_f.status = ?");
                params.add(settleStatus);
            }
        }
        List<Map<String, Object>> snapRows = jdbc.queryForList("""
                SELECT ofs.recognized_at, ofs.items_gross_vnd, ofs.customer_payable_vnd,
                       ofs.merchant_funded_item_discount_vnd, ofs.merchant_funded_shipping_discount_vnd,
                       ofs.merchant_commission_vnd, ofs.customer_service_fee_gross_vnd,
                       ofs.shipping_fee_gross_vnd, ofs.driver_payable_vnd, ofs.delivery_spread_vnd,
                       ofs.platform_funded_discount_vnd, ofs.payment_cost_status,
                       ofs.payment_processing_cost_vnd, ofs.other_variable_cost_vnd, ofs.merchant_payable_vnd
                FROM order_financial_snapshots ofs
                """ + joinSettle + " WHERE " + String.join(" AND ", where), params.toArray());
        for (Map<String, Object> r : snapRows) {
            LocalDate d = FinanceHelpers.objToLocalDate(r.get("recognized_at"));
            if (d == null) continue;
            DayBucket b = daysMap.get(d.toString());
            if (b == null) continue;
            b.completedOrdersCount++;
            b.itemsGrossVnd += FinanceHelpers.asLong(r.get("items_gross_vnd"));
            b.completedOrderValueVnd += FinanceHelpers.asLong(r.get("customer_payable_vnd"));
            b.merchantFundedDiscountVnd += FinanceHelpers.asLong(r.get("merchant_funded_item_discount_vnd"))
                    + FinanceHelpers.asLong(r.get("merchant_funded_shipping_discount_vnd"));
            b.merchantCommissionVnd += FinanceHelpers.asLong(r.get("merchant_commission_vnd"));
            b.customerServiceFeeVnd += FinanceHelpers.asLong(r.get("customer_service_fee_gross_vnd"));
            b.shippingFeeGrossVnd += FinanceHelpers.asLong(r.get("shipping_fee_gross_vnd"));
            b.driverPayableOrdersVnd += FinanceHelpers.asLong(r.get("driver_payable_vnd"));
            b.deliverySpreadVnd += FinanceHelpers.asLong(r.get("delivery_spread_vnd"));
            b.platformPromoCostVnd += FinanceHelpers.asLong(r.get("platform_funded_discount_vnd"));
            if ("known".equalsIgnoreCase(FinanceHelpers.str(r.get("payment_cost_status")))) {
                b.knownPaymentProcessingCostVnd += FinanceHelpers.asLong(r.get("payment_processing_cost_vnd"));
            } else {
                b.unknownPaymentCostOrderCount++;
            }
            b.otherVariableCostVnd += FinanceHelpers.asLong(r.get("other_variable_cost_vnd"));
            b.merchantReceivableEarnedVnd += FinanceHelpers.asLong(r.get("merchant_payable_vnd"));
        }

        // 2. Platform Financial Entries
        if (settleStatus.isEmpty() || "all".equals(settleStatus)) {
            List<String> pWhere = new ArrayList<>();
            List<Object> pParams = new ArrayList<>();
            pWhere.add("pfe.effective_at BETWEEN ? AND ?");
            pParams.add(startTs);
            pParams.add(endTs);
            String pJoin = "";
            if (storeId > 0) {
                pWhere.add("pfe.store_id = ?");
                pParams.add(storeId);
            }
            if (!payMethod.isEmpty()) {
                pJoin = " LEFT JOIN orders o_pm ON o_pm.id = pfe.order_id";
                pWhere.add("(pfe.order_id IS NOT NULL AND o_pm.payment_method = ?)");
                pParams.add(payMethod);
            }
            List<Map<String, Object>> platRows = jdbc.queryForList("""
                    SELECT pfe.effective_at, pfe.entry_category, pfe.signed_revenue_vnd, pfe.signed_cost_vnd,
                           pfe.signed_cash_in_vnd, pfe.signed_cash_out_vnd
                    FROM platform_financial_entries pfe
                    """ + pJoin + " WHERE " + String.join(" AND ", pWhere), pParams.toArray());
            for (Map<String, Object> r : platRows) {
                LocalDate d = FinanceHelpers.objToLocalDate(r.get("effective_at"));
                if (d == null) continue;
                DayBucket b = daysMap.get(d.toString());
                if (b == null) continue;
                String cat = FinanceHelpers.str(r.get("entry_category"));
                switch (cat) {
                    case "fee_reversal" -> b.feeReversalsVnd += Math.abs(FinanceHelpers.asLong(r.get("signed_revenue_vnd")));
                    case "driver_incentive_cost" -> b.driverIncentiveCostVnd += FinanceHelpers.asLong(r.get("signed_cost_vnd"));
                    case "platform_refund_cost" -> b.platformRefundCostVnd += FinanceHelpers.asLong(r.get("signed_cost_vnd"));
                    case "manual_adjustment" -> b.otherVariableCostVnd += FinanceHelpers.asLong(r.get("signed_cost_vnd"));
                    default -> { }
                }
                b.actualCashInVnd += FinanceHelpers.asLong(r.get("signed_cash_in_vnd"));
                b.actualCashOutVnd += FinanceHelpers.asLong(r.get("signed_cash_out_vnd"));
            }
        }

        // 3. Legacy unallocated orders
        List<String> lWhere = new ArrayList<>();
        List<Object> lParams = new ArrayList<>();
        lWhere.add("o.status = 'completed'");
        lWhere.add("COALESCE(o.delivered_at, o.placed_at, o.created_at) BETWEEN ? AND ?");
        lParams.add(startTs);
        lParams.add(endTs);
        lWhere.add("(ofs.id IS NULL OR ofs.recognition_state = 'legacy_unallocated')");
        if (storeId > 0) {
            lWhere.add("o.store_id = ?");
            lParams.add(storeId);
        }
        if (!payMethod.isEmpty()) {
            lWhere.add("o.payment_method = ?");
            lParams.add(payMethod);
        }
        List<Map<String, Object>> legRows = jdbc.queryForList("""
                SELECT COALESCE(o.delivered_at, o.placed_at, o.created_at) AS eff_dt, o.total_amount
                FROM orders o
                LEFT JOIN order_financial_snapshots ofs ON ofs.order_id = o.id
                WHERE \s""" + String.join(" AND ", lWhere), lParams.toArray());
        for (Map<String, Object> r : legRows) {
            LocalDate d = FinanceHelpers.objToLocalDate(r.get("eff_dt"));
            if (d == null) continue;
            DayBucket b = daysMap.get(d.toString());
            if (b == null) continue;
            b.legacyUnallocatedCount++;
            b.legacyUnallocatedGmvVnd += FinanceHelpers.asLong(r.get("total_amount"));
        }

        DayBucket totals = new DayBucket("TOTAL");
        List<Map<String, Object>> dailyList = new ArrayList<>();
        for (DayBucket d : daysMap.values()) {
            d.netPlatformFeeRevenueVnd = d.merchantCommissionVnd + d.customerServiceFeeVnd + d.deliverySpreadVnd - d.feeReversalsVnd;
            d.totalKnownCostVnd = d.platformPromoCostVnd + d.knownPaymentProcessingCostVnd
                    + d.driverIncentiveCostVnd + d.platformRefundCostVnd + d.otherVariableCostVnd;
            d.provisionalContributionMarginVnd = d.netPlatformFeeRevenueVnd
                    - (d.platformPromoCostVnd + d.driverIncentiveCostVnd + d.platformRefundCostVnd + d.otherVariableCostVnd);
            Long dayFinal = d.unknownPaymentCostOrderCount == 0
                    ? (d.provisionalContributionMarginVnd - d.knownPaymentProcessingCostVnd) : null;
            totals.add(d);
            dailyList.add(d.toMap(dayFinal));
        }

        Long totalFinal = totals.unknownPaymentCostOrderCount == 0
                ? (totals.provisionalContributionMarginVnd - totals.knownPaymentProcessingCostVnd) : null;
        return new AggregatedReport(totals, totalFinal, dailyList);
    }

    private static long parsePositiveLong(String s) {
        if (s == null || s.isBlank() || !s.trim().matches("\\d+")) return 0L;
        return Long.parseLong(s.trim());
    }

    private static void appendCsvRow(StringBuilder sb, List<Object> cols) {
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(FinanceHelpers.csvCell(cols.get(i)));
        }
        sb.append('\n');
    }
}
