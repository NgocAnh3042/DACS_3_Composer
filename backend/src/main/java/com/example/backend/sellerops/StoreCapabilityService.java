package com.example.backend.sellerops;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.sellerops.SellerOpsDtos.ActorCapabilities;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service phân quyền chi tiết cấp cửa hàng (owner / manager / staff / admin)
 * theo đúng logic của StoreHoursService.php.
 */
@Service
public class StoreCapabilityService {
    private final JdbcTemplate jdbc;

    public StoreCapabilityService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Long resolveActorStoreId(FirebasePrincipal p) {
        if (p == null || p.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Yêu cầu đăng nhập", "UNAUTHORIZED");
        }
        List<Long> rows = jdbc.query("""
                SELECT s.id
                FROM stores s
                LEFT JOIN merchants m ON m.id = s.merchant_id
                WHERE s.deleted_at IS NULL
                  AND (m.owner_user_id = ?
                       OR EXISTS (SELECT 1 FROM store_staff ss WHERE ss.store_id = s.id AND ss.user_id = ? AND ss.is_active = TRUE))
                ORDER BY s.id ASC
                LIMIT 1
                """, (rs, n) -> rs.getLong(1), p.userId(), p.userId());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public long requireActorStoreId(FirebasePrincipal p) {
        Long storeId = resolveActorStoreId(p);
        if (storeId == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Tài khoản chưa có cửa hàng", "STORE_NOT_FOUND");
        }
        return storeId;
    }

    public ActorCapabilities getActorCapabilities(FirebasePrincipal p, long storeId) {
        ActorCapabilities none = new ActorCapabilities(false, false, "none", false, false, false, false, false);
        if (p == null || p.userId() == null || storeId <= 0) {
            return none;
        }
        if ("admin".equals(p.databaseRole())) {
            return new ActorCapabilities(true, true, "admin", true, true, true, true, true);
        }

        List<Long> ownerCheck = jdbc.query("""
                SELECT 1 FROM stores s
                JOIN merchants m ON m.id = s.merchant_id
                WHERE s.id = ? AND s.deleted_at IS NULL AND m.owner_user_id = ?
                LIMIT 1
                """, (rs, n) -> rs.getLong(1), storeId, p.userId());
        if (!ownerCheck.isEmpty()) {
            return new ActorCapabilities(true, true, "owner", true, true, true, true, true);
        }

        List<Map<String, Object>> staffRows = jdbc.queryForList("""
                SELECT staff_role, can_manage_orders, can_manage_menu, can_view_finance, can_manage_staff
                FROM store_staff
                WHERE store_id = ? AND user_id = ? AND is_active = TRUE
                LIMIT 1
                """, storeId, p.userId());
        if (staffRows.isEmpty()) {
            return none;
        }
        Map<String, Object> row = staffRows.getFirst();
        String sr = String.valueOf(row.getOrDefault("staff_role", "staff")).toLowerCase(Locale.ROOT);
        boolean isOwnerRole = "owner".equals(sr);
        boolean isManager = "manager".equals(sr);

        boolean canOrders = optBool(row.get("can_manage_orders"), true);
        boolean canMenu = optBool(row.get("can_manage_menu"), isOwnerRole || isManager);
        boolean canFinance = optBool(row.get("can_view_finance"), isOwnerRole || isManager);
        boolean canStaff = optBool(row.get("can_manage_staff"), isOwnerRole);
        boolean canStore = isOwnerRole || isManager;

        return new ActorCapabilities(true, isOwnerRole, sr, canOrders, canMenu, canFinance, canStaff, canStore);
    }

    public boolean hasCapability(FirebasePrincipal p, long storeId, String capability) {
        ActorCapabilities caps = getActorCapabilities(p, storeId);
        return switch (capability) {
            case "hasAccess" -> caps.hasAccess();
            case "isOwner" -> caps.isOwner();
            case "canManageOrders" -> caps.canManageOrders();
            case "canManageMenu" -> caps.canManageMenu();
            case "canViewFinance" -> caps.canViewFinance();
            case "canManageStaff" -> caps.canManageStaff();
            case "canManageStore" -> caps.canManageStore();
            default -> false;
        };
    }

    public boolean canManageStore(FirebasePrincipal p, long storeId, List<String> allowedRoles) {
        if (p == null || p.userId() == null || storeId <= 0) {
            return false;
        }
        if ("admin".equals(p.databaseRole())) {
            return true;
        }
        ActorCapabilities caps = getActorCapabilities(p, storeId);
        if (!caps.hasAccess()) {
            return false;
        }
        if (caps.isOwner()) {
            return true;
        }
        return allowedRoles.contains(caps.staffRole());
    }

    public void requireCapability(FirebasePrincipal p, long storeId, String capability, String code, String message) {
        if (!hasCapability(p, storeId, capability)) {
            throw new ApiException(HttpStatus.FORBIDDEN, message, code);
        }
    }

    public void requireAdmin(FirebasePrincipal p, String message) {
        if (p == null || !"admin".equals(p.databaseRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, message, "ADMIN_ONLY");
        }
    }

    private static boolean optBool(Object val, boolean fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof Number n) {
            return n.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(val));
    }
}
