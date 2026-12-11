package com.example.backend.sellerops;

import java.math.BigDecimal;
import java.util.List;

/** DTOs cho các API quản lý quán, danh mục nền tảng, tùy chọn món và thao tác hàng loạt. */
public final class SellerOpsDtos {
    private SellerOpsDtos() { }

    public record ActorCapabilities(
            boolean hasAccess,
            boolean isOwner,
            String staffRole,
            boolean canManageOrders,
            boolean canManageMenu,
            boolean canViewFinance,
            boolean canManageStaff,
            boolean canManageStore) { }

    public record PlatformCategoryView(
            String id,
            String name,
            String slug,
            String iconUrl,
            int sortOrder,
            boolean isActive,
            int dishCount) { }

    public record PlatformCategoryRequest(
            String name,
            String slug,
            String iconUrl,
            Integer sortOrder,
            Boolean isActive) { }

    public record OptionView(
            String id,
            String groupId,
            String name,
            double extraPrice,
            boolean available,
            int sortOrder) { }

    public record OptionGroupView(
            String id,
            String name,
            int minSelect,
            int maxSelect,
            boolean required,
            int sortOrder,
            List<OptionView> options) { }

    public record OptionRequest(
            Long id,
            String name,
            BigDecimal extraPrice,
            Boolean available) { }

    public record OptionGroupRequest(
            Long id,
            String name,
            Integer minSelect,
            Integer maxSelect,
            List<OptionRequest> options) { }

    public record SaveOptionGroupsRequest(List<OptionGroupRequest> optionGroups) { }

    public record BulkSortOrderItem(Long id, Integer sortOrder) { }

    public record BulkDishRequest(
            Long restaurantId,
            List<Long> dishIds,
            Boolean available,
            String pausePreset,
            Boolean isHidden,
            String category,
            List<BulkSortOrderItem> sortOrders) { }

    public record WeeklyHourView(
            int weekday,
            boolean isClosed,
            String openTime,
            String closeTime,
            String breakStart,
            String breakEnd,
            boolean customConfigured) { }

    public record WeeklyHourRequest(
            Integer weekday,
            String openTime,
            String closeTime,
            Boolean isClosed,
            String breakStart,
            String breakEnd) { }

    public record StoreScheduleRequest(
            Integer avgPrepMinutes,
            String closedUntil,
            String closureReason,
            List<WeeklyHourRequest> weeklyHours) { }

    public record PauseStoreRequest(
            String preset,
            Integer minutes,
            String reason) { }

    public record StoreStaffView(
            String id,
            String userId,
            String uid,
            String name,
            String email,
            String phone,
            String staffRole,
            boolean canManageOrders,
            boolean canManageMenu,
            boolean canViewFinance,
            boolean canManageStaff,
            boolean isActive,
            String createdAt) { }

    public record UpsertStaffRequest(
            String email,
            String staffRole,
            Boolean canManageOrders,
            Boolean canManageMenu,
            Boolean canViewFinance,
            Boolean canManageStaff) { }

    public record MerchantVoucherRequest(
            String code,
            String title,
            String description,
            String imageUrl,
            String type,
            BigDecimal value,
            BigDecimal maxDiscount,
            BigDecimal minOrderValue,
            Integer usageLimit,
            String startDate,
            String endDate,
            String status) { }

    public record MerchantVoucherView(
            String id,
            String storeId,
            String fundingSource,
            String code,
            String imageUrl,
            String type,
            double value,
            double maxDiscount,
            double minOrderValue,
            int usageCount,
            int usageLimit,
            String description,
            String title,
            String status,
            String startDate,
            String endDate) { }
}
