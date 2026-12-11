package com.example.backend.review;

import com.example.backend.review.ReviewDtos.DishReviewItemDto;
import com.example.backend.review.ReviewDtos.EligibleOrderDto;
import com.example.backend.review.ReviewDtos.ReviewListItemDto;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ReviewRepository {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ReviewRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record OrderTarget(long id, long customerId, long storeId, String status, Long driverId) { }
    public record OrderItemRow(long id, long dishId, String dishName) { }
    public record DishRow(long id, long storeId, String name, double ratingAvg, int ratingCount) { }
    public record EligibleDishOrder(long orderId, long orderItemId, long storeId) { }
    public record ExistingReviewRow(String table, long id, long orderId, long storeId, Long driverId, Long dishId) { }

    public OrderTarget findOrderWithDelivery(long orderId) {
        return jdbc.query(
                "SELECT o.id, o.customer_id, o.store_id, o.status, de.driver_id "
                        + "FROM orders o LEFT JOIN deliveries de ON de.order_id = o.id WHERE o.id = ? LIMIT 1",
                rs -> rs.next() ? new OrderTarget(
                        rs.getLong("id"), rs.getLong("customer_id"), rs.getLong("store_id"),
                        rs.getString("status"), rs.getObject("driver_id") != null ? rs.getLong("driver_id") : null)
                        : null,
                orderId);
    }

    public List<OrderItemRow> findOrderItemsWithDish(long orderId) {
        return jdbc.query(
                "SELECT id, dish_id, dish_name FROM order_items WHERE order_id = ? AND dish_id IS NOT NULL ORDER BY id ASC",
                (rs, n) -> new OrderItemRow(rs.getLong("id"), rs.getLong("dish_id"), rs.getString("dish_name")),
                orderId);
    }

    public Long findOrderReviewId(long orderId) {
        return jdbc.query("SELECT id FROM reviews WHERE order_id = ? LIMIT 1",
                rs -> rs.next() ? rs.getLong("id") : null, orderId);
    }

    public boolean existsDishReview(long orderId, long dishId) {
        Integer found = jdbc.query("SELECT 1 FROM dish_reviews WHERE order_id = ? AND dish_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, orderId, dishId);
        return found != null;
    }

    public long insertOrderReview(long orderId, long customerId, long storeId, Long driverId,
            int storeRating, Integer driverRating, String comment, String driverComment, String imagesJson) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO reviews (order_id, customer_id, store_id, driver_id, store_rating, driver_rating, comment, driver_comment, images_json, moderation_status, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'visible', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    new String[] { "id" });
            ps.setLong(1, orderId);
            ps.setLong(2, customerId);
            ps.setLong(3, storeId);
            if (driverId != null) ps.setLong(4, driverId); else ps.setNull(4, java.sql.Types.BIGINT);
            ps.setInt(5, storeRating);
            if (driverRating != null) ps.setInt(6, driverRating); else ps.setNull(6, java.sql.Types.INTEGER);
            if (comment != null && !comment.isEmpty()) ps.setString(7, comment); else ps.setNull(7, java.sql.Types.VARCHAR);
            if (driverComment != null && !driverComment.isEmpty()) ps.setString(8, driverComment); else ps.setNull(8, java.sql.Types.VARCHAR);
            if (imagesJson != null) ps.setString(9, imagesJson); else ps.setNull(9, java.sql.Types.VARCHAR);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    public long insertDishReview(long orderId, long orderItemId, long dishId, long storeId, long customerId,
            int rating, String comment, String imagesJson) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO dish_reviews (order_id, order_item_id, dish_id, store_id, customer_id, rating, comment, images_json, moderation_status, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'visible', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    new String[] { "id" });
            ps.setLong(1, orderId);
            ps.setLong(2, orderItemId);
            ps.setLong(3, dishId);
            ps.setLong(4, storeId);
            ps.setLong(5, customerId);
            ps.setInt(6, rating);
            if (comment != null && !comment.isEmpty()) ps.setString(7, comment); else ps.setNull(7, java.sql.Types.VARCHAR);
            if (imagesJson != null) ps.setString(8, imagesJson); else ps.setNull(8, java.sql.Types.VARCHAR);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }

    public DishRow findDish(long dishId) {
        return jdbc.query(
                "SELECT id, store_id, name, rating_avg, rating_count FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1",
                rs -> rs.next() ? new DishRow(rs.getLong("id"), rs.getLong("store_id"),
                        rs.getString("name"), rs.getDouble("rating_avg"), rs.getInt("rating_count")) : null,
                dishId);
    }

    public Object[] findOrderDishCheck(long dishId, long orderId) {
        return jdbc.query(
                "SELECT o.id AS order_id, o.customer_id, o.store_id, o.status, oi.id AS order_item_id "
                        + "FROM orders o LEFT JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ? "
                        + "WHERE o.id = ? LIMIT 1",
                rs -> rs.next() ? new Object[] {
                        rs.getLong("customer_id"), rs.getLong("store_id"), rs.getString("status"),
                        rs.getObject("order_item_id") != null ? rs.getLong("order_item_id") : null
                } : null,
                dishId, orderId);
    }

    public EligibleDishOrder findMostRecentUnreviewedCompletedOrder(long dishId, long customerId) {
        return jdbc.query(
                "SELECT o.id AS order_id, o.store_id, MIN(oi.id) AS order_item_id "
                        + "FROM orders o "
                        + "JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ? "
                        + "LEFT JOIN dish_reviews dr ON dr.order_id = o.id AND dr.dish_id = ? "
                        + "WHERE o.customer_id = ? AND o.status = 'completed' AND dr.id IS NULL "
                        + "GROUP BY o.id, o.store_id, o.delivered_at "
                        + "ORDER BY o.delivered_at DESC, o.id DESC LIMIT 1",
                rs -> rs.next() ? new EligibleDishOrder(rs.getLong("order_id"),
                        rs.getLong("order_item_id"), rs.getLong("store_id")) : null,
                dishId, dishId, customerId);
    }

    public boolean hasAnyCompletedOrderForDish(long customerId, long dishId) {
        Integer found = jdbc.query(
                "SELECT 1 FROM orders o JOIN order_items oi ON oi.order_id = o.id "
                        + "WHERE o.customer_id = ? AND o.status = 'completed' AND oi.dish_id = ? LIMIT 1",
                rs -> rs.next() ? 1 : null, customerId, dishId);
        return found != null;
    }

    public List<Integer> findVisibleStoreStars(long storeId) {
        List<Integer> stars = new ArrayList<>();
        stars.addAll(jdbc.query(
                "SELECT rating FROM dish_reviews WHERE store_id = ? AND moderation_status = 'visible'",
                (rs, n) -> rs.getInt(1), storeId));
        stars.addAll(jdbc.query(
                "SELECT r.store_rating FROM reviews r WHERE r.store_id = ? AND r.moderation_status = 'visible' "
                        + "AND NOT EXISTS (SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id)",
                (rs, n) -> rs.getInt(1), storeId));
        return stars;
    }

    public void updateStoreRating(long storeId, double avg, int count) {
        jdbc.update("UPDATE stores SET rating_avg = ?, rating_count = ? WHERE id = ?", avg, count, storeId);
    }

    public double[] driverRatingStats(long driverId) {
        return jdbc.query(
                "SELECT COALESCE(AVG(CAST(driver_rating AS DOUBLE)), 0) AS avg_r, COUNT(driver_rating) AS cnt_r "
                        + "FROM reviews WHERE driver_id = ? AND driver_rating IS NOT NULL AND moderation_status = 'visible'",
                rs -> rs.next() ? new double[] { rs.getDouble("avg_r"), rs.getDouble("cnt_r") } : new double[] { 0.0, 0.0 },
                driverId);
    }

    public void updateDriverRating(long driverId, double avg) {
        jdbc.update("UPDATE drivers SET rating_avg = ? WHERE id = ?", avg, driverId);
    }

    public List<Long> findDistinctDishIdsForOrder(long orderId) {
        return jdbc.query(
                "SELECT DISTINCT dish_id FROM order_items WHERE order_id = ? AND dish_id IS NOT NULL",
                (rs, n) -> rs.getLong(1), orderId);
    }

    public List<Integer> findVisibleDishStars(long dishId) {
        List<Integer> stars = new ArrayList<>();
        stars.addAll(jdbc.query(
                "SELECT rating FROM dish_reviews WHERE dish_id = ? AND moderation_status = 'visible'",
                (rs, n) -> rs.getInt(1), dishId));
        stars.addAll(jdbc.query(
                "SELECT r.store_rating FROM reviews r JOIN order_items oi ON oi.order_id = r.order_id "
                        + "WHERE oi.dish_id = ? AND r.moderation_status = 'visible' "
                        + "AND NOT EXISTS (SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id AND dr.dish_id = ?)",
                (rs, n) -> rs.getInt(1), dishId, dishId));
        return stars;
    }

    public void updateDishRating(long dishId, double avg, int count) {
        jdbc.update("UPDATE dishes SET rating_avg = ?, rating_count = ? WHERE id = ?", avg, count, dishId);
    }

    public List<DishReviewItemDto> listDishReviewsForDish(long dishId, String dishName, boolean isAdmin) {
        String vis = isAdmin ? "1=1" : "dr.moderation_status = 'visible'";
        return jdbc.query(
                "SELECT dr.*, u.name AS customer_name, u.avatar_url AS customer_avatar, o.code AS order_code "
                        + "FROM dish_reviews dr JOIN users u ON u.id = dr.customer_id JOIN orders o ON o.id = dr.order_id "
                        + "WHERE dr.dish_id = ? AND " + vis + " ORDER BY dr.created_at DESC, dr.id DESC LIMIT 100",
                (rs, n) -> new DishReviewItemDto(
                        Long.toString(rs.getLong("id")),
                        "DISH",
                        Long.toString(rs.getLong("order_id")),
                        nonNull(rs.getString("order_code")),
                        Long.toString(rs.getLong("dish_id")),
                        dishName,
                        Long.toString(rs.getLong("store_id")),
                        nonNull(rs.getString("customer_name")),
                        nonNull(rs.getString("customer_avatar")),
                        rs.getInt("rating"),
                        rs.getInt("rating"),
                        nonNull(rs.getString("comment")),
                        parseImages(rs.getString("images_json")),
                        rs.getString("seller_reply"),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("seller_replied_at")),
                        nonNull(rs.getString("moderation_status")).toUpperCase(Locale.ROOT),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("created_at"))),
                dishId);
    }

    public List<Object[]> findCompletedOrderEligibility(long dishId, long customerId) {
        return jdbc.query(
                "SELECT o.id, o.code, COALESCE(o.delivered_at, o.placed_at, o.created_at) AS completed_at, dr.id AS existing_review_id "
                        + "FROM orders o "
                        + "JOIN order_items oi ON oi.order_id = o.id AND oi.dish_id = ? "
                        + "LEFT JOIN dish_reviews dr ON dr.order_id = o.id AND dr.dish_id = ? "
                        + "WHERE o.customer_id = ? AND o.status = 'completed' "
                        + "GROUP BY o.id, o.code, o.delivered_at, o.placed_at, o.created_at, dr.id "
                        + "ORDER BY o.id DESC LIMIT 20",
                (rs, n) -> new Object[] {
                        new EligibleOrderDto(
                                Long.toString(rs.getLong("id")),
                                nonNull(rs.getString("code")),
                                StoreOperationalHelper.formatTimestamp(rs.getTimestamp("completed_at"))),
                        rs.getObject("existing_review_id") != null
                },
                dishId, dishId, customerId);
    }

    public Long findOwnDriverId(long userId) {
        return jdbc.query("SELECT id FROM drivers WHERE user_id = ? LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, userId);
    }

    public Long findOwnedStoreIdForSeller(long userId) {
        return jdbc.query(
                "SELECT s.id FROM stores s LEFT JOIN merchants m ON m.id = s.merchant_id "
                        + "WHERE s.deleted_at IS NULL AND (m.owner_user_id = ? OR s.merchant_id = ?) ORDER BY s.id ASC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, userId, userId);
    }

    public List<ReviewListItemDto> listDriverReviews(long driverId, boolean isAdmin, String moderationStatus) {
        StringBuilder where = new StringBuilder("r.driver_id = ? AND r.driver_rating IS NOT NULL");
        List<Object> params = new ArrayList<>();
        params.add(driverId);
        if (!isAdmin) {
            where.append(" AND r.moderation_status = 'visible'");
        } else if (moderationStatus != null && !moderationStatus.isBlank() && !"all".equalsIgnoreCase(moderationStatus)) {
            where.append(" AND r.moderation_status = ?");
            params.add(moderationStatus.trim().toLowerCase(Locale.ROOT));
        }
        return jdbc.query(
                "SELECT r.id, r.order_id, r.store_id, r.driver_id, r.driver_rating, r.driver_comment, "
                        + "r.moderation_status, r.moderation_note, r.created_at, "
                        + "o.code AS order_code, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name "
                        + "FROM reviews r JOIN orders o ON o.id = r.order_id JOIN users u ON u.id = r.customer_id JOIN stores s ON s.id = r.store_id "
                        + "WHERE " + where + " ORDER BY r.created_at DESC, r.id DESC LIMIT 100",
                (rs, n) -> {
                    String drvComment = nonNull(rs.getString("driver_comment"));
                    int drvRating = rs.getInt("driver_rating");
                    return new ReviewListItemDto(
                            "drv-" + rs.getLong("id"),
                            "DRIVER",
                            Long.toString(rs.getLong("order_id")),
                            nonNull(rs.getString("order_code")),
                            null,
                            null,
                            Long.toString(rs.getLong("store_id")),
                            nonNull(rs.getString("store_name")),
                            nonNull(rs.getString("customer_name")),
                            nonNull(rs.getString("customer_avatar")),
                            drvRating,
                            0,
                            drvRating,
                            drvComment,
                            drvComment,
                            List.of(),
                            null,
                            null,
                            nonNull(rs.getString("moderation_status")).toUpperCase(Locale.ROOT),
                            rs.getString("moderation_note"),
                            StoreOperationalHelper.formatTimestamp(rs.getTimestamp("created_at")));
                },
                params.toArray());
    }

    public List<ReviewListItemDto> listDishReviews(boolean isAdmin, String moderationStatus, Long restaurantId, Long orderId) {
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (!isAdmin) {
            where.add("dr.moderation_status = 'visible'");
        } else if (moderationStatus != null && !moderationStatus.isBlank() && !"all".equalsIgnoreCase(moderationStatus)) {
            where.add("dr.moderation_status = ?");
            params.add(moderationStatus.trim().toLowerCase(Locale.ROOT));
        }
        if (restaurantId != null) {
            where.add("dr.store_id = ?");
            params.add(restaurantId);
        }
        if (orderId != null) {
            where.add("dr.order_id = ?");
            params.add(orderId);
        }
        String clause = where.isEmpty() ? "1=1" : String.join(" AND ", where);
        return jdbc.query(
                "SELECT dr.*, o.code AS order_code, d.name AS dish_name, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name "
                        + "FROM dish_reviews dr JOIN orders o ON o.id = dr.order_id JOIN dishes d ON d.id = dr.dish_id "
                        + "JOIN users u ON u.id = dr.customer_id JOIN stores s ON s.id = dr.store_id "
                        + "WHERE " + clause + " ORDER BY dr.created_at DESC, dr.id DESC LIMIT 100",
                (rs, n) -> new ReviewListItemDto(
                        Long.toString(rs.getLong("id")),
                        "DISH",
                        Long.toString(rs.getLong("order_id")),
                        nonNull(rs.getString("order_code")),
                        Long.toString(rs.getLong("dish_id")),
                        nonNull(rs.getString("dish_name")),
                        Long.toString(rs.getLong("store_id")),
                        nonNull(rs.getString("store_name")),
                        nonNull(rs.getString("customer_name")),
                        nonNull(rs.getString("customer_avatar")),
                        rs.getInt("rating"),
                        rs.getInt("rating"),
                        null,
                        nonNull(rs.getString("comment")),
                        "",
                        parseImages(rs.getString("images_json")),
                        rs.getString("seller_reply"),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("seller_replied_at")),
                        nonNull(rs.getString("moderation_status")).toUpperCase(Locale.ROOT),
                        rs.getString("moderation_note"),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("created_at"))),
                params.toArray());
    }

    public List<ReviewListItemDto> listStandaloneOrderReviews(boolean isAdmin, String moderationStatus, Long restaurantId, Long orderId) {
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (!isAdmin) {
            where.add("r.moderation_status = 'visible'");
        } else if (moderationStatus != null && !moderationStatus.isBlank() && !"all".equalsIgnoreCase(moderationStatus)) {
            where.add("r.moderation_status = ?");
            params.add(moderationStatus.trim().toLowerCase(Locale.ROOT));
        }
        if (restaurantId != null) {
            where.add("r.store_id = ?");
            params.add(restaurantId);
        }
        if (orderId != null) {
            where.add("r.order_id = ?");
            params.add(orderId);
        }
        where.add("NOT EXISTS (SELECT 1 FROM dish_reviews dr WHERE dr.order_id = r.order_id)");
        return jdbc.query(
                "SELECT r.*, o.code AS order_code, u.name AS customer_name, u.avatar_url AS customer_avatar, s.name AS store_name "
                        + "FROM reviews r JOIN orders o ON o.id = r.order_id JOIN users u ON u.id = r.customer_id JOIN stores s ON s.id = r.store_id "
                        + "WHERE " + String.join(" AND ", where) + " ORDER BY r.created_at DESC, r.id DESC LIMIT 100",
                (rs, n) -> new ReviewListItemDto(
                        Long.toString(rs.getLong("id")),
                        "ORDER",
                        Long.toString(rs.getLong("order_id")),
                        nonNull(rs.getString("order_code")),
                        null,
                        null,
                        Long.toString(rs.getLong("store_id")),
                        nonNull(rs.getString("store_name")),
                        nonNull(rs.getString("customer_name")),
                        nonNull(rs.getString("customer_avatar")),
                        rs.getInt("store_rating"),
                        rs.getInt("store_rating"),
                        rs.getObject("driver_rating") != null ? rs.getInt("driver_rating") : null,
                        nonNull(rs.getString("comment")),
                        nonNull(rs.getString("driver_comment")),
                        parseImages(rs.getString("images_json")),
                        rs.getString("seller_reply"),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("seller_replied_at")),
                        nonNull(rs.getString("moderation_status")).toUpperCase(Locale.ROOT),
                        rs.getString("moderation_note"),
                        StoreOperationalHelper.formatTimestamp(rs.getTimestamp("created_at"))),
                params.toArray());
    }

    public ExistingReviewRow findReviewForUpdate(long reviewId, boolean dishFirst) {
        if (dishFirst) {
            return findInDishReviews(reviewId);
        }
        ExistingReviewRow row = jdbc.query(
                "SELECT id, order_id, store_id, driver_id FROM reviews WHERE id = ? LIMIT 1",
                rs -> rs.next() ? new ExistingReviewRow("reviews", rs.getLong("id"), rs.getLong("order_id"),
                        rs.getLong("store_id"), rs.getObject("driver_id") != null ? rs.getLong("driver_id") : null, null)
                        : null,
                reviewId);
        return row != null ? row : findInDishReviews(reviewId);
    }

    private ExistingReviewRow findInDishReviews(long reviewId) {
        return jdbc.query(
                "SELECT id, order_id, store_id, dish_id FROM dish_reviews WHERE id = ? LIMIT 1",
                rs -> rs.next() ? new ExistingReviewRow("dish_reviews", rs.getLong("id"), rs.getLong("order_id"),
                        rs.getLong("store_id"), null, rs.getLong("dish_id")) : null,
                reviewId);
    }

    public void saveSellerReply(String table, long reviewId, long orderId, String reply) {
        jdbc.update("UPDATE " + table + " SET seller_reply = ?, seller_replied_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                reply, reviewId);
        if ("reviews".equals(table)) {
            jdbc.update("UPDATE dish_reviews SET seller_reply = COALESCE(seller_reply, ?), seller_replied_at = COALESCE(seller_replied_at, CURRENT_TIMESTAMP) WHERE order_id = ?",
                    reply, orderId);
        }
    }

    public void saveModeration(String table, long reviewId, long orderId, String modStatus, String modNote, long adminId) {
        jdbc.update("UPDATE " + table + " SET moderation_status = ?, moderation_note = ?, moderated_by_user_id = ?, moderated_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                modStatus, modNote, adminId, reviewId);
        if ("reviews".equals(table)) {
            jdbc.update("UPDATE dish_reviews SET moderation_status = ?, moderation_note = ?, moderated_by_user_id = ?, moderated_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE order_id = ?",
                    modStatus, modNote, adminId, orderId);
        }
    }

    public String toJsonOrNull(List<String> images) {
        if (images == null || images.isEmpty()) return null;
        return json.writeValueAsString(images);
    }

    private List<String> parseImages(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            List<String> parsed = json.readValue(raw, STRING_LIST);
            return parsed == null ? List.of() : parsed;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
