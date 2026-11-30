package com.example.dacs_3_composer.feature.restaurant.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.TopDish
import com.example.dacs_3_composer.feature.restaurant.common.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestaurantHomeScreen(
    workspaceViewModel: RestaurantWorkspaceViewModel,
    onOpenOrders: (RestaurantOrderGroup, String?) -> Unit,
    onOpenMenu: () -> Unit,
    onOpenFinance: () -> Unit,
    onOpenMessages: () -> Unit,
    onOpenHelpAssistant: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by workspaceViewModel.uiState.collectAsState()
    val store = state.store
    val counts = remember(state.orders) { computeRestaurantOrderCounts(state.orders) }
    val urgentOrders = remember(state.orders) { findUrgentRestaurantOrders(state.orders) }

    var showPauseSheet by remember { mutableStateOf(false) }

    val notificationsDisabled = remember(context) {
        val permDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        permDenied || !NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    val operationalAlerts = remember(store, state.dishes, notificationsDisabled) {
        buildList {
            if (store != null && !store.isAcceptingImmediate) {
                add(
                    OperationalAlertItem(
                        title = store.operationalStatusLabel.ifBlank { "Quán đang tạm ngừng nhận đơn" },
                        detail = store.closureReason?.takeIf { it.isNotBlank() }
                            ?: "Khách chưa thể đặt giao ngay; các đơn đã nhận vẫn xử lý bình thường.",
                        actionLabel = if (store.operationalStatus == "ADMIN_LOCKED") null else "Mở lại",
                        isCritical = store.operationalStatus == "ADMIN_LOCKED",
                        onAction = { showPauseSheet = true }
                    )
                )
            }
            val outCount = store?.outOfStockDishesCount ?: state.dishes.count { !it.available && !it.isHidden }
            if (outCount > 0) {
                add(
                    OperationalAlertItem(
                        title = "$outCount món đang tạm hết bán",
                        detail = "Kiểm tra lại thực đơn để bật bán khi có hàng.",
                        actionLabel = "Xem thực đơn",
                        isCritical = false,
                        onAction = onOpenMenu
                    )
                )
            }
            val pendAgr = store?.pendingAgreementsCount ?: state.financeOverview?.pendingAgreementsCount ?: 0
            if (pendAgr > 0) {
                add(
                    OperationalAlertItem(
                        title = "$pendAgr thỏa thuận hoa hồng chờ xác nhận",
                        detail = "Kiểm tra mục Tài chính để xem chi tiết chính sách áp dụng.",
                        actionLabel = "Tài chính",
                        isCritical = false,
                        onAction = onOpenFinance
                    )
                )
            }
            if (notificationsDisabled) {
                add(
                    OperationalAlertItem(
                        title = "Thông báo đơn mới đang bị tắt trên máy",
                        detail = "Bật quyền thông báo để không bỏ lỡ đơn mới khi quán đông khách.",
                        actionLabel = "Cài đặt",
                        isCritical = true,
                        onAction = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(intent)
                            }.onFailure { onOpenNotificationSettings() }
                        }
                    )
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
            .statusBarsPadding()
    ) {
        // A. THANH ĐẦU GỌN, THỰC DỤNG (Tên quán, trạng thái, Tin nhắn, Trợ giúp, Làm mới)
        OverviewTopHeader(
            store = store,
            lastSyncedAt = state.lastSyncedAt,
            isRefreshing = state.isRefreshing,
            onStatusClick = { if (store != null) showPauseSheet = true },
            onMessageClick = onOpenMessages,
            onHelpClick = onOpenHelpAssistant,
            onRefreshClick = { workspaceViewModel.refreshNow() }
        )

        HorizontalDivider(color = RestColors.Divider)

        if (state.isInitialLoading && store == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RestColors.Blue)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (!state.syncError.isNullOrBlank()) {
                    item {
                        RestSyncWarningBanner(
                            message = state.syncError!!,
                            lastSyncedAt = state.lastSyncedAt,
                            onRetry = { workspaceViewModel.refreshNow() }
                        )
                    }
                }

                // B. CÔNG VIỆC CẦN XỬ LÝ (chạm mở đúng bộ lọc ở tab Đơn hàng)
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RestSectionHeader(
                            title = "Công việc hôm nay",
                            actionLabel = "Tất cả đơn",
                            onActionClick = { onOpenOrders(RestaurantOrderGroup.NEW, null) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            WorkQueueTile(
                                label = "Đơn mới",
                                count = counts.newCount,
                                accentColor = if (counts.newCount > 0) RestColors.Amber else RestColors.Ink,
                                badgeBg = if (counts.newCount > 0) RestColors.AmberSoft else RestColors.SurfaceSubtle,
                                onClick = { onOpenOrders(RestaurantOrderGroup.NEW, null) },
                                modifier = Modifier.weight(1f)
                            )
                            WorkQueueTile(
                                label = "Đang chuẩn bị",
                                count = counts.preparingCount,
                                accentColor = if (counts.preparingCount > 0) RestColors.Blue else RestColors.Ink,
                                badgeBg = if (counts.preparingCount > 0) RestColors.BlueSoft else RestColors.SurfaceSubtle,
                                onClick = { onOpenOrders(RestaurantOrderGroup.PREPARING, null) },
                                modifier = Modifier.weight(1f)
                            )
                            WorkQueueTile(
                                label = "Chờ bàn giao",
                                count = counts.handoverCount,
                                accentColor = if (counts.handoverCount > 0) RestColors.Green else RestColors.Ink,
                                badgeBg = if (counts.handoverCount > 0) RestColors.GreenSoft else RestColors.SurfaceSubtle,
                                onClick = { onOpenOrders(RestaurantOrderGroup.HANDOVER, null) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // C. ĐƠN CẦN XỬ LÝ NGAY (chỉ hiện khi có đơn thật — không tạo cảnh báo giả)
                if (urgentOrders.isNotEmpty()) {
                    item {
                        RestSectionHeader(title = "Đơn cần xử lý ngay (${urgentOrders.size})")
                    }
                    item {
                        RestCard(contentPadding = PaddingValues(0.dp)) {
                            urgentOrders.forEachIndexed { idx, alert ->
                                UrgentOrderRow(
                                    alert = alert,
                                    onClick = { onOpenOrders(alert.targetGroup, alert.order.id) }
                                )
                                if (idx < urgentOrders.lastIndex) {
                                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }

                // D. TÓM TẮT HÔM NAY (dùng cùng định nghĩa tài chính backend với tab Tài chính)
                item {
                    TodayFinanceSummaryBlock(
                        state = state,
                        onOpenFinance = onOpenFinance
                    )
                }

                // E. CẢNH BÁO VẬN HÀNH (chỉ hiện khi có cảnh báo thực tế)
                if (operationalAlerts.isNotEmpty()) {
                    item {
                        RestSectionHeader(title = "Cảnh báo vận hành")
                    }
                    item {
                        RestCard(contentPadding = PaddingValues(0.dp)) {
                            operationalAlerts.forEachIndexed { idx, item ->
                                OperationalAlertRow(item)
                                if (idx < operationalAlerts.lastIndex) {
                                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }

                // F. MÓN BÁN CHẠY + LIÊN KẾT BÁO CÁO
                item {
                    RestSectionHeader(
                        title = "Món bán chạy",
                        actionLabel = "Báo cáo chi tiết",
                        onActionClick = onOpenFinance
                    )
                }

                if (state.topDishes.isEmpty()) {
                    item {
                        RestCard {
                            Text(
                                text = "Chưa có dữ liệu món hoàn tất để thống kê bán chạy.",
                                fontSize = 13.sp,
                                color = RestColors.Muted
                            )
                        }
                    }
                } else {
                    item {
                        RestCard(contentPadding = PaddingValues(0.dp)) {
                            state.topDishes.forEachIndexed { idx, dish ->
                                CompactTopDishRow(dish)
                                if (idx < state.topDishes.lastIndex) {
                                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }

    if (showPauseSheet && store != null) {
        PauseStoreBottomSheet(
            store = store,
            isSubmitting = state.isPausingStore,
            onDismiss = { if (!state.isPausingStore) showPauseSheet = false },
            onSelectPreset = { preset, reason ->
                workspaceViewModel.pauseStore(preset, reason) {
                    showPauseSheet = false
                }
            }
        )
    }
}

@Composable
private fun OverviewTopHeader(
    store: RestaurantDetail?,
    lastSyncedAt: String,
    isRefreshing: Boolean,
    onStatusClick: () -> Unit,
    onMessageClick: () -> Unit,
    onHelpClick: () -> Unit,
    onRefreshClick: () -> Unit
) {
    Surface(color = RestColors.Surface, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(RestColors.BlueSoft),
                    contentAlignment = Alignment.Center
                ) {
                    val img = store?.avatarUrl?.takeIf { it.isNotBlank() } ?: store?.coverImage.orEmpty()
                    if (img.isNotBlank()) {
                        AsyncImage(
                            model = img,
                            contentDescription = "Ảnh quán",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Default.Storefront, contentDescription = null, tint = RestColors.Blue, modifier = Modifier.size(22.dp))
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = store?.name?.ifBlank { "Cửa hàng của tôi" } ?: "Cửa hàng của tôi",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = RestColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (lastSyncedAt.isNotBlank()) {
                        Text(
                            text = "Cập nhật $lastSyncedAt (+07:00)",
                            fontSize = 11.sp,
                            color = RestColors.Muted
                        )
                    }
                }

                IconButton(onClick = onMessageClick, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Tin nhắn", tint = RestColors.InkSecondary)
                }
                IconButton(onClick = onHelpClick, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "Trợ giúp", tint = RestColors.Blue)
                }
                IconButton(onClick = onRefreshClick, enabled = !isRefreshing, modifier = Modifier.size(44.dp)) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RestColors.Blue)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = RestColors.InkSecondary)
                    }
                }
            }

            // Trạng thái nhận đơn thật + chạm để tạm ngừng / mở lại
            if (store != null) {
                val (bg, fg, icon) = when (store.operationalStatus.uppercase()) {
                    "OPEN" -> Triple(RestColors.GreenSoft, RestColors.Green, Icons.Default.CheckCircle)
                    "PAUSED", "CLOSED_MANUAL" -> Triple(RestColors.AmberSoft, RestColors.Amber, Icons.Default.PauseCircle)
                    "ADMIN_LOCKED" -> Triple(RestColors.RedSoft, RestColors.Red, Icons.Default.Lock)
                    else -> Triple(RestColors.SurfaceSubtle, RestColors.InkSecondary, Icons.Default.Schedule)
                }
                Surface(
                    onClick = onStatusClick,
                    shape = RoundedCornerShape(10.dp),
                    color = bg,
                    border = BorderStroke(1.dp, fg.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                        Text(
                            text = store.operationalStatusLabel.ifBlank { if (store.isOpen) "Đang nhận đơn" else "Đang tạm nghỉ" },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = fg,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (store.operationalStatus != "ADMIN_LOCKED") {
                            Text(
                                text = if (store.isAcceptingImmediate) "Tạm nghỉ ▾" else "Mở lại ▾",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = fg
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkQueueTile(
    label: String,
    count: Int,
    accentColor: Color,
    badgeBg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 84.dp),
        shape = RoundedCornerShape(14.dp),
        color = RestColors.Surface,
        border = BorderStroke(1.dp, if (count > 0) accentColor.copy(alpha = 0.35f) else RestColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = count.toString(),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = accentColor
                )
            }
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun UrgentOrderRow(
    alert: UrgentOrderAlert,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val accent = if (alert.isCritical) RestColors.Red else RestColors.Amber
        val soft = if (alert.isCritical) RestColors.RedSoft else RestColors.AmberSoft
        Icon(
            imageVector = when (alert.kind) {
                UrgentOrderKind.PREP_OVERDUE -> Icons.Default.WarningAmber
                UrgentOrderKind.SCHEDULED_DUE_SOON -> Icons.Default.Schedule
                UrgentOrderKind.NEW_WAITING -> Icons.Default.NotificationsActive
            },
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "#${alert.order.code.ifBlank { alert.order.id }}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = RestColors.Ink
                )
                Surface(color = soft, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = alert.badgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = alert.detailText,
                fontSize = 12.sp,
                color = RestColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.Default.ChevronRight, contentDescription = "Mở đơn", tint = RestColors.Muted)
    }
}

@Composable
private fun TodayFinanceSummaryBlock(
    state: RestaurantWorkspaceUiState,
    onOpenFinance: () -> Unit
) {
    val fin = state.financeOverview
    RestCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Tóm tắt hôm nay", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                Text(
                    text = if (fin != null) "Hoa hồng áp dụng: ${fin.activePolicy.commissionRatePercent}%" else "Dữ liệu từ sổ tài chính FoodHub",
                    fontSize = 12.sp,
                    color = RestColors.Muted
                )
            }
            if (!state.financePermissionDenied) {
                TextButton(onClick = onOpenFinance) {
                    Text("Tài chính →", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                }
            }
        }

        if (state.financePermissionDenied) {
            Text(
                text = "Tài khoản nhân viên hiện chưa được cấp quyền xem số liệu tài chính.",
                fontSize = 13.sp,
                color = RestColors.Muted
            )
        } else if (fin == null) {
            Text(
                text = "Đang tải số liệu tài chính hôm nay...",
                fontSize = 13.sp,
                color = RestColors.Muted
            )
        } else {
            val today = fin.todaySummary
            HorizontalDivider(color = RestColors.Divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricCell(
                    label = "Tiền bán món",
                    value = formatVnd(today.itemsGrossVnd),
                    valueColor = RestColors.Ink,
                    modifier = Modifier.weight(1f)
                )
                MetricCell(
                    label = "Thực nhận dự kiến",
                    value = formatVnd(today.netPayableVnd),
                    valueColor = RestColors.Blue,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Đơn hoàn tất hôm nay: ${today.completedOrdersCount}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = RestColors.InkSecondary
                )
                Text(
                    text = "Chờ đối soát: ${formatVnd(fin.summary.totalRemainingPayableVnd)}",
                    fontSize = 12.sp,
                    color = RestColors.Muted
                )
            }
            if (today.legacyUnallocatedOrdersCount > 0) {
                Text(
                    text = "Ghi chú: Có ${today.legacyUnallocatedOrdersCount} đơn cũ chưa có snapshot hoa hồng (${formatVnd(today.legacyUnallocatedSubtotalVnd)}).",
                    fontSize = 11.sp,
                    color = RestColors.Amber
                )
            }
        }
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(RestColors.SurfaceSubtle)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label, fontSize = 12.sp, color = RestColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private data class OperationalAlertItem(
    val title: String,
    val detail: String,
    val actionLabel: String?,
    val isCritical: Boolean,
    val onAction: () -> Unit
)

@Composable
private fun OperationalAlertRow(item: OperationalAlertItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (item.isCritical) Icons.Default.ErrorOutline else Icons.Default.Info,
            contentDescription = null,
            tint = if (item.isCritical) RestColors.Red else RestColors.Amber,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Ink)
            Text(item.detail, fontSize = 12.sp, color = RestColors.Muted)
        }
        if (!item.actionLabel.isNullOrBlank()) {
            TextButton(onClick = item.onAction) {
                Text(item.actionLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
            }
        }
    }
}

@Composable
private fun CompactTopDishRow(dish: TopDish) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "#${dish.rank}",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = if (dish.rank == 1) RestColors.Blue else RestColors.Muted,
            modifier = Modifier.width(24.dp)
        )
        if (dish.imageUrl.isNotBlank()) {
            AsyncImage(
                model = dish.imageUrl,
                contentDescription = dish.dishName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(RestColors.SurfaceSubtle),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Restaurant, contentDescription = null, tint = RestColors.Muted, modifier = Modifier.size(18.dp))
            }
        }
        Text(
            text = dish.dishName,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = RestColors.Ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${dish.ordersCount} phần",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = RestColors.InkSecondary
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PauseStoreBottomSheet(
    store: RestaurantDetail,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onSelectPreset: (preset: String, reason: String) -> Unit
) {
    var reason by remember { mutableStateOf(store.closureReason.orEmpty()) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = RestColors.Surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Trạng thái nhận đơn", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
            Text(
                text = "Tạm ngừng chỉ chặn đơn giao ngay mới. Các đơn đã nhận vẫn tiếp tục chế biến và bàn giao bình thường.",
                fontSize = 13.sp,
                color = RestColors.Muted
            )

            if (!store.isAcceptingImmediate && store.operationalStatus != "ADMIN_LOCKED") {
                Button(
                    onClick = { onSelectPreset("resume", "") },
                    enabled = !isSubmitting,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Green)
                ) {
                    Text(
                        text = if (isSubmitting) "Đang mở lại..." else "Mở lại nhận đơn ngay",
                        fontWeight = FontWeight.Bold
                    )
                }
                HorizontalDivider(color = RestColors.Divider)
            }

            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it.take(150) },
                label = { Text("Lý do tạm ngừng (không bắt buộc)") },
                placeholder = { Text("VD: Bếp đang quá tải, hết nguyên liệu...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            val presets = listOf(
                "15m" to "Tạm ngừng 15 phút",
                "30m" to "Tạm ngừng 30 phút",
                "60m" to "Tạm ngừng 60 phút",
                "end_of_day" to "Tạm ngừng đến hết hôm nay"
            )
            presets.forEach { (key, label) ->
                OutlinedButton(
                    onClick = { onSelectPreset(key, reason) },
                    enabled = !isSubmitting && store.operationalStatus != "ADMIN_LOCKED",
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, RestColors.Border)
                ) {
                    Text(label, color = RestColors.Ink, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
