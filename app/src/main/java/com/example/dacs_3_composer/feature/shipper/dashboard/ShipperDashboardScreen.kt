package com.example.dacs_3_composer.feature.shipper.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocalShipping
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.feature.shipper.common.ShipperColors
import com.example.dacs_3_composer.feature.shipper.dashboard.components.*
import com.example.dacs_3_composer.feature.shipper.profile.ShipperProfileViewModel
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun ShipperDashboardScreen(
    onOrderClick: (String) -> Unit,
    onNavigateToChat: () -> Unit,
    onNavigateToEarnings: () -> Unit = {},
    shipperViewModel: ShipperViewModel = viewModel(),
    profileViewModel: ShipperProfileViewModel = viewModel()
) {
    val isReadyToWork by shipperViewModel.isReadyToWork.collectAsState()
    val availableOrders by shipperViewModel.availableOrders.collectAsState()
    val activeDeliveryOrders by shipperViewModel.activeDeliveryOrders.collectAsState()
    val acceptingOrderId by shipperViewModel.acceptingOrderId.collectAsState()
    val isUpdatingOrderStatus by shipperViewModel.isUpdatingOrderStatus.collectAsState()
    val dispatchNotice by shipperViewModel.dispatchNotice.collectAsState()

    val todayIncome by shipperViewModel.todayIncomeStr.collectAsState()
    val completedCount by shipperViewModel.completedOrdersCountStr.collectAsState()

    val user by profileViewModel.user.collectAsState()
    val context = LocalContext.current
    var touchingMap by remember { mutableStateOf(false) }

    // Đơn đang giao được chọn hiển thị bản đồ/thao tác (hỗ trợ ghép tối đa 2 đơn)
    var selectedActiveOrderId by remember { mutableStateOf<String?>(null) }
    val focusedActiveOrder = remember(activeDeliveryOrders, selectedActiveOrderId) {
        activeDeliveryOrders.firstOrNull { it.id == selectedActiveOrderId } ?: activeDeliveryOrders.firstOrNull()
    }
    LaunchedEffect(focusedActiveOrder?.id) {
        selectedActiveOrderId = focusedActiveOrder?.id
    }

    // Đơn đang được tài xế chọn xem lộ trình ① Quán → ② Khách trên bản đồ lớn
    var selectedPreviewOrderId by remember { mutableStateOf<String?>(null) }
    val selectedPreviewOrder = remember(availableOrders, selectedPreviewOrderId) {
        resolveSelectedPreviewOrder(availableOrders, selectedPreviewOrderId)
    }
    val carouselListState = rememberLazyListState()

    // Giữ selectedPreviewOrderId đồng bộ khi danh sách đơn thay đổi (ví dụ đơn cũ vừa bị shipper khác nhận)
    LaunchedEffect(selectedPreviewOrder?.id) {
        selectedPreviewOrderId = selectedPreviewOrder?.id
    }

    // Khi tài xế chạm chọn pin đơn trên bản đồ -> tự động cuộn thẻ tương ứng bên dưới vào tầm nhìn
    LaunchedEffect(selectedPreviewOrder?.id, availableOrders.size) {
        val targetId = selectedPreviewOrder?.id ?: return@LaunchedEffect
        val idx = availableOrders.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            runCatching { carouselListState.animateScrollToItem(idx) }
        }
    }

    LaunchedEffect(dispatchNotice) {
        dispatchNotice?.let { msg ->
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
            shipperViewModel.clearDispatchNotice()
        }
    }

    val locationPermissionState = rememberPermissionState(
        android.Manifest.permission.ACCESS_FINE_LOCATION
    )

    LaunchedEffect(shipperViewModel.currentShipperId) {
        if (shipperViewModel.currentShipperId.isNotBlank()) {
            shipperViewModel.startAllListeners()
        }
    }

    LaunchedEffect(locationPermissionState.status.isGranted) {
        profileViewModel.loadProfile()
        if (locationPermissionState.status.isGranted) {
            shipperViewModel.fetchCurrentLocationOnce(context)
        } else {
            locationPermissionState.launchPermissionRequest()
        }
    }

    LaunchedEffect(focusedActiveOrder?.id, locationPermissionState.status.isGranted) {
        val order = focusedActiveOrder
        if (order != null && locationPermissionState.status.isGranted) {
            shipperViewModel.startLocationUpdates(context, order.id)
        } else {
            shipperViewModel.stopLocationUpdates()
        }
    }

    Scaffold(
        topBar = {
            ShipperDashboardTopBar(
                user = user,
                isReady = isReadyToWork,
                onReadyChange = { shipperViewModel.toggleWorkStatus(it) },
                onChatClick = onNavigateToChat
            )
        },
        containerColor = ShipperColors.Background
    ) { innerPadding ->
        LazyColumn(
            userScrollEnabled = !touchingMap,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp)
        ) {
            // Compact Swiss Cockpit KPI Bar — keeps the Dispatch Map prominently above the fold
            item(key = "cockpit-kpi-strip") {
                ShipperCockpitKpiStrip(
                    todayIncome = todayIncome,
                    completedCount = completedCount,
                    queueLabel = if (activeDeliveryOrders.isNotEmpty()) "Đang giao" else "Đơn chờ",
                    queueValue = if (activeDeliveryOrders.isNotEmpty()) "${activeDeliveryOrders.size}/2 chuyến" else "${availableOrders.size} đơn",
                    queueHighlight = activeDeliveryOrders.isNotEmpty() || availableOrders.isNotEmpty(),
                    onEarningsClick = onNavigateToEarnings
                )
            }

            if (focusedActiveOrder != null) {
                val activeOrder = focusedActiveOrder
                item(key = "active-delivery-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Chuyến giao đang thực hiện (${activeDeliveryOrders.size}/2)",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Ink
                            )
                            Text(
                                text = if (activeDeliveryOrders.size == 1) {
                                    "Có thể ghép thêm 1 đơn gần tuyến (≤ 2,5 km lấy món, ≤ 4 km giao)"
                                } else {
                                    "Đang giao song song 2 đơn — chọn thẻ bên dưới để chuyển nhanh"
                                },
                                fontSize = 12.sp,
                                color = ShipperColors.Secondary
                            )
                        }
                        Surface(
                            color = ShipperColors.PrimarySoft,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, ShipperColors.Primary.copy(alpha = 0.25f))
                        ) {
                            Text(
                                text = "Ghép ${activeDeliveryOrders.size}/2",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Primary
                            )
                        }
                    }
                }

                if (activeDeliveryOrders.size > 1) {
                    item(key = "active-batch-switcher") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            activeDeliveryOrders.forEachIndexed { idx, batchOrder ->
                                val isSelected = batchOrder.id == activeOrder.id
                                val shortCode = batchOrder.code.ifBlank { batchOrder.id.take(6) }
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { selectedActiveOrderId = batchOrder.id },
                                    modifier = Modifier.weight(1f),
                                    label = {
                                        Text(
                                            text = "Đơn ${idx + 1} • #$shortCode",
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = ShipperColors.Surface,
                                        labelColor = ShipperColors.Secondary,
                                        selectedContainerColor = ShipperColors.Primary,
                                        selectedLabelColor = Color.White
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = isSelected,
                                        borderColor = ShipperColors.Border,
                                        selectedBorderColor = ShipperColors.Primary
                                    )
                                )
                            }
                        }
                    }
                }

                item(key = "active-delivery-card-${activeOrder.id}") {
                    ActiveDeliveryDetailCard(
                        onMapTouchChange = { touchingMap = it },
                        order = activeOrder,
                        isUpdating = isUpdatingOrderStatus,
                        onUpdateStatusClick = { targetStatus ->
                            shipperViewModel.updateActiveOrderStatus(
                                orderId = activeOrder.id,
                                targetStatus = targetStatus
                            )
                        },
                        onCardClick = { onOrderClick(activeOrder.id) }
                    )
                }

                if (activeDeliveryOrders.size == 1 && availableOrders.isNotEmpty()) {
                    item(key = "batch-addon-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Ghép thêm đơn gần tuyến (${availableOrders.size})",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Ink
                            )
                            Text(
                                text = "Tối đa 2 đơn",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ShipperColors.Primary
                            )
                        }
                    }
                    item(key = "batch-addon-carousel") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(end = 12.dp)
                        ) {
                            itemsIndexed(availableOrders, key = { idx, o -> "batch-${o.id}-$idx" }) { idx, candidate ->
                                DashboardAvailableOrderCard(
                                    order = candidate,
                                    isSelected = false,
                                    orderIndexLabel = "Ghép #${idx + 1}",
                                    onCardClick = { onOrderClick(candidate.id) },
                                    onDetailClick = { onOrderClick(candidate.id) },
                                    onAcceptClick = {
                                        shipperViewModel.acceptOrder(candidate.id) { acceptedId ->
                                            selectedActiveOrderId = acceptedId
                                        }
                                    },
                                    isAccepting = acceptingOrderId == candidate.id,
                                    canAccept = true,
                                    modifier = Modifier.width(314.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                // Bản đồ điều phối lớn phong cách ShopeeFood Driver — hiển thị ngay trong khung nhìn đầu tiên
                item(key = "dispatch-map-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Bản đồ nhận đơn",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Ink
                            )
                            if (isReadyToWork) {
                                Surface(
                                    color = if (availableOrders.isNotEmpty()) ShipperColors.PrimarySoft else Color(0xFFE2E8F0),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (availableOrders.isNotEmpty()) ShipperColors.Primary.copy(alpha = 0.25f) else Color.Transparent
                                    )
                                ) {
                                    Text(
                                        text = "${availableOrders.size} đơn khả dụng",
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (availableOrders.isNotEmpty()) ShipperColors.Primary else ShipperColors.Secondary
                                    )
                                }
                            }
                        }
                        Text(
                            text = if (isReadyToWork && availableOrders.isNotEmpty()) {
                                "Chạm vào pin trên bản đồ hoặc chọn thẻ đơn bên dưới để xem tuyến ① Quán → ② Khách."
                            } else if (isReadyToWork) {
                                "Đang quét các đơn mới quanh khu vực của bạn theo thời gian thực."
                            } else {
                                "Bật nút Sẵn sàng ở góc trên để hiển thị toàn bộ đơn chờ và xem trước lộ trình."
                            },
                            fontSize = 12.sp,
                            color = ShipperColors.Secondary
                        )
                    }
                }

                item(key = "dispatch-map-view") {
                    ShipperDispatchMapView(
                        isReadyToWork = isReadyToWork,
                        availableOrders = availableOrders,
                        selectedOrder = selectedPreviewOrder,
                        shipperViewModel = shipperViewModel,
                        onSelectOrder = { clickedOrderId ->
                            selectedPreviewOrderId = clickedOrderId
                        },
                        onToggleReady = { shipperViewModel.toggleWorkStatus(true) },
                        onMapTouchChange = { touchingMap = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(400.dp)
                    )
                }

                if (isReadyToWork && availableOrders.isNotEmpty()) {
                    item(key = "dispatch-order-carousel-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Chọn đơn xem lộ trình (${availableOrders.size})",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Ink
                            )
                            if (availableOrders.size > 1) {
                                Text(
                                    text = "Vuốt ngang để đổi đơn",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ShipperColors.Primary
                                )
                            }
                        }
                    }

                    item(key = "dispatch-order-carousel") {
                        if (availableOrders.size == 1) {
                            val singleOrder = availableOrders.first()
                            DashboardAvailableOrderCard(
                                order = singleOrder,
                                isSelected = true,
                                orderIndexLabel = "Đơn 1/1",
                                onCardClick = { selectedPreviewOrderId = singleOrder.id },
                                onDetailClick = { onOrderClick(singleOrder.id) },
                                onAcceptClick = {
                                    shipperViewModel.acceptOrder(singleOrder.id) { acceptedId ->
                                        onOrderClick(acceptedId)
                                    }
                                },
                                isAccepting = acceptingOrderId == singleOrder.id,
                                canAccept = true
                            )
                        } else {
                            LazyRow(
                                state = carouselListState,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(end = 12.dp)
                            ) {
                                itemsIndexed(availableOrders, key = { idx, o -> "${o.id}-$idx" }) { idx, order ->
                                    val isSelected = selectedPreviewOrder?.id == order.id
                                    DashboardAvailableOrderCard(
                                        order = order,
                                        isSelected = isSelected,
                                        orderIndexLabel = "Đơn ${idx + 1}/${availableOrders.size}",
                                        onCardClick = { selectedPreviewOrderId = order.id },
                                        onDetailClick = { onOrderClick(order.id) },
                                        onAcceptClick = {
                                            shipperViewModel.acceptOrder(order.id) { acceptedId ->
                                                onOrderClick(acceptedId)
                                            }
                                        },
                                        isAccepting = acceptingOrderId == order.id,
                                        canAccept = true,
                                        modifier = Modifier.width(314.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShipperCockpitKpiStrip(
    todayIncome: String,
    completedCount: String,
    queueLabel: String,
    queueValue: String,
    queueHighlight: Boolean,
    onEarningsClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ShipperColors.Surface,
        border = BorderStroke(1.dp, ShipperColors.Border),
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Today's earnings (tappable -> Earnings analytics)
            Column(
                modifier = Modifier
                    .weight(1.45f)
                    .clickable(onClick = onEarningsClick)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountBalanceWallet,
                        contentDescription = null,
                        tint = ShipperColors.Primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Thu nhập hôm nay",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ShipperColors.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = todayIncome,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = ShipperColors.Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Xem chi tiết thu nhập",
                        tint = ShipperColors.Primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(vertical = 12.dp)
                    .background(ShipperColors.Border)
            )

            // Center: Completed orders
            Column(
                modifier = Modifier
                    .weight(0.85f)
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = ShipperColors.OnlineGreen,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Hoàn tất",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ShipperColors.Secondary,
                        maxLines = 1
                    )
                }
                Text(
                    text = completedCount,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = ShipperColors.Ink,
                    maxLines = 1
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(vertical = 12.dp)
                    .background(ShipperColors.Border)
            )

            // Right: Queue / Active count
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LocalShipping,
                        contentDescription = null,
                        tint = if (queueHighlight) ShipperColors.Primary else ShipperColors.Muted,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = queueLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ShipperColors.Secondary,
                        maxLines = 1
                    )
                }
                Text(
                    text = queueValue,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (queueHighlight) ShipperColors.Primary else ShipperColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
