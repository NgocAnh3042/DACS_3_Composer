package com.example.dacs_3_composer.core.model

data class RefundLogDto(
    val id: String = "",
    val actorName: String = "",
    val fromStatus: String? = null,
    val toStatus: String = "",
    val note: String = "",
    val referenceCode: String? = null,
    val createdAt: String = ""
)

data class RefundRequestDto(
    val id: String = "",
    val orderId: String = "",
    val orderCode: String = "",
    val orderStatus: String = "",
    val paymentId: String? = null,
    val paymentMethod: String = "",
    val paymentStatus: String = "",
    val gatewayTxnId: String? = null,
    val paymentLinkId: String? = null,
    val customerName: String = "",
    val customerPhone: String = "",
    val storeName: String = "",
    val amount: Double = 0.0,
    val reason: String = "",
    val triggerSource: String = "",
    val status: String = "PENDING_REVIEW",
    val refundReference: String? = null,
    val resolutionNote: String? = null,
    val processedByName: String? = null,
    val processedAt: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val logs: List<RefundLogDto> = emptyList()
)

data class ComplaintLogDto(
    val id: String = "",
    val actorName: String = "",
    val actorRole: String = "",
    val action: String = "",
    val fromStatus: String? = null,
    val toStatus: String = "",
    val message: String = "",
    val attachments: List<String> = emptyList(),
    val createdAt: String = ""
)

data class ComplaintDto(
    val id: String = "",
    val code: String = "",
    val orderId: String = "",
    val orderCode: String = "",
    val orderStatus: String = "",
    val paymentMethod: String = "",
    val paymentStatus: String = "",
    val orderTotalAmount: Double = 0.0,
    val customerId: String = "",
    val customerName: String = "",
    val customerPhone: String = "",
    val storeId: String = "",
    val storeName: String = "",
    val assignedAdminId: String? = null,
    val assignedAdminName: String? = null,
    val conversationId: String? = null,
    val category: String = "OTHER",
    val categoryLabel: String = "Khiếu nại đơn hàng",
    val title: String = "",
    val description: String = "",
    val images: List<String> = emptyList(),
    val status: String = "OPEN",
    val resolutionType: String? = null,
    val resolutionNote: String? = null,
    val reopenedCount: Int = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
    val logs: List<ComplaintLogDto> = emptyList()
)

data class ReviewDto(
    val id: String = "",
    val reviewType: String = "ORDER",
    val orderId: String = "",
    val orderCode: String = "",
    val dishId: String? = null,
    val dishName: String? = null,
    val storeId: String = "",
    val storeName: String = "",
    val customerName: String = "",
    val customerAvatar: String = "",
    val rating: Int = 5,
    val storeRating: Int = 5,
    val driverRating: Int? = null,
    val comment: String = "",
    val driverComment: String = "",
    val images: List<String> = emptyList(),
    val sellerReply: String? = null,
    val sellerRepliedAt: String? = null,
    val moderationStatus: String = "VISIBLE",
    val moderationNote: String? = null,
    val createdAt: String = ""
)

data class EligibleDishOrderDto(
    val orderId: String = "",
    val orderCode: String = "",
    val completedAt: String? = null
)

data class DishReviewEligibilityDto(
    val dishId: String = "",
    val ratingAvg: Double = 0.0,
    val ratingCount: Int = 0,
    val canReview: Boolean = false,
    val alreadyReviewedCompletedCount: Int = 0,
    val eligibleOrders: List<EligibleDishOrderDto> = emptyList(),
    val reviews: List<ReviewDto> = emptyList()
)

data class OrderQuoteDto(
    val currency: String = "VND",
    val feePolicyCode: String = "BASELINE_NO_FEE",
    val itemsGrossVnd: Long = 0L,
    val shippingFeeVnd: Long = 0L,
    val serviceFeeVnd: Long = 0L,
    val merchantDiscountVnd: Long = 0L,
    val platformDiscountVnd: Long = 0L,
    val discountVnd: Long = 0L,
    val voucherFundingSource: String? = null,
    val appliedPromotionCode: String? = null,
    val taxMode: String = "TAX_INCLUSIVE_LISTED_PRICE",
    val taxAmountVnd: Long = 0L,
    val totalVnd: Long = 0L
)

data class DriverLedgerSummaryDto(
    val completedTrips: Int = 0,
    val shippingFeeCustomerPaid: Double = 0.0,
    val driverEarning: Double = 0.0,
    val codCollected: Double = 0.0,
    val codRemitted: Double = 0.0,
    val driverPayableToPlatform: Double = 0.0,
    val platformPayableToDriver: Double = 0.0,
    val adjustments: Double = 0.0,
    val netBalance: Double = 0.0
)

data class DriverLedgerEntryDto(
    val id: String = "",
    val driverId: String = "",
    val orderId: String? = null,
    val orderCode: String? = null,
    val entryType: String = "",
    val shippingFeeCustomerPaid: Double = 0.0,
    val driverEarningAmount: Double = 0.0,
    val codCollectedAmount: Double = 0.0,
    val driverPayableDelta: Double = 0.0,
    val platformPayableDelta: Double = 0.0,
    val description: String = "",
    val referenceCode: String? = null,
    val createdAt: String = ""
)

data class SettlementPeriodDto(
    val id: String = "",
    val driverId: String = "",
    val driverName: String = "",
    val periodCode: String = "",
    val periodStart: String = "",
    val periodEnd: String = "",
    val grossShippingFee: Double = 0.0,
    val driverEarning: Double = 0.0,
    val codCollected: Double = 0.0,
    val codRemitted: Double = 0.0,
    val platformPayable: Double = 0.0,
    val driverPayable: Double = 0.0,
    val adjustmentAmount: Double = 0.0,
    val status: String = "OPEN",
    val settlementReference: String? = null,
    val note: String? = null,
    val settledAt: String? = null
)

data class DriverLedgerReportDto(
    val summary: DriverLedgerSummaryDto = DriverLedgerSummaryDto(),
    val entries: List<DriverLedgerEntryDto> = emptyList(),
    val settlementPeriods: List<SettlementPeriodDto> = emptyList()
)

data class ReorderPreviewItemDto(
    val dishId: String = "",
    val name: String = "",
    val imageUrl: String = "",
    val category: String = "",
    val quantity: Int = 1,
    val oldUnitPrice: Double = 0.0,
    val liveBasePrice: Double = 0.0,
    val liveUnitPrice: Double = 0.0,
    val available: Boolean = true,
    val reason: String? = null,
    val selectedOptions: List<SelectedDishOption> = emptyList(),
    val note: String = "",
    val hasMissingRequiredOptions: Boolean = false
)

data class ReorderPreviewDto(
    val orderId: String = "",
    val orderCode: String = "",
    val restaurantId: String = "",
    val restaurantName: String = "",
    val restaurantOpen: Boolean = true,
    val operationalStatus: String = "OPEN",
    val operationalStatusLabel: String = "Đang nhận đơn",
    val isAcceptingImmediate: Boolean = true,
    val items: List<ReorderPreviewItemDto> = emptyList(),
    val unavailableItems: List<String> = emptyList(),
    val priceChanges: List<String> = emptyList(),
    val canReorder: Boolean = false
)

data class SearchHistoryItemDto(
    val id: String = "",
    val query: String = "",
    val normalizedQuery: String = "",
    val searchedAt: String = ""
)

data class RecommendationPrefsDto(
    val userId: Int = 0,
    val searchPersonalizationEnabled: Boolean = true,
    val retentionDays: Int = 90,
    val updatedAt: String? = null
)

data class AiPersonalizationPrefsDto(
    val personalizationEnabled: Boolean = true,
    val dietaryTags: List<String> = emptyList(),
    val spicyLevel: String? = null,
    val dislikedIngredients: List<String> = emptyList(),
    val preferredCategories: List<String> = emptyList(),
    val typicalBudgetVnd: Long? = null,
    val updatedAt: String? = null
)

data class PlatformCategoryDto(
    val id: String = "",
    val name: String = "",
    val slug: String = "",
    val iconUrl: String = "",
    val sortOrder: Int = 0,
    val isActive: Boolean = true,
    val dishCount: Int = 0
)

data class MerchantCopilotKpiDto(
    val totalOrders30d: Int = 0,
    val completedOrders30d: Int = 0,
    val cancelledOrders30d: Int = 0,
    val completionRatePercent: Double = 0.0,
    val cancelRatePercent: Double = 0.0,
    val grossRevenue30dVnd: Long = 0L,
    val storeRatingAvg: Double = 0.0,
    val storeRatingCount: Int = 0,
    val outOfStockCount: Int = 0,
    val unansweredReviewsCount: Int = 0
)

data class PeakHourDto(
    val hour: Int = 0,
    val windowLabel: String = "",
    val orderCount: Int = 0
)

data class LowRatedDishDto(
    val dishId: String = "",
    val name: String = "",
    val avgRating: Double = 0.0,
    val reviewCount: Int = 0
)

data class CopilotInsightDto(
    val severity: String = "info",
    val title: String = "",
    val detail: String = "",
    val actionType: String = ""
)

data class CopilotReplyDraftDto(
    val tone: String = "",
    val text: String = ""
)

data class CopilotUnansweredReviewDto(
    val reviewId: String = "",
    val orderId: String = "",
    val customerName: String = "",
    val rating: Int = 5,
    val comment: String = "",
    val createdAt: String = "",
    val suggestedReply: String = "",
    val draftOptions: List<CopilotReplyDraftDto> = emptyList()
)

data class MerchantCopilotReportDto(
    val storeName: String = "",
    val windowDays: Int = 30,
    val generatedAt: String = "",
    val kpis: MerchantCopilotKpiDto = MerchantCopilotKpiDto(),
    val peakHours: List<PeakHourDto> = emptyList(),
    val lowRatedDishes: List<LowRatedDishDto> = emptyList(),
    val insights: List<CopilotInsightDto> = emptyList(),
    val unansweredReviews: List<CopilotUnansweredReviewDto> = emptyList()
)
