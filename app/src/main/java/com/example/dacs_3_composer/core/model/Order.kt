package com.example.dacs_3_composer.core.model

enum class OrderStatus(val displayName: String) {
    PENDING_PAYMENT("Chờ thanh toán"),
    PENDING("Chờ xác nhận"),
    PROCESSING("Đang chuẩn bị"),
    ACCEPTED("Đã chuẩn bị xong"),
    SHIPPING("Đang giao hàng"),
    COMPLETED("Đã giao hàng"),
    CANCELLED("Đã hủy")
}

data class OrderItem(
    var dishId: String = "",
    var name: String = "",
    var quantity: Int = 0,
    var price: Double = 0.0,
    var imageUrl: String = "",
    var note: String = "",
    var selectedOptions: List<SelectedDishOption> = emptyList(),
    var optionsSummary: String = "",
    var userRating: Int? = null,
    var userReviewComment: String? = null
)

data class Order(
    var id: String = "",
    var code: String = "",
    var time: String = "",
    var acceptedAt: String? = null,
    var readyAt: String? = null,
    var scheduledFor: String? = null,
    var prepMinutes: Int? = null,
    var estimatedReadyAt: String? = null,
    var handoverCode: String? = null,
    var handoverBagCount: Int = 1,
    var handoverConfirmedAt: String? = null,
    var proofImageUrl: String? = null,
    var proofUploadedAt: String? = null,
    var status: String = "PENDING",
    var paymentMethod: String = "CASH",
    var paymentStatus: String = "PENDING",
    var refundStatus: String? = null,
    var isPaid: Boolean = false,

    var totalDishPrice: Double = 0.0,
    var shippingFee: Double = 20000.0,
    var serviceFee: Double = 0.0,
    var driverEarning: Double = 0.0,
    var merchantNetPayableVnd: Long? = null,
    var discountAmount: Double = 0.0,
    var totalPrice: Double = 0.0,

    var appliedPromotionId: String? = null,
    var appliedPromotionTitle: String = "",
    var promotionDiscount: Double = 0.0,

    var userId: String = "",
    var customerName: String = "",
    var customerPhone: String = "",
    var customerAddress: String = "",
    var customerLat: Double? = null,
    var customerLng: Double? = null,

    var restaurantId: String = "",
    var restaurantName: String = "",
    var restaurantAddress: String = "",
    var restaurantLat: Double? = null,
    var restaurantLng: Double? = null,

    var distanceKm: Double? = null,
    var estimatedMinutes: Int? = null,

    var shipperId: String = "",
    var driverName: String = "",
    var driverPhone: String = "",
    var driverVehiclePlate: String = "",
    var items: List<OrderItem> = emptyList(),
    var completedAt: String? = null,
    var restaurantCoverImage: String = "",
    var note: String = "",
    var cancelReason: String? = null,
    var hasReview: Boolean = false
) {
    constructor() : this(
        id = "", code = "", time = "", acceptedAt = null, readyAt = null, scheduledFor = null,
        prepMinutes = null, estimatedReadyAt = null, handoverCode = null, handoverBagCount = 1, handoverConfirmedAt = null,
        proofImageUrl = null, proofUploadedAt = null,
        status = "PENDING", paymentMethod = "CASH", paymentStatus = "PENDING", refundStatus = null, isPaid = false,
        totalDishPrice = 0.0, shippingFee = 20000.0, serviceFee = 0.0, driverEarning = 0.0, merchantNetPayableVnd = null,
        discountAmount = 0.0, totalPrice = 0.0,
        appliedPromotionId = null, appliedPromotionTitle = "", promotionDiscount = 0.0,
        userId = "", customerName = "", customerPhone = "", customerAddress = "",
        customerLat = null, customerLng = null,
        restaurantId = "", restaurantName = "", restaurantAddress = "",
        restaurantLat = null, restaurantLng = null,
        distanceKm = null, estimatedMinutes = null,
        shipperId = "", driverName = "", driverPhone = "", driverVehiclePlate = "",
        items = emptyList()
    )

    fun isPrepaidTransfer(): Boolean {
        val m = paymentMethod.uppercase()
        return m == "ONLINE" || m == "PAYOS" || (isPaid && m != "CASH")
    }

    fun effectiveDriverEarning(): Double =
        if (driverEarning > 0.0) driverEarning else kotlin.math.round(shippingFee * 0.85)

    fun codCollectAmount(): Double =
        if (isPrepaidTransfer()) 0.0 else totalPrice

    fun effectiveDistanceKm(): Double? {
        val explicit = distanceKm
        if (explicit != null && explicit > 0.0) return explicit
        val sLat = restaurantLat ?: return null
        val sLng = restaurantLng ?: return null
        val cLat = customerLat ?: return null
        val cLng = customerLng ?: return null
        if (sLat !in -90.0..90.0 || sLng !in -180.0..180.0 || cLat !in -90.0..90.0 || cLng !in -180.0..180.0) return null
        val r = 6371.0
        val dLat = Math.toRadians(cLat - sLat)
        val dLng = Math.toRadians(cLng - sLng)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(sLat)) * kotlin.math.cos(Math.toRadians(cLat)) *
            kotlin.math.sin(dLng / 2) * kotlin.math.sin(dLng / 2)
        val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
        val roadKm = kotlin.math.max(r * c, r * c * 1.25)
        return kotlin.math.round(roadKm * 10.0) / 10.0
    }

    fun effectiveEstimatedMinutes(): Int? {
        val explicit = estimatedMinutes
        if (explicit != null && explicit > 0) return explicit
        val km = effectiveDistanceKm() ?: return null
        return kotlin.math.max(5, kotlin.math.ceil((km / 24.0) * 60.0).toInt())
    }
}
