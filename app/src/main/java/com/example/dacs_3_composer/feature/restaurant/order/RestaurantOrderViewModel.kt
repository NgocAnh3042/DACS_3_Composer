package com.example.dacs_3_composer.feature.restaurant.order

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ActivityLogRepository
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class RestaurantOrderViewModel : ViewModel() {
    private val auth = FirebaseAuth.getInstance()
    private val activityLogRepository = ActivityLogRepository()

    private val _orders = MutableStateFlow<List<Order>>(emptyList())
    val orders: StateFlow<List<Order>> = _orders

    var isLoading by mutableStateOf(false)
        private set

    var actionError by mutableStateOf<String?>(null)
        private set

    private var pollingJob: Job? = null

    private val currentRestaurantId: String
        get() = auth.currentUser?.uid ?: ""

    fun startObservingOrders() {
        if (currentRestaurantId.isBlank() || pollingJob?.isActive == true) return
        if (_orders.value.isEmpty()) isLoading = true
        pollingJob = viewModelScope.launch {
            while (isActive) {
                runCatching { FoodHubClient.list<Order>("orders") }
                    .onSuccess { list ->
                        _orders.value = list
                            .filter { order -> order.status != OrderStatus.PENDING_PAYMENT.name }
                            .sortedByDescending { order -> order.id.toLongOrNull() ?: 0L }
                    }
                    .onFailure { Log.e("RestaurantOrderVM", "Lỗi tải đơn MySQL: ${it.message}") }
                isLoading = false
                delay(5_000)
            }
        }
    }

    fun stopObservingOrders() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun clearActionError() {
        actionError = null
    }

    fun updateOrderStatus(orderId: String, nextStatus: OrderStatus, reason: String? = null) {
        if (orderId.isBlank()) return

        viewModelScope.launch {
            try {
                val payload = mutableMapOf<String, Any?>("status" to nextStatus.name)
                if (!reason.isNullOrBlank()) {
                    payload["cancelReason"] = reason.trim()
                    payload["note"] = reason.trim()
                }
                FoodHubClient.updateObject("orders", orderId, payload)

                val statusMsg = when (nextStatus) {
                    OrderStatus.PROCESSING -> "Đã xác nhận đơn hàng"
                    OrderStatus.ACCEPTED -> "Đã chuẩn bị xong món"
                    OrderStatus.SHIPPING -> "Đã bàn giao cho Shipper"
                    OrderStatus.COMPLETED -> "Đã hoàn tất đơn hàng"
                    OrderStatus.CANCELLED -> "Đã từ chối / hủy đơn hàng"
                    else -> "Cập nhật trạng thái đơn hàng"
                }

                activityLogRepository.logActivity(
                    restaurantId = currentRestaurantId,
                    type = "order",
                    title = statusMsg,
                    description = "Đơn hàng #$orderId" + (reason?.let { " ($it)" } ?: ""),
                    extraInfo = mapOf("orderId" to orderId)
                )

                // Làm mới ngay sau khi cập nhật thành công
                runCatching { FoodHubClient.list<Order>("orders") }.onSuccess { list ->
                    _orders.value = list
                        .filter { o -> o.status != OrderStatus.PENDING_PAYMENT.name }
                        .sortedByDescending { o -> o.id.toLongOrNull() ?: 0L }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                actionError = FoodHubClient.extractReadableError(e, "Không thể cập nhật trạng thái đơn hàng.")
                Log.e("RestaurantOrderVM", "Lỗi cập nhật trạng thái đơn $orderId", e)
            }
        }
    }
}
