package com.example.dacs_3_composer.feature.customer.order.presentation

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.ui.FoodHubPullToRefresh
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.common.mapOrderStatusShortVi
import com.example.dacs_3_composer.feature.customer.order.components.EmptyOrderState

private enum class OrderFilterChip(val label: String) {
    ALL("Tất cả"),
    NEEDS_PAYMENT("Cần thanh toán"),
    COMPLETED("Hoàn tất"),
    CANCELLED("Đã hủy")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderScreen(
    chuyenHienThiTrangChiTiet: (String) -> Unit,
    onNavigateToPayment: (String, Double) -> Unit = { _, _ -> },
    onNavigateToChat: () -> Unit = {},
    onReorderOrder: (Order) -> Unit = {},
    orderViewModel: OrderViewModel = viewModel(),
    modifier: Modifier = Modifier
) {
    var selectedTabIndex by remember { mutableIntStateOf(0) } // 0 = Đang xử lý, 1 = Lịch sử
    var activeFilter by remember(selectedTabIndex) { mutableStateOf(OrderFilterChip.ALL) }
    var visibleOrderLimit by remember(selectedTabIndex, activeFilter) { mutableIntStateOf(20) }
    var orderToCancel by remember { mutableStateOf<Order?>(null) }
    val context = LocalContext.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, orderViewModel) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { orderViewModel.observeUserOrders() }
    }

    val ongoingOrders by orderViewModel.ongoingOrders.collectAsStateWithLifecycle()
    val historyOrders by orderViewModel.historyOrders.collectAsStateWithLifecycle()
    val isLoading by orderViewModel.isLoading.collectAsStateWithLifecycle()
    val isRefreshing by orderViewModel.isRefreshing.collectAsStateWithLifecycle()
    val refreshFailed by orderViewModel.refreshFailed.collectAsStateWithLifecycle()

    val displayedOrders = remember(selectedTabIndex, activeFilter, ongoingOrders, historyOrders) {
        if (selectedTabIndex == 0) {
            when (activeFilter) {
                OrderFilterChip.NEEDS_PAYMENT -> ongoingOrders.filter { it.status.equals("PENDING_PAYMENT", true) }
                else -> ongoingOrders
            }
        } else {
            when (activeFilter) {
                OrderFilterChip.COMPLETED -> historyOrders.filter { it.status.equals("COMPLETED", true) }
                OrderFilterChip.CANCELLED -> historyOrders.filter { it.status.equals("CANCELLED", true) }
                else -> historyOrders
            }
        }
    }
    val visibleOrders = remember(displayedOrders, visibleOrderLimit) { displayedOrders.take(visibleOrderLimit) }

    Scaffold(
        containerColor = CustomerColors.Background,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0.dp),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                title = {
                    Text(
                        text = "Đơn hàng",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = CustomerColors.Ink
                    )
                },
                actions = {
                    IconButton(onClick = onNavigateToChat) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Chat,
                            contentDescription = "Tin nhắn",
                            tint = CustomerColors.Primary
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(CustomerColors.Background)
                .padding(paddingValues)
        ) {
            TabRow(
                selectedTabIndex = selectedTabIndex,
                containerColor = Color.White,
                contentColor = CustomerColors.Primary
            ) {
                Tab(
                    selected = selectedTabIndex == 0,
                    onClick = { selectedTabIndex = 0 },
                    text = { Text("Đang xử lý (${ongoingOrders.size})", fontWeight = FontWeight.SemiBold) }
                )
                Tab(
                    selected = selectedTabIndex == 1,
                    onClick = { selectedTabIndex = 1 },
                    text = { Text("Lịch sử (${historyOrders.size})", fontWeight = FontWeight.SemiBold) }
                )
            }

            // Contextual filter chips per tab
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val chips = if (selectedTabIndex == 0) {
                    listOf(OrderFilterChip.ALL, OrderFilterChip.NEEDS_PAYMENT)
                } else {
                    listOf(OrderFilterChip.ALL, OrderFilterChip.COMPLETED, OrderFilterChip.CANCELLED)
                }
                items(chips, key = { it.name }) { chip ->
                    FilterChip(
                        selected = activeFilter == chip,
                        onClick = { activeFilter = chip },
                        label = { Text(chip.label, fontSize = 12.sp) }
                    )
                }
            }

            if (isLoading && displayedOrders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CustomerColors.Primary)
                }
            } else {
                FoodHubPullToRefresh(
                    refreshing = isRefreshing,
                    onRefresh = { orderViewModel.refreshOrders() },
                    modifier = Modifier.fillMaxSize()
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (refreshFailed) {
                            item(key = "ord-refresh-warn") {
                                Text(
                                    text = "Chưa thể làm mới; đang giữ danh sách đơn gần nhất.",
                                    color = CustomerColors.MutedText,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        if (visibleOrders.isEmpty()) {
                            item(key = "ord-empty") {
                                if (selectedTabIndex == 0 && activeFilter == OrderFilterChip.ALL) {
                                    EmptyOrderState()
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillParentMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Không có đơn hàng nào trong mục này.",
                                            color = CustomerColors.MutedText,
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            }
                        } else {
                            items(visibleOrders, key = { it.id }) { order ->
                                CustomerOrderRowCard(
                                    order = order,
                                    isHistory = selectedTabIndex == 1,
                                    onOpenDetail = { chuyenHienThiTrangChiTiet(order.id) },
                                    onPayNow = { onNavigateToPayment(order.id, order.totalPrice) },
                                    onCancelClick = { orderToCancel = order },
                                    onReorderClick = { onReorderOrder(order) }
                                )
                            }
                            if (visibleOrders.size < displayedOrders.size) {
                                item(key = "ord-load-more") {
                                    TextButton(
                                        onClick = { visibleOrderLimit += 20 },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Tải thêm đơn", color = CustomerColors.Primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    orderToCancel?.let { target ->
        AlertDialog(
            onDismissRequest = { orderToCancel = null },
            containerColor = Color.White,
            title = { Text("Xác nhận hủy đơn hàng?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Bạn muốn hủy đơn #${target.code.ifBlank { target.id }} tại ${target.restaurantName}? Thao tác này không thể hoàn tác.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        orderToCancel = null
                        orderViewModel.cancelOrder(
                            orderId = id,
                            onSuccess = {
                                Toast.makeText(context, "Đã hủy đơn hàng.", Toast.LENGTH_SHORT).show()
                                orderViewModel.refreshOrders()
                            },
                            onFailure = { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Danger)
                ) { Text("Xác nhận hủy") }
            },
            dismissButton = {
                TextButton(onClick = { orderToCancel = null }) { Text("Giữ đơn") }
            }
        )
    }
}

@Composable
private fun CustomerOrderRowCard(
    order: Order,
    isHistory: Boolean,
    onOpenDetail: () -> Unit,
    onPayNow: () -> Unit,
    onCancelClick: () -> Unit,
    onReorderClick: () -> Unit
) {
    val statusUpper = order.status.trim().uppercase()
    val (statusLabel, statusText, statusBg) = mapOrderStatusShortVi(statusUpper)
    val canCancel = statusUpper in setOf("PENDING_PAYMENT", "PENDING")
    val itemsSummary = order.items.joinToString(", ") { "${it.quantity}x ${it.name}" }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = order.restaurantName.ifBlank { "Cửa hàng đối tác" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = CustomerColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "#${order.code.ifBlank { order.id.takeLast(6) }} · ${order.time}",
                        fontSize = 11.sp,
                        color = CustomerColors.MutedText
                    )
                }
                Spacer(Modifier.width(8.dp))
                CustomerStatusBadge(label = statusLabel, textColor = statusText, bgColor = statusBg)
            }

            if (itemsSummary.isNotBlank()) {
                Text(
                    text = itemsSummary,
                    fontSize = 13.sp,
                    color = CustomerColors.SecondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val payMethodLabel = if (order.isPrepaidTransfer()) "PayOS" else "COD"
                Text(
                    text = "$payMethodLabel · ${formatCustomerVnd(order.totalPrice)}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = CustomerColors.Primary
                )
                if (!order.estimatedReadyAt.isNullOrBlank() && statusUpper == "PROCESSING") {
                    Text(
                        text = "Xong dự kiến ${order.estimatedReadyAt?.takeLast(8)?.take(5)}",
                        fontSize = 12.sp,
                        color = CustomerColors.Warning,
                        fontWeight = FontWeight.Medium
                    )
                } else if (!order.scheduledFor.isNullOrBlank()) {
                    Text(
                        text = "Hẹn ${order.scheduledFor}",
                        fontSize = 12.sp,
                        color = CustomerColors.Warning
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isHistory) {
                    OutlinedButton(
                        onClick = onOpenDetail,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Chi tiết", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onReorderClick,
                        colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Đặt lại", fontWeight = FontWeight.Bold)
                    }
                } else {
                    if (statusUpper == "PENDING_PAYMENT") {
                        Button(
                            onClick = onPayNow,
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Thanh toán ngay", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = onOpenDetail,
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Theo dõi đơn", fontWeight = FontWeight.Bold)
                        }
                    }
                    if (canCancel) {
                        OutlinedButton(
                            onClick = onCancelClick,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CustomerColors.Danger),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CustomerColors.Danger),
                            modifier = Modifier.weight(0.75f)
                        ) {
                            Text("Hủy đơn", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
