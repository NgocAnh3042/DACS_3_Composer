package com.example.dacs_3_composer.feature.admin.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.util.Locale

val AdminBlue = Color(0xFF2159BC)
val AdminBlueDark = Color(0xFF163D85)
val AdminBlueSoft = Color(0xFFEAF1FF)
val AdminInk = Color(0xFF111827)
val AdminSecondary = Color(0xFF334155)
val AdminMuted = Color(0xFF526075)
val AdminBackground = Color(0xFFF4F7FB)
val AdminBorder = Color(0xFFDCE5F2)
val AdminGreen = Color(0xFF15803D)
val AdminGreenSoft = Color(0xFFDCFCE7)
val AdminAmber = Color(0xFFB45309)
val AdminAmberSoft = Color(0xFFFEF3C7)
val AdminRed = Color(0xFFDC2626)
val AdminRedSoft = Color(0xFFFEE2E2)

val AdminLocale: Locale = Locale.forLanguageTag("vi-VN")
val AdminShortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", AdminLocale)
val AdminFullDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, dd/MM/yyyy", AdminLocale)

fun adminMoney(value: Double): String =
    NumberFormat.getNumberInstance(AdminLocale).apply { maximumFractionDigits = 0 }.format(value) + " đ"

fun adminCompactMoney(value: Double): String = when {
    value >= 1_000_000_000 -> String.format(AdminLocale, "%.1f tỷ", value / 1_000_000_000)
    value >= 1_000_000 -> String.format(AdminLocale, "%.1f tr", value / 1_000_000)
    value >= 1_000 -> String.format(AdminLocale, "%.0fk", value / 1_000)
    else -> value.toInt().toString()
}

@Composable
fun AdminTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = AdminBlue, onPrimary = Color.White,
            primaryContainer = AdminBlueSoft, onPrimaryContainer = AdminBlue,
            secondary = AdminBlue, onSecondary = Color.White,
            secondaryContainer = AdminBlueSoft, onSecondaryContainer = AdminBlue,
            background = AdminBackground, onBackground = AdminInk,
            surface = Color.White, onSurface = AdminInk,
            surfaceVariant = Color(0xFFF0F4FA), onSurfaceVariant = AdminMuted,
            outline = Color(0xFFBBC8DA), outlineVariant = AdminBorder
        ),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content
    )
}

@Composable
fun AdminTopHeader(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(AdminBlue, AdminBlueDark)
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun AdminHeaderIconButton(
    onClick: () -> Unit,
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
fun AdminPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        border = BorderStroke(1.dp, AdminBorder),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun AdminMetric(label: String, value: String, detail: String, modifier: Modifier = Modifier) {
    AdminPanel(modifier) {
        Text(label, color = AdminMuted, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        Text(value, fontWeight = FontWeight.ExtraBold, fontSize = 21.sp, color = AdminInk)
        Text(detail, style = MaterialTheme.typography.labelSmall, color = AdminSecondary)
    }
}

@Composable
fun AdminEmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    AdminPanel(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(AdminBlueSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = AdminBlue, modifier = Modifier.size(24.dp))
            }
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AdminInk, textAlign = TextAlign.Center)
            Text(subtitle, fontSize = 13.sp, color = AdminMuted, textAlign = TextAlign.Center)
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                OutlinedButton(
                    onClick = onActionClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AdminBlue),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(actionLabel, color = AdminBlue, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
