package com.example.dacs_3_composer.feature.admin.analytics

import com.example.dacs_3_composer.core.model.AdminFinanceDailyEnvelopeDto
import com.example.dacs_3_composer.core.model.AdminFinanceSummaryDto
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.FeePolicyVersionDto
import com.example.dacs_3_composer.core.model.OrderFinancialDetailDto
import com.example.dacs_3_composer.core.model.StoreFinanceOverviewDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartPersistenceStore
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AdminFinanceLogicTest {

    @Test
    fun gsonMapsServerFinanceSummarySeparatingCompletedOrderValueFromPlatformFeeRevenue() {
        val rawJson = """
            {
              "timezone": "Asia/Ho_Chi_Minh (+07:00)",
              "window": {"period": "MONTH", "startDate": "2026-11-01", "endDate": "2026-11-30", "observedDays": 28},
              "scale": {
                "itemsGrossVnd": 100000,
                "completedOrderValueVnd": 107000,
                "completedOrdersCount": 1,
                "averageCompletedOrderVnd": 107000,
                "merchantFundedDiscountVnd": 10000
              },
              "platformRevenue": {
                "merchantCommissionVnd": 9000,
                "customerServiceFeeVnd": 2000,
                "shippingFeeGrossCustomerPaidVnd": 20000,
                "driverPayoutLockedOnOrdersVnd": 17000,
                "deliverySpreadVnd": 3000,
                "feeReversalsVnd": 0,
                "netPlatformFeeRevenueVnd": 14000,
                "comparisonCurrentVnd": 14000,
                "comparisonPreviousVnd": 7000,
                "growthPercent": 100.0
              },
              "costs": {
                "platformPromoCostVnd": 5000,
                "knownPaymentProcessingCostVnd": 0,
                "paymentProcessingCostStatus": "PARTIALLY_UNKNOWN",
                "driverIncentiveCostVnd": 0,
                "platformRefundCostVnd": 0,
                "otherVariableCostVnd": 0,
                "totalKnownVariableCostVnd": 5000
              },
              "efficiency": {
                "provisionalContributionMarginVnd": 9000,
                "finalContributionMarginVnd": null,
                "provisionalMarginPerOrderVnd": 9000,
                "takeRateOnItemsGrossBps": 1400,
                "takeRatePercent": 14.0,
                "legacyUnallocatedCompletedCount": 2,
                "legacyUnallocatedGmvVnd": 190000,
                "unknownPaymentCostOrderCount": 1
              },
              "workingCapitalAndCashFlow": {
                "merchantUnpaidPayableVnd": 81000,
                "driverUnpaidPayableVnd": 17000,
                "driverUnremittedCodReceivableVnd": 107000,
                "pendingRefundObligationVnd": 0,
                "actualCashCollectedInPeriodVnd": 0,
                "actualCashDisbursedInPeriodVnd": 0,
                "reconciliationGapVnd": 107000
              }
            }
        """.trimIndent()

        val summary = FoodHubClient.gson.fromJson(rawJson, AdminFinanceSummaryDto::class.java)
        assertEquals(107000L, summary.scale.completedOrderValueVnd)
        assertEquals(14000L, summary.platformFeeRevenue.netPlatformFeeRevenueVnd)
        assertEquals(20000L, summary.platformFeeRevenue.shippingFeeCustomerPaidVnd)
        assertEquals(17000L, summary.platformFeeRevenue.driverPayableOnCompletedVnd)
        assertEquals(3000L, summary.platformFeeRevenue.deliverySpreadVnd)
        assertEquals(5000L, summary.variableCosts.totalKnownVariableCostsVnd)
        assertEquals(9000L, summary.efficiency.provisionalContributionMarginVnd)
        assertNull("Unknown online gateway fee must keep final margin null", summary.efficiency.finalContributionMarginVnd)
        assertEquals(1, summary.efficiency.unknownPaymentCostOrderCount)
        assertEquals(2, summary.efficiency.legacyUnallocatedCompletedCount)
        assertEquals(107000L, summary.workingCapitalAndCash.driverUnremittedCodReceivableVnd)
        assertEquals(0L, summary.workingCapitalAndCash.actualCashCollectedInPeriodVnd)
    }

    @Test
    fun dailyEnvelopeAndLegacyOrderAndFeePolicyParseCleanly() {
        val dailyJson = """
            {
              "window": {"period": "DAY", "startDate": "2026-11-28", "endDate": "2026-11-28"},
              "daily": [{
                "date": "2026-11-28",
                "completedOrdersCount": 2,
                "itemsGrossVnd": 200000,
                "completedOrderValueVnd": 214000,
                "driverPayableOrdersVnd": 34000,
                "netPlatformFeeRevenueVnd": 28000,
                "totalKnownCostVnd": 10000,
                "provisionalContributionMarginVnd": 18000,
                "unknownPaymentCostOrderCount": 0,
                "actualCashInVnd": 214000,
                "actualCashOutVnd": 81000
              }]
            }
        """.trimIndent()
        val env = FoodHubClient.gson.fromJson(dailyJson, AdminFinanceDailyEnvelopeDto::class.java)
        assertEquals(1, env.daily.size)
        assertEquals(34000L, env.daily[0].driverPayableVnd)
        assertEquals(10000L, env.daily[0].totalKnownVariableCostsVnd)
        assertEquals(214000L, env.daily[0].cashInVnd)

        val legacyJson = """{"orderId":"99","orderCode":"LEG99","allocationStatus":"LEGACY_UNALLOCATED","customerPayableVnd":95000}"""
        val legacyDetail = FoodHubClient.gson.fromJson(legacyJson, OrderFinancialDetailDto::class.java)
        assertTrue(legacyDetail.isLegacyUnallocated)

        val polJson = """{"id":"2","policyCode":"FH_STD_2026_V1","commissionRateBps":1000,"commissionRatePercent":10.0,"customerServiceFeeVnd":2000,"driverPayoutRateBps":8500,"driverPayoutRatePercent":85.0,"status":"PENDING_APPROVAL"}"""
        val pol = FoodHubClient.gson.fromJson(polJson, FeePolicyVersionDto::class.java)
        assertEquals(1000, pol.merchantCommissionBps)
        assertEquals(2000L, pol.customerServiceFeeFlatVnd)
        assertEquals(85.0, pol.driverPayoutPercent, 0.001)

        val storeFinJson = """{"storeId":"1","activePolicy":{"policyCode":"FH_STD_2026_V1","commissionRateBps":1000,"commissionRatePercent":10.0},"summary":{"itemsGrossVnd":100000,"commissionVnd":10000,"totalNetPayableVnd":90000,"totalPaidVnd":30000,"totalRemainingPayableVnd":60000}}"""
        val storeFin = FoodHubClient.gson.fromJson(storeFinJson, StoreFinanceOverviewDto::class.java)
        assertEquals(90000L, storeFin.summary.totalNetPayableVnd)
        assertEquals(60000L, storeFin.summary.totalRemainingPayableVnd)
    }

    @Test
    fun dateRangeResolverHandlesDayWeekMonthAndInvertedCustomRange() {
        val anchor = LocalDate.of(2026, 11, 28) // Saturday
        assertEquals(anchor to anchor, resolveAdminFinanceDateRange(AdminFinanceWindow.DAY, anchor))
        assertEquals(LocalDate.of(2026, 11, 23) to LocalDate.of(2026, 11, 29), resolveAdminFinanceDateRange(AdminFinanceWindow.WEEK, anchor))
        assertEquals(LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30), resolveAdminFinanceDateRange(AdminFinanceWindow.MONTH, anchor))
        assertEquals(
            LocalDate.of(2026, 11, 5) to LocalDate.of(2026, 11, 20),
            resolveAdminFinanceDateRange(AdminFinanceWindow.CUSTOM, anchor, "2026-11-20", "2026-11-05")
        )
    }

    @Test
    fun cartCheckoutIncludesExpectedPolicyCodeAndMintsFreshIdempotencyKeyWhenPolicyChanges() = runBlocking {
        val mem = mutableMapOf<String, String>()
        val fakeStore = object : CartPersistenceStore {
            override fun readAccountCartJson(uid: String): String? = mem[uid]
            override fun writeAccountCartJson(uid: String, json: String) { mem[uid] = json }
            override fun clearAccountCart(uid: String) { mem.remove(uid) }
        }
        val vm = CartViewModel(
            persistence = fakeStore,
            uidProvider = { "uid_test_1" },
            attachFirebaseAuthListener = false,
            overrideScope = this
        )
        val dish = DishItem(
            id = "101",
            name = "Phở Bò",
            price = 50000.0,
            description = "Phở truyền thống",
            imageUrl = "",
            category = "Món nước",
            isAvailable = true,
            restaurantId = "1",
            restaurantName = "Phở Việt"
        )
        vm.addToCart(dish, quantity = 2)

        val fpV1 = vm.buildCheckoutFingerprint("1", vm.uiState.value.cartItems, "123 Lê Lợi", "0901112222", "CASH", null, null, "BASELINE_NO_FEE")
        val fpV2 = vm.buildCheckoutFingerprint("1", vm.uiState.value.cartItems, "123 Lê Lợi", "0901112222", "CASH", null, null, "FH_STD_2026_V1")
        assertNotEquals("Changing feePolicyCode must produce a distinct checkout fingerprint", fpV1, fpV2)

        var capturedPayload: Map<String, Any?>? = null
        vm.placeOrder(
            customerName = "Khách Test",
            customerPhone = "0901112222",
            customerAddress = "123 Lê Lợi",
            customerLat = 16.07,
            customerLng = 108.22,
            restaurantId = "1",
            restaurantName = "Phở Việt",
            shippingFee = 15000.0,
            totalDishPrice = 100000.0,
            finalTotal = 117000.0,
            appliedPromotionId = null,
            appliedPromotionTitle = "",
            promotionDiscount = 0.0,
            paymentMethod = "CASH",
            expectedPolicyCode = "FH_STD_2026_V1",
            orderSubmitter = { payload ->
                capturedPayload = payload
                "555"
            },
            onSuccess = {},
            onFailure = { fail("Unexpected failure: $it") }
        )

        kotlinx.coroutines.yield()
        assertNotNull(capturedPayload)
        assertEquals("FH_STD_2026_V1", capturedPayload!!["expectedPolicyCode"])
        assertEquals(117000.0, capturedPayload!!["expectedTotal"])
    }
}
