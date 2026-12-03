package com.example.dacs_3_composer.feature.shipper.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.util.Locale

/**
 * FoodHub Shipper Operational Cockpit Design Tokens (UI/UX Pro Max — Swiss Density 8/10).
 * Keeps FoodHub white/blue identity with WCAG AA contrast (>= 4.5:1) and clear delivery semantics.
 */
object ShipperColors {
    val Primary = Color(0xFF2159BC)
    val PrimaryDark = Color(0xFF163D85)
    val PrimarySoft = Color(0xFFEAF1FF)
    val Background = Color(0xFFF4F7FB)
    val Surface = Color(0xFFFFFFFF)
    val Border = Color(0xFFDCE5F2)
    val Ink = Color(0xFF111827)
    val Secondary = Color(0xFF475569)
    val Muted = Color(0xFF64748B)

    val OnlineGreen = Color(0xFF15803D)
    val OnlineGreenBg = Color(0xFFDCFCE7)
    val OnlineDotBright = Color(0xFF4ADE80)

    val OfflineSlate = Color(0xFF475569)
    val OfflineBg = Color(0xFFE2E8F0)

    val CodAmber = Color(0xFFB45309)
    val CodAmberBg = Color(0xFFFEF3C7)

    val DangerRed = Color(0xFFDC2626)
    val DangerRedBg = Color(0xFFFEE2E2)
}

private val viLocale: Locale = Locale.forLanguageTag("vi-VN")

fun formatShipperVnd(amount: Double): String {
    val formatter = NumberFormat.getNumberInstance(viLocale).apply { maximumFractionDigits = 0 }
    return "${formatter.format(amount.toLong())}đ"
}

@Composable
fun ShipperStatusPill(
    label: String,
    containerColor: Color,
    contentColor: Color,
    dotColor: Color = contentColor,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
fun ShipperPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = ShipperColors.Surface,
        border = BorderStroke(1.dp, ShipperColors.Border),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}
