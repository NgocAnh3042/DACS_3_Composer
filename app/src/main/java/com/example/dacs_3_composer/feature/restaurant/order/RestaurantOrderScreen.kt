package com.example.dacs_3_composer.feature.restaurant.order

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.feature.restaurant.common.*
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

private enum class HistoryDateFilter(val label: String) {
    ALL("Tất cả ngày"),
    TODAY("Hôm nay"),
    LAST_7_DAYS("7 ngày")
}

private enum class HistoryStatusFilter(val label: String) {
    ALL("Tất cả"),
    COMPLETED("Hoàn tất"),
    CANCELLED("Đã hủy")
}

private val COMMON_REJECT_REASONS = listOf(
    "Hết nguyên liệu món khách đặt",
    "Quán đang quá tải đơn giờ cao điểm",
    "Món đã ngừng phục vụ hôm nay",
    "Không thể đáp ứng ghi chú đặc biệt"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestaurantOrderScreen(
    workspaceViewModel: RestaurantWorkspaceViewModel,
    onOpenMessages: () -> Unit = {},
    onChatWithDriver: (driverUid: String, orderId: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by workspaceViewModel.uiState.collectAsState()
    val mutatingIds by workspaceViewModel.mutatingOrderIds.collectAsState()
    val requestedGroup by workspaceViewModel.requestedOrderGroup.collectAsState()
    val highlightOrderId by workspaceViewModel.requestedHighlightOrderId.collectAsState()

    val canManageOrders = state.store?.capabilities?.canManageOrders ?: true
    val defaultPrepMinutes = (state.store?.avgPrepMinutes ?: 20).coerceIn(10, 60)

    var selectedGroupName by rememberSaveable { mutableStateOf(RestaurantOrderGroup.NEW.name) }
    val selectedGroup = remember(selectedGroupName) {
        runCatching { RestaurantOrderGroup.valueOf(selectedGroupName) }.getOrDefault(RestaurantOrderGroup.NEW)
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var onlyScheduled by rememberSaveable { mutableStateOf(false) }
    var historyDateFilterName by rememberSaveable { mutableStateOf(HistoryDateFilter.ALL.name) }
    var historyStatusFilterName by rememberSaveable { mutableStateOf(HistoryStatusFilter.ALL.name) }

    val historyDateFilter = remember(historyDateFilterName) { HistoryDateFilter.valueOf(historyDateFilterName) }
    val historyStatusFilter = remember(historyStatusFilterName) { HistoryStatusFilter.valueOf(historyStatusFilterName) }

    var acceptPrepOrder by remember { mutableStateOf<Order?>(null) }
    var editPrepOrder by remember { mutableStateOf<Order?>(null) }
    var handoverOrder by remember { mutableStateOf<Order?>(null) }
    var driverInfoOrder by remember { mutableStateOf<Order?>(null) }
    var cancellingOrder by remember { mutableStateOf<Order?>(null) }

    val listState = rememberLazyListState()

    LaunchedEffect(requestedGroup) {
        requestedGroup?.let { grp ->
            selectedGroupName = grp.name
            workspaceViewModel.consumeRequestedOrderGroup()
        }
    }

    val counts = remember(state.orders) { computeRestaurantOrderCounts(state.orders) }

    val filteredOrders = remember(
        state.orders,
        selectedGroup,
        searchQuery,
        onlyScheduled,
        historyDateFilter,
        historyStatusFilter
    ) {
        val q = searchQuery.trim().lowercase()
        val today = LocalDate.now(VN_ZONE)
        state.orders.filter { order ->
            if (classifyRestaurantOrderGroup(order) != selectedGroup) return@filter false
            if (onlyScheduled && order.scheduledFor.isNullOrBlank()) return@filter false
            if (q.isNotBlank()) {
                val hay = "${order.code} ${order.id} ${order.customerName}".lowercase()
                if (!hay.contains(q)) return@filter false
            }
            if (selectedGroup == RestaurantOrderGroup.HISTORY) {
                when (historyStatusFilter) {
                    HistoryStatusFilter.COMPLETED -> if (order.status != OrderStatus.COMPLETED.name) return@filter false
                    HistoryStatusFilter.CANCELLED -> if (order.status != OrderStatus.CANCELLED.name) return@filter false
                    HistoryStatusFilter.ALL -> Unit
                }
                if (historyDateFilter != HistoryDateFilter.ALL) {
                    val epoch = parseServerTimestampEpochSec(order.completedAt ?: order.time)
                    val d = epoch?.let { Instant.ofEpochSecond(it).atZone(VN_ZONE).toLocalDate() }
                    val matchesDate = when (historyDateFilter) {
                        HistoryDateFilter.TODAY -> d == today
                        HistoryDateFilter.LAST_7_DAYS -> d != null && !d.isBefore(today.minusDays(6))
                        HistoryDateFilter.ALL -> true
                    }
                    if (!matchesDate) return@filter false
                }
            }
            true
        }
    }

    LaunchedEffect(highlightOrderId, filteredOrders) {
        val targetId = highlightOrderId ?: return@LaunchedEffect
        val idx = filteredOrders.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            runCatching { listState.animateScrollToItem(idx) }
            workspaceViewModel.consumeHighlightOrderId()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
    ) {
        // Header FoodHub Blue thống nhất (>= 48dp touch targets)
        RestTopHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Đơn hàng", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = if (state.lastSyncedAt.isNotBlank()) {
                            "Đồng bộ lúc ${state.lastSyncedAt} · ${counts.newCount} đơn mới"
                        } else {
                            "Nhận đơn · Chuẩn bị · Bàn giao tài xế"
                        },
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                RestHeaderIconButton(onClick = onOpenMessages, contentDescription = "Tin nhắn") {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Tin nhắn", tint = Color.White, modifier = Modifier.size(20.dp))
                }
                RestHeaderIconButton(
                    onClick = { workspaceViewModel.refreshNow() },
                    contentDescription = "Làm mới",
                    enabled = !state.isRefreshing
                ) {
                    if (state.isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = Color.White, modifier = Modifier.size(21.dp))
                    }
                }
            }
        }

        // Tìm mã đơn + lọc đơn hẹn giờ
        Surface(color = RestColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it.take(40) },
                    placeholder = { Text("Tìm mã đơn hoặc tên khách...", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RestColors.Muted, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Xóa tìm", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = RestColors.Border,
                        focusedBorderColor = RestColors.Blue,
                        unfocusedContainerColor = RestColors.Bg,
                        focusedContainerColor = RestColors.Surface
                    ),
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = onlyScheduled,
                    onClick = { onlyScheduled = !onlyScheduled },
                    label = { Text("Hẹn giờ", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = {
                        Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = RestColors.Surface,
                        labelColor = RestColors.InkSecondary,
                        selectedContainerColor = RestColors.AmberSoft,
                        selectedLabelColor = RestColors.Amber,
                        selectedLeadingIconColor = RestColors.Amber
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = onlyScheduled,
                        borderColor = RestColors.Border,
                        selectedBorderColor = RestColors.Amber.copy(alpha = 0.5f)
                    )
                )
            }
        }

        // 4 nhóm vận hành có bộ đếm rõ ràng
        val tabCounts = mapOf(
            RestaurantOrderGroup.NEW to counts.newCount,
            RestaurantOrderGroup.PREPARING to counts.preparingCount,
            RestaurantOrderGroup.HANDOVER to counts.handoverCount,
            RestaurantOrderGroup.HISTORY to counts.historyCount
        )
        val selectedTabIdx = RestaurantOrderGroup.entries.indexOf(selectedGroup)
        ScrollableTabRow(
            selectedTabIndex = selectedTabIdx,
            containerColor = RestColors.Surface,
            contentColor = RestColors.Blue,
            edgePadding = 12.dp,
            indicator = { tabPositions ->
                if (selectedTabIdx < tabPositions.size) {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIdx]),
                        height = 3.dp,
                        color = RestColors.Blue
                    )
                }
            },
            divider = { HorizontalDivider(color = RestColors.Divider) }
        ) {
            RestaurantOrderGroup.entries.forEach { grp ->
                val cnt = tabCounts[grp] ?: 0
                Tab(
                    selected = selectedGroup == grp,
                    onClick = { selectedGroupName = grp.name },
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = grp.label,
                                fontSize = 13.sp,
                                fontWeight = if (selectedGroup == grp) FontWeight.Bold else FontWeight.Medium
                            )
                            if (cnt > 0) {
                                Surface(
                                    color = if (grp == RestaurantOrderGroup.NEW) RestColors.AmberSoft
                                    else if (selectedGroup == grp) RestColors.BlueSoft
                                    else RestColors.SurfaceSubtle,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = cnt.toString(),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (grp == RestaurantOrderGroup.NEW) RestColors.Amber
                                        else if (selectedGroup == grp) RestColors.Blue
                                        else RestColors.Muted,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    }
                )
            }
        }

        // Bộ lọc bổ sung riêng cho Lịch sử
        if (selectedGroup == RestaurantOrderGroup.HISTORY) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RestColors.Surface)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(HistoryDateFilter.entries) { df ->
                    FilterChip(
                        selected = historyDateFilter == df,
                        onClick = { historyDateFilterName = df.name },
                        label = { Text(df.label, fontSize = 12.sp) }
                    )
                }
                items(HistoryStatusFilter.entries) { sf ->
                    FilterChip(
                        selected = historyStatusFilter == sf,
                        onClick = { historyStatusFilterName = sf.name },
                        label = { Text(sf.label, fontSize = 12.sp) }
                    )
                }
            }
            HorizontalDivider(color = RestColors.Divider)
        }

        if (!state.syncError.isNullOrBlank()) {
            RestSyncWarningBanner(
                message = state.syncError!!,
                lastSyncedAt = state.lastSyncedAt,
                onRetry = { workspaceViewModel.refreshNow() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                state.isInitialLoading && state.orders.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = RestColors.Blue)
                }
                filteredOrders.isEmpty() -> {
                    RestEmptyStateCard(
                        icon = Icons.Default.Inbox,
                        title = if (searchQuery.isNotBlank() || onlyScheduled) {
                            "Không tìm thấy đơn phù hợp"
                        } else {
                            "Chưa có đơn trong mục \"${selectedGroup.label}\""
                        },
                        subtitle = if (searchQuery.isNotBlank() || onlyScheduled) {
                            "Thử xóa từ khóa hoặc bỏ lọc đơn hẹn giờ để xem toàn bộ đơn."
                        } else {
                            "Đơn mới từ khách hàng sẽ tự động đồng bộ theo thời gian thực."
                        },
                        actionLabel = if (searchQuery.isNotBlank() || onlyScheduled) "Xóa bộ lọc" else null,
                        onActionClick = if (searchQuery.isNotBlank() || onlyScheduled) {
                            { searchQuery = ""; onlyScheduled = false }
                        } else null,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 16.dp, vertical = 20.dp)
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(filteredOrders, key = { idx, o -> "ord-${o.id}-$idx" }) { _, order ->
                            OperationalOrderCard(
                                order = order,
                                isMutating = order.id in mutatingIds,
                                canManageOrders = canManageOrders,
                                onAcceptClick = { acceptPrepOrder = order },
                                onEditPrepTimeClick = { editPrepOrder = order },
                                onMarkReadyClick = { workspaceViewModel.markOrderReady(order.id) },
                                onHandoverClick = { handoverOrder = order },
                                onViewDriverClick = { driverInfoOrder = order },
                                onRejectClick = { cancellingOrder = order }
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }

    // 1. Dialog chọn thời gian chuẩn bị khi Nhận đơn (15 / 20 / 30 phút)
    acceptPrepOrder?.let { ord ->
        PrepTimePickerDialog(
            title = "Nhận đơn #${ord.code.ifBlank { ord.id }}",
            subtitle = "Chọn thời gian chuẩn bị món dự kiến để đồng bộ cho khách và tài xế.",
            initialMinutes = defaultPrepMinutes,
            confirmLabel = "Nhận đơn",
            requireReason = false,
            onDismiss = { acceptPrepOrder = null },
            onConfirm = { mins, _ ->
                workspaceViewModel.acceptOrder(ord.id, mins)
                acceptPrepOrder = null
            }
        )
    }

    // 2. Dialog đổi giờ chuẩn bị khi đơn Đang làm
    editPrepOrder?.let { ord ->
        PrepTimePickerDialog(
            title = "Điều chỉnh giờ chuẩn bị #${ord.code.ifBlank { ord.id }}",
            subtitle = "Thời gian mới sẽ được ghi lịch sử đơn và cập nhật cho khách; phí đơn không thay đổi.",
            initialMinutes = ord.prepMinutes ?: defaultPrepMinutes,
            confirmLabel = "Cập nhật",
            requireReason = false,
            onDismiss = { editPrepOrder = null },
            onConfirm = { mins, reason ->
                workspaceViewModel.updateOrderPrepTime(ord.id, mins, reason)
                editPrepOrder = null
            }
        )
    }

    // 3. Dialog xác nhận bàn giao cho tài xế (phân biệt mã bàn giao quán–tài xế với OTP khách)
    handoverOrder?.let { ord ->
        HandoverConfirmDialog(
            order = ord,
            onDismiss = { handoverOrder = null },
            onConfirm = { bags, code, checklist ->
                workspaceViewModel.confirmHandover(ord.id, bags, code, checklist)
                handoverOrder = null
            }
        )
    }

    // 4. Dialog xem thông tin tài xế & nhắn tin
    driverInfoOrder?.let { ord ->
        AlertDialog(
            onDismissRequest = { driverInfoOrder = null },
            title = { Text("Tài xế nhận đơn #${ord.code.ifBlank { ord.id }}", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tài xế: ${ord.driverName.ifBlank { "Đang cập nhật" }}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (ord.driverPhone.isNotBlank()) {
                        Text("Số điện thoại: ${ord.driverPhone}", fontSize = 14.sp, color = RestColors.InkSecondary)
                    }
                    if (ord.driverVehiclePlate.isNotBlank()) {
                        Text("Biển số xe: ${ord.driverVehiclePlate}", fontSize = 14.sp, color = RestColors.InkSecondary)
                    }
                    if (!ord.handoverCode.isNullOrBlank()) {
                        Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(8.dp)) {
                            Text(
                                text = "Mã bàn giao quán–tài xế: ${ord.handoverCode}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = RestColors.Blue,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Text(
                        text = "Lưu ý: Xác nhận bàn giao của quán không tự đánh dấu đơn đã giao tới khách hàng.",
                        fontSize = 12.sp,
                        color = RestColors.Muted
                    )
                }
            },
            confirmButton = {
                if (ord.shipperId.isNotBlank()) {
                    Button(
                        onClick = {
                            val uid = ord.shipperId
                            val oid = ord.id
                            driverInfoOrder = null
                            onChatWithDriver(uid, oid)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                    ) {
                        Text("Nhắn tài xế")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { driverInfoOrder = null }) { Text("Đóng") }
            }
        )
    }

    // 5. Dialog từ chối / hủy đơn có lý do chọn nhanh + giải thích hoàn tiền dễ hiểu
    cancellingOrder?.let { ord ->
        var selectedQuickReason by remember(ord.id) { mutableStateOf("") }
        var customReason by remember(ord.id) { mutableStateOf("") }
        val isOnlinePaid = ord.isPrepaidTransfer() && ord.isPaid

        AlertDialog(
            onDismissRequest = { cancellingOrder = null },
            title = { Text("Từ chối / Hủy đơn #${ord.code.ifBlank { ord.id }}", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = if (isOnlinePaid) RestColors.AmberSoft else RestColors.SurfaceSubtle,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = if (isOnlinePaid) {
                                "Khách đã thanh toán trực tuyến. Khi hủy, FoodHub sẽ tự động chuyển hoàn tiền lại cho khách hàng."
                            } else {
                                "Đơn thanh toán tiền mặt khi giao. Khách chưa bị thu tiền."
                            },
                            fontSize = 12.sp,
                            color = RestColors.Ink,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Text("Chọn nhanh lý do:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Muted)
                    COMMON_REJECT_REASONS.forEach { reasonOption ->
                        val picked = selectedQuickReason == reasonOption
                        Surface(
                            onClick = {
                                selectedQuickReason = reasonOption
                                customReason = reasonOption
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (picked) RestColors.RedSoft else RestColors.SurfaceSubtle,
                            border = BorderStroke(1.dp, if (picked) RestColors.Red else RestColors.Border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = reasonOption,
                                fontSize = 13.sp,
                                color = if (picked) RestColors.Red else RestColors.Ink,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customReason,
                        onValueChange = { customReason = it.take(250) },
                        label = { Text("Hoặc nhập lý do cụ thể *") },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val finalReason = customReason.trim()
                        if (finalReason.length < 3) {
                            Toast.makeText(context, "Vui lòng chọn hoặc nhập lý do tối thiểu 3 ký tự.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        workspaceViewModel.cancelOrder(ord.id, finalReason)
                        cancellingOrder = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Red)
                ) { Text("Xác nhận hủy") }
            },
            dismissButton = {
                TextButton(onClick = { cancellingOrder = null }) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun OperationalOrderCard(
    order: Order,
    isMutating: Boolean,
    canManageOrders: Boolean,
    onAcceptClick: () -> Unit,
    onEditPrepTimeClick: () -> Unit,
    onMarkReadyClick: () -> Unit,
    onHandoverClick: () -> Unit,
    onViewDriverClick: () -> Unit,
    onRejectClick: () -> Unit
) {
    val isOnlinePaid = order.isPrepaidTransfer() && order.isPaid
    val totalItemQty = remember(order.items) { order.items.sumOf { it.quantity } }
    val waitedMins = minutesSince(order.time)
    val prepRemaining = if (order.status == OrderStatus.PROCESSING.name) minutesUntil(order.estimatedReadyAt) else null
    val isUrgentTiming = (order.status == OrderStatus.PENDING.name && (waitedMins ?: 0L) >= 5L) ||
        (prepRemaining != null && prepRemaining <= 5L)

    RestCard(
        borderColor = if (isUrgentTiming) RestColors.Amber else RestColors.Border
    ) {
        // Hàng 1: Mã đơn + Thời gian nhận/chờ + Trạng thái có icon & chữ
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "#${order.code.ifBlank { order.id.takeLast(6).uppercase() }}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = RestColors.Ink
                )
                val timePart = formatTimeShortVn(order.time)
                val waitPart = when {
                    order.status == OrderStatus.PENDING.name && waitedMins != null ->
                        if (waitedMins == 0L) " · Vừa đặt" else " · Chờ ${waitedMins}p"
                    order.status == OrderStatus.PROCESSING.name && prepRemaining != null ->
                        if (prepRemaining < 0) " · Quá hạn ${abs(prepRemaining)}p" else " · Còn ${prepRemaining}p"
                    else -> ""
                }
                Text(
                    text = "Nhận $timePart$waitPart",
                    fontSize = 12.sp,
                    fontWeight = if (isUrgentTiming) FontWeight.Bold else FontWeight.Normal,
                    color = if (isUrgentTiming) RestColors.Amber else RestColors.Muted
                )
            }
            OrderStepBadge(order)
        }

        // Nhãn đơn hẹn giờ nếu có
        if (!order.scheduledFor.isNullOrBlank()) {
            RestStatusPill(
                text = "Đơn hẹn giờ: ${formatDateTimeShortVn(order.scheduledFor)}",
                icon = Icons.Default.Schedule,
                containerColor = RestColors.AmberSoft,
                contentColor = RestColors.Amber
            )
        }

        // Nhãn thời gian chuẩn bị dự kiến khi đang làm
        if (order.status == OrderStatus.PROCESSING.name && !order.estimatedReadyAt.isNullOrBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val overdue = (prepRemaining ?: 1L) < 0L
                RestStatusPill(
                    text = if (overdue) "Trễ dự kiến ${formatTimeShortVn(order.estimatedReadyAt)}"
                    else "Dự kiến xong lúc ${formatTimeShortVn(order.estimatedReadyAt)}",
                    icon = if (overdue) Icons.Default.WarningAmber else Icons.Default.Timer,
                    containerColor = if (overdue) RestColors.RedSoft else RestColors.BlueSoft,
                    contentColor = if (overdue) RestColors.Red else RestColors.Blue
                )
                if (canManageOrders && !isMutating) {
                    TextButton(onClick = onEditPrepTimeClick, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("Đổi giờ", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Blue)
                    }
                }
            }
        }

        // Khách & danh sách món gọn
        Text(
            text = "${order.customerName.ifBlank { "Khách hàng" }} · ${order.items.size} món ($totalItemQty phần)",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = RestColors.InkSecondary
        )

        if (order.note.isNotBlank()) {
            Surface(color = RestColors.AmberSoft, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Ghi chú khách: ${order.note}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = RestColors.Amber,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        HorizontalDivider(color = RestColors.Divider)

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            order.items.forEach { item ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = RestColors.Ink)
                        if (item.optionsSummary.isNotBlank()) {
                            Text("  + ${item.optionsSummary}", fontSize = 12.sp, color = RestColors.Muted)
                        }
                        if (item.note.isNotBlank()) {
                            Text("  Ghi chú: ${item.note}", fontSize = 12.sp, color = RestColors.Amber)
                        }
                    }
                    Text("×${item.quantity}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                }
            }
        }

        // Thông tin tài xế & mã bàn giao (chỉ khi đã có tài xế)
        if (order.status in setOf(OrderStatus.ACCEPTED.name, OrderStatus.SHIPPING.name)) {
            HorizontalDivider(color = RestColors.Divider)
            if (order.shipperId.isBlank()) {
                RestStatusPill(
                    text = "Đang tìm tài xế nhận đơn...",
                    icon = Icons.Default.DeliveryDining,
                    containerColor = RestColors.SurfaceSubtle,
                    contentColor = RestColors.InkSecondary
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Tài xế: ${order.driverName.ifBlank { "Đã phân công" }}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RestColors.Ink
                        )
                        val meta = listOfNotNull(
                            order.driverVehiclePlate.takeIf { it.isNotBlank() },
                            order.handoverCode?.let { "Mã bàn giao: $it" }
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(meta, fontSize = 12.sp, color = RestColors.Blue, fontWeight = FontWeight.Medium)
                        }
                    }
                    OutlinedButton(
                        onClick = onViewDriverClick,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Text("Xem tài xế", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Blue)
                    }
                }
                if (!order.handoverConfirmedAt.isNullOrBlank()) {
                    RestStatusPill(
                        text = "Đã xác nhận bàn giao (${order.handoverBagCount} túi · ${formatTimeShortVn(order.handoverConfirmedAt)})",
                        icon = Icons.Default.CheckCircle,
                        containerColor = RestColors.GreenSoft,
                        contentColor = RestColors.Green
                    )
                }
            }
        }

        // Tiền món & Quán thực nhận dự kiến + Trạng thái thanh toán đúng nghiệp vụ
        HorizontalDivider(color = RestColors.Divider)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isOnlinePaid) "Khách đã thanh toán" else "Tiền mặt do tài xế thu",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isOnlinePaid) RestColors.Green else RestColors.InkSecondary
                )
                Text(
                    text = "Tiền món: ${formatVnd(order.totalDishPrice.takeIf { it > 0 } ?: order.totalPrice)}",
                    fontSize = 13.sp,
                    color = RestColors.Muted
                )
                order.merchantNetPayableVnd?.let { netVnd ->
                    Text(
                        text = "Quán thực nhận dự kiến: ${formatVnd(netVnd)}",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = RestColors.Blue
                    )
                }
            }
        }

        if (order.status == OrderStatus.CANCELLED.name && !order.cancelReason.isNullOrBlank()) {
            Text(
                text = "Lý do hủy: ${order.cancelReason}",
                fontSize = 12.sp,
                color = RestColors.Red
            )
        }

        // 1 thao tác chính nổi bật (vùng chạm >= 48dp, khóa chống bấm lặp)
        if (canManageOrders) {
            when (order.status) {
                OrderStatus.PENDING.name -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRejectClick,
                            enabled = !isMutating,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, RestColors.Red.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(0.75f).height(48.dp)
                        ) {
                            Text("Từ chối", color = RestColors.Red, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = onAcceptClick,
                            enabled = !isMutating,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue),
                            modifier = Modifier.weight(1.35f).height(48.dp)
                        ) {
                            if (isMutating) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                Text("Nhận đơn", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                OrderStatus.PROCESSING.name -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRejectClick,
                            enabled = !isMutating,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, RestColors.Red.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(0.65f).height(48.dp)
                        ) {
                            Text("Hủy", color = RestColors.Red, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = onMarkReadyClick,
                            enabled = !isMutating,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = RestColors.Green),
                            modifier = Modifier.weight(1.45f).height(48.dp)
                        ) {
                            if (isMutating) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                Text("Sẵn sàng giao", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                OrderStatus.ACCEPTED.name, OrderStatus.SHIPPING.name -> {
                    if (order.shipperId.isNotBlank() && order.handoverConfirmedAt.isNullOrBlank()) {
                        Button(
                            onClick = onHandoverClick,
                            enabled = !isMutating,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue),
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) {
                            if (isMutating) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                Text("Xác nhận bàn giao", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderStepBadge(order: Order) {
    val (label, icon, bg, fg) = when (order.status) {
        OrderStatus.PENDING.name -> Quad4("Đơn mới", Icons.Default.FiberNew, RestColors.AmberSoft, RestColors.Amber)
        OrderStatus.PROCESSING.name -> Quad4("Đang làm", Icons.Default.OutdoorGrill, RestColors.BlueSoft, RestColors.Blue)
        OrderStatus.ACCEPTED.name -> Quad4("Chờ lấy món", Icons.Default.Inventory2, RestColors.GreenSoft, RestColors.Green)
        OrderStatus.SHIPPING.name -> Quad4("Tài xế đang giao", Icons.Default.DeliveryDining, RestColors.BlueSoft, RestColors.Blue)
        OrderStatus.COMPLETED.name -> Quad4("Hoàn tất", Icons.Default.CheckCircle, RestColors.GreenSoft, RestColors.Green)
        OrderStatus.CANCELLED.name -> Quad4("Đã hủy", Icons.Default.Cancel, RestColors.RedSoft, RestColors.Red)
        else -> Quad4(order.status, Icons.Default.Info, RestColors.SurfaceSubtle, RestColors.Muted)
    }
    RestStatusPill(text = label, icon = icon, containerColor = bg, contentColor = fg)
}

private data class Quad4<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
private fun PrepTimePickerDialog(
    title: String,
    subtitle: String,
    initialMinutes: Int,
    confirmLabel: String,
    requireReason: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Int, String) -> Unit
) {
    var selectedMins by remember { mutableIntStateOf(initialMinutes.coerceIn(5, 120)) }
    var customInput by remember { mutableStateOf(initialMinutes.toString()) }
    var reason by remember { mutableStateOf("") }
    val presets = listOf(15, 20, 30, 45)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, fontSize = 13.sp, color = RestColors.Muted)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { m ->
                        val picked = selectedMins == m
                        FilterChip(
                            selected = picked,
                            onClick = {
                                selectedMins = m
                                customInput = m.toString()
                            },
                            label = { Text("${m}p", fontWeight = FontWeight.Bold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RestColors.Blue,
                                selectedLabelColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                OutlinedTextField(
                    value = customInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(3)
                        customInput = digits
                        digits.toIntOrNull()?.let { if (it in 5..120) selectedMins = it }
                    },
                    label = { Text("Thời gian tùy chọn (5–120 phút)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (requireReason) {
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it.take(150) },
                        label = { Text("Lý do đổi giờ (không bắt buộc)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedMins.coerceIn(5, 120), reason) },
                colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
            ) { Text("$confirmLabel (${selectedMins}p)") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}

@Composable
private fun HandoverConfirmDialog(
    order: Order,
    onDismiss: () -> Unit,
    onConfirm: (bagCount: Int, handoverCode: String?, checklist: List<String>) -> Unit
) {
    var bagCount by remember { mutableIntStateOf(order.handoverBagCount.coerceIn(1, 20)) }
    val checklistOptions = remember {
        listOf("Đủ số lượng món & tùy chọn", "Đóng gói kỹ, đủ dụng cụ ăn", "Đã đối chiếu đúng tài xế & mã đơn")
    }
    var checkedItems by remember { mutableStateOf(checklistOptions.toSet()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Xác nhận bàn giao #${order.code.ifBlank { order.id }}", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Tài xế: ${order.driverName.ifBlank { "Đã phân công" }}" +
                                (order.driverVehiclePlate.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = RestColors.Ink
                        )
                        if (!order.handoverCode.isNullOrBlank()) {
                            Text(
                                text = "Mã bàn giao quán–tài xế: ${order.handoverCode}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = RestColors.Blue
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Số túi bàn giao", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Ink)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedIconButton(onClick = { if (bagCount > 1) bagCount-- }, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Default.Remove, contentDescription = "Giảm túi")
                        }
                        Text("$bagCount túi", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                        OutlinedIconButton(onClick = { if (bagCount < 20) bagCount++ }, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Default.Add, contentDescription = "Tăng túi")
                        }
                    }
                }

                Text("Kiểm tra đóng gói:", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RestColors.InkSecondary)
                checklistOptions.forEach { label ->
                    val checked = label in checkedItems
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                checkedItems = if (isChecked) checkedItems + label else checkedItems - label
                            }
                        )
                        Text(label, fontSize = 13.sp, color = RestColors.Ink)
                    }
                }

                Text(
                    text = "Thao tác này chỉ xác nhận quán đã bàn giao cho tài xế, không đánh dấu khách đã nhận hàng.",
                    fontSize = 11.sp,
                    color = RestColors.Muted
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(bagCount, order.handoverCode, checkedItems.toList()) },
                colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
            ) { Text("Xác nhận bàn giao") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}
