package com.example.dacs_3_composer.core.model


data class StoreCapabilitiesDto(
    val hasAccess: Boolean = true,
    val isOwner: Boolean = true,
    val staffRole: String = "owner",
    val canManageOrders: Boolean = true,
    val canManageMenu: Boolean = true,
    val canViewFinance: Boolean = true,
    val canManageStaff: Boolean = true,
    val canManageStore: Boolean = true
)

data class StoreWeeklyHourDto(
    val weekday: Int = 0,
    val isClosed: Boolean = false,
    val openTime: String = "08:00",
    val closeTime: String = "22:00",
    val breakStart: String? = null,
    val breakEnd: String? = null,
    val customConfigured: Boolean = false
)

data class StoreStaffMemberDto(
    val id: String = "",
    val userId: String = "",
    val uid: String = "",
    val name: String = "",
    val email: String = "",
    val phone: String = "",
    val staffRole: String = "staff",
    val canManageOrders: Boolean = true,
    val canManageMenu: Boolean = false,
    val canViewFinance: Boolean = false,
    val canManageStaff: Boolean = false,
    val isActive: Boolean = true,
    val createdAt: String = ""
)

data class RestaurantDetail(
    var id: String = "",
    val name: String = "",
    val storeStatus: String = "ACTIVE",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
    var address: String = "", // Chuyển thành var để tiện gán cập nhật chuỗi chữ từ Map
    val deliveryTime: String = "15-20 min",
    val distance: String = "0.5 km",
    val description: String = "",
    val coverImage: String = "",
    val avatarUrl: String = "",
    val email: String = "",
    val phone: String = "",
    val openTime: String = "",
    val closeTime: String = "",

    // Cài đặt thông báo
    val orderNotify: Boolean = true,
    val soundNotify: Boolean = true,
    val pushNotify: Boolean = true,
    val emailNotify: Boolean = false,
    val promoNotify: Boolean = false,

    // 🌟 BỔ SUNG 2 TRƯỜNG NÀY ĐỂ ĐỊNH VỊ QUÁN
    val latitude: Double? = null,
    val longitude: Double? = null,
    val distanceKm: Double? = null,
    val shippingFee: Double = 15000.0,
    val isOpen: Boolean = true,
    val avgPrepMinutes: Int = 25,
    val closedUntil: String? = null,
    val closureReason: String? = null,
    val operationalStatus: String = "OPEN",
    val operationalStatusLabel: String = "Đang nhận đơn",
    val isAcceptingImmediate: Boolean = true,
    val capabilities: StoreCapabilitiesDto = StoreCapabilitiesDto(),
    val outOfStockDishesCount: Int = 0,
    val pendingAgreementsCount: Int = 0,
    val unansweredReviewsCount: Int = 0,
    val serverTime: String? = null,
    val weeklyHours: List<StoreWeeklyHourDto> = emptyList()
) {
    // Constructor không tham số bắt buộc cho Firestore .toObject()
    constructor() : this(
        "", "", "ACTIVE", 0.0, 0, "", "15-20 phút", "Chưa rõ vị trí", "", "", "", "", "", "", "",
        true, true, true, false, false, null, null, null, 15000.0, true, 25, null, null
    )
}
