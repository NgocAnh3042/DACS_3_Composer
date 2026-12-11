package com.example.backend.review;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FavoriteService {
    private final JdbcTemplate jdbc;
    private final double deliveryFee;

    public FavoriteService(JdbcTemplate jdbc, @Value("${foodhub.delivery-fee:15000}") double deliveryFee) {
        this.jdbc = jdbc;
        this.deliveryFee = deliveryFee;
    }

    public record FavoriteStoreItem(
            String id,
            String name,
            double rating,
            int ratingCount,
            String address,
            String deliveryTime,
            int avgPrepMinutes,
            String distance,
            Double distanceKm,
            double shippingFee,
            String description,
            String coverImage,
            String avatarUrl,
            String openTime,
            String closeTime,
            String closedUntil,
            boolean isOpen,
            boolean isActive,
            String operationalStatus,
            String operationalStatusLabel,
            boolean isAcceptingImmediate,
            String statusNotice,
            String favoritedAt) { }

    public record FavoriteToggleResponse(boolean ok, boolean isFavorite, String restaurantId) { }

    public List<FavoriteStoreItem> list(FirebasePrincipal principal, String lat, String lng) {
        long userId = requireUserId(principal);
        Double uLat = numeric(lat);
        Double uLng = numeric(lng);

        return jdbc.query(
                "SELECT f.created_at AS favorited_at, "
                        + "s.id, s.name, s.rating_avg, s.rating_count, s.address_line, s.avg_prep_minutes, "
                        + "s.latitude, s.longitude, s.description, s.cover_url, s.logo_url, "
                        + "s.open_time, s.close_time, s.is_open, s.status, s.deleted_at, s.closed_until, s.closure_reason "
                        + "FROM favorites f JOIN stores s ON s.id = f.store_id "
                        + "WHERE f.user_id = ? ORDER BY f.created_at DESC",
                (rs, rowNum) -> {
                    long storeId = rs.getLong("id");
                    String status = rs.getString("status");
                    Timestamp deletedAt = rs.getTimestamp("deleted_at");
                    boolean isActive = "active".equals(status) && deletedAt == null;
                    boolean isOpenFlag = rs.getBoolean("is_open");
                    Timestamp closedUntil = rs.getTimestamp("closed_until");
                    String closureReason = rs.getString("closure_reason");
                    String openTime = nonNull(rs.getString("open_time"));
                    String closeTime = nonNull(rs.getString("close_time"));

                    StoreOperationalHelper.OperationalStatus opState = isActive
                            ? StoreOperationalHelper.computeOperationalStatus(jdbc, storeId, status, isOpenFlag,
                                    closedUntil, closureReason, openTime, closeTime)
                            : new StoreOperationalHelper.OperationalStatus("CLOSED", "Ngừng hoạt động", false, null, null);

                    Double sLat = rs.getObject("latitude") != null ? rs.getDouble("latitude") : null;
                    Double sLng = rs.getObject("longitude") != null ? rs.getDouble("longitude") : null;
                    Double km = StoreOperationalHelper.distanceKm(sLat, sLng, uLat, uLng);
                    Integer prepRaw = rs.getObject("avg_prep_minutes") != null ? rs.getInt("avg_prep_minutes") : null;
                    int prep = prepRaw == null ? 20 : prepRaw;
                    String deliveryTime = km != null
                            ? StoreOperationalHelper.deliveryEstimate(km, prepRaw)
                            : Integer.toString(prep);
                    String statusNotice = !isActive
                            ? "Quán hiện tạm ngừng hoạt động"
                            : (!opState.isAcceptingImmediate() ? opState.operationalStatusLabel() : null);

                    return new FavoriteStoreItem(
                            Long.toString(storeId),
                            nonNull(rs.getString("name")),
                            rs.getDouble("rating_avg"),
                            rs.getInt("rating_count"),
                            nonNull(rs.getString("address_line")),
                            deliveryTime,
                            prep,
                            km != null ? String.format(Locale.US, "%.1f km", km) : "",
                            km,
                            StoreOperationalHelper.shippingFee(km, deliveryFee),
                            nonNull(rs.getString("description")),
                            nonNull(rs.getString("cover_url")),
                            nonNull(rs.getString("logo_url")),
                            openTime,
                            closeTime,
                            opState.pausedUntil(),
                            isActive && isOpenFlag,
                            isActive,
                            opState.operationalStatus(),
                            opState.operationalStatusLabel(),
                            opState.isAcceptingImmediate(),
                            statusNotice,
                            StoreOperationalHelper.formatTimestamp(rs.getTimestamp("favorited_at")));
                },
                userId);
    }

    @Transactional
    public FavoriteToggleResponse add(FirebasePrincipal principal, Map<String, Object> body) {
        long userId = requireUserId(principal);
        long storeId = parseStoreId(body);
        if (storeId <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_STORE_ID", "Mã cửa hàng không hợp lệ.");
        }
        var store = jdbc.query(
                "SELECT id, status, deleted_at FROM stores WHERE id = ? LIMIT 1",
                rs -> rs.next() ? new Object[] { rs.getString("status"), rs.getTimestamp("deleted_at") } : null,
                storeId);
        if (store == null || store[1] != null || !"active".equals(store[0])) {
            throw new ApiException(HttpStatus.CONFLICT, "STORE_INACTIVE", "Cửa hàng không tồn tại hoặc đã ngừng hoạt động.");
        }
        Integer exists = jdbc.query(
                "SELECT 1 FROM favorites WHERE user_id = ? AND store_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, userId, storeId);
        if (exists == null) {
            jdbc.update("INSERT INTO favorites (user_id, store_id, created_at) VALUES (?, ?, CURRENT_TIMESTAMP)",
                    userId, storeId);
        }
        return new FavoriteToggleResponse(true, true, Long.toString(storeId));
    }

    @Transactional
    public FavoriteToggleResponse remove(FirebasePrincipal principal, long storeId) {
        long userId = requireUserId(principal);
        jdbc.update("DELETE FROM favorites WHERE user_id = ? AND store_id = ?", userId, storeId);
        return new FavoriteToggleResponse(true, false, Long.toString(storeId));
    }

    private static long parseStoreId(Map<String, Object> body) {
        if (body == null) return 0;
        Object raw = body.get("restaurantId") != null ? body.get("restaurantId") : body.get("storeId");
        if (raw == null) return 0;
        try {
            return Long.parseLong(raw.toString().trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static long requireUserId(FirebasePrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ tài khoản");
        }
        return principal.userId();
    }

    private static Double numeric(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Double.valueOf(value.trim()); } catch (NumberFormatException ignored) { return null; }
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
