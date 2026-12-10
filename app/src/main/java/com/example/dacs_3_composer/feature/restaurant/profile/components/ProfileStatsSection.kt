package com.example.dacs_3_composer.feature.restaurant.profile.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Wallet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

import java.util.Locale

@Composable
fun ProfileStatsSection(
    ratingAvg: Double = 0.0,
    ratingCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val ratingText = if (ratingCount > 0 && ratingAvg > 0.0) {
        "${String.format(Locale.US, "%.1f", ratingAvg)} ★ ($ratingCount)"
    } else if (ratingAvg > 0.0) {
        "${String.format(Locale.US, "%.1f", ratingAvg)}/5.0"
    } else {
        "Chưa có"
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        RestauranStatCard(
            icon = Icons.Default.Wallet,
            iconColor = Color(0xFF2159BC),
            title = "Trạng thái quán",
            value = "Đang mở",
            modifier = Modifier.weight(1f)
        )
        RestauranStatCard(
            icon = Icons.Default.Star,
            iconColor = Color(0xFFE28743),
            title = "Đánh giá quán",
            value = ratingText,
            modifier = Modifier.weight(1f)
        )
    }
}

@Preview(showBackground = true)
@Composable
fun ProfileStatsSectionPreview() {
    ProfileStatsSection()
}