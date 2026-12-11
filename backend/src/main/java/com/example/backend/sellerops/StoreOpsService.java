package com.example.backend.sellerops;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.ActorCapabilities;
import com.example.backend.sellerops.SellerOpsDtos.MerchantVoucherRequest;
import com.example.backend.sellerops.SellerOpsDtos.MerchantVoucherView;
import com.example.backend.sellerops.SellerOpsDtos.PauseStoreRequest;
import com.example.backend.sellerops.SellerOpsDtos.StoreScheduleRequest;
import com.example.backend.sellerops.SellerOpsDtos.StoreStaffView;
import com.example.backend.sellerops.SellerOpsDtos.UpsertStaffRequest;
import com.example.backend.sellerops.SellerOpsDtos.WeeklyHourRequest;
import com.example.backend.sellerops.SellerOpsDtos.WeeklyHourView;
import java.math.BigDecimal;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service quản lý lịch mở cửa, tạm nghỉ nhận đơn, nhân sự và voucher của quán. */
@Service
public class StoreOpsService {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter SQL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter HH_MM_LABEL = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern HH_MM = Pattern.compile("^\\d{2}:\\d{2}$");
    private static final Pattern HH_MM_EXTRACT = Pattern.compile("^(\\d{1,2}):(\\d{2})");

    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;

    public StoreOpsService(JdbcTemplate jdbc, StoreCapabilityService capabilityService) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
    }

    // =========================================================================
    // STORE HOURS & PAUSE
    // =========================================================================

    public List<WeeklyHourView> getStoreWeeklySchedule(long storeId) {
        List<Map<String, Object>> storeRows = jdbc.queryForList(
                "SELECT open_time, close_time FROM stores WHERE id = ? AND deleted_at IS NULL LIMIT 1", storeId);
        String defOpen = "08:00";
        String defClose = "22:00";
        if (!storeRows.isEmpty()) {
            defOpen = shortTime(storeRows.getFirst().get("open_time"), "08:00");
            defClose = shortTime(storeRows.getFirst().get("close_time"), "22:00");
        }

        List<Map<String, Object>> hourRows = jdbc.queryForList(
                "SELECT weekday, is_closed, open_time, close_time, break_start, break_end "
                        + "FROM store_opening_hours WHERE store_id = ? ORDER BY weekday ASC", storeId);
        Map<Integer, WeeklyHourView> byDay = new LinkedHashMap<>();
        for (Map<String, Object> r : hourRows) {
            int wd = ((Number) r.get("weekday")).intValue();
            boolean isClosed = asBool(r.get("is_closed"));
            String openT = shortTime(r.get("open_time"), defOpen);
            String closeT = shortTime(r.get("close_time"), defClose);
            String bStart = r.get("break_start") != null ? shortTime(r.get("break_start"), null) : null;
            String bEnd = r.get("break_end") != null ? shortTime(r.get("break_end"), null) : null;
            byDay.put(wd, new WeeklyHourView(wd, isClosed, openT, closeT, bStart, bEnd, true));
        }

        List<WeeklyHourView> result = new ArrayList<>(7);
        for (int wd = 0; wd <= 6; wd++) {
            result.add(byDay.getOrDefault(wd,
                    new WeeklyHourView(wd, false, defOpen, defClose, null, null, false)));
        }
        return result;
    }

    @Transactional
    public List<WeeklyHourView> saveStoreSchedule(FirebasePrincipal p, long storeId, StoreScheduleRequest req) {
        if (!capabilityService.canManageStore(p, storeId, List.of("owner", "manager"))) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền cập nhật lịch hoạt động của cửa hàng này.", "STORE_FORBIDDEN");
        }
        if (req != null) {
            if (req.avgPrepMinutes() != null) {
                int prep = Math.max(5, Math.min(180, req.avgPrepMinutes()));
                jdbc.update("UPDATE stores SET avg_prep_minutes = ? WHERE id = ?", prep, storeId);
            }
            if (req.closedUntil() != null) {
                String cu = req.closedUntil().trim();
                String reason = req.closureReason() != null ? req.closureReason().trim() : "";
                if (reason.length() > 255) reason = reason.substring(0, 255);
                if (cu.isEmpty()) {
                    jdbc.update("UPDATE stores SET closed_until = NULL, closure_reason = NULL WHERE id = ?", storeId);
                } else {
                    Timestamp ts = parseFlexibleTimestamp(cu, "Thời điểm đóng cửa tạm thời không hợp lệ.", "INVALID_CLOSED_UNTIL");
                    jdbc.update("UPDATE stores SET closed_until = ?, closure_reason = ? WHERE id = ?",
                            ts, reason.isEmpty() ? null : reason, storeId);
                }
            }
            if (req.weeklyHours() != null) {
                for (WeeklyHourRequest day : req.weeklyHours()) {
                    if (day == null || day.weekday() == null) continue;
                    int wd = day.weekday();
                    if (wd < 0 || wd > 6) continue;
                    String openT = (day.openTime() != null && HH_MM.matcher(day.openTime().trim()).matches())
                            ? day.openTime().trim() : "08:00";
                    String closeT = (day.closeTime() != null && HH_MM.matcher(day.closeTime().trim()).matches())
                            ? day.closeTime().trim() : "22:00";
                    boolean isClosed = Boolean.TRUE.equals(day.isClosed());
                    String bStart = (day.breakStart() != null && HH_MM.matcher(day.breakStart().trim()).matches())
                            ? day.breakStart().trim() : null;
                    String bEnd = (day.breakEnd() != null && HH_MM.matcher(day.breakEnd().trim()).matches())
                            ? day.breakEnd().trim() : null;

                    if (!isClosed && parseMinutes(openT, 480) >= parseMinutes(closeT, 1320)) {
                        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Giờ mở cửa phải sớm hơn giờ đóng cửa (thứ " + wd + ").", "INVALID_OPEN_HOURS");
                    }
                    if ((bStart != null) != (bEnd != null)) {
                        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Khoảng nghỉ giữa ca cần có đủ giờ bắt đầu và kết thúc.", "INVALID_BREAK_HOURS");
                    }
                    if (bStart != null && parseMinutes(bStart, 0) >= parseMinutes(bEnd, 0)) {
                        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Giờ bắt đầu nghỉ phải sớm hơn giờ kết thúc nghỉ.", "INVALID_BREAK_HOURS");
                    }

                    jdbc.update("DELETE FROM store_opening_hours WHERE store_id = ? AND weekday = ?", storeId, wd);
                    jdbc.update("""
                            INSERT INTO store_opening_hours(store_id, weekday, is_closed, open_time, close_time, break_start, break_end)
                            VALUES(?, ?, ?, ?, ?, ?, ?)
                            """,
                            storeId, wd, isClosed,
                            Time.valueOf(openT + ":00"),
                            Time.valueOf(closeT + ":00"),
                            bStart != null ? Time.valueOf(bStart + ":00") : null,
                            bEnd != null ? Time.valueOf(bEnd + ":00") : null);
                }
            }
        }
        return getStoreWeeklySchedule(storeId);
    }

    @Transactional
    public Map<String, Object> pauseStore(FirebasePrincipal p, long storeId, PauseStoreRequest req) {
        capabilityService.requireCapability(p, storeId, "canManageOrders",
                "STORE_FORBIDDEN", "Bạn không có quyền tạm ngừng hoặc mở lại nhận đơn của quán.");

        List<Map<String, Object>> storeRows = jdbc.queryForList(
                "SELECT id, name, status, is_open, open_time, close_time, closed_until, closure_reason "
                        + "FROM stores WHERE id = ? AND deleted_at IS NULL LIMIT 1", storeId);
        if (storeRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy cửa hàng.", "STORE_NOT_FOUND");
        }
        Map<String, Object> store = storeRows.getFirst();
        if (!"active".equalsIgnoreCase(String.valueOf(store.getOrDefault("status", "active")))) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Cửa hàng đang bị quản trị viên tạm khóa nên không thể tự mở nhận đơn.", "STORE_LOCKED_BY_ADMIN");
        }

        LocalDateTime nowVn = LocalDateTime.now(VN_ZONE);
        String preset = req != null && req.preset() != null ? req.preset().trim().toLowerCase(Locale.ROOT) : "";
        String reason = req != null && req.reason() != null ? req.reason().trim() : "";
        if (reason.length() > 255) reason = reason.substring(0, 255);

        LocalDateTime closedUntilLdt = null;
        String logTitle;
        String logDesc;

        if ("resume".equals(preset) || "open".equals(preset)) {
            logTitle = "Mở lại nhận đơn";
            logDesc = "Cửa hàng đã mở lại trạng thái nhận đơn theo lịch bán.";
        } else if ("15m".equals(preset) || "30m".equals(preset) || "60m".equals(preset)) {
            int mins = Integer.parseInt(preset.substring(0, preset.length() - 1));
            closedUntilLdt = nowVn.plusMinutes(mins);
            logTitle = "Tạm ngừng nhận đơn " + mins + " phút";
            logDesc = "Tạm nghỉ đến " + closedUntilLdt.format(HH_MM_LABEL) + (reason.isEmpty() ? "" : " (" + reason + ")");
        } else if ("end_of_day".equals(preset) || "today".equals(preset)) {
            closedUntilLdt = LocalDate.now(VN_ZONE).atTime(23, 59, 59);
            logTitle = "Tạm ngừng nhận đơn đến hết hôm nay";
            logDesc = "Tạm nghỉ đến 23:59 hôm nay" + (reason.isEmpty() ? "" : " (" + reason + ")");
        } else if (req != null && req.minutes() != null) {
            int mins = Math.max(5, Math.min(720, req.minutes()));
            closedUntilLdt = nowVn.plusMinutes(mins);
            logTitle = "Tạm ngừng nhận đơn " + mins + " phút";
            logDesc = "Tạm nghỉ đến " + closedUntilLdt.format(HH_MM_LABEL) + (reason.isEmpty() ? "" : " (" + reason + ")");
        } else {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Lựa chọn tạm ngừng không hợp lệ. Chỉ hỗ trợ: 15m, 30m, 60m, end_of_day, resume.",
                    "INVALID_PAUSE_PRESET");
        }

        Timestamp closedTs = closedUntilLdt != null ? Timestamp.valueOf(closedUntilLdt) : null;
        String savedReason = (closedUntilLdt != null && !reason.isEmpty()) ? reason : null;
        jdbc.update("UPDATE stores SET is_open = TRUE, closed_until = ?, closure_reason = ?, updated_at = ? WHERE id = ?",
                closedTs, savedReason, Timestamp.valueOf(nowVn), storeId);

        jdbc.update("""
                INSERT INTO activity_logs(actor_user_id, store_id, type, title, description, created_at)
                VALUES(?, ?, 'store_status', ?, ?, ?)
                """, p.userId(), storeId, logTitle, logDesc, Timestamp.valueOf(nowVn));

        String closedStr = closedUntilLdt != null ? closedUntilLdt.format(SQL_DT) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("storeId", Long.toString(storeId));
        out.put("isOpen", true);
        out.put("closedUntil", closedStr);
        out.put("closureReason", savedReason);
        if (closedUntilLdt != null && closedUntilLdt.isAfter(nowVn)) {
            out.put("operationalStatus", "PAUSED");
            out.put("operationalStatusLabel", "Tạm nghỉ đến " + closedUntilLdt.format(HH_MM_LABEL));
            out.put("isAcceptingImmediate", false);
            out.put("pausedUntil", closedStr);
        } else {
            out.put("operationalStatus", "OPEN");
            out.put("operationalStatusLabel", "Đang nhận đơn");
            out.put("isAcceptingImmediate", true);
            out.put("pausedUntil", null);
        }
        return out;
    }

    // =========================================================================
    // STORE STAFF RBAC MANAGEMENT
    // =========================================================================

    public List<StoreStaffView> listStoreStaff(FirebasePrincipal p, long storeId) {
        if (!capabilityService.hasCapability(p, storeId, "canManageStaff")
                && !capabilityService.canManageStore(p, storeId, List.of("owner", "manager"))) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Bạn không có quyền xem danh sách nhân sự của quán.", "FORBIDDEN");
        }
        return queryStaffRows(storeId);
    }

    @Transactional
    public List<StoreStaffView> upsertStoreStaff(FirebasePrincipal p, long storeId, UpsertStaffRequest req) {
        capabilityService.requireCapability(p, storeId, "canManageStaff",
                "OWNER_REQUIRED", "Chỉ chủ quán hoặc người có quyền quản lý nhân sự mới được phân quyền nhân viên.");
        String email = req != null && req.email() != null ? req.email().trim() : "";
        String staffRole = req != null && req.staffRole() != null ? req.staffRole().trim().toLowerCase(Locale.ROOT) : "staff";
        if (!Set.of("manager", "staff").contains(staffRole)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vai trò nhân sự chỉ nhận manager hoặc staff.", "INVALID_STAFF_ROLE");
        }
        if (email.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập email tài khoản nhân viên.", "EMAIL_REQUIRED");
        }
        List<Long> userIds = jdbc.query(
                "SELECT id FROM users WHERE email = ? AND deleted_at IS NULL LIMIT 1",
                (rs, n) -> rs.getLong(1), email);
        if (userIds.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Không tìm thấy tài khoản FoodHub với email này.", "STAFF_USER_NOT_FOUND");
        }
        long targetUserId = userIds.getFirst();
        ActorCapabilities actorCaps = capabilityService.getActorCapabilities(p, storeId);
        if (!actorCaps.isOwner() && targetUserId == p.userId()) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Nhân viên không được phép tự thay đổi quyền của chính mình.", "SELF_ESCALATION_FORBIDDEN");
        }

        boolean isManager = "manager".equals(staffRole);
        boolean canOrders = req.canManageOrders() != null ? req.canManageOrders() : true;
        boolean canMenu = req.canManageMenu() != null ? req.canManageMenu() : isManager;
        boolean canFinance = req.canViewFinance() != null ? req.canViewFinance() : isManager;
        boolean canStaff = actorCaps.isOwner() && Boolean.TRUE.equals(req.canManageStaff());

        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, staff_role FROM store_staff WHERE store_id = ? AND user_id = ? LIMIT 1",
                storeId, targetUserId);
        if (!existing.isEmpty()) {
            String curRole = String.valueOf(existing.getFirst().getOrDefault("staff_role", "")).toLowerCase(Locale.ROOT);
            if ("owner".equals(curRole)) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Không thể hạ quyền tài khoản chủ quán.", "CANNOT_MODIFY_OWNER");
            }
            long rowId = ((Number) existing.getFirst().get("id")).longValue();
            jdbc.update("""
                    UPDATE store_staff
                    SET staff_role = ?, can_manage_orders = ?, can_manage_menu = ?,
                        can_view_finance = ?, can_manage_staff = ?, is_active = TRUE
                    WHERE id = ?
                    """, staffRole, canOrders, canMenu, canFinance, canStaff, rowId);
        } else {
            jdbc.update("""
                    INSERT INTO store_staff(store_id, user_id, staff_role, can_manage_orders, can_manage_menu, can_view_finance, can_manage_staff, is_active)
                    VALUES(?, ?, ?, ?, ?, ?, ?, TRUE)
                    """, storeId, targetUserId, staffRole, canOrders, canMenu, canFinance, canStaff);
        }
        return queryStaffRows(storeId);
    }

    @Transactional
    public void removeStoreStaff(FirebasePrincipal p, long storeId, long staffId) {
        capabilityService.requireCapability(p, storeId, "canManageStaff",
                "OWNER_REQUIRED", "Chỉ chủ quán hoặc người có quyền quản lý nhân sự mới được gỡ nhân viên.");
        jdbc.update("UPDATE store_staff SET is_active = FALSE WHERE id = ? AND store_id = ? AND staff_role <> 'owner'",
                staffId, storeId);
    }

    private List<StoreStaffView> queryStaffRows(long storeId) {
        return jdbc.query("""
                SELECT ss.id, ss.user_id, ss.staff_role, ss.is_active, ss.created_at,
                       ss.can_manage_orders, ss.can_manage_menu, ss.can_view_finance, ss.can_manage_staff,
                       u.firebase_uid, u.name, u.email, u.phone
                FROM store_staff ss
                JOIN users u ON u.id = ss.user_id
                WHERE ss.store_id = ?
                ORDER BY ss.is_active DESC, ss.id ASC
                """, (rs, n) -> {
            String sr = String.valueOf(rs.getString("staff_role")).toLowerCase(Locale.ROOT);
            boolean isOwnerRole = "owner".equals(sr);
            boolean isManager = "manager".equals(sr);
            boolean canOrders = rs.getObject("can_manage_orders") != null ? rs.getBoolean("can_manage_orders") : true;
            boolean canMenu = rs.getObject("can_manage_menu") != null ? rs.getBoolean("can_manage_menu") : (isOwnerRole || isManager);
            boolean canFinance = rs.getObject("can_view_finance") != null ? rs.getBoolean("can_view_finance") : (isOwnerRole || isManager);
            boolean canStaff = rs.getObject("can_manage_staff") != null ? rs.getBoolean("can_manage_staff") : isOwnerRole;
            Timestamp ca = rs.getTimestamp("created_at");
            return new StoreStaffView(
                    Long.toString(rs.getLong("id")),
                    Long.toString(rs.getLong("user_id")),
                    rs.getString("firebase_uid") != null ? rs.getString("firebase_uid") : "",
                    rs.getString("name") != null ? rs.getString("name") : "",
                    rs.getString("email") != null ? rs.getString("email") : "",
                    rs.getString("phone") != null ? rs.getString("phone") : "",
                    sr,
                    canOrders,
                    canMenu,
                    canFinance,
                    canStaff,
                    rs.getBoolean("is_active"),
                    ca != null ? ca.toLocalDateTime().format(SQL_DT) : ""
            );
        }, storeId);
    }

    // =========================================================================
    // MERCHANT-SPONSORED VOUCHERS
    // =========================================================================

    public List<MerchantVoucherView> listMerchantVouchers(FirebasePrincipal p, long storeId) {
        assertCanManageVouchers(p, storeId);
        return jdbc.query("SELECT * FROM vouchers WHERE store_id = ? ORDER BY created_at DESC, id DESC",
                (rs, n) -> mapVoucher(rs), storeId);
    }

    @Transactional
    public MerchantVoucherView createMerchantVoucher(FirebasePrincipal p, long storeId, MerchantVoucherRequest req) {
        assertCanManageVouchers(p, storeId);
        String rawCode = req != null && req.code() != null ? req.code().trim().replaceAll("[^A-Za-z0-9_-]", "").toUpperCase(Locale.ROOT) : "";
        if (rawCode.length() < 3 || rawCode.length() > 32) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Mã khuyến mãi phải gồm 3–32 ký tự chữ hoặc số (không dấu, không khoảng trắng).",
                    "INVALID_VOUCHER_CODE");
        }
        String title = req.title() != null ? req.title().trim() : "";
        if (title.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Vui lòng nhập tiêu đề ưu đãi.", "INVALID_VOUCHER_TITLE");
        }
        String type = req.type() != null ? req.type().trim().toLowerCase(Locale.ROOT) : "percentage";
        if (!Set.of("percentage", "fixed", "free_shipping").contains(type)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Loại giảm giá không hợp lệ (percentage, fixed, free_shipping).", "INVALID_VOUCHER_TYPE");
        }
        BigDecimal value = req.value() != null ? req.value() : BigDecimal.ZERO;
        if ("percentage".equals(type) && (value.compareTo(BigDecimal.ZERO) <= 0 || value.compareTo(new BigDecimal("90")) > 0)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Mức giảm theo phần trăm phải từ 1% đến 90%.", "INVALID_VOUCHER_VALUE");
        }
        if (!"percentage".equals(type) && value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Giá trị giảm giá phải lớn hơn 0đ.", "INVALID_VOUCHER_VALUE");
        }
        BigDecimal maxDiscount = (req.maxDiscount() != null && req.maxDiscount().compareTo(BigDecimal.ZERO) > 0)
                ? req.maxDiscount() : null;
        BigDecimal minOrder = (req.minOrderValue() != null && req.minOrderValue().compareTo(BigDecimal.ZERO) > 0)
                ? req.minOrderValue() : BigDecimal.ZERO;
        Integer usageLimit = (req.usageLimit() != null && req.usageLimit() > 0) ? req.usageLimit() : null;
        String desc = req.description() != null ? req.description().trim() : "";
        String imageUrl = req.imageUrl() != null ? req.imageUrl().trim() : "";
        Timestamp startTs = normalizeVoucherDate(req.startDate());
        Timestamp endTs = normalizeVoucherDate(req.endDate());
        boolean isActive = req.status() == null || "active".equalsIgnoreCase(req.status().trim());

        List<Long> dup = jdbc.query("SELECT id FROM vouchers WHERE code = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), rawCode);
        if (!dup.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Mã khuyến mãi \"" + rawCode + "\" đã tồn tại trên hệ thống. Vui lòng chọn mã khác.",
                    "DUPLICATE_VOUCHER_CODE");
        }

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO vouchers(store_id, funding_source, code, title, description, image_url,
                                         discount_type, discount_value, max_discount, min_order_amount,
                                         usage_limit, used_count, starts_at, ends_at, is_active)
                    VALUES(?, 'merchant', ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)
                    """, new String[]{"id"});
            ps.setLong(1, storeId);
            ps.setString(2, rawCode);
            ps.setString(3, title);
            if (desc.isEmpty()) ps.setNull(4, Types.VARCHAR); else ps.setString(4, desc);
            if (imageUrl.isEmpty()) ps.setNull(5, Types.VARCHAR); else ps.setString(5, imageUrl);
            ps.setString(6, type);
            ps.setBigDecimal(7, value);
            if (maxDiscount == null) ps.setNull(8, Types.DECIMAL); else ps.setBigDecimal(8, maxDiscount);
            ps.setBigDecimal(9, minOrder);
            if (usageLimit == null) ps.setNull(10, Types.INTEGER); else ps.setInt(10, usageLimit);
            if (startTs == null) ps.setNull(11, Types.TIMESTAMP); else ps.setTimestamp(11, startTs);
            if (endTs == null) ps.setNull(12, Types.TIMESTAMP); else ps.setTimestamp(12, endTs);
            ps.setBoolean(13, isActive);
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        return jdbc.query("SELECT * FROM vouchers WHERE id = ? LIMIT 1", (rs, n) -> mapVoucher(rs), id).getFirst();
    }

    @Transactional
    public MerchantVoucherView updateMerchantVoucher(FirebasePrincipal p, long storeId, long voucherId, MerchantVoucherRequest req) {
        assertCanManageVouchers(p, storeId);
        List<Map<String, Object>> curRows = jdbc.queryForList(
                "SELECT * FROM vouchers WHERE id = ? AND store_id = ? LIMIT 1", voucherId, storeId);
        if (curRows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Không tìm thấy mã khuyến mãi thuộc cửa hàng của bạn.", "VOUCHER_NOT_FOUND");
        }
        Map<String, Object> cur = curRows.getFirst();
        String title = (req != null && req.title() != null) ? req.title().trim() : String.valueOf(cur.get("title"));
        if (title.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Tiêu đề ưu đãi không được để trống.", "INVALID_VOUCHER_TITLE");
        }
        String desc = (req != null && req.description() != null) ? req.description().trim()
                : (cur.get("description") != null ? String.valueOf(cur.get("description")) : "");
        String type = (req != null && req.type() != null) ? req.type().trim().toLowerCase(Locale.ROOT)
                : String.valueOf(cur.get("discount_type"));
        if (!Set.of("percentage", "fixed", "free_shipping").contains(type)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Loại giảm giá không hợp lệ.", "INVALID_VOUCHER_TYPE");
        }
        BigDecimal value = (req != null && req.value() != null) ? req.value()
                : new BigDecimal(String.valueOf(cur.get("discount_value")));
        if ("percentage".equals(type) && (value.compareTo(BigDecimal.ZERO) <= 0 || value.compareTo(new BigDecimal("90")) > 0)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Mức giảm theo phần trăm phải từ 1% đến 90%.", "INVALID_VOUCHER_VALUE");
        }
        if (!"percentage".equals(type) && value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Giá trị giảm giá phải lớn hơn 0đ.", "INVALID_VOUCHER_VALUE");
        }
        BigDecimal maxDiscount = (req != null && req.maxDiscount() != null)
                ? (req.maxDiscount().compareTo(BigDecimal.ZERO) > 0 ? req.maxDiscount() : null)
                : (cur.get("max_discount") != null ? new BigDecimal(String.valueOf(cur.get("max_discount"))) : null);
        BigDecimal minOrder = (req != null && req.minOrderValue() != null)
                ? (req.minOrderValue().compareTo(BigDecimal.ZERO) > 0 ? req.minOrderValue() : BigDecimal.ZERO)
                : new BigDecimal(String.valueOf(cur.getOrDefault("min_order_amount", 0)));
        Integer usageLimit = (req != null && req.usageLimit() != null)
                ? (req.usageLimit() > 0 ? req.usageLimit() : null)
                : (cur.get("usage_limit") != null ? ((Number) cur.get("usage_limit")).intValue() : null);
        Timestamp startTs = (req != null && req.startDate() != null)
                ? normalizeVoucherDate(req.startDate()) : (Timestamp) cur.get("starts_at");
        Timestamp endTs = (req != null && req.endDate() != null)
                ? normalizeVoucherDate(req.endDate()) : (Timestamp) cur.get("ends_at");
        boolean isActive = (req != null && req.status() != null)
                ? "active".equalsIgnoreCase(req.status().trim()) : asBool(cur.get("is_active"));

        jdbc.update("""
                UPDATE vouchers
                SET title = ?, description = ?, discount_type = ?, discount_value = ?, max_discount = ?,
                    min_order_amount = ?, usage_limit = ?, starts_at = ?, ends_at = ?, is_active = ?
                WHERE id = ? AND store_id = ?
                """, title, desc.isEmpty() ? null : desc, type, value, maxDiscount,
                minOrder, usageLimit, startTs, endTs, isActive, voucherId, storeId);

        return jdbc.query("SELECT * FROM vouchers WHERE id = ? AND store_id = ? LIMIT 1",
                (rs, n) -> mapVoucher(rs), voucherId, storeId).getFirst();
    }

    @Transactional
    public void deleteMerchantVoucher(FirebasePrincipal p, long storeId, long voucherId) {
        assertCanManageVouchers(p, storeId);
        int affected = jdbc.update("DELETE FROM vouchers WHERE id = ? AND store_id = ?", voucherId, storeId);
        if (affected == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    "Không tìm thấy mã khuyến mãi thuộc cửa hàng của bạn.", "VOUCHER_NOT_FOUND");
        }
    }

    private void assertCanManageVouchers(FirebasePrincipal p, long storeId) {
        if (!capabilityService.hasCapability(p, storeId, "canManageStore")
                && !capabilityService.hasCapability(p, storeId, "canManageMenu")) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Tài khoản của bạn chưa được cấp quyền quản lý khuyến mãi của quán.",
                    "VOUCHER_MANAGE_FORBIDDEN");
        }
    }

    private static MerchantVoucherView mapVoucher(java.sql.ResultSet rs) throws java.sql.SQLException {
        Long stId = rs.getObject("store_id") != null ? rs.getLong("store_id") : null;
        String rawSrc = rs.getString("funding_source");
        String fSrc = rawSrc != null && !rawSrc.isBlank()
                ? rawSrc.toUpperCase(Locale.ROOT)
                : (stId != null ? "MERCHANT" : "PLATFORM");
        Timestamp sa = rs.getTimestamp("starts_at");
        Timestamp ea = rs.getTimestamp("ends_at");
        return new MerchantVoucherView(
                Long.toString(rs.getLong("id")),
                stId != null ? Long.toString(stId) : null,
                fSrc,
                rs.getString("code") != null ? rs.getString("code") : "",
                rs.getString("image_url") != null ? rs.getString("image_url") : "",
                rs.getString("discount_type") != null ? rs.getString("discount_type") : "percentage",
                rs.getDouble("discount_value"),
                rs.getObject("max_discount") != null ? rs.getDouble("max_discount") : 0.0,
                rs.getObject("min_order_amount") != null ? rs.getDouble("min_order_amount") : 0.0,
                rs.getInt("used_count"),
                rs.getObject("usage_limit") != null ? rs.getInt("usage_limit") : 0,
                rs.getString("description") != null ? rs.getString("description") : "",
                rs.getString("title") != null ? rs.getString("title") : "",
                rs.getBoolean("is_active") ? "active" : "expired",
                sa != null ? sa.toLocalDateTime().format(SQL_DT) : null,
                ea != null ? ea.toLocalDateTime().format(SQL_DT) : null
        );
    }

    private static Timestamp normalizeVoucherDate(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String s = raw.trim();
        if (s.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            return Timestamp.valueOf(s + " 23:59:59");
        }
        return parseFlexibleTimestamp(s, "Ngày giờ voucher không hợp lệ.", "INVALID_DATE");
    }

    private static Timestamp parseFlexibleTimestamp(String raw, String msg, String code) {
        String s = raw.trim().replace('T', ' ');
        if (s.length() == 16) s += ":00";
        if (s.length() > 19) s = s.substring(0, 19);
        try {
            return Timestamp.valueOf(s);
        } catch (IllegalArgumentException ex) {
            try {
                return Timestamp.valueOf(LocalDateTime.parse(raw.trim()));
            } catch (DateTimeParseException ex2) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, msg, code);
            }
        }
    }

    private static int parseMinutes(String hhmm, int fallback) {
        if (hhmm == null || hhmm.isBlank()) return fallback;
        Matcher m = HH_MM_EXTRACT.matcher(hhmm.trim());
        if (!m.find()) return fallback;
        int h = Math.max(0, Math.min(23, Integer.parseInt(m.group(1))));
        int min = Math.max(0, Math.min(59, Integer.parseInt(m.group(2))));
        return h * 60 + min;
    }

    private static String shortTime(Object val, String fallback) {
        if (val == null) return fallback;
        String s = String.valueOf(val);
        return s.length() >= 5 ? s.substring(0, 5) : s;
    }

    private static boolean asBool(Object val) {
        if (val instanceof Boolean b) return b;
        if (val instanceof Number n) return n.intValue() != 0;
        return false;
    }
}
