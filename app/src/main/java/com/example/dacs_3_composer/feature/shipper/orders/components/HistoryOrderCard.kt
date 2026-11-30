package com.example.dacs_3_composer.feature.shipper.orders.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.feature.shipper.common.ShipperColors
import com.example.dacs_3_composer.feature.shipper.common.formatShipperVnd
import java.util.Locale

@Composable
fun HistoryOrderCard(
    order: Order,
    onCardClick: () -> Unit
) {
    val isCancelled = order.status == "CANCELLED"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable { onCardClick() },
        shape = RoundedCornerShape(16.dp),
        color = ShipperColors.Surface,
        border = BorderStroke(1.dp, ShipperColors.Border),
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "#${order.code.ifBlank { "ORD-${order.id.takeLast(4).uppercase(Locale.getDefault())}" }}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = ShipperColors.Secondary
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val isPrepaid = order.isPrepaidTransfer()
                    val methodLabel = if (isPrepaid) "ĐÃ CK" else "COD"
                    val methodColor = if (isPrepaid) ShipperColors.OnlineGreen else ShipperColors.CodAmber
                    val methodBg = if (isPrepaid) ShipperColors.OnlineGreenBg else ShipperColors.CodAmberBg

                    Surface(color = methodBg, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = methodLabel,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = methodColor
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isCancelled) ShipperColors.DangerRedBg else ShipperColors.OnlineGreenBg)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (isCancelled) "Đã hủy" else "Hoàn tất",
                            color = if (isCancelled) ShipperColors.DangerRed else ShipperColors.OnlineGreen,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = order.restaurantName.ifBlank { "Nhà hàng" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = ShipperColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isCancelled) "0đ" else "+${formatShipperVnd(order.effectiveDriverEarning())}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (isCancelled) ShipperColors.Muted else ShipperColors.Primary
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.LocationOn,
                    contentDescription = null,
                    tint = ShipperColors.Muted,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = order.customerAddress.ifBlank { "Chưa rõ địa chỉ khách" },
                    fontSize = 12.sp,
                    color = ShipperColors.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (order.time.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = ShipperColors.Muted,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = order.time,
                        fontSize = 11.sp,
                        color = ShipperColors.Secondary
                    )
                }
            }
        }
    }
}
