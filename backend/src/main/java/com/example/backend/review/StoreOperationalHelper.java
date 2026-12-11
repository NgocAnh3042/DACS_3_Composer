package com.example.backend.review;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import java.sql.Timestamp;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

public final class StoreOperationalHelper {
    public static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    public static final DateTimeFormatter SQL_DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern HTTPS_IMAGE_URL = Pattern.compile("^https://[a-zA-Z0-9._-]+(?:/[^\\s<>\"]*)?$");
    public static final int MAX_IMAGES = 5;

    private StoreOperationalHelper() { }

    public record OperationalStatus(
            String operationalStatus,
            String operationalStatusLabel,
            boolean isAcceptingImmediate,
            String pausedUntil,
            String closureReason) { }

    public static String nowVnString() {
        return ZonedDateTime.now(VN_ZONE).toLocalDateTime().format(SQL_DATETIME);
    }

    public static String formatTimestamp(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(SQL_DATETIME);
    }

    public static boolean canManageStore(JdbcTemplate jdbc, FirebasePrincipal actor, long storeId, List<String> allowedStaffRoles) {
        if (actor == null || storeId <= 0) return false;
        if ("admin".equals(actor.databaseRole())) return true;
        Long userId = actor.userId();
        if (userId == null || userId <= 0) return false;

        Integer owner = jdbc.query(
                "SELECT 1 FROM stores s JOIN merchants m ON m.id = s.merchant_id "
                        + "WHERE s.id = ? AND s.deleted_at IS NULL AND m.owner_user_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, storeId, userId);
        if (owner != null) return true;

        if (allowedStaffRoles != null && !allowedStaffRoles.isEmpty()) {
            String marks = String.join(",", java.util.Collections.nCopies(allowedStaffRoles.size(), "?"));
            List<Object> args = new ArrayList<>();
            args.add(storeId);
            args.add(userId);
            args.addAll(allowedStaffRoles);
            Integer staff = jdbc.query(
                    "SELECT 1 FROM store_staff WHERE store_id = ? AND user_id = ? AND is_active = TRUE AND staff_role IN (" + marks + ") LIMIT 1",
                    rs -> rs.next() ? 1 : null, args.toArray());
            return staff != null;
        }
        return false;
    }

    public static OperationalStatus computeOperationalStatus(
            JdbcTemplate jdbc, long storeId, String status, boolean isOpen, Timestamp closedUntil,
            String closureReason, String openTime, String closeTime) {
        String st = status == null ? "active" : status.toLowerCase(Locale.ROOT);
        String cleanReason = closureReason == null ? "" : closureReason.trim();
        ZonedDateTime now = ZonedDateTime.now(VN_ZONE);

        if (!"active".equals(st)) {
            return new OperationalStatus("ADMIN_LOCKED", "Quán đang bị tạm khóa", false, null,
                    cleanReason.isEmpty() ? "Cửa hàng đang bị tạm khóa bởi quản trị viên" : cleanReason);
        }
        if (closedUntil != null) {
            ZonedDateTime until = closedUntil.toLocalDateTime().atZone(VN_ZONE);
            if (until.isAfter(now)) {
                return new OperationalStatus("PAUSED",
                        "Tạm nghỉ đến " + until.format(DateTimeFormatter.ofPattern("HH:mm")),
                        false,
                        until.toLocalDateTime().format(SQL_DATETIME),
                        cleanReason.isEmpty() ? null : cleanReason);
            }
        }
        if (!isOpen) {
            return new OperationalStatus("CLOSED_MANUAL", "Đang tạm nghỉ", false, null,
                    cleanReason.isEmpty() ? null : cleanReason);
        }

        int weekday = now.getDayOfWeek().getValue() % 7;
        var dayRule = jdbc.query(
                "SELECT is_closed, open_time, close_time, break_start, break_end FROM store_opening_hours WHERE store_id = ? AND weekday = ? LIMIT 1",
                rs -> rs.next() ? new Object[] {
                        rs.getBoolean("is_closed"),
                        rs.getString("open_time"),
                        rs.getString("close_time"),
                        rs.getString("break_start"),
                        rs.getString("break_end")
                } : null,
                storeId, weekday);
        if (dayRule != null) {
            boolean dayClosed = (Boolean) dayRule[0];
            if (dayClosed) {
                return new OperationalStatus("OUTSIDE_HOURS", "Nghỉ bán hôm nay", false, null, null);
            }
            int minsNow = now.getHour() * 60 + now.getMinute();
            int openM = parseMinutes((String) dayRule[1], 480);
            int closeM = parseMinutes((String) dayRule[2], 1320);
            if (minsNow < openM || minsNow > closeM) {
                return new OperationalStatus("OUTSIDE_HOURS",
                        "Ngoài giờ bán (" + shortTime((String) dayRule[1], "08:00") + "–" + shortTime((String) dayRule[2], "22:00") + ")",
                        false, null, null);
            }
            String bStartStr = (String) dayRule[3];
            String bEndStr = (String) dayRule[4];
            if (bStartStr != null && !bStartStr.isBlank() && bEndStr != null && !bEndStr.isBlank()) {
                int bStart = parseMinutes(bStartStr, 0);
                int bEnd = parseMinutes(bEndStr, 0);
                if (minsNow >= bStart && minsNow < bEnd) {
                    return new OperationalStatus("BREAK", "Giờ nghỉ giữa ca đến " + shortTime(bEndStr, ""),
                            false, null, null);
                }
            }
        }
        return new OperationalStatus("OPEN", "Đang nhận đơn", true, null, null);
    }

    public static List<String> validateImageUrls(Object rawImages) {
        if (rawImages == null || "".equals(rawImages)) return List.of();
        if (!(rawImages instanceof List<?> list)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGES_FORMAT", "Danh sách ảnh đính kèm không hợp lệ.");
        }
        if (list.size() > MAX_IMAGES) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TOO_MANY_IMAGES",
                    "Mỗi khiếu nại đính kèm tối đa " + MAX_IMAGES + " ảnh minh họa.");
        }
        Set<String> clean = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof String raw)) continue;
            String url = raw.trim();
            if (url.isEmpty()) continue;
            if (url.length() > 1200 || !HTTPS_IMAGE_URL.matcher(url).matches()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_IMAGE_URL",
                        "URL ảnh đính kèm không hợp lệ (chỉ chấp nhận đường dẫn HTTPS an toàn).");
            }
            clean.add(url);
        }
        return List.copyOf(clean);
    }

    public static Double distanceKm(Double storeLat, Double storeLng, Double userLat, Double userLng) {
        if (storeLat == null || storeLng == null || userLat == null || userLng == null) return null;
        if (!Double.isFinite(storeLat) || !Double.isFinite(storeLng)
                || !Double.isFinite(userLat) || !Double.isFinite(userLng)) return null;
        if ((Math.abs(storeLat) < 0.0001 && Math.abs(storeLng) < 0.0001)
                || (Math.abs(userLat) < 0.0001 && Math.abs(userLng) < 0.0001)) return null;
        if (storeLat < -90 || storeLat > 90 || userLat < -90 || userLat > 90
                || storeLng < -180 || storeLng > 180 || userLng < -180 || userLng > 180) return null;
        double earthRadius = 6371.0;
        double dLat = Math.toRadians(userLat - storeLat);
        double dLng = Math.toRadians(userLng - storeLng);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(storeLat)) * Math.cos(Math.toRadians(userLat))
                * Math.pow(Math.sin(dLng / 2), 2);
        double raw = 2 * earthRadius * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return Math.round(Math.max(0.1, raw) * 10.0) / 10.0;
    }

    public static String deliveryEstimate(double distanceKm, Integer prepMinutes) {
        int prep = prepMinutes == null || prepMinutes <= 0 || prepMinutes >= 28
                ? 12 : Math.max(8, Math.min(25, prepMinutes));
        int travel = (int) Math.ceil(distanceKm * 2.5) + 3;
        int min = Math.max(12, prep + travel);
        int max = min + (distanceKm > 5.0 ? 7 : 5);
        return min + "–" + max + " phút";
    }

    public static double shippingFee(Double distanceKm, double baseDeliveryFee) {
        if (distanceKm == null || distanceKm <= 3.0) return baseDeliveryFee;
        int extraKm = Math.max(1, (int) Math.ceil(Math.round((distanceKm - 3.0) * 10000.0) / 10000.0 - 1e-9));
        return baseDeliveryFee + extraKm * 10000.0;
    }

    private static int parseMinutes(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            String trimmed = value.trim();
            LocalTime t = LocalTime.parse(trimmed.length() == 5 ? trimmed + ":00" : trimmed);
            return t.getHour() * 60 + t.getMinute();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static String shortTime(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String clean = value.trim();
        return clean.length() >= 5 ? clean.substring(0, 5) : clean;
    }
}
