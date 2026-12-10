package com.example.dacs_3_composer.feature.customer.home.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.image.cloudinaryThumbnail
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerOperationalStatusBadge
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import java.util.Locale

@Composable
fun RestaurantItem(
    restaurant: RestaurantDetail,
    modifier: Modifier = Modifier,
    isFavorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null
) {
    val ratingText = when {
        restaurant.ratingCount > 0 && restaurant.rating > 0.0 ->
            "${String.format(Locale.US, "%.1f", restaurant.rating)} (${restaurant.ratingCount})"
        restaurant.rating > 0.0 ->
            String.format(Locale.US, "%.1f", restaurant.rating)
        else -> "Chưa có đánh giá"
    }
    val timeText = restaurant.deliveryTime.let { raw ->
        val cleaned = raw.trim()
        when {
            cleaned.isBlank() -> "${restaurant.avgPrepMinutes.coerceAtLeast(15)} phút"
            cleaned.contains("phút") || cleaned.contains("min") -> cleaned
            else -> "$cleaned phút"
        }
    }
    val distanceText = restaurant.distance.ifBlank { "" }
    val feeText = DeliveryEstimate.formatFee(restaurant.shippingFee)
    val imageWidthPx = with(LocalDensity.current) { 360.dp.roundToPx() }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color.White,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
            ) {
                AsyncImage(
                    model = cloudinaryThumbnail(restaurant.coverImage, imageWidthPx),
                    contentDescription = restaurant.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)),
                    contentScale = ContentScale.Crop
                )

                // Real operational status badge (icon + text, never color alone)
                CustomerOperationalStatusBadge(
                    store = restaurant,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                )

                if (isFavorite != null && onToggleFavorite != null) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(38.dp)
                            .background(Color.White.copy(alpha = 0.92f), CircleShape)
                    ) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = if (isFavorite) "Bỏ lưu quán" else "Lưu quán",
                            tint = if (isFavorite) Color(0xFFE53935) else CustomerColors.SecondaryText,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = restaurant.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = CustomerColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (restaurant.description.isNotBlank()) {
                    Text(
                        text = restaurant.description,
                        fontSize = 13.sp,
                        color = CustomerColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Row 1: Rating + estimated shipping fee
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = Color(0xFFFFB200),
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = ratingText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CustomerColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (restaurant.distanceKm != null) {
                        Surface(
                            color = CustomerColors.PrimarySoft,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Giao ước tính $feeText",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CustomerColors.Primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                // Row 2: ETA and distance (only shown if known)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Schedule, contentDescription = null, tint = CustomerColors.MutedText, modifier = Modifier.size(14.dp))
                        Text(
                            text = timeText,
                            fontSize = 12.sp,
                            color = CustomerColors.SecondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (distanceText.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, tint = CustomerColors.MutedText, modifier = Modifier.size(14.dp))
                            Text(
                                text = distanceText,
                                fontSize = 12.sp,
                                color = CustomerColors.SecondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
