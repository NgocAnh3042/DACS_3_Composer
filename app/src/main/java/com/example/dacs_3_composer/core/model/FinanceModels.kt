package com.example.dacs_3_composer.core.model

import com.google.gson.annotations.SerializedName

data class FinanceWindowDto(
    val period: String = "MONTH",
    val startDate: String = "",
    val endDate: String = "",
    val observedDays: Int = 0
)

data class FinanceScaleDto(
    val itemsGrossVnd: Long = 0L,
    val completedOrderValueVnd: Long = 0L,
    val completedOrdersCount: Int = 0,
    val averageCompletedOrderVnd: Long = 0L,
    val merchantFundedDiscountVnd: Long = 0L
)

data class FinanceFeeRevenueDto(
    val merchantCommissionVnd: Long = 0L,
    val customerServiceFeeVnd: Long = 0L,
    @SerializedName("shippingFeeGrossCustomerPaidVnd")
    val shippingFeeCustomerPaidVnd: Long = 0L,
    @SerializedName("driverPayoutLockedOnOrdersVnd")
    val driverPayableOnCompletedVnd: Long = 0L,
    val deliverySpreadVnd: Long = 0L,
    val feeReversalsVnd: Long = 0L,
    val netPlatformFeeRevenueVnd: Long = 0L,
    val comparisonCurrentVnd: Long = 0L,
    val comparisonPreviousVnd: Long = 0L,
    val growthPercent: Double? = null
)

data class FinanceVariableCostsDto(
    val platformPromoCostVnd: Long = 0L,
    val knownPaymentProcessingCostVnd: Long = 0L,
    val paymentProcessingCostStatus: String = "ALL_KNOWN",
    val driverIncentiveCostVnd: Long = 0L,
    val platformRefundCostVnd: Long = 0L,
    val otherVariableCostVnd: Long = 0L,
    @SerializedName("totalKnownVariableCostVnd")
    val totalKnownVariableCostsVnd: Long = 0L
)

data class FinanceEfficiencyDto(
    val provisionalContributionMarginVnd: Long = 0L,
    val finalContributionMarginVnd: Long? = null,
    val provisionalMarginPerOrderVnd: Long = 0L,
    val takeRateOnItemsGrossBps: Int? = null,
    val takeRatePercent: Double? = null,
    val takeRateDenominatorLabel: String = "",
    val incompleteFinancialDataOrdersCount: Int = 0,
    val legacyUnallocatedCompletedCount: Int = 0,
    val legacyUnallocatedGmvVnd: Long = 0L,
    val unknownPaymentCostOrderCount: Int = 0
)

data class FinanceWorkingCapitalDto(
    val merchantUnpaidPayableVnd: Long = 0L,
    val driverUnpaidPayableVnd: Long = 0L,
    val driverUnremittedCodReceivableVnd: Long = 0L,
    val pendingRefundObligationVnd: Long = 0L,
    val actualCashCollectedInPeriodVnd: Long = 0L,
    val actualCashDisbursedInPeriodVnd: Long = 0L,
    val reconciliationGapVnd: Long = 0L
)

data class PartnerDebtItemDto(
    val partnerType: String = "",
    val partnerId: String = "",
    val partnerName: String = "",
    val amountVnd: Long = 0L
)

data class AdminFinanceSummaryDto(
    val timezone: String = "Asia/Ho_Chi_Minh (+07:00)",
    val reportDisclaimer: String = "",
    val window: FinanceWindowDto = FinanceWindowDto(),
    val scale: FinanceScaleDto = FinanceScaleDto(),
    @SerializedName("platformRevenue")
    val platformFeeRevenue: FinanceFeeRevenueDto = FinanceFeeRevenueDto(),
    @SerializedName("costs")
    val variableCosts: FinanceVariableCostsDto = FinanceVariableCostsDto(),
    val efficiency: FinanceEfficiencyDto = FinanceEfficiencyDto(),
    @SerializedName("workingCapitalAndCashFlow")
    val workingCapitalAndCash: FinanceWorkingCapitalDto = FinanceWorkingCapitalDto(),
    val partnerDebts: List<PartnerDebtItemDto> = emptyList()
)

data class AdminFinanceDailyPointDto(
    val date: String = "",
    val completedOrdersCount: Int = 0,
    val itemsGrossVnd: Long = 0L,
    val completedOrderValueVnd: Long = 0L,
    val merchantFundedDiscountVnd: Long = 0L,
    val merchantCommissionVnd: Long = 0L,
    val customerServiceFeeVnd: Long = 0L,
    val shippingFeeGrossVnd: Long = 0L,
    @SerializedName("driverPayableOrdersVnd")
    val driverPayableVnd: Long = 0L,
    val deliverySpreadVnd: Long = 0L,
    val feeReversalsVnd: Long = 0L,
    val netPlatformFeeRevenueVnd: Long = 0L,
    val platformPromoCostVnd: Long = 0L,
    val knownPaymentProcessingCostVnd: Long = 0L,
    @SerializedName("unknownPaymentCostOrderCount")
    val unknownPaymentCostOrdersCount: Int = 0,
    val driverIncentiveCostVnd: Long = 0L,
    val platformRefundCostVnd: Long = 0L,
    val otherVariableCostVnd: Long = 0L,
    @SerializedName("totalKnownCostVnd")
    val totalKnownVariableCostsVnd: Long = 0L,
    val provisionalContributionMarginVnd: Long = 0L,
    val finalContributionMarginVnd: Long? = null,
    @SerializedName("actualCashInVnd")
    val cashInVnd: Long = 0L,
    @SerializedName("actualCashOutVnd")
    val cashOutVnd: Long = 0L,
    @SerializedName("legacyUnallocatedCount")
    val legacyCompletedOrdersCount: Int = 0,
    @SerializedName("legacyUnallocatedGmvVnd")
    val legacyCompletedGmvVnd: Long = 0L
)

data class AdminFinanceDailyEnvelopeDto(
    val window: FinanceWindowDto = FinanceWindowDto(),
    val daily: List<AdminFinanceDailyPointDto> = emptyList()
)

data class FeePolicyVersionDto(
    val id: String = "",
    val policyCode: String = "",
    val title: String = "",
    @SerializedName("commissionRateBps")
    val merchantCommissionBps: Int = 0,
    @SerializedName("commissionRatePercent")
    val merchantCommissionPercent: Double = 0.0,
    @SerializedName("customerServiceFeeVnd")
    val customerServiceFeeFlatVnd: Long = 0L,
    @SerializedName("driverPayoutRateBps")
    val driverPayoutBps: Int = 8500,
    @SerializedName("driverPayoutRatePercent")
    val driverPayoutPercent: Double = 85.0,
    val taxMode: String = "NONE",
    val taxRateBps: Int = 0,
    val status: String = "PENDING_APPROVAL",
    val isLocked: Boolean = false,
    val effectiveFrom: String = "",
    val effectiveTo: String? = null,
    val changeReason: String = "",
    val createdByName: String? = null,
    val approvedByName: String? = null,
    val approvedAt: String? = null,
    val createdAt: String = ""
)

data class StoreCommissionAgreementDto(
    val id: String = "",
    val storeId: String = "",
    @SerializedName("agreementCode")
    val contractReference: String? = null,
    @SerializedName("commissionRateBps")
    val commissionBps: Int = 0,
    @SerializedName("commissionRatePercent")
    val commissionPercent: Double = 0.0,
    @SerializedName("customServiceFeeVnd")
    val serviceFeeOverrideFlatVnd: Long? = null,
    val status: String = "PENDING_CONFIRMATION",
    val isLocked: Boolean = false,
    val effectiveFrom: String = "",
    val effectiveTo: String? = null,
    val reason: String? = null,
    val merchantConfirmedAt: String? = null,
    val adminApprovedAt: String? = null
)

data class PlatformFinancialEntryDto(
    val id: String = "",
    val category: String = "",
    val direction: String = "",
    val amountVnd: Long = 0L,
    val effectiveAt: String = "",
    val referenceCode: String? = null,
    val description: String = ""
)

data class OrderRefundAllocationDto(
    val id: String = "",
    val amountVnd: Long = 0L,
    val refundScope: String = "",
    val merchantBorneVnd: Long = 0L,
    val platformBorneVnd: Long = 0L,
    val commissionReversedVnd: Long = 0L,
    val serviceFeeReversedVnd: Long = 0L,
    val status: String = "",
    val refundReference: String? = null
)

data class OrderFinancialDetailDto(
    val orderId: String = "",
    val orderCode: String = "",
    val storeId: String = "",
    val storeName: String = "",
    val orderStatus: String = "",
    val status: String = "",
    val allocationStatus: String? = null,
    val message: String? = null,
    val paymentMethod: String = "",
    val recognitionState: String = "",
    val feePolicyCode: String = "",
    val lockedAt: String = "",
    val recognizedAt: String? = null,
    val customerPayableVnd: Long = 0L,
    val customerPaidActualVnd: Long = 0L,
    val itemsGrossVnd: Long = 0L,
    val merchantFundedItemDiscountVnd: Long = 0L,
    val merchantFundedShippingDiscountVnd: Long = 0L,
    val merchantFundedDiscountVnd: Long = 0L,
    val platformFundedDiscountVnd: Long = 0L,
    val voucherCode: String? = null,
    val voucherFundingSource: String? = null,
    val commissionBaseVnd: Long = 0L,
    val commissionRateBps: Int = 0,
    val merchantCommissionVnd: Long = 0L,
    val merchantPayableVnd: Long = 0L,
    val shippingFeeGrossVnd: Long = 0L,
    val driverPayoutRateBps: Int = 8500,
    val driverPayableVnd: Long = 0L,
    val deliverySpreadVnd: Long = 0L,
    val customerServiceFeeGrossVnd: Long = 0L,
    val taxMode: String = "NONE",
    val taxAmountVnd: Long = 0L,
    val paymentCostStatus: String = "UNKNOWN",
    val paymentProcessingCostVnd: Long? = null,
    val provisionalContributionMarginVnd: Long? = null,
    val finalContributionMarginVnd: Long? = null,
    val balanceCheckDeltaVnd: Long = 0L,
    val merchantSettlementStatus: String? = null,
    val refunds: List<OrderRefundAllocationDto> = emptyList(),
    val ledgerHistory: List<PlatformFinancialEntryDto> = emptyList()
) {
    val isLegacyUnallocated: Boolean
        get() = allocationStatus.equals("LEGACY_UNALLOCATED", ignoreCase = true) ||
            (feePolicyCode.isBlank() && itemsGrossVnd == 0L && merchantPayableVnd == 0L)
}

data class MerchantSettlementPeriodDto(
    val id: String = "",
    val storeId: String = "",
    val storeName: String = "",
    val periodCode: String = "",
    val periodStart: String = "",
    val periodEnd: String = "",
    val itemsGrossVnd: Long = 0L,
    val merchantDiscountVnd: Long = 0L,
    val commissionVnd: Long = 0L,
    val refundDeductionVnd: Long = 0L,
    val adjustmentVnd: Long = 0L,
    val netPayableVnd: Long = 0L,
    val paidAmountVnd: Long = 0L,
    val remainingPayableVnd: Long = 0L,
    val status: String = "OPEN",
    val closedAt: String? = null,
    val note: String? = null
)

data class MerchantPayoutDto(
    val id: String = "",
    val periodId: String? = null,
    val storeId: String = "",
    val storeName: String = "",
    val payoutMethod: String = "bank_transfer_manual",
    val reversalOfPayoutId: String? = null,
    val amountVnd: Long = 0L,
    val referenceCode: String = "",
    val proofNote: String? = null,
    val status: String = "RECORDED_PAID",
    val paidAt: String = ""
)

data class MerchantLedgerEntryDto(
    val id: String = "",
    val orderId: String? = null,
    val orderCode: String? = null,
    val entryType: String = "",
    val itemsGrossVnd: Long = 0L,
    val merchantDiscountVnd: Long = 0L,
    val commissionVnd: Long = 0L,
    val payableDeltaVnd: Long = 0L,
    val description: String = "",
    val effectiveAt: String = ""
)

data class MerchantSettlementInquiryDto(
    val id: String = "",
    val storeId: String = "",
    val storeName: String = "",
    val settlementPeriodId: String? = null,
    val subject: String = "",
    val message: String = "",
    val status: String = "OPEN",
    val adminReply: String? = null,
    val createdByName: String = "",
    val createdAt: String = ""
)

data class StorePayableBalanceDto(
    val storeId: String = "",
    val storeName: String = "",
    val itemsGrossVnd: Long = 0L,
    val commissionVnd: Long = 0L,
    val totalEarnedNetVnd: Long = 0L,
    val totalPaidNetVnd: Long = 0L,
    val unpaidBalanceVnd: Long = 0L
)

data class MerchantSettlementSummaryDto(
    val itemsGrossVnd: Long = 0L,
    val merchantDiscountVnd: Long = 0L,
    val commissionVnd: Long = 0L,
    val refundDeductionVnd: Long = 0L,
    val adjustmentVnd: Long = 0L,
    val totalNetPayableVnd: Long = 0L,
    val totalPaidVnd: Long = 0L,
    val totalRemainingPayableVnd: Long = 0L
)

data class MerchantSettlementBundleDto(
    val summary: MerchantSettlementSummaryDto = MerchantSettlementSummaryDto(),
    val storeBalances: List<StorePayableBalanceDto> = emptyList(),
    val periods: List<MerchantSettlementPeriodDto> = emptyList(),
    val payouts: List<MerchantPayoutDto> = emptyList(),
    val inquiries: List<MerchantSettlementInquiryDto> = emptyList()
)

data class ActiveMerchantCommissionPolicyDto(
    val policyCode: String = "",
    val storeAgreementCode: String? = null,
    val commissionRateBps: Int = 0,
    val commissionRatePercent: Double = 0.0,
    val customerServiceFeeVnd: Long = 0L
)

data class StoreFinanceWindowSummaryDto(
    val from: String? = null,
    val to: String? = null,
    val itemsGrossVnd: Long = 0L,
    val merchantDiscountVnd: Long = 0L,
    val commissionVnd: Long = 0L,
    val refundDeductionVnd: Long = 0L,
    val adjustmentVnd: Long = 0L,
    val netPayableVnd: Long = 0L,
    val completedOrdersCount: Int = 0,
    val legacyUnallocatedOrdersCount: Int = 0,
    val legacyUnallocatedSubtotalVnd: Long = 0L
)

data class StoreFinanceOverviewDto(
    val storeId: String = "",
    val activePolicy: ActiveMerchantCommissionPolicyDto = ActiveMerchantCommissionPolicyDto(),
    val summary: MerchantSettlementSummaryDto = MerchantSettlementSummaryDto(),
    val todaySummary: StoreFinanceWindowSummaryDto = StoreFinanceWindowSummaryDto(),
    val periodSummary: StoreFinanceWindowSummaryDto = StoreFinanceWindowSummaryDto(),
    val pendingAgreementsCount: Int = 0,
    val legacyUnallocatedOrdersCount: Int = 0,
    val legacyUnallocatedSubtotalVnd: Long = 0L,
    val periods: List<MerchantSettlementPeriodDto> = emptyList(),
    val payouts: List<MerchantPayoutDto> = emptyList(),
    val recentEntries: List<MerchantLedgerEntryDto> = emptyList(),
    val inquiries: List<MerchantSettlementInquiryDto> = emptyList()
)

data class CsvExportDto(
    val filename: String = "foodhub_export.csv",
    val mimeType: String = "text/csv;charset=utf-8",
    val rowsCount: Int = 0,
    val csv: String = "",
    val csvContent: String = ""
) {
    val resolvedCsv: String
        get() = csvContent.ifBlank { csv }
}
