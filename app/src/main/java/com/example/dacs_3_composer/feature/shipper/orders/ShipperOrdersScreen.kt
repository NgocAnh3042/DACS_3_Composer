package com.example.dacs_3_composer.feature.shipper.orders

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.feature.shipper.common.ShipperColors
import com.example.dacs_3_composer.feature.shipper.common.ShipperPanel
import com.example.dacs_3_composer.feature.shipper.common.ShipperStatusPill
import com.example.dacs_3_composer.feature.shipper.dashboard.ShipperViewModel
import com.example.dacs_3_composer.feature.shipper.orders.components.ActiveDeliveryCard
import com.example.dacs_3_composer.feature.shipper.orders.components.AvailableOrderCard
import com.example.dacs_3_composer.feature.shipper.orders.components.HistoryOrderCard

private enum class AvailableOrderFilter(val label: String) {
    ALL("Tất cả"),
    NEAREST("Gần nhất"),
    HIGHEST_EARNING("Thu nhập cao"),
    PREPAID("Đã CK"),
    COD("Thu hộ COD")
}

@Composable
fun ShipperOrdersScreen(
    viewModel: ShipperViewModel,
    onNavigateToDetail: (String) -> Unit
) {
    val context = LocalContext.current
    val isReadyToWork by viewModel.isReadyToWork.collectAsState()
    val availableOrders by viewModel.availableOrders.collectAsState()
    val activeDeliveryOrders by viewModel.activeDeliveryOrders.collectAsState()
    val historyOrders by viewModel.historyOrders.collectAsState()
    val acceptingOrderId by viewModel.acceptingOrderId.collectAsState()
    val dispatchNotice by viewModel.dispatchNotice.collectAsState()

    var selectedTab by remember { mutableIntStateOf(if (activeDeliveryOrders.isNotEmpty()) 1 else 0) }
    var selectedFilter by remember { mutableStateOf(AvailableOrderFilter.ALL) }
    val tabs = listOf(
        "Đơn chờ (${availableOrders.size})",
        if (activeDeliveryOrders.isNotEmpty()) "Đang giao (${activeDeliveryOrders.size}/2)" else "Đang giao",
        "Lịch sử"
    )

    LaunchedEffect(dispatchNotice) {
        dispatchNotice?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            viewModel.clearDispatchNotice()
        }
    }

    val filteredAvailableOrders = remember(availableOrders, selectedFilter) {
        when (selectedFilter) {
            AvailableOrderFilter.ALL -> availableOrders
            AvailableOrderFilter.NEAREST -> availableOrders.sortedBy { it.effectiveDistanceKm() ?: Double.MAX_VALUE }
            AvailableOrderFilter.HIGHEST_EARNING -> availableOrders.sortedByDescending { it.effectiveDriverEarning() }
            AvailableOrderFilter.PREPAID -> availableOrders.filter { it.isPrepaidTransfer() }
            AvailableOrderFilter.COD -> availableOrders.filter { !it.isPrepaidTransfer() }
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(ShipperColors.Primary, ShipperColors.PrimaryDark)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Đơn giao hàng",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        ShipperStatusPill(
                            label = if (isReadyToWork) "Đang nhận đơn mới" else "Đang ngoại tuyến",
                            containerColor = if (isReadyToWork) Color(0xFF15803D).copy(alpha = 0.34f) else Color.White.copy(alpha = 0.16f),
                            contentColor = Color.White,
                            dotColor = if (isReadyToWork) ShipperColors.OnlineDotBright else Color(0xFFCBD5E1)
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f))
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (isReadyToWork) "Bật" else "Tắt",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Switch(
                                checked = isReadyToWork,
                                onCheckedChange = { viewModel.toggleWorkStatus(it) },
                                modifier = Modifier.semantics {
                                    contentDescription = if (isReadyToWork) "Tắt sẵn sàng nhận đơn" else "Bật sẵn sàng nhận đơn"
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = Color(0xFF22C55E),
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = Color.White.copy(alpha = 0.32f),
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }
                }
            }
        },
        containerColor = ShipperColors.Background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Surface(color = ShipperColors.Surface) {
                Column {
                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = ShipperColors.Surface,
                        contentColor = ShipperColors.Primary,
                        indicator = { tabPositions ->
                            if (selectedTab < tabPositions.size) {
                                TabRowDefaults.SecondaryIndicator(
                                    modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                                    height = 3.dp,
                                    color = ShipperColors.Primary
                                )
                            }
                        },
                        divider = { HorizontalDivider(color = ShipperColors.Border) }
                    ) {
                        tabs.forEachIndexed { index, title ->
                            Tab(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                selectedContentColor = ShipperColors.Primary,
                                unselectedContentColor = ShipperColors.Secondary,
                                text = {
                                    Text(
                                        text = title,
                                        fontSize = 13.sp,
                                        fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            when (selectedTab) {
                0 -> {
                    // --- TAB 0: ĐƠN CHỜ TỰ DO (CHỌN ĐƠN THỜI GIAN THỰC) ---
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!isReadyToWork && activeDeliveryOrders.isEmpty()) {
                            item(key = "orders-offline-card") {
                                ShipperPanel(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(ShipperColors.PrimarySoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PowerSettingsNew,
                                                contentDescription = null,
                                                tint = ShipperColors.Primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        Text(
                                            "Bạn đang ở trạng thái ngoại tuyến",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ShipperColors.Ink
                                        )
                                    }
                                    Text(
                                        "Bật trạng thái Sẵn sàng để xem danh sách đơn chờ theo thời gian thực, xem tuyến ① Quán → ② Khách và chọn đơn phù hợp.",
                                        fontSize = 13.sp,
                                        color = ShipperColors.Secondary
                                    )
                                    Button(
                                        onClick = { viewModel.toggleWorkStatus(true) },
                                        modifier = Modifier.height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = ShipperColors.Primary)
                                    ) {
                                        Text("Bật sẵn sàng nhận đơn", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        } else {
                            if (activeDeliveryOrders.isNotEmpty()) {
                                val atLimit = activeDeliveryOrders.size >= 2
                                item(key = "orders-active-warning") {
                                    Surface(
                                        color = if (atLimit) ShipperColors.CodAmberBg else ShipperColors.PrimarySoft,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (atLimit) ShipperColors.CodAmber.copy(alpha = 0.25f) else ShipperColors.Primary.copy(alpha = 0.25f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Info,
                                                contentDescription = null,
                                                tint = if (atLimit) ShipperColors.CodAmber else ShipperColors.Primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = if (atLimit) {
                                                    "Đã đủ tối đa 2/2 đơn ghép. Hoàn tất 1 đơn trước khi nhận thêm đơn mới."
                                                } else {
                                                    "Đang giao 1/2 đơn — bạn có thể ghép thêm tối đa 1 đơn gần tuyến (cùng quán hoặc lấy món ≤ 2,5 km & giao ≤ 4 km)."
                                                },
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (atLimit) ShipperColors.CodAmber else ShipperColors.Primary
                                            )
                                        }
                                    }
                                }
                            }

                            item(key = "orders-filter-row") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(AvailableOrderFilter.entries, key = { it.name }) { filter ->
                                        val selected = selectedFilter == filter
                                        FilterChip(
                                            selected = selected,
                                            onClick = { selectedFilter = filter },
                                            label = {
                                                Text(
                                                    text = filter.label,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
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
                                                selected = selected,
                                                borderColor = ShipperColors.Border,
                                                selectedBorderColor = ShipperColors.Primary
                                            )
                                        )
                                    }
                                }
                            }

                            item(key = "orders-hint") {
                                Text(
                                    text = "Chạm vào đơn để xem chi tiết lộ trình ① Quán → ② Khách trước khi nhận",
                                    fontSize = 12.sp,
                                    color = ShipperColors.Secondary,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }

                            if (filteredAvailableOrders.isEmpty()) {
                                item(key = "orders-empty-available") {
                                    ShipperEmptyStateCard(
                                        icon = Icons.Default.Inbox,
                                        title = if (availableOrders.isEmpty()) "Chưa có đơn chờ quanh bạn" else "Không có đơn khớp bộ lọc",
                                        subtitle = if (availableOrders.isEmpty()) {
                                            "Hệ thống đang quét đơn mới theo thời gian thực. Đơn sẽ xuất hiện ngay khi quán xác nhận."
                                        } else {
                                            "Thử chuyển về bộ lọc \"Tất cả\" để xem toàn bộ đơn chờ hiện có."
                                        },
                                        actionLabel = if (availableOrders.isNotEmpty()) "Xem tất cả đơn chờ" else null,
                                        onAction = if (availableOrders.isNotEmpty()) {
                                            { selectedFilter = AvailableOrderFilter.ALL }
                                        } else null
                                    )
                                }
                            } else {
                                itemsIndexed(filteredAvailableOrders, key = { idx, o -> "avail-${o.id}-$idx" }) { _, order ->
                                    AvailableOrderCard(
                                        order = order,
                                        onCardClick = { onNavigateToDetail(order.id) },
                                        onUpdateClick = {
                                            viewModel.acceptOrder(order.id) { acceptedId ->
                                                selectedTab = 1
                                                onNavigateToDetail(acceptedId)
                                            }
                                        },
                                        isAccepting = acceptingOrderId == order.id,
                                        canAccept = activeDeliveryOrders.size < 2
                                    )
                                }
                            }
                        }
                    }
                }

                1 -> {
                    // --- TAB 1: ĐANG GIAO (HỖ TRỢ GHÉP TỐI ĐA 2 ĐƠN) ---
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (activeDeliveryOrders.isNotEmpty()) {
                            if (activeDeliveryOrders.size == 2) {
                                item(key = "active-batch-banner") {
                                    Surface(
                                        color = ShipperColors.PrimarySoft,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, ShipperColors.Primary.copy(alpha = 0.25f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.LocalShipping,
                                                contentDescription = null,
                                                tint = ShipperColors.Primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "Đang ghép 2/2 đơn gần tuyến — nhấn vào từng đơn để xem lộ trình, cập nhật trạng thái hoặc chụp ảnh bàn giao.",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = ShipperColors.Primary
                                            )
                                        }
                                    }
                                }
                            }
                            itemsIndexed(activeDeliveryOrders, key = { idx, o -> "active-${o.id}-$idx" }) { idx, activeOrder ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "Chuyến ${idx + 1}/${activeDeliveryOrders.size}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ShipperColors.Primary,
                                        modifier = Modifier.padding(horizontal = 20.dp)
                                    )
                                    ActiveDeliveryCard(
                                        order = activeOrder,
                                        onDetailClick = { onNavigateToDetail(activeOrder.id) }
                                    )
                                }
                            }
                            if (activeDeliveryOrders.size == 1) {
                                item(key = "active-find-batch-cta") {
                                    OutlinedButton(
                                        onClick = { selectedTab = 0 },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                            .height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, ShipperColors.Primary),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ShipperColors.Primary)
                                    ) {
                                        Text("Tìm thêm 1 đơn ghép gần tuyến (1/2)", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        } else {
                            item(key = "orders-empty-active") {
                                ShipperEmptyStateCard(
                                    icon = Icons.Default.LocalShipping,
                                    title = "Chưa có chuyến giao đang thực hiện",
                                    subtitle = "Bạn có thể chủ động chọn đơn phù hợp ở tab Đơn chờ hoặc từ Bản đồ nhận đơn.",
                                    actionLabel = "Xem danh sách đơn chờ",
                                    onAction = { selectedTab = 0 }
                                )
                            }
                        }
                    }
                }

                else -> {
                    // --- TAB 2: LỊCH SỬ ĐƠN GIAO ---
                    if (historyOrders.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 24.dp),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            ShipperEmptyStateCard(
                                icon = Icons.Default.History,
                                title = "Chưa có lịch sử giao hàng",
                                subtitle = "Các đơn bạn đã hoàn tất hoặc hủy sẽ hiển thị tại đây cùng thu nhập chi tiết."
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(historyOrders, key = { idx, o -> "hist-${o.id}-$idx" }) { _, historicalOrder ->
                                HistoryOrderCard(
                                    order = historicalOrder,
                                    onCardClick = { onNavigateToDetail(historicalOrder.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShipperEmptyStateCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    ShipperPanel(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentPadding = 22.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(ShipperColors.PrimarySoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ShipperColors.Primary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = ShipperColors.Ink,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = ShipperColors.Secondary,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onAction != null) {
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier.height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ShipperColors.Primary),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ShipperColors.Primary)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
