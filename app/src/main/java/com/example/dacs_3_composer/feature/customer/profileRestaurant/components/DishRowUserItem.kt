package com.example.dacs_3_composer.feature.customer.profileRestaurant.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import java.util.Locale

@Composable
fun DishRowUserItem(
    dish: DishItem,
    onDishClick: () -> Unit = {},
    onAddToCartClick: () -> Unit
) {
    val isAvailable = dish.isAvailable
    Surface(
        onClick = onDishClick,
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .alpha(if (isAvailable) 1f else 0.6f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = dish.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = CustomerColors.Ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (dish.description.isNotBlank()) {
                    Text(
                        text = dish.description,
                        fontSize = 12.sp,
                        color = CustomerColors.SecondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = formatCustomerVnd(dish.price),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = CustomerColors.Primary
                    )
                    if (dish.ratingCount > 0 && dish.ratingAvg > 0.0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = Color(0xFFFFB200),
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = " ${String.format(Locale.US, "%.1f", dish.ratingAvg)} (${dish.ratingCount})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CustomerColors.SecondaryText
                            )
                        }
                    }
                }
                if (!isAvailable) {
                    CustomerStatusBadge(
                        label = "Tạm hết món",
                        textColor = CustomerColors.Danger,
                        bgColor = CustomerColors.DangerBg
                    )
                } else if (dish.hasRequiredOptions) {
                    CustomerStatusBadge(
                        label = "Cần chọn tùy chọn",
                        textColor = CustomerColors.Primary,
                        bgColor = CustomerColors.PrimarySoft,
                        icon = Icons.Default.Tune
                    )
                }
            }

            Box(
                modifier = Modifier.size(84.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                if (dish.imageUrl.isEmpty()) {
                    Image(
                        painter = painterResource(id = R.drawable.pizza_banner),
                        contentDescription = dish.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    AsyncImage(
                        model = dish.imageUrl,
                        contentDescription = dish.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop
                    )
                }

                if (isAvailable) {
                    Box(
                        modifier = Modifier
                            .padding(4.dp)
                            .size(34.dp)
                            .background(CustomerColors.Primary, shape = CircleShape)
                            .clickable {
                                // Never bypass required option groups!
                                if (dish.hasRequiredOptions) onDishClick() else onAddToCartClick()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (dish.hasRequiredOptions) Icons.Default.Tune else Icons.Default.Add,
                            contentDescription = if (dish.hasRequiredOptions) "Chọn tùy chọn món" else "Thêm món vào giỏ",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
