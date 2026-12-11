package com.example.backend.recommendation;

import com.example.backend.recommendation.RecommendationDtos.PreferencesDto;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class RecommendationRepository {
    private static final DateTimeFormatter SQL_UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private final JdbcTemplate jdbc;

    public RecommendationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record HistoryRow(long id, String query, String normalizedQuery, Instant searchedAt) { }

    public record EligibleDishRow(
            long id,
            long storeId,
            String name,
            String description,
            double price,
            String imageUrl,
            double ratingAvg,
            String restaurantName,
            String category,
            String platformCategory) { }

    public PreferencesDto findPreferences(long userId, int defaultRetentionDays) {
        return jdbc.query(
                "SELECT search_personalization_enabled, retention_days, updated_at FROM user_recommendation_preferences WHERE user_id = ? LIMIT 1",
                rs -> rs.next() ? new PreferencesDto(
                        userId,
                        rs.getBoolean("search_personalization_enabled"),
                        rs.getInt("retention_days"),
                        rs.getTimestamp("updated_at") != null
                                ? DateTimeFormatter.ISO_INSTANT.format(rs.getTimestamp("updated_at").toInstant().truncatedTo(ChronoUnit.SECONDS))
                                : null)
                        : new PreferencesDto(userId, true, defaultRetentionDays, null),
                userId);
    }

    public void upsertPreferences(long userId, boolean enabled, int retentionDays, Instant updatedAt) {
        Timestamp ts = Timestamp.from(updatedAt);
        int updated = jdbc.update(
                "UPDATE user_recommendation_preferences SET search_personalization_enabled = ?, retention_days = ?, updated_at = ? WHERE user_id = ?",
                enabled, retentionDays, ts, userId);
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO user_recommendation_preferences (user_id, search_personalization_enabled, retention_days, updated_at) VALUES (?, ?, ?, ?)",
                    userId, enabled, retentionDays, ts);
        }
    }

    public boolean existsRecentDuplicateSearch(long userId, String normalizedQuery, Instant cutoff) {
        Integer found = jdbc.query(
                "SELECT 1 FROM user_search_history WHERE user_id = ? AND normalized_query = ? AND searched_at >= ? LIMIT 1",
                rs -> rs.next() ? 1 : null,
                userId, normalizedQuery, Timestamp.from(cutoff));
        return found != null;
    }

    public long insertSearchHistory(long userId, String cleanQuery, String normalizedQuery, Instant searchedAt) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO user_search_history (user_id, search_query, normalized_query, searched_at) VALUES (?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, userId);
            ps.setString(2, cleanQuery);
            ps.setString(3, normalizedQuery);
            ps.setTimestamp(4, Timestamp.from(searchedAt));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public List<HistoryRow> listHistory(long userId, Instant cutoff, int limit) {
        return jdbc.query(
                "SELECT id, search_query, normalized_query, searched_at FROM user_search_history "
                        + "WHERE user_id = ? AND searched_at >= ? ORDER BY searched_at DESC, id DESC LIMIT ?",
                (rs, n) -> new HistoryRow(
                        rs.getLong("id"),
                        nonNull(rs.getString("search_query")),
                        nonNull(rs.getString("normalized_query")),
                        rs.getTimestamp("searched_at").toInstant()),
                userId, Timestamp.from(cutoff), limit);
    }

    public int clearHistory(long userId) {
        return jdbc.update("DELETE FROM user_search_history WHERE user_id = ?", userId);
    }

    public boolean deleteHistoryItem(long userId, long itemId) {
        return jdbc.update("DELETE FROM user_search_history WHERE id = ? AND user_id = ?", itemId, userId) > 0;
    }

    public List<EligibleDishRow> fetchEligibleDishes() {
        return jdbc.query(
                "SELECT d.id, d.store_id, d.name, d.description, d.price, d.image_url, d.rating_avg, "
                        + "s.name AS restaurant_name, "
                        + "COALESCE(mc.name, '') AS category, "
                        + "COALESCE(pc.name, '') AS platform_category "
                        + "FROM dishes d "
                        + "JOIN stores s ON s.id = d.store_id "
                        + "JOIN merchants m ON m.id = s.merchant_id "
                        + "JOIN users owner ON owner.id = m.owner_user_id "
                        + "LEFT JOIN menu_categories mc ON mc.id = d.menu_category_id "
                        + "LEFT JOIN platform_categories pc ON pc.id = d.platform_category_id "
                        + "WHERE d.deleted_at IS NULL "
                        + "  AND d.is_available = TRUE "
                        + "  AND d.price > 0 "
                        + "  AND (d.stock_quantity IS NULL OR d.stock_quantity > 0) "
                        + "  AND s.deleted_at IS NULL "
                        + "  AND s.status = 'active' "
                        + "  AND s.is_open = TRUE "
                        + "  AND m.status = 'active' "
                        + "  AND owner.status = 'active' "
                        + "  AND owner.deleted_at IS NULL "
                        + "ORDER BY d.rating_avg DESC, d.id DESC LIMIT 200",
                (rs, n) -> new EligibleDishRow(
                        rs.getLong("id"),
                        rs.getLong("store_id"),
                        nonNull(rs.getString("name")),
                        nonNull(rs.getString("description")),
                        rs.getDouble("price"),
                        nonNull(rs.getString("image_url")),
                        rs.getDouble("rating_avg"),
                        nonNull(rs.getString("restaurant_name")),
                        nonNull(rs.getString("category")),
                        nonNull(rs.getString("platform_category"))));
    }

    public Map<Long, Integer> dishOrderCounts() {
        Map<Long, Integer> counts = new HashMap<>();
        jdbc.query(
                "SELECT oi.dish_id, SUM(oi.quantity) AS total_qty "
                        + "FROM order_items oi JOIN orders o ON o.id = oi.order_id "
                        + "WHERE oi.dish_id IS NOT NULL AND o.status <> 'cancelled' "
                        + "GROUP BY oi.dish_id",
                rs -> {
                    counts.put(rs.getLong("dish_id"), rs.getInt("total_qty"));
                });
        return counts;
    }

    public static String formatUtc(Instant instant) {
        return SQL_UTC.format(instant);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
