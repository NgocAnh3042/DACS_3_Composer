package com.example.dacs_3_composer.feature.restaurant.common

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.StoreFinanceOverviewDto
import com.example.dacs_3_composer.core.model.TopDish
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ActivityLogRepository
import com.example.dacs_3_composer.data.repository.RestaurantStoreRepository
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class RestaurantWorkspaceUiState(
    val store: RestaurantDetail? = null,
    val orders: List<Order> = emptyList(),
    val dishes: List<Dish> = emptyList(),
    val financeOverview: StoreFinanceOverviewDto? = null,
    val financePermissionDenied: Boolean = false,
    val topDishes: List<TopDish> = emptyList(),
    val isInitialLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isPausingStore: Boolean = false,
    val lastSyncedAt: String = "",
    val syncError: String? = null,
    val actionMessage: String? = null
)

/**
 * Single authoritative operational ViewModel shared across Restaurant tabs so there is
 * NO duplicate polling across Overview / Orders / Finance / Manage.
 * Keeps previously loaded data visible when refresh fails and flags stale state clearly.
 */
class RestaurantWorkspaceViewModel : ViewModel() {
    private val auth = FirebaseAuth.getInstance()
    private val activityLogRepository = ActivityLogRepository()
    private val syncMutex = Mutex()
    private var pollingJob: Job? = null

    private val _uiState = MutableStateFlow(RestaurantWorkspaceUiState())
    val uiState: StateFlow<RestaurantWorkspaceUiState> = _uiState.asStateFlow()

    // Khóa thao tác theo từng đơn để chống bấm lặp
    private val _mutatingOrderIds = MutableStateFlow<Set<String>>(emptySet())
    val mutatingOrderIds: StateFlow<Set<String>> = _mutatingOrderIds.asStateFlow()

    // Điều hướng nhảy thẳng sang đúng bộ lọc / đúng đơn ở tab Đơn hàng
    private val _requestedOrderGroup = MutableStateFlow<RestaurantOrderGroup?>(null)
    val requestedOrderGroup: StateFlow<RestaurantOrderGroup?> = _requestedOrderGroup.asStateFlow()

    private val _requestedHighlightOrderId = MutableStateFlow<String?>(null)
    val requestedHighlightOrderId: StateFlow<String?> = _requestedHighlightOrderId.asStateFlow()

    private val currentUid: String
        get() = auth.currentUser?.uid.orEmpty()

    fun requestOpenOrders(group: RestaurantOrderGroup? = null, highlightOrderId: String? = null) {
        if (group != null) _requestedOrderGroup.value = group
        if (!highlightOrderId.isNullOrBlank()) _requestedHighlightOrderId.value = highlightOrderId
    }

    fun consumeRequestedOrderGroup() {
        _requestedOrderGroup.value = null
    }

    fun consumeHighlightOrderId() {
        _requestedHighlightOrderId.value = null
    }

    fun clearActionMessage() {
        _uiState.value = _uiState.value.copy(actionMessage = null)
    }

    fun startActiveSync() {
        if (currentUid.isBlank() || pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            var first = _uiState.value.lastSyncedAt.isBlank()
            while (isActive) {
                syncAll(showSpinner = first)
                first = false
                delay(8_000L)
            }
        }
    }

    fun stopActiveSync() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun refreshNow(forceInvalidate: Boolean = true) {
        if (currentUid.isBlank()) return
        viewModelScope.launch {
            if (forceInvalidate) {
                FoodHubClient.invalidateCache("stores", "orders", "dishes")
            }
            syncAll(showSpinner = true)
        }
    }

    private suspend fun syncAll(showSpinner: Boolean) = syncMutex.withLock {
        val current = _uiState.value
        _uiState.value = current.copy(
            isInitialLoading = current.lastSyncedAt.isBlank() && showSpinner,
            isRefreshing = showSpinner
        )
        try {
            val bundle = coroutineScope {
                val storeDef = async {
                    runCatching { FoodHubClient.get<RestaurantDetail>("stores", "mine") }
                        .getOrElse { RestaurantStoreRepository.ensureStore() }
                }
                val ordersDef = async { FoodHubClient.list<Order>("orders") }

                val store = storeDef.await()
                val orders = ordersDef.await()
                    .filter { it.status != OrderStatus.PENDING_PAYMENT.name }
                    .sortedByDescending { it.id.toLongOrNull() ?: 0L }

                val dishesDef = async {
                    runCatching {
                        FoodHubClient.list<Dish>(
                            "dishes",
                            mapOf("restaurantId" to store.id, "includeUnavailable" to "1")
                        )
                    }.getOrElse { _uiState.value.dishes }
                }

                val financeDef = async {
                    if (!store.capabilities.canViewFinance) {
                        null to true
                    } else {
                        runCatching {
                            FoodHubClient.getSingle<StoreFinanceOverviewDto>("stores/mine/finance") to false
                        }.getOrElse { err ->
                            val is403 = err is com.example.dacs_3_composer.data.remote.FoodHubApiException && err.statusCode == 403
                            _uiState.value.financeOverview to is403
                        }
                    }
                }

                val dishes = dishesDef.await()
                val (finance, denied) = financeDef.await()
                Quad(store, orders, dishes, finance to denied)
            }

            val topDishes = computeTopDishes(bundle.orders, bundle.dishes)
            val nowClock = LocalTime.now(VN_ZONE).format(DateTimeFormatter.ofPattern("HH:mm"))
            _uiState.value = _uiState.value.copy(
                store = bundle.store,
                orders = bundle.orders,
                dishes = bundle.dishes,
                financeOverview = bundle.financePair.first,
                financePermissionDenied = bundle.financePair.second,
                topDishes = topDishes,
                isInitialLoading = false,
                isRefreshing = false,
                lastSyncedAt = nowClock,
                syncError = null
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("RestaurantWorkspaceVM", "Lỗi đồng bộ dữ liệu quán", e)
            _uiState.value = _uiState.value.copy(
                isInitialLoading = false,
                isRefreshing = false,
                syncError = FoodHubClient.extractReadableError(e, "Chưa đồng bộ được với máy chủ.")
            )
        }
    }

    private data class Quad(
        val store: RestaurantDetail,
        val orders: List<Order>,
        val dishes: List<Dish>,
        val financePair: Pair<StoreFinanceOverviewDto?, Boolean>
    )

    private fun computeTopDishes(orders: List<Order>, storeDishes: List<Dish>): List<TopDish> {
        val completedOrders = orders.filter { it.status == OrderStatus.COMPLETED.name }
        val dishById = storeDishes.associateBy { it.id }
        val dishByName = storeDishes.associateBy { it.name.trim().lowercase(Locale.ROOT) }
        data class DishAgg(var count: Int = 0, var displayName: String = "", var imageUrl: String = "")
        val map = LinkedHashMap<String, DishAgg>()
        completedOrders.flatMap { it.items }.forEach { item ->
            val rawName = item.name.trim()
            if (rawName.isBlank()) return@forEach
            val key = if (item.dishId.isNotBlank()) "id:${item.dishId}" else "name:${rawName.lowercase(Locale.ROOT)}"
            val resolved = dishById[item.dishId] ?: dishByName[rawName.lowercase(Locale.ROOT)]
            val resolvedImg = item.imageUrl.trim().ifBlank { resolved?.imageUrl?.trim().orEmpty() }
            val resolvedName = resolved?.name?.takeIf { it.isNotBlank() } ?: rawName
            val cur = map.getOrPut(key) { DishAgg(0, resolvedName, resolvedImg) }
            cur.count += item.quantity
            if (cur.imageUrl.isBlank() && resolvedImg.isNotBlank()) cur.imageUrl = resolvedImg
        }
        return map.values.sortedByDescending { it.count }.take(5).mapIndexed { idx, entry ->
            TopDish(rank = idx + 1, dishName = entry.displayName, ordersCount = entry.count, imageUrl = entry.imageUrl)
        }
    }

    fun pauseStore(preset: String, reason: String = "", onDone: () -> Unit = {}) {
        if (_uiState.value.isPausingStore) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPausingStore = true)
            try {
                FoodHubClient.post<Any>(
                    "stores/mine/pause",
                    mapOf("preset" to preset, "reason" to reason.trim())
                )
                FoodHubClient.invalidateCache("stores")
                syncAll(showSpinner = false)
                val msg = when (preset) {
                    "resume" -> "Đã mở lại trạng thái nhận đơn theo lịch bán."
                    "end_of_day" -> "Đã tạm ngừng nhận đơn đến hết hôm nay. Các đơn đã nhận vẫn xử lý bình thường."
                    else -> "Đã tạm ngừng nhận đơn mới. Các đơn đang làm không bị ảnh hưởng."
                }
                _uiState.value = _uiState.value.copy(actionMessage = msg)
                onDone()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    actionMessage = FoodHubClient.extractReadableError(e, "Không thể thay đổi trạng thái nhận đơn.")
                )
            } finally {
                _uiState.value = _uiState.value.copy(isPausingStore = false)
            }
        }
    }

    fun acceptOrder(orderId: String, prepMinutes: Int, onDone: () -> Unit = {}) {
        runOrderMutation(orderId) {
            FoodHubClient.updateObject(
                "orders",
                orderId,
                mapOf("status" to OrderStatus.PROCESSING.name, "prepMinutes" to prepMinutes)
            )
            logOrderAction(orderId, "Nhận đơn hàng", "Nhận đơn #$orderId (chuẩn bị $prepMinutes phút)")
            "Đã nhận đơn · Dự kiến chuẩn bị $prepMinutes phút."
        }.also { started -> if (started) onDone() }
    }

    fun updateOrderPrepTime(orderId: String, prepMinutes: Int, reason: String = "", onDone: () -> Unit = {}) {
        runOrderMutation(orderId) {
            FoodHubClient.patch<Any>(
                "orders/$orderId",
                "prep-time",
                mapOf("prepMinutes" to prepMinutes, "reason" to reason.trim())
            )
            "Đã cập nhật thời gian chuẩn bị còn $prepMinutes phút."
        }.also { started -> if (started) onDone() }
    }

    fun markOrderReady(orderId: String, onDone: () -> Unit = {}) {
        runOrderMutation(orderId) {
            FoodHubClient.updateObject("orders", orderId, mapOf("status" to OrderStatus.ACCEPTED.name))
            logOrderAction(orderId, "Sẵn sàng giao", "Đơn #$orderId đã chuẩn bị xong, chờ bàn giao tài xế")
            "Đơn đã sẵn sàng giao cho tài xế."
        }.also { started -> if (started) onDone() }
    }

    fun confirmHandover(
        orderId: String,
        bagCount: Int,
        handoverCode: String? = null,
        checklist: List<String> = emptyList(),
        onDone: () -> Unit = {}
    ) {
        runOrderMutation(orderId) {
            val payload = mutableMapOf<String, Any?>(
                "bagCount" to bagCount.coerceIn(1, 20),
                "checklist" to checklist
            )
            if (!handoverCode.isNullOrBlank()) payload["handoverCode"] = handoverCode.trim()
            FoodHubClient.post<Any>("orders/$orderId/handover", payload)
            "Đã xác nhận bàn giao $bagCount túi cho tài xế."
        }.also { started -> if (started) onDone() }
    }

    fun cancelOrder(orderId: String, reason: String, onDone: () -> Unit = {}) {
        runOrderMutation(orderId) {
            FoodHubClient.updateObject(
                "orders",
                orderId,
                mapOf(
                    "status" to OrderStatus.CANCELLED.name,
                    "cancelReason" to reason.trim(),
                    "note" to reason.trim()
                )
            )
            logOrderAction(orderId, "Từ chối / hủy đơn", "Đơn #$orderId: ${reason.trim()}")
            "Đã hủy đơn hàng."
        }.also { started -> if (started) onDone() }
    }

    private fun runOrderMutation(orderId: String, block: suspend () -> String): Boolean {
        if (orderId.isBlank() || orderId in _mutatingOrderIds.value) return false
        _mutatingOrderIds.value = _mutatingOrderIds.value + orderId
        viewModelScope.launch {
            try {
                val successMsg = block()
                FoodHubClient.invalidateCache("orders", "stores")
                syncAll(showSpinner = false)
                _uiState.value = _uiState.value.copy(actionMessage = successMsg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                // Đối chiếu lại server nếu đơn vừa đổi trạng thái ở thiết bị khác (409)
                val readable = FoodHubClient.extractReadableError(e, "Không thể cập nhật đơn hàng.")
                _uiState.value = _uiState.value.copy(actionMessage = readable)
                runCatching {
                    FoodHubClient.invalidateCache("orders")
                    syncAll(showSpinner = false)
                }
            } finally {
                _mutatingOrderIds.value = _mutatingOrderIds.value - orderId
            }
        }
        return true
    }

    private suspend fun logOrderAction(orderId: String, title: String, desc: String) {
        if (currentUid.isBlank()) return
        runCatching {
            activityLogRepository.logActivity(
                restaurantId = currentUid,
                type = "order",
                title = title,
                description = desc,
                extraInfo = mapOf("orderId" to orderId)
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopActiveSync()
    }
}
