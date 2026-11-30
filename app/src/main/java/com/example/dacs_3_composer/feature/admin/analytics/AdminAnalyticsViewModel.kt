package com.example.dacs_3_composer.feature.admin.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.AdminFinanceDailyEnvelopeDto
import com.example.dacs_3_composer.core.model.AdminFinanceDailyPointDto
import com.example.dacs_3_composer.core.model.AdminFinanceSummaryDto
import com.example.dacs_3_composer.core.model.CsvExportDto
import com.example.dacs_3_composer.core.model.FeePolicyVersionDto
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.User
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class AnalyticsState(
    val totalUsers: Int = 0,
    val totalRestaurants: Int = 0,
    val totalShippers: Int = 0,
    val totalOrders: Int = 0,
    val shippingOrders: Int = 0,
    val completedOrders: Int = 0,
    val weeklyRevenue: List<Double> = List(7) { 0.0 },
    val orders: List<Order> = emptyList(),
    val users: List<User> = emptyList(),
    val stores: List<RestaurantDetail> = emptyList(),
    val activeStores: Int = 0,
    val adminName: String = "",
    val financeSummary: AdminFinanceSummaryDto = AdminFinanceSummaryDto(),
    val financeDaily: List<AdminFinanceDailyPointDto> = emptyList(),
    val feePolicies: List<FeePolicyVersionDto> = emptyList(),
    val window: AdminFinanceWindow = AdminFinanceWindow.MONTH,
    val anchorEpochDay: Long = LocalDate.now().toEpochDay(),
    val customStartDate: String = LocalDate.now().withDayOfMonth(1).toString(),
    val customEndDate: String = LocalDate.now().toString(),
    val selectedStoreId: String = "",
    val paymentMethodFilter: String = "ALL", // ALL, COD, PAYOS
    val settlementStatusFilter: String = "ALL", // ALL, UNSETTLED, SETTLED
    val isLoading: Boolean = true,
    val error: String? = null,
    val lastUpdated: String = ""
)

class AdminAnalyticsViewModel : ViewModel() {
    private val _analyticsState = MutableStateFlow(AnalyticsState())
    val analyticsState = _analyticsState.asStateFlow()
    private val loadMutex = Mutex()
    private var loaded = false

    fun refresh() {
        viewModelScope.launch { load(showLoading = true) }
    }

    /**
     * Lifecycle-aware loop invoked from `repeatOnLifecycle(Lifecycle.State.STARTED)`
     * so backgrounded screens do not waste network or battery.
     */
    suspend fun observeWhileStarted() {
        while (true) {
            load(showLoading = !loaded)
            delay(20_000L)
        }
    }

    fun updateFilters(
        window: AdminFinanceWindow = _analyticsState.value.window,
        anchorEpochDay: Long = _analyticsState.value.anchorEpochDay,
        customStartDate: String = _analyticsState.value.customStartDate,
        customEndDate: String = _analyticsState.value.customEndDate,
        selectedStoreId: String = _analyticsState.value.selectedStoreId,
        paymentMethodFilter: String = _analyticsState.value.paymentMethodFilter,
        settlementStatusFilter: String = _analyticsState.value.settlementStatusFilter
    ) {
        _analyticsState.update {
            it.copy(
                window = window,
                anchorEpochDay = anchorEpochDay,
                customStartDate = customStartDate,
                customEndDate = customEndDate,
                selectedStoreId = selectedStoreId,
                paymentMethodFilter = paymentMethodFilter,
                settlementStatusFilter = settlementStatusFilter
            )
        }
        refresh()
    }

    suspend fun exportCsv(type: String): CsvExportDto {
        val st = _analyticsState.value
        val (startDate, endDate) = resolveAdminFinanceDateRange(
            st.window,
            LocalDate.ofEpochDay(st.anchorEpochDay),
            st.customStartDate,
            st.customEndDate
        )
        val params = buildFinanceQueryParams(st, startDate, endDate).toMutableMap()
        params["type"] = type
        return FoodHubClient.getSingle("admin/finance/export-csv", params)
    }

    private fun buildFinanceQueryParams(
        state: AnalyticsState,
        startDate: LocalDate,
        endDate: LocalDate
    ): Map<String, String> {
        val params = mutableMapOf(
            "period" to state.window.apiCode,
            "startDate" to startDate.toString(),
            "endDate" to endDate.toString()
        )
        if (state.selectedStoreId.isNotBlank()) {
            params["storeId"] = state.selectedStoreId
        }
        if (state.paymentMethodFilter != "ALL") {
            params["paymentMethod"] = state.paymentMethodFilter.lowercase()
        }
        if (state.settlementStatusFilter != "ALL") {
            params["settlementStatus"] = state.settlementStatusFilter.lowercase()
        }
        return params
    }

    private suspend fun load(showLoading: Boolean = false) = loadMutex.withLock {
        val snapState = _analyticsState.value
        val (startDate, endDate) = resolveAdminFinanceDateRange(
            snapState.window,
            LocalDate.ofEpochDay(snapState.anchorEpochDay),
            snapState.customStartDate,
            snapState.customEndDate
        )
        val financeParams = buildFinanceQueryParams(snapState, startDate, endDate)

        _analyticsState.update { it.copy(isLoading = showLoading || !loaded, error = null) }
        try {
            coroutineScope {
                val summaryReq = async { FoodHubClient.getSingle<AdminFinanceSummaryDto>("admin/finance/summary", financeParams) }
                val dailyReq = async { FoodHubClient.getSingle<AdminFinanceDailyEnvelopeDto>("admin/finance/daily", financeParams) }
                val policiesReq = async { runCatching { FoodHubClient.list<FeePolicyVersionDto>("admin/fee-policies") }.getOrDefault(emptyList()) }
                val storesReq = async { runCatching { FoodHubClient.list<RestaurantDetail>("stores") }.getOrDefault(emptyList()) }
                val usersReq = async { runCatching { FoodHubClient.list<User>("users") }.getOrDefault(emptyList()) }
                val recentOrdersReq = async { runCatching { FoodHubClient.list<Order>("orders", mapOf("limit" to "30")) }.getOrDefault(emptyList()) }

                val summary = summaryReq.await()
                val daily = dailyReq.await().daily
                val policies = policiesReq.await()
                val stores = storesReq.await()
                val users = usersReq.await()
                val orders = recentOrdersReq.await()
                val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()

                _analyticsState.update { cur ->
                    cur.copy(
                        totalUsers = users.size,
                        totalRestaurants = users.count { it.role in setOf("restaurant", "seller") },
                        totalShippers = users.count { it.role in setOf("shipper", "driver") },
                        totalOrders = orders.size,
                        shippingOrders = orders.count { it.status in setOf("PENDING", "PROCESSING", "ACCEPTED", "SHIPPING") },
                        completedOrders = summary.scale.completedOrdersCount,
                        weeklyRevenue = daily.takeLast(7).map { it.netPlatformFeeRevenueVnd.toDouble() },
                        orders = orders,
                        users = users,
                        stores = stores,
                        activeStores = stores.count { it.isOpen },
                        adminName = users.firstOrNull { it.uid == uid }?.getDisplayName().orEmpty(),
                        financeSummary = summary,
                        financeDaily = daily,
                        feePolicies = policies,
                        isLoading = false,
                        error = null,
                        lastUpdated = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                    )
                }
                loaded = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            _analyticsState.update {
                it.copy(
                    isLoading = false,
                    error = FoodHubClient.extractReadableError(e, "Không tải được dữ liệu tài chính tổng quan. Vui lòng thử lại.")
                )
            }
        }
    }
}
