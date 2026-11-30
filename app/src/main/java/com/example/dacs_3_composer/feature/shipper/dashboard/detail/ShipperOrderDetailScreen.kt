package com.example.dacs_3_composer.feature.shipper.dashboard.detail

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AddCard
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.shipper.dashboard.ShipperViewModel
import com.example.dacs_3_composer.feature.shipper.dashboard.detail.components.*
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

@Composable
fun ShipperOrderDetailScreen(
    orderId: String,
    onBackClick: () -> Unit,
    onNavigateToChat: (String) -> Unit = {},
    shipperViewModel: ShipperViewModel = viewModel()
) {
    val context = LocalContext.current
    val auth = FirebaseAuth.getInstance()
    val scope = rememberCoroutineScope()
    val currentShipperId = remember { auth.currentUser?.uid ?: "" }
    val nf = remember { NumberFormat.getNumberInstance(Locale("vi", "VN")) }

    var orderState by remember { mutableStateOf<Order?>(null) }
    var takenByOtherDriver by remember { mutableStateOf(false) }
    var isUpdating by remember { mutableStateOf(false) }
    var touchingMap by remember { mutableStateOf(false) }

    val acceptingOrderId by shipperViewModel.acceptingOrderId.collectAsState()
    val isUpdatingVm by shipperViewModel.isUpdatingOrderStatus.collectAsState()
    val dispatchNotice by shipperViewModel.dispatchNotice.collectAsState()
    val busyUpdating = isUpdating || isUpdatingVm

    LaunchedEffect(dispatchNotice) {
        dispatchNotice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            shipperViewModel.clearDispatchNotice()
        }
    }

    LaunchedEffect(orderId) {
        if (orderId.isBlank()) return@LaunchedEffect
        while (true) {
            runCatching { FoodHubClient.get<Order>("orders", orderId) }
                .onSuccess { fetched ->
                    orderState = fetched
                    takenByOtherDriver = fetched.shipperId.isNotBlank() && fetched.shipperId != currentShipperId
                }
                .onFailure {
                    if (orderState != null && orderState?.shipperId.isNullOrBlank()) {
                        takenByOtherDriver = true
                    }
                }
            delay(3_000)
        }
    }

    val order = orderState

    if (order == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color(0xFF2159BC))
        }
    } else {
        val driverEarning = order.effectiveDriverEarning()
        val isPrepaid = order.isPrepaidTransfer()
        val distanceKm = order.effectiveDistanceKm()
        val estMins = order.effectiveEstimatedMinutes()

        Scaffold(
            topBar = { OrderDetailTopBar(onBackClick = onBackClick) },
            contentWindowInsets = WindowInsets(0.dp),
            bottomBar = {
                if (order.status != OrderStatus.COMPLETED.name && order.status != OrderStatus.CANCELLED.name) {
                    Surface(
                        color = Color.White,
                        shadowElevation = 10.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .imePadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            if (takenByOtherDriver) {
                                Surface(
                                    color = Color(0xFFFEF2F2),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Đơn hàng này vừa được tài xế khác nhận. Hãy quay lại để chọn đơn khác.",
                                        color = Color(0xFFB91C1C),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            } else if (order.shipperId.isBlank()) {
                                val claimingThis = acceptingOrderId == order.id || busyUpdating
                                Button(
                                    onClick = {
                                        shipperViewModel.acceptOrder(order.id) {
                                            scope.launch {
                                                runCatching { FoodHubClient.get<Order>("orders", order.id) }
                                                    .onSuccess { orderState = it }
                                            }
                                        }
                                    },
                                    enabled = !claimingThis,
                                    modifier = Modifier.fillMaxWidth().height(50.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    if (claimingThis) {
                                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(text = "Đang xác nhận giữ đơn...", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    } else {
                                        Icon(Icons.Default.AddCard, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Nhận giao đơn này (+${nf.format(driverEarning.toLong())}đ)",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            } else if (order.shipperId == currentShipperId) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = {
                                            isUpdating = true
                                            shipperViewModel.updateActiveOrderStatus(
                                                orderId = orderId,
                                                targetStatus = OrderStatus.SHIPPING.name,
                                                onSuccess = {
                                                    scope.launch {
                                                        runCatching { FoodHubClient.get<Order>("orders", orderId) }
                                                            .onSuccess { orderState = it }
                                                        isUpdating = false
                                                    }
                                                },
                                                onError = { isUpdating = false }
                                            )
                                        },
                                        enabled = !busyUpdating && order.status == OrderStatus.ACCEPTED.name,
                                        modifier = Modifier.weight(1f).height(48.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEFF6FF), contentColor = Color(0xFF2159BC)),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(text = "Đã lấy hàng", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    }

                                    Button(
                                        onClick = {
                                            isUpdating = true
                                            shipperViewModel.updateActiveOrderStatus(
                                                orderId = orderId,
                                                targetStatus = OrderStatus.COMPLETED.name,
                                                onSuccess = {
                                                    isUpdating = false
                                                    onBackClick()
                                                },
                                                onError = { isUpdating = false }
                                            )
                                        },
                                        enabled = !busyUpdating && order.status == OrderStatus.SHIPPING.name,
                                        modifier = Modifier.weight(1.2f).height(48.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Default.LocalShipping, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(text = "Giao xong", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            containerColor = Color(0xFFF8F9FA)
        ) { innerPadding ->
            LazyColumn(
                userScrollEnabled = !touchingMap,
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    MapRouteSection(
                        order = order,
                        enableTracking = order.shipperId == currentShipperId,
                        onMapTouchChange = { touchingMap = it }
                    )
                }

                // Tóm tắt nhanh tiền shipper nhận • km • COD / Chuyển khoản
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Tiền bạn nhận", fontSize = 11.sp, color = Color(0xFF64748B))
                                Text(
                                    "+${nf.format(driverEarning.toLong())}đ",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF2159BC)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Quãng đường ①→②", fontSize = 11.sp, color = Color(0xFF64748B))
                                Text(
                                    text = if (distanceKm != null) {
                                        "${String.format(Locale.US, "%.1f", distanceKm)} km" + (estMins?.let { " (~${it}p)" } ?: "")
                                    } else "Chưa rõ",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF172333)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                                Text(if (isPrepaid) "Thanh toán" else "Thu hộ COD", fontSize = 11.sp, color = Color(0xFF64748B))
                                Text(
                                    text = if (isPrepaid) "Đã CK (0đ)" else "${nf.format(order.codCollectAmount().toLong())}đ",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isPrepaid) Color(0xFF15803D) else Color(0xFFC2410C)
                                )
                            }
                        }
                    }
                }

                item {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (order.shipperId == currentShipperId) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFE0E7FF))
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Liên hệ hỗ trợ đơn:", modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Color(0xFF1E40AF))
                                    IconButton(onClick = { scope.launch { runCatching { ChatRepository().createConversation(order.userId, "user", order.id) }.onSuccess(onNavigateToChat) } }) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, "Chat Khách", tint = Color(0xFF1E40AF))
                                    }
                                    IconButton(onClick = { scope.launch { runCatching { ChatRepository().createConversation(order.restaurantId, "restaurant", order.id) }.onSuccess(onNavigateToChat) } }) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, "Chat Quán", tint = Color(0xFFD97706))
                                    }
                                }
                            }
                        }

                        CustomerInfoCard(
                            customerName = order.customerName,
                            customerPhone = order.customerPhone,
                            customerAddress = order.customerAddress,
                            restaurantName = order.restaurantName,
                            restaurantAddress = order.restaurantAddress
                        )

                        ItemsBillCard(
                            orderId = order.id,
                            items = order.items,
                            totalPrice = order.totalPrice,
                            shippingFee = order.shippingFee,
                            driverEarning = driverEarning,
                            paymentMethod = order.paymentMethod
                        )
                        CustomerNoteBox(noteText = order.note.ifBlank { "Vui lòng gọi điện trước khi giao hàng." })
                        if (order.status == OrderStatus.COMPLETED.name || order.status == OrderStatus.CANCELLED.name) {
                            Spacer(modifier = Modifier.navigationBarsPadding())
                        }
                    }
                }
            }
        }
    }
}
