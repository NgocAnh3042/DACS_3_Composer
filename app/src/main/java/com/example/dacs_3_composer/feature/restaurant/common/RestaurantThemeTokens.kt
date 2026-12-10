package com.example.dacs_3_composer.feature.restaurant.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

object RestColors {
    val Bg = Color(0xFFF4F7FB)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceSubtle = Color(0xFFF1F5FA)
    val Border = Color(0xFFDCE5F2)
    val Divider = Color(0xFFE8EEF7)

    val Blue = Color(0xFF2159BC)
    val BlueDark = Color(0xFF163D85)
    val BlueSoft = Color(0xFFEAF1FF)
    val Green = Color(0xFF15803D)
    val GreenSoft = Color(0xFFDCFCE7)
    val OnlineDot = Color(0xFF4ADE80)
    val Amber = Color(0xFFB45309)
    val AmberSoft = Color(0xFFFEF3C7)
    val Red = Color(0xFFDC2626)
    val RedSoft = Color(0xFFFEE2E2)

    val Ink = Color(0xFF111827)
    val InkSecondary = Color(0xFF334155)
    val Muted = Color(0xFF526075)
}

val VN_ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
private val VN_NUMBER_FORMAT: NumberFormat = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"))
private val SQL_DT_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
private val DISPLAY_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DISPLAY_DATE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm dd/MM")

fun formatVnd(amountVnd: Long): String {
    val prefix = if (amountVnd < 0L) "-" else ""
    val formatted = synchronized(VN_NUMBER_FORMAT) { VN_NUMBER_FORMAT.format(abs(amountVnd)) }
    return "$prefix${formatted}đ"
}

fun formatVnd(amount: Double): String = formatVnd(amount.roundToLong())

fun parseServerTimestampEpochSec(raw: String?): Long? {
    val clean = raw?.trim().orEmpty()
    if (clean.isBlank()) return null
    return runCatching {
        LocalDateTime.parse(clean.take(19).replace('T', ' '), SQL_DT_FMT)
            .atZone(VN_ZONE)
            .toEpochSecond()
    }.getOrElse {
        runCatching { Instant.parse(clean).epochSecond }.getOrNull()
    }
}

fun formatTimeShortVn(raw: String?): String {
    val sec = parseServerTimestampEpochSec(raw) ?: return raw?.take(16).orEmpty()
    return Instant.ofEpochSecond(sec).atZone(VN_ZONE).format(DISPLAY_TIME_FMT)
}

fun formatDateTimeShortVn(raw: String?): String {
    val sec = parseServerTimestampEpochSec(raw) ?: return raw?.take(16).orEmpty()
    return Instant.ofEpochSecond(sec).atZone(VN_ZONE).format(DISPLAY_DATE_TIME_FMT)
}

fun minutesSince(raw: String?, nowEpochSec: Long = Instant.now().epochSecond): Long? {
    val sec = parseServerTimestampEpochSec(raw) ?: return null
    return ((nowEpochSec - sec) / 60L).coerceAtLeast(0L)
}

fun minutesUntil(raw: String?, nowEpochSec: Long = Instant.now().epochSecond): Long? {
    val sec = parseServerTimestampEpochSec(raw) ?: return null
    return (sec - nowEpochSec) / 60L
}

enum class RestaurantOrderGroup(val label: String) {
    NEW("Đơn mới"),
    PREPARING("Đang làm"),
    HANDOVER("Chờ bàn giao"),
    HISTORY("Lịch sử")
}

data class RestaurantOrderCounts(
    val newCount: Int = 0,
    val preparingCount: Int = 0,
    val handoverCount: Int = 0,
    val historyCount: Int = 0
)

enum class UrgentOrderKind {
    NEW_WAITING,
    SCHEDULED_DUE_SOON,
    PREP_OVERDUE
}

data class UrgentOrderAlert(
    val order: Order,
    val kind: UrgentOrderKind,
    val targetGroup: RestaurantOrderGroup,
    val badgeText: String,
    val detailText: String,
    val isCritical: Boolean
)

/**
 * Pure display grouping for Restaurant Orders tab.
 * NEVER redefines backend order statuses (`PENDING_PAYMENT` is excluded from kitchen intake).
 */
fun classifyRestaurantOrderGroup(order: Order): RestaurantOrderGroup? = when (order.status.uppercase()) {
    OrderStatus.PENDING_PAYMENT.name -> null
    OrderStatus.PENDING.name -> RestaurantOrderGroup.NEW
    OrderStatus.PROCESSING.name -> RestaurantOrderGroup.PREPARING
    OrderStatus.ACCEPTED.name, OrderStatus.SHIPPING.name -> RestaurantOrderGroup.HANDOVER
    OrderStatus.COMPLETED.name, OrderStatus.CANCELLED.name -> RestaurantOrderGroup.HISTORY
    else -> null
}

fun computeRestaurantOrderCounts(orders: List<Order>): RestaurantOrderCounts {
    var newC = 0
    var prepC = 0
    var handC = 0
    var histC = 0
    orders.forEach { order ->
        when (classifyRestaurantOrderGroup(order)) {
            RestaurantOrderGroup.NEW -> newC++
            RestaurantOrderGroup.PREPARING -> prepC++
            RestaurantOrderGroup.HANDOVER -> handC++
            RestaurantOrderGroup.HISTORY -> histC++
            null -> Unit
        }
    }
    return RestaurantOrderCounts(newC, prepC, handC, histC)
}

/**
 * Builds real actionable urgent-order items for Overview.
 * Returns empty list when there are no matching orders (NEVER creates fake alerts).
 */
fun findUrgentRestaurantOrders(
    orders: List<Order>,
    nowEpochSec: Long = Instant.now().epochSecond
): List<UrgentOrderAlert> {
    val alerts = mutableListOf<UrgentOrderAlert>()
    val seenIds = mutableSetOf<String>()

    // 1. Đơn đang làm quá thời gian chuẩn bị dự kiến
    orders.filter { it.status == OrderStatus.PROCESSING.name }
        .mapNotNull { ord ->
            val rem = minutesUntil(ord.estimatedReadyAt, nowEpochSec)
            if (rem != null && rem <= 5L) ord to rem else null
        }
        .sortedBy { it.second }
        .take(2)
        .forEach { (ord, rem) ->
            if (seenIds.add(ord.id)) {
                val overdue = rem < 0L
                alerts += UrgentOrderAlert(
                    order = ord,
                    kind = UrgentOrderKind.PREP_OVERDUE,
                    targetGroup = RestaurantOrderGroup.PREPARING,
                    badgeText = if (overdue) "Quá hạn ${abs(rem)} phút" else "Còn ${rem} phút",
                    detailText = "Dự kiến xong lúc ${formatTimeShortVn(ord.estimatedReadyAt)} · ${ord.items.sumOf { it.quantity }} món",
                    isCritical = overdue
                )
            }
        }

    // 2. Đơn hẹn giờ sắp đến giờ chuẩn bị/giao (trong vòng 60 phút tới)
    orders.filter {
        it.status in setOf(OrderStatus.PENDING.name, OrderStatus.PROCESSING.name) &&
            !it.scheduledFor.isNullOrBlank()
    }.mapNotNull { ord ->
        val minsToSched = minutesUntil(ord.scheduledFor, nowEpochSec)
        if (minsToSched != null && minsToSched in -15L..60L) ord to minsToSched else null
    }.sortedBy { it.second }
        .take(2)
        .forEach { (ord, minsToSched) ->
            if (seenIds.add(ord.id)) {
                val grp = classifyRestaurantOrderGroup(ord) ?: RestaurantOrderGroup.NEW
                alerts += UrgentOrderAlert(
                    order = ord,
                    kind = UrgentOrderKind.SCHEDULED_DUE_SOON,
                    targetGroup = grp,
                    badgeText = if (minsToSched <= 0) "Đến giờ hẹn" else "Hẹn sau ${minsToSched}p",
                    detailText = "Hẹn giao ${formatDateTimeShortVn(ord.scheduledFor)} · ${ord.customerName.ifBlank { "Khách hàng" }}",
                    isCritical = minsToSched <= 20L
                )
            }
        }

    // 3. Đơn mới chờ lâu nhất
    orders.filter { it.status == OrderStatus.PENDING.name }
        .sortedBy { parseServerTimestampEpochSec(it.time) ?: Long.MAX_VALUE }
        .take(2)
        .forEach { ord ->
            if (seenIds.add(ord.id)) {
                val waited = minutesSince(ord.time, nowEpochSec)
                val waitTxt = when {
                    waited == null -> "Chờ xác nhận"
                    waited == 0L -> "Vừa đặt"
                    else -> "Chờ ${waited} phút"
                }
                alerts += UrgentOrderAlert(
                    order = ord,
                    kind = UrgentOrderKind.NEW_WAITING,
                    targetGroup = RestaurantOrderGroup.NEW,
                    badgeText = waitTxt,
                    detailText = "${ord.items.sumOf { it.quantity }} món · ${formatVnd(ord.totalDishPrice.takeIf { it > 0 } ?: ord.totalPrice)}",
                    isCritical = (waited ?: 0L) >= 5L
                )
            }
        }

    return alerts
}

@Composable
fun RestCard(
    modifier: Modifier = Modifier,
    containerColor: Color = RestColors.Surface,
    borderColor: Color = RestColors.Border,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

/**
 * Unified FoodHub Royal Blue operational header across all 5 Restaurant merchant tabs.
 * Enforces status-bar safe area and >=48dp touch targets (UI/UX Pro Max).
 */
@Composable
fun RestTopHeader(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(RestColors.Blue, RestColors.BlueDark)
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun RestHeaderIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(Color.White.copy(alpha = 0.16f))
    ) {
        content()
    }
}

@Composable
fun RestEmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    RestCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(RestColors.BlueSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = RestColors.Blue, modifier = Modifier.size(24.dp))
            }
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = RestColors.Ink,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = RestColors.Muted,
                textAlign = TextAlign.Center
            )
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Spacer(Modifier.height(2.dp))
                OutlinedButton(
                    onClick = onActionClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, RestColors.Blue),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(actionLabel, color = RestColors.Blue, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun RestStatusPill(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(14.dp))
            Text(
                text = text,
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun RestSectionHeader(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = RestColors.Ink,
            modifier = Modifier.weight(1f)
        )
        if (!actionLabel.isNullOrBlank() && onActionClick != null) {
            TextButton(
                onClick = onActionClick,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = RestColors.Blue
                )
            }
        }
    }
}

@Composable
fun RestSyncWarningBanner(
    message: String,
    lastSyncedAt: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = RestColors.AmberSoft,
        border = BorderStroke(1.dp, RestColors.Amber.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Default.CloudOff, contentDescription = null, tint = RestColors.Amber, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = message,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = RestColors.Ink
                )
                if (lastSyncedAt.isNotBlank()) {
                    Text(
                        text = "Đang hiển thị dữ liệu lúc $lastSyncedAt",
                        fontSize = 11.sp,
                        color = RestColors.Muted
                    )
                }
            }
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = null, tint = RestColors.Blue, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Thử lại", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
            }
        }
    }
}
