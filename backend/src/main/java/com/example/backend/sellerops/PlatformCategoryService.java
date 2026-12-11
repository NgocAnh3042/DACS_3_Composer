package com.example.backend.sellerops;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.PlatformCategoryRequest;
import com.example.backend.sellerops.SellerOpsDtos.PlatformCategoryView;
import java.sql.Types;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Quản lý danh mục nền tảng toàn hệ thống (port từ CatalogVoucherService.php). */
@Service
public class PlatformCategoryService {
    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;

    public PlatformCategoryService(JdbcTemplate jdbc, StoreCapabilityService capabilityService) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
    }

    public List<PlatformCategoryView> list(FirebasePrincipal p) {
        boolean isAdmin = p != null && "admin".equals(p.databaseRole());
        String where = isAdmin ? "" : "WHERE pc.is_active = TRUE ";
        String sql = "SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active, "
                + "(SELECT COUNT(*) FROM dishes d WHERE d.platform_category_id = pc.id AND d.deleted_at IS NULL) AS dish_count "
                + "FROM platform_categories pc "
                + where
                + "ORDER BY pc.sort_order ASC, pc.id ASC";
        return jdbc.query(sql, (rs, n) -> mapRow(rs));
    }

    @Transactional
    public PlatformCategoryView create(FirebasePrincipal p, PlatformCategoryRequest req) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên được quản lý danh mục nền tảng.");
        String name = req != null && req.name() != null ? req.name().trim() : "";
        if (name.isEmpty() || name.length() > 100) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Tên danh mục bắt buộc và tối đa 100 ký tự.", "INVALID_CATEGORY_NAME");
        }
        String slugInput = req.slug() != null ? req.slug().trim() : "";
        String slug = !slugInput.isEmpty() ? slugifyVietnamese(slugInput) : slugifyVietnamese(name);
        String iconUrl = req.iconUrl() != null ? req.iconUrl().trim() : "";
        if (!iconUrl.isEmpty() && !iconUrl.matches("(?i)^https?://.*")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "URL biểu tượng phải bắt đầu bằng http:// hoặc https://.", "INVALID_ICON_URL");
        }
        int sortOrder = req.sortOrder() != null ? req.sortOrder() : 0;
        boolean isActive = req.isActive() == null || req.isActive();

        List<Long> dup = jdbc.query("SELECT id FROM platform_categories WHERE slug = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), slug);
        if (!dup.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Danh mục với đường dẫn \"" + slug + "\" đã tồn tại.", "DUPLICATE_CATEGORY_SLUG");
        }

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO platform_categories(name, slug, icon_url, sort_order, is_active) VALUES(?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setString(1, name);
            ps.setString(2, slug);
            if (iconUrl.isEmpty()) ps.setNull(3, Types.VARCHAR); else ps.setString(3, iconUrl);
            ps.setInt(4, sortOrder);
            ps.setBoolean(5, isActive);
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        return getById(id);
    }

    @Transactional
    public PlatformCategoryView update(FirebasePrincipal p, long id, PlatformCategoryRequest req) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên được cập nhật danh mục nền tảng.");
        List<PlatformCategoryView> existing = jdbc.query(
                "SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active, "
                        + "(SELECT COUNT(*) FROM dishes d WHERE d.platform_category_id = pc.id AND d.deleted_at IS NULL) AS dish_count "
                        + "FROM platform_categories pc WHERE pc.id = ? LIMIT 1",
                (rs, n) -> mapRow(rs), id);
        if (existing.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy danh mục nền tảng.", "CATEGORY_NOT_FOUND");
        }
        PlatformCategoryView cur = existing.getFirst();
        String name = (req != null && req.name() != null) ? req.name().trim() : cur.name();
        if (name.isEmpty() || name.length() > 100) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Tên danh mục bắt buộc và tối đa 100 ký tự.", "INVALID_CATEGORY_NAME");
        }
        String slug = (req != null && req.slug() != null && !req.slug().trim().isEmpty())
                ? slugifyVietnamese(req.slug().trim())
                : cur.slug();
        if (!slug.equals(cur.slug())) {
            List<Long> dup = jdbc.query("SELECT id FROM platform_categories WHERE slug = ? AND id <> ? LIMIT 1",
                    (rs, n) -> rs.getLong(1), slug, id);
            if (!dup.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Đường dẫn danh mục \"" + slug + "\" đã tồn tại.", "DUPLICATE_CATEGORY_SLUG");
            }
        }
        String iconUrl = (req != null && req.iconUrl() != null) ? req.iconUrl().trim() : cur.iconUrl();
        if (!iconUrl.isEmpty() && !iconUrl.matches("(?i)^https?://.*")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "URL biểu tượng không hợp lệ.", "INVALID_ICON_URL");
        }
        int sortOrder = (req != null && req.sortOrder() != null) ? req.sortOrder() : cur.sortOrder();
        boolean isActive = (req != null && req.isActive() != null) ? req.isActive() : cur.isActive();

        jdbc.update("UPDATE platform_categories SET name = ?, slug = ?, icon_url = ?, sort_order = ?, is_active = ? WHERE id = ?",
                name, slug, iconUrl.isEmpty() ? null : iconUrl, sortOrder, isActive, id);
        return getById(id);
    }

    @Transactional
    public void delete(FirebasePrincipal p, long id) {
        capabilityService.requireAdmin(p, "Chỉ quản trị viên được xóa danh mục nền tảng.");
        List<Long> found = jdbc.query("SELECT id FROM platform_categories WHERE id = ? LIMIT 1",
                (rs, n) -> rs.getLong(1), id);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy danh mục nền tảng.", "CATEGORY_NOT_FOUND");
        }
        jdbc.update("UPDATE dishes SET platform_category_id = NULL WHERE platform_category_id = ?", id);
        jdbc.update("DELETE FROM platform_categories WHERE id = ?", id);
    }

    private PlatformCategoryView getById(long id) {
        List<PlatformCategoryView> rows = jdbc.query(
                "SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active, "
                        + "(SELECT COUNT(*) FROM dishes d WHERE d.platform_category_id = pc.id AND d.deleted_at IS NULL) AS dish_count "
                        + "FROM platform_categories pc WHERE pc.id = ? LIMIT 1",
                (rs, n) -> mapRow(rs), id);
        return rows.getFirst();
    }

    private static PlatformCategoryView mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PlatformCategoryView(
                Long.toString(rs.getLong("id")),
                rs.getString("name") != null ? rs.getString("name") : "",
                rs.getString("slug") != null ? rs.getString("slug") : "",
                rs.getString("icon_url") != null ? rs.getString("icon_url") : "",
                rs.getInt("sort_order"),
                rs.getBoolean("is_active"),
                rs.getInt("dish_count")
        );
    }

    public static String slugifyVietnamese(String name) {
        String s = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        s = s.replace('đ', 'd');
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        s = s.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.isEmpty()) {
            return "danh-muc-" + UUID.randomUUID().toString().substring(0, 6);
        }
        return s.length() > 100 ? s.substring(0, 100) : s;
    }
}
