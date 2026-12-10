package com.example.dacs_3_composer.feature.customer.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

object CustomerColors {
    val Background = Color(0xFFF6F8FB)
    val Surface = Color(0xFFFFFFFF)
    val Primary = Color(0xFF2159BC)
    val PrimarySoft = Color(0xFFEAF1FD)
    val Ink = Color(0xFF191C1D)
    val SecondaryText = Color(0xFF5F6672)
    val MutedText = Color(0xFF7B8391)
    val Border = Color(0xFFE3E8F0)
    val Divider = Color(0xFFF0F3F7)
    val Success = Color(0xFF16794C)
    val SuccessBg = Color(0xFFE7F6EE)
    val Warning = Color(0xFFB45309)
    val WarningBg = Color(0xFFFFF4E5)
    val Danger = Color(0xFFC5221F)
    val DangerBg = Color(0xFFFDECEB)
}

fun formatCustomerVnd(amount: Double): String {
    val rounded = amount.roundToLong()
    val nf = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"))
    return "${nf.format(rounded)}đ"
}

fun formatCustomerVnd(amount: Long): String {
    val nf = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"))
    return "${nf.format(amount)}đ"
}

data class StatusPresentation(
    val label: String,
    val textColor: Color,
    val bgColor: Color,
    val icon: ImageVector
)

fun resolveStoreOperationalPresentation(store: RestaurantDetail): StatusPresentation {
    val op = store.operationalStatus.trim().uppercase(Locale.ROOT)
    val isAccepting = store.isAcceptingImmediate && store.isOpen
    return when {
        op == "OPEN" && isAccepting -> StatusPresentation(
            label = store.operationalStatusLabel.ifBlank { "Đang nhận đơn" },
            textColor = CustomerColors.Success,
            bgColor = CustomerColors.SuccessBg,
            icon = Icons.Default.CheckCircle
        )
        op == "PAUSED" -> StatusPresentation(
            label = store.operationalStatusLabel.ifBlank { "Tạm nghỉ" },
            textColor = CustomerColors.Warning,
            bgColor = CustomerColors.WarningBg,
            icon = Icons.Default.PauseCircle
        )
        op == "OUTSIDE_HOURS" -> StatusPresentation(
            label = store.operationalStatusLabel.ifBlank { "Ngoài giờ bán" },
            textColor = CustomerColors.Warning,
            bgColor = CustomerColors.WarningBg,
            icon = Icons.Default.Schedule
        )
        !store.isOpen || op == "CLOSED" -> StatusPresentation(
            label = store.operationalStatusLabel.ifBlank { "Đang đóng cửa" },
            textColor = CustomerColors.Danger,
            bgColor = CustomerColors.DangerBg,
            icon = Icons.Default.Storefront
        )
        else -> StatusPresentation(
            label = store.operationalStatusLabel.ifBlank { "Đang nhận đơn" },
            textColor = CustomerColors.Success,
            bgColor = CustomerColors.SuccessBg,
            icon = Icons.Default.CheckCircle
        )
    }
}

fun mapComplaintStatusVi(rawStatus: String): Triple<String, Color, Color> {
    return when (rawStatus.trim().uppercase(Locale.ROOT)) {
        "OPEN", "NEW", "SUBMITTED" -> Triple("Đã tiếp nhận", CustomerColors.Primary, CustomerColors.PrimarySoft)
        "IN_REVIEW", "IN_PROGRESS", "INVESTIGATING", "REOPENED" -> Triple("Đang xử lý", CustomerColors.Warning, CustomerColors.WarningBg)
        "RESOLVED", "CLOSED" -> Triple("Đã giải quyết", CustomerColors.Success, CustomerColors.SuccessBg)
        "REJECTED" -> Triple("Từ chối", CustomerColors.Danger, CustomerColors.DangerBg)
        else -> Triple("Đang cập nhật", CustomerColors.SecondaryText, CustomerColors.Divider)
    }
}

/**
 * Strictly maps backend refund status to natural Vietnamese.
 * Never shows "Đã hoàn" on newly created or pending review refund requests!
 */
fun mapRefundStatusVi(rawStatus: String): Triple<String, Color, Color> {
    return when (rawStatus.trim().uppercase(Locale.ROOT)) {
        "PENDING_REVIEW", "REQUESTED", "OPEN" -> Triple("Đã tiếp nhận", CustomerColors.Primary, CustomerColors.PrimarySoft)
        "PROCESSING", "IN_PROGRESS" -> Triple("Đang xử lý", CustomerColors.Warning, CustomerColors.WarningBg)
        "APPROVED" -> Triple("Đã chấp thuận", CustomerColors.Primary, CustomerColors.PrimarySoft)
        "COMPLETED", "REFUNDED", "SUCCESS" -> Triple("Đã hoàn tiền", CustomerColors.Success, CustomerColors.SuccessBg)
        "REJECTED", "FAILED", "CANCELLED" -> Triple("Từ chối", CustomerColors.Danger, CustomerColors.DangerBg)
        else -> Triple("Đang kiểm tra", CustomerColors.SecondaryText, CustomerColors.Divider)
    }
}

fun mapOrderStatusShortVi(rawStatus: String): Triple<String, Color, Color> {
    return when (rawStatus.trim().uppercase(Locale.ROOT)) {
        "PENDING_PAYMENT" -> Triple("Chờ thanh toán", CustomerColors.Warning, CustomerColors.WarningBg)
        "PENDING" -> Triple("Chờ quán xác nhận", CustomerColors.Warning, CustomerColors.WarningBg)
        "PROCESSING" -> Triple("Quán đang chuẩn bị", CustomerColors.Primary, CustomerColors.PrimarySoft)
        "ACCEPTED" -> Triple("Đã xong, chờ lấy món", CustomerColors.Primary, CustomerColors.PrimarySoft)
        "SHIPPING" -> Triple("Đang giao đến bạn", CustomerColors.Success, CustomerColors.SuccessBg)
        "COMPLETED" -> Triple("Hoàn tất", CustomerColors.Success, CustomerColors.SuccessBg)
        "CANCELLED" -> Triple("Đã hủy", CustomerColors.Danger, CustomerColors.DangerBg)
        else -> Triple("Đang xử lý", CustomerColors.SecondaryText, CustomerColors.Divider)
    }
}

@Composable
fun CustomerStatusBadge(
    label: String,
    textColor: Color,
    bgColor: Color,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = bgColor,
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = label,
                color = textColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CustomerOperationalStatusBadge(
    store: RestaurantDetail,
    modifier: Modifier = Modifier
) {
    val p = resolveStoreOperationalPresentation(store)
    CustomerStatusBadge(
        label = p.label,
        textColor = p.textColor,
        bgColor = p.bgColor,
        icon = p.icon,
        modifier = modifier
    )
}

/**
 * Calm, compact AI entry for Customer ONLY — replaces the continuously glowing/pulsing FoodHubAiFab.
 */
@Composable
fun CustomerCompactAiEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        color = CustomerColors.PrimarySoft,
        border = BorderStroke(1.dp, CustomerColors.Primary.copy(alpha = 0.25f)),
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = "Nhờ chọn món",
                tint = CustomerColors.Primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Nhờ chọn món",
                color = CustomerColors.Primary,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/**
 * Pure policy object verifying delivery address compatibility with active cart store
 * (max delivery radius 25 km when coordinates are known) and address source precedence.
 */
object CustomerDeliveryAddressPolicy {
    const val MAX_DELIVERY_DISTANCE_KM = 25.0

    fun checkCartCompatibility(
        storeLat: Double?,
        storeLng: Double?,
        newAddressLat: Double?,
        newAddressLng: Double?
    ): Pair<Boolean, Double?> {
        val dist = DeliveryEstimate.distanceKm(storeLat, storeLng, newAddressLat, newAddressLng)
            ?: return true to null
        return (dist <= MAX_DELIVERY_DISTANCE_KM) to dist
    }

    /**
     * Never silently overwrite a user-selected session address with a background GPS update.
     */
    fun shouldAcceptGpsUpdate(currentSource: DeliveryAddressSource?): Boolean {
        return currentSource == null || currentSource == DeliveryAddressSource.GPS_ONCE
    }
}

enum class DeliveryAddressSource {
    ACCOUNT_DEFAULT,
    SAVED_ADDRESS,
    TEMPORARY_MAP,
    GPS_ONCE
}
