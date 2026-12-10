package com.example.dacs_3_composer.feature.customer.payment

import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

@Composable
fun PaymentScreen(
    orderId: String,
    amount: Double,
    viewModel: PaymentViewModel,
    onPaymentFinished: () -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val checkoutUrl = viewModel.checkoutUrl
    val isSuccess = viewModel.isPaymentSuccess
    var hasAutoLaunchedTab by remember(orderId) { mutableStateOf(false) }

    LaunchedEffect(orderId) {
        viewModel.resetState()
        viewModel.createPayment(orderId, amount, "Thanh toán đơn hàng #$orderId")
    }

    // Tự động kiểm tra lại khi người dùng từ trình duyệt QR quay lại ứng dụng, và dừng polling khi màn hình ẩn!
    LaunchedEffect(lifecycle, orderId, checkoutUrl) {
        if (checkoutUrl != null && !viewModel.isPaymentSuccess && !viewModel.isOrderCancelled) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.observeOrderStatus(orderId)
                try {
                    awaitCancellation()
                } finally {
                    viewModel.stopObserving()
                }
            }
        }
    }

    LaunchedEffect(checkoutUrl) {
        if (checkoutUrl != null && !hasAutoLaunchedTab) {
            hasAutoLaunchedTab = true
            try {
                val intent = CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                intent.launchUrl(context, Uri.parse(checkoutUrl))
            } catch (e: Exception) {
                Log.e("PaymentScreen", "Không thể mở trình duyệt: ${e.message}")
            }
        }
    }

    LaunchedEffect(isSuccess) {
        if (isSuccess) {
            delay(2000)
            onPaymentFinished()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            when {
                isSuccess -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = Color(0xFF2ECC71),
                        modifier = Modifier.size(100.dp)
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "Thanh toán thành công!",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1D1B20)
                    )
                    Text(
                        text = "Đang chuyển đến trang theo dõi đơn hàng...",
                        fontSize = 14.sp,
                        color = Color.Gray
                    )
                }

                viewModel.isLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(50.dp),
                        color = Color(0xFF2159BC),
                        strokeWidth = 4.dp
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "Đang khởi tạo phiên thanh toán an toàn...",
                        fontWeight = FontWeight.Medium,
                        color = Color.DarkGray
                    )
                    Text(
                        text = "Hệ thống đang kiểm chứng đơn hàng với PayOS",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                }

                viewModel.errorMessage != null -> {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(76.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = viewModel.errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    if (!viewModel.isOrderCancelled) {
                        Button(
                            onClick = {
                                hasAutoLaunchedTab = false
                                viewModel.createPayment(orderId, amount, "Thanh toán đơn hàng #$orderId")
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Thử lại thanh toán")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.stopObserving()
                            onPaymentFinished()
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Xem danh sách đơn hàng")
                    }
                }

                checkoutUrl != null -> {
                    CircularProgressIndicator(color = Color(0xFF2159BC))
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "Đang chờ xác nhận thanh toán...",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Sau khi quét mã QR hoặc chuyển khoản trên PayOS, hệ thống sẽ tự động cập nhật trạng thái đơn.",
                        fontSize = 13.sp,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(32.dp))

                    Button(
                        onClick = {
                            val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
                            intent.launchUrl(context, Uri.parse(checkoutUrl))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Mở lại mã QR thanh toán")
                    }

                    TextButton(
                        onClick = {
                            viewModel.stopObserving()
                            onPaymentFinished()
                        },
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Text("Quay lại danh sách đơn hàng", color = Color(0xFF4B5563))
                    }
                }
            }
        }
    }
}
