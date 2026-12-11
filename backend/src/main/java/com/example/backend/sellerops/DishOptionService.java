package com.example.backend.sellerops;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupRequest;
import com.example.backend.sellerops.SellerOpsDtos.OptionGroupView;
import com.example.backend.sellerops.SellerOpsDtos.OptionRequest;
import com.example.backend.sellerops.SellerOpsDtos.OptionView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service quản lý nhóm tùy chọn (option groups / options) của món ăn (port DishOptionService.php). */
@Service
public class DishOptionService {
    private final JdbcTemplate jdbc;
    private final StoreCapabilityService capabilityService;

    public DishOptionService(JdbcTemplate jdbc, StoreCapabilityService capabilityService) {
        this.jdbc = jdbc;
        this.capabilityService = capabilityService;
    }

    public List<OptionGroupView> getDishOptionGroups(FirebasePrincipal p, long dishId, boolean includeUnavailable) {
        if (dishId <= 0) {
            return List.of();
        }
        List<Long> storeIds = jdbc.query(
                "SELECT store_id FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1",
                (rs, n) -> rs.getLong(1), dishId);
        if (storeIds.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy món ăn.", "DISH_NOT_FOUND");
        }
        if (includeUnavailable) {
            capabilityService.requireCapability(p, storeIds.getFirst(), "canManageMenu",
                    "FORBIDDEN", "Bạn không có quyền xem tùy chọn ẩn của món này.");
        }
        return loadGroups(dishId, includeUnavailable);
    }

    public List<OptionGroupView> loadGroups(long dishId, boolean includeUnavailable) {
        List<Map<String, Object>> groupRows = jdbc.queryForList("""
                SELECT og.id, og.store_id, og.name, og.min_select, og.max_select, dog.sort_order
                FROM dish_option_groups dog
                JOIN option_groups og ON og.id = dog.option_group_id
                WHERE dog.dish_id = ?
                ORDER BY dog.sort_order ASC, og.id ASC
                """, dishId);
        if (groupRows.isEmpty()) {
            return List.of();
        }
        List<Long> groupIds = groupRows.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
        String marks = groupIds.stream().map(id -> "?").collect(Collectors.joining(","));
        String optSql = "SELECT id, option_group_id, name, extra_price, is_available, sort_order FROM options "
                + "WHERE option_group_id IN (" + marks + ") "
                + (includeUnavailable ? "" : "AND is_available = TRUE ")
                + "ORDER BY sort_order ASC, id ASC";
        List<Map<String, Object>> optRows = jdbc.queryForList(optSql, groupIds.toArray());

        Map<Long, List<OptionView>> optsByGroup = new LinkedHashMap<>();
        for (Map<String, Object> opt : optRows) {
            long gid = ((Number) opt.get("option_group_id")).longValue();
            long oid = ((Number) opt.get("id")).longValue();
            double extra = opt.get("extra_price") != null ? ((Number) opt.get("extra_price")).doubleValue() : 0.0;
            boolean avail = opt.get("is_available") instanceof Boolean b
                    ? b
                    : ((Number) opt.getOrDefault("is_available", 1)).intValue() != 0;
            int sortOrder = ((Number) opt.getOrDefault("sort_order", 0)).intValue();
            optsByGroup.computeIfAbsent(gid, k -> new ArrayList<>()).add(new OptionView(
                    Long.toString(oid),
                    Long.toString(gid),
                    String.valueOf(opt.getOrDefault("name", "")),
                    extra,
                    avail,
                    sortOrder
            ));
        }

        List<OptionGroupView> out = new ArrayList<>();
        for (Map<String, Object> g : groupRows) {
            long gid = ((Number) g.get("id")).longValue();
            int minSel = Math.max(0, ((Number) g.getOrDefault("min_select", 0)).intValue());
            int maxSel = Math.max(minSel, Math.max(1, ((Number) g.getOrDefault("max_select", 1)).intValue()));
            int sortOrder = ((Number) g.getOrDefault("sort_order", 0)).intValue();
            out.add(new OptionGroupView(
                    Long.toString(gid),
                    String.valueOf(g.getOrDefault("name", "")),
                    minSel,
                    maxSel,
                    minSel > 0,
                    sortOrder,
                    optsByGroup.getOrDefault(gid, List.of())
            ));
        }
        return out;
    }

    @Transactional
    public List<OptionGroupView> saveDishOptionGroups(FirebasePrincipal p, long dishId, List<OptionGroupRequest> groupsPayload) {
        if (p == null || !Set.of("seller", "admin").contains(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Chỉ cửa hàng hoặc quản trị viên được quản lý tùy chọn món.", "FORBIDDEN");
        }
        List<Long> storeIds = jdbc.query(
                "SELECT store_id FROM dishes WHERE id = ? AND deleted_at IS NULL LIMIT 1",
                (rs, n) -> rs.getLong(1), dishId);
        if (storeIds.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy món ăn.", "DISH_NOT_FOUND");
        }
        long storeId = storeIds.getFirst();
        capabilityService.requireCapability(p, storeId, "canManageMenu",
                "STORE_OWNERSHIP_REQUIRED", "Bạn không có quyền quản lý tùy chọn của cửa hàng này.");

        List<OptionGroupRequest> rawGroups = groupsPayload != null ? groupsPayload : List.of();
        if (rawGroups.size() > 15) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Mỗi món hỗ trợ tối đa 15 nhóm tùy chọn.", "TOO_MANY_OPTION_GROUPS");
        }

        record NormOpt(Long id, String name, BigDecimal extraPrice, boolean available, int sortOrder) { }
        record NormGroup(Long id, String name, int minSelect, int maxSelect, int sortOrder, List<NormOpt> options) { }

        List<NormGroup> normalized = new ArrayList<>();
        for (int gIdx = 0; gIdx < rawGroups.size(); gIdx++) {
            OptionGroupRequest rawG = rawGroups.get(gIdx);
            if (rawG == null) continue;
            String gName = rawG.name() != null ? rawG.name().trim() : "";
            if (gName.length() > 120) gName = gName.substring(0, 120);
            if (gName.isEmpty()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Tên nhóm tùy chọn không được để trống.", "INVALID_OPTION_GROUP");
            }
            int minSel = Math.max(0, rawG.minSelect() != null ? rawG.minSelect() : 0);
            int maxSel = Math.max(1, rawG.maxSelect() != null ? rawG.maxSelect() : 1);
            if (minSel > maxSel) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Số lựa chọn tối thiểu không được lớn hơn số lựa chọn tối đa ở nhóm \"" + gName + "\".",
                        "INVALID_MIN_MAX");
            }
            List<OptionRequest> rawOpts = rawG.options() != null ? rawG.options() : List.of();
            if (rawOpts.isEmpty()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Nhóm tùy chọn \"" + gName + "\" cần có ít nhất 1 lựa chọn.", "EMPTY_OPTION_GROUP");
            }
            if (rawOpts.size() > 30) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Nhóm \"" + gName + "\" vượt quá số lượng lựa chọn tối đa.", "TOO_MANY_OPTIONS");
            }

            List<NormOpt> normOpts = new ArrayList<>();
            for (int oIdx = 0; oIdx < rawOpts.size(); oIdx++) {
                OptionRequest rawOpt = rawOpts.get(oIdx);
                if (rawOpt == null) continue;
                String oName = rawOpt.name() != null ? rawOpt.name().trim() : "";
                if (oName.length() > 120) oName = oName.substring(0, 120);
                if (oName.isEmpty()) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "Tên lựa chọn trong nhóm \"" + gName + "\" không được để trống.", "INVALID_OPTION_NAME");
                }
                BigDecimal extra = rawOpt.extraPrice() != null && rawOpt.extraPrice().compareTo(BigDecimal.ZERO) > 0
                        ? rawOpt.extraPrice().setScale(2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                boolean avail = rawOpt.available() == null || rawOpt.available();
                Long oid = (rawOpt.id() != null && rawOpt.id() > 0) ? rawOpt.id() : null;
                normOpts.add(new NormOpt(oid, oName, extra, avail, oIdx));
            }
            if (normOpts.isEmpty()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Nhóm tùy chọn \"" + gName + "\" cần có ít nhất 1 lựa chọn.", "EMPTY_OPTION_GROUP");
            }
            if (minSel > normOpts.size()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Nhóm \"" + gName + "\" yêu cầu chọn tối thiểu " + minSel + " nhưng chỉ có " + normOpts.size() + " mục.",
                        "INVALID_MIN_SELECT");
            }
            Long gid = (rawG.id() != null && rawG.id() > 0) ? rawG.id() : null;
            normalized.add(new NormGroup(gid, gName, minSel, maxSel, gIdx, normOpts));
        }

        List<Long> oldGroupIds = jdbc.query(
                "SELECT option_group_id FROM dish_option_groups WHERE dish_id = ?",
                (rs, n) -> rs.getLong(1), dishId);
        jdbc.update("DELETE FROM dish_option_groups WHERE dish_id = ?", dishId);

        List<Long> keptGroupIds = new ArrayList<>();
        for (NormGroup g : normalized) {
            Long gid = null;
            if (g.id() != null && oldGroupIds.contains(g.id())) {
                List<Long> chk = jdbc.query(
                        "SELECT id FROM option_groups WHERE id = ? AND store_id = ? LIMIT 1",
                        (rs, n) -> rs.getLong(1), g.id(), storeId);
                if (!chk.isEmpty()) {
                    gid = g.id();
                    jdbc.update("UPDATE option_groups SET name = ?, min_select = ?, max_select = ? WHERE id = ?",
                            g.name(), g.minSelect(), g.maxSelect(), gid);
                }
            }
            if (gid == null) {
                GeneratedKeyHolder kh = new GeneratedKeyHolder();
                jdbc.update(con -> {
                    var ps = con.prepareStatement(
                            "INSERT INTO option_groups(store_id, name, min_select, max_select) VALUES(?, ?, ?, ?)",
                            new String[]{"id"});
                    ps.setLong(1, storeId);
                    ps.setString(2, g.name());
                    ps.setInt(3, g.minSelect());
                    ps.setInt(4, g.maxSelect());
                    return ps;
                }, kh);
                gid = kh.getKey().longValue();
            }
            keptGroupIds.add(gid);

            jdbc.update("INSERT INTO dish_option_groups(dish_id, option_group_id, sort_order) VALUES(?, ?, ?)",
                    dishId, gid, g.sortOrder());

            final long targetGid = gid;
            List<Long> existingOptIds = jdbc.query(
                    "SELECT id FROM options WHERE option_group_id = ?",
                    (rs, n) -> rs.getLong(1), targetGid);
            List<Long> keptOptIds = new ArrayList<>();
            for (NormOpt opt : g.options()) {
                if (opt.id() != null && existingOptIds.contains(opt.id())) {
                    jdbc.update("UPDATE options SET name = ?, extra_price = ?, is_available = ?, sort_order = ? WHERE id = ? AND option_group_id = ?",
                            opt.name(), opt.extraPrice(), opt.available(), opt.sortOrder(), opt.id(), targetGid);
                    keptOptIds.add(opt.id());
                } else {
                    GeneratedKeyHolder okh = new GeneratedKeyHolder();
                    jdbc.update(con -> {
                        var ps = con.prepareStatement(
                                "INSERT INTO options(option_group_id, name, extra_price, is_available, sort_order) VALUES(?, ?, ?, ?, ?)",
                                new String[]{"id"});
                        ps.setLong(1, targetGid);
                        ps.setString(2, opt.name());
                        ps.setBigDecimal(3, opt.extraPrice());
                        ps.setBoolean(4, opt.available());
                        ps.setInt(5, opt.sortOrder());
                        return ps;
                    }, okh);
                    keptOptIds.add(okh.getKey().longValue());
                }
            }

            for (Long oldOptId : existingOptIds) {
                if (!keptOptIds.contains(oldOptId)) {
                    try {
                        jdbc.update("DELETE FROM options WHERE id = ? AND option_group_id = ?", oldOptId, targetGid);
                    } catch (DataIntegrityViolationException ex) {
                        jdbc.update("UPDATE options SET is_available = FALSE WHERE id = ? AND option_group_id = ?", oldOptId, targetGid);
                    }
                }
            }
        }

        for (Long oldGid : oldGroupIds) {
            if (!keptGroupIds.contains(oldGid)) {
                List<Long> stillUsed = jdbc.query(
                        "SELECT 1 FROM dish_option_groups WHERE option_group_id = ? LIMIT 1",
                        (rs, n) -> rs.getLong(1), oldGid);
                if (stillUsed.isEmpty()) {
                    try {
                        jdbc.update("DELETE FROM option_groups WHERE id = ? AND store_id = ?", oldGid, storeId);
                    } catch (DataIntegrityViolationException ex) {
                        jdbc.update("UPDATE options SET is_available = FALSE WHERE option_group_id = ?", oldGid);
                    }
                }
            }
        }

        return loadGroups(dishId, true);
    }
}
