package com.example.backend.sellerops;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.management.ManagementRepository;
import com.example.backend.sellerops.SellerOpsDtos.BulkDishRequest;
import com.example.backend.sellerops.SellerOpsDtos.BulkSortOrderItem;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupRequest;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupView;
import com.example.backend.sellerops.SellerOpsDtos.OptionRequest;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service cập nhật hàng loạt món (dishes/bulk) và nhân bản món (dishes/{id}/duplicate). */
@Service
public class DishOpsService {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;
    private final ManagementRepository managementRepository;
    private final DishOptionService optionService;

    public DishOpsService(
            JdbcTemplate jdbc,
            StoreCapabilityService capabilityService,
            ManagementRepository managementRepository,
            DishOptionService optionService) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
        this.managementRepository = managementRepository;
        this.optionService = optionService;
    }

    @Transactional
    public int bulkUpdate(FirebasePrincipal p, BulkDishRequest req) {
        if (req == null || req.restaurantId() == null || req.restaurantId() <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Thiếu cửa hàng hoặc danh sách món cần cập nhật.", "INVALID_BULK_REQUEST");
        }
        long storeId = req.restaurantId();
        capabilityService.requireCapability(p, storeId, "canManageMenu",
                "FORBIDDEN", "Bạn không có quyền chỉnh sửa thực đơn của cửa hàng này.");

        // Ưu tiên cập nhật sortOrders giống backenddd/api/index.php:673
        if (req.sortOrders() != null && !req.sortOrders().isEmpty()) {
            int updated = 0;
            for (BulkSortOrderItem item : req.sortOrders()) {
                if (item != null && item.id() != null && item.sortOrder() != null) {
                    updated += jdbc.update(
                            "UPDATE dishes SET sort_order = ? WHERE id = ? AND store_id = ? AND deleted_at IS NULL",
                            item.sortOrder(), item.id(), storeId);
                }
            }
            return req.sortOrders().size();
        }

        List<Long> dishIds = req.dishIds() == null ? List.of()
                : req.dishIds().stream().filter(id -> id != null && id > 0).distinct().toList();
        if (dishIds.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Thiếu cửa hàng hoặc danh sách món cần cập nhật.", "INVALID_BULK_REQUEST");
        }

        List<String> sets = new ArrayList<>();
        List<Object> params = new ArrayList<>();

        if (req.available() != null) {
            sets.add("is_available = ?");
            params.add(req.available());
            if (req.available()) {
                sets.add("paused_until = NULL");
            }
        }
        if (req.pausePreset() != null) {
            String preset = req.pausePreset().trim().toLowerCase(Locale.ROOT);
            LocalDateTime nowVn = LocalDateTime.now(VN_ZONE);
            switch (preset) {
                case "30m" -> {
                    sets.add("paused_until = ?");
                    params.add(Timestamp.valueOf(nowVn.plusMinutes(30)));
                    sets.add("is_available = TRUE");
                }
                case "end_of_day" -> {
                    sets.add("paused_until = ?");
                    params.add(Timestamp.valueOf(LocalDate.now(VN_ZONE).atTime(23, 59, 59)));
                    sets.add("is_available = TRUE");
                }
                case "clear", "" -> sets.add("paused_until = NULL");
                default -> throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Tùy chọn tạm ngưng món không hợp lệ.", "INVALID_PAUSE_PRESET");
            }
        }
        if (req.isHidden() != null) {
            sets.add("is_hidden = ?");
            params.add(req.isHidden());
            if (req.isHidden()) {
                sets.add("is_available = FALSE");
            }
        }
        if (req.category() != null && !req.category().trim().isEmpty()) {
            String cat = req.category().trim().replaceAll("\\s+", " ");
            if (cat.length() > 120) cat = cat.substring(0, 120);
            Long mcId = managementRepository.resolveMenuCategory(storeId, cat);
            sets.add("menu_category_id = ?");
            params.add(mcId);
        }

        if (sets.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Không có thay đổi hợp lệ để cập nhật hàng loạt.", "NO_BULK_CHANGES");
        }

        String marks = dishIds.stream().map(id -> "?").collect(Collectors.joining(","));
        params.add(storeId);
        params.addAll(dishIds);
        return jdbc.update(
                "UPDATE dishes SET " + String.join(", ", sets) + " WHERE store_id = ? AND deleted_at IS NULL AND id IN (" + marks + ")",
                params.toArray());
    }

    @Transactional
    public Map<String, Object> duplicateDish(FirebasePrincipal p, long dishId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, store_id, platform_category_id, menu_category_id, name, description, image_url, price, is_available, stock_quantity, prep_minutes "
                        + "FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1",
                dishId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy món cần nhân bản.", "DISH_NOT_FOUND");
        }
        Map<String, Object> src = rows.getFirst();
        long storeId = ((Number) src.get("store_id")).longValue();
        capabilityService.requireCapability(p, storeId, "canManageMenu",
                "FORBIDDEN", "Bạn không có quyền nhân bản món của cửa hàng này.");

        String baseName = String.valueOf(src.getOrDefault("name", "Món ăn")).trim();
        String newName = baseName + " (Bản sao)";
        if (newName.length() > 180) {
            newName = newName.substring(0, 180);
        }
        final String finalName = newName;

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO dishes(store_id, platform_category_id, menu_category_id, name, description, image_url, price, is_available, stock_quantity, prep_minutes) "
                            + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setLong(1, storeId);
            setNullableLong(ps, 2, src.get("platform_category_id"));
            setNullableLong(ps, 3, src.get("menu_category_id"));
            ps.setString(4, finalName);
            ps.setString(5, src.get("description") != null ? String.valueOf(src.get("description")) : null);
            ps.setString(6, src.get("image_url") != null ? String.valueOf(src.get("image_url")) : null);
            ps.setBigDecimal(7, new BigDecimal(String.valueOf(src.get("price"))));
            boolean avail = src.get("is_available") instanceof Boolean b
                    ? b
                    : ((Number) src.getOrDefault("is_available", 1)).intValue() != 0;
            ps.setBoolean(8, avail);
            setNullableInt(ps, 9, src.get("stock_quantity"));
            setNullableInt(ps, 10, src.get("prep_minutes"));
            return ps;
        }, kh);
        long newDishId = kh.getKey().longValue();

        List<OptionGroupView> optGroups = optionService.loadGroups(dishId, true);
        if (!optGroups.isEmpty()) {
            List<OptionGroupRequest> cloneGroups = new ArrayList<>();
            for (OptionGroupView g : optGroups) {
                List<OptionRequest> cloneOpts = g.options().stream()
                        .map(o -> new OptionRequest(null, o.name(), BigDecimal.valueOf(o.extraPrice()), o.available()))
                        .toList();
                cloneGroups.add(new OptionGroupRequest(null, g.name(), g.minSelect(), g.maxSelect(), cloneOpts));
            }
            optionService.saveDishOptionGroups(p, newDishId, cloneGroups);
        }

        return Map.of("id", Long.toString(newDishId), "name", finalName);
    }

    private static void setNullableLong(java.sql.PreparedStatement ps, int idx, Object val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.BIGINT);
        else ps.setLong(idx, ((Number) val).longValue());
    }

    private static void setNullableInt(java.sql.PreparedStatement ps, int idx, Object val) throws java.sql.SQLException {
        if (val == null) ps.setNull(idx, Types.INTEGER);
        else ps.setInt(idx, ((Number) val).intValue());
    }
}
