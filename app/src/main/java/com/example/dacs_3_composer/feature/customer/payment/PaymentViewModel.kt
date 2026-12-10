package com.example.dacs_3_composer.feature.customer.payment

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.PaymentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PaymentViewModel(private val repository: PaymentRepository) : ViewModel() {
    var checkoutUrl by mutableStateOf<String?>(null)
    var isLoading by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var isPaymentSuccess by mutableStateOf(false)
    var isOrderCancelled by mutableStateOf(false)

    private var statusJob: Job? = null

    fun createPayment(orderId: String, amount: Double, description: String) {
        if (isLoading) return
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            isOrderCancelled = false
            try {
                // Kiểm tra trạng thái đơn trước khi mở link (phòng trường hợp khách quay lại màn hình khi đơn đã trả hoặc đã hủy)
                val liveOrder = runCatching { FoodHubClient.get<Order>("orders", orderId) }.getOrNull()
                if (liveOrder != null) {
                    if (liveOrder.isPaid || liveOrder.paymentStatus.equals("PAID", ignoreCase = true)) {
                        isPaymentSuccess = true
                        return@launch
                    }
                    if (liveOrder.status.equals("CANCELLED", ignoreCase = true)) {
                        isOrderCancelled = true
                        errorMessage = "Đơn hàng đã bị hủy nên không thể tạo phiên thanh toán."
                        return@launch
                    }
                }

                val response = repository.createPaymentLink(orderId, amount, description)
                checkoutUrl = response.checkoutUrl
                observeOrderStatus(orderId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                errorMessage = FoodHubClient.extractReadableError(e, "Chưa thể khởi tạo liên kết thanh toán PayOS.")
            } finally {
                isLoading = false
            }
        }
    }

    fun observeOrderStatus(orderId: String) {
        if (orderId.isBlank() || isPaymentSuccess || isOrderCancelled) return
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            var attempts = 0
            while (isActive && attempts < 200) { // tối đa ~10 phút, tự dừng khi rời màn hình
                attempts++
                runCatching { FoodHubClient.get<Order>("orders", orderId) }.getOrNull()?.let { order ->
                    when {
                        order.isPaid || order.paymentStatus.equals("PAID", ignoreCase = true) ||
                            (order.status != "PENDING_PAYMENT" && order.status != "CANCELLED") -> {
                            isPaymentSuccess = true
                        }
                        order.status.equals("CANCELLED", ignoreCase = true) -> {
                            isOrderCancelled = true
                            checkoutUrl = null
                            errorMessage = "Đơn hàng đã bị hủy. Nếu bạn vừa chuyển khoản thành công, hệ thống sẽ tự động ghi nhận yêu cầu đối soát hoàn tiền."
                        }
                    }
                }
                if (isPaymentSuccess || isOrderCancelled) break
                delay(3000)
            }
            if (!isPaymentSuccess && !isOrderCancelled && attempts >= 200) {
                errorMessage = "Phiên chờ thanh toán đã quá thời gian. Vui lòng kiểm tra trạng thái đơn hoặc tạo lại liên kết."
            }
        }
    }

    fun stopObserving() {
        statusJob?.cancel()
        statusJob = null
    }

    fun resetState() {
        stopObserving()
        checkoutUrl = null
        errorMessage = null
        isLoading = false
        isPaymentSuccess = false
        isOrderCancelled = false
    }
}
