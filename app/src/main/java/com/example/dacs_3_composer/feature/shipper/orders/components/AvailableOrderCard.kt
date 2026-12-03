package com.example.dacs_3_composer.feature.shipper.orders.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Order
import java.text.NumberFormat
import java.util.Locale

private val CardBlue = Color(0xFF2159BC)
private val CardGreen = Color(0xFF15803D)
private val CardAmber = Color(0xFFC2410C)
private val CardInk = Color(0xFF172333)
private val CardMuted = Color(0xFF64748B)

@Composable
fun AvailableOrderCard(
    order: Order,
    onCardClick: () -> Unit = {},
    onUpdateClick: () -> Unit,
    isAccepting: Boolean = false,
    canAccept: Boolean = true
) {
    val nf = remember { NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")) }
    val driverEarning = order.effectiveDriverEarning()
    val distanceKm = order.effectiveDistanceKm()
    val estMins = order.effectiveEstimatedMinutes()
    val isPrepaid = order.isPrepaidTransfer()
    val codAmount = order.codCollectAmount()

    val paymentBadgeText = if (isPrepaid) "Đã chuyển khoản" else "Thu hộ COD"
    val paymentBadgeColor = if (isPrepaid) CardGreen else CardAmber
    val paymentBadgeBg = if (isPrepaid) Color(0xFFDCFCE7) else Color(0xFFFFEDD5)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clickable { onCardClick() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, Color(0xFFE8EEF7))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Hàng 1: Mã đơn + Hẹn giờ (nếu có) + Badge COD / Chuyển khoản
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "#${order.code.ifBlank { order.id.takeLast(6).uppercase(Locale.getDefault()) }}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = CardBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!order.scheduledFor.isNullOrBlank()) {
                        Surface(
                            color = Color(0xFFFFF3E0),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "Hẹn ${order.scheduledFor!!.takeLast(8).take(5)}",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFE65100),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        color = paymentBadgeBg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = paymentBadgeText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = paymentBadgeColor,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Hàng 2: Khối chỉ số quyết định nhận đơn (Tiền shipper nhận • Số km • Tiền thu hộ COD / Đã CK)
            Surface(
                color = Color(0xFFF5F8FD),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetricCol(
                        label = "Bạn nhận",
                        value = "+${nf.format(driverEarning.toLong())}đ",
                        valueColor = CardBlue,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCol(
                        label = "Quãng đường",
                        value = if (distanceKm != null) {
                            "${String.format(Locale.US, "%.1f", distanceKm)} km"
                        } else {
                            "Đang tính"
                        },
                        subValue = estMins?.let { "~$it phút" },
                        valueColor = CardInk,
                        modifier = Modifier.weight(1f)
                    )
                    MetricCol(
                        label = if (isPrepaid) "Thanh toán" else "Thu hộ COD",
                        value = if (isPrepaid) "0đ (Đã CK)" else "${nf.format(codAmount.toLong())}đ",
                        valueColor = if (isPrepaid) CardGreen else CardAmber,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Hàng 3: Điểm số ① (Quán lấy hàng) -> Điểm số ② (Khách nhận hàng)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RouteStopRow(
                    badgeNumber = "1",
                    badgeColor = CardBlue,
                    title = order.restaurantName.ifBlank { "Nhà hàng" },
                    subtitle = order.restaurantAddress.ifBlank { "Điểm lấy hàng (Quán)" }
                )
                RouteStopRow(
                    badgeNumber = "2",
                    badgeColor = Color(0xFFDC2626),
                    title = order.customerAddress.ifBlank { "Chưa cập nhật địa chỉ giao" },
                    subtitle = if (order.customerName.isNotBlank()) "Khách: ${order.customerName}" else "Điểm giao hàng (Khách)"
                )
            }

            HorizontalDivider(color = Color(0xFFF1F5F9))

            // Hàng 4: Nút xem bản đồ vị trí ①→② & Nút nhận đơn tức thì
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onCardClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CardBlue.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CardBlue),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Bản đồ ①→②",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Button(
                    onClick = onUpdateClick,
                    enabled = canAccept && !isAccepting,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CardBlue),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1.1f)
                ) {
                    if (isAccepting) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Đang nhận...", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    } else {
                        Text(
                            text = if (canAccept) "Nhận đơn" else "Đang có đơn",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCol(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    subValue: String? = null
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = label, fontSize = 11.sp, color = CardMuted, maxLines = 1)
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (!subValue.isNullOrBlank()) {
            Text(text = subValue, fontSize = 10.sp, color = CardMuted, maxLines = 1)
        }
    }
}

@Composable
private fun RouteStopRow(
    badgeNumber: String,
    badgeColor: Color,
    title: String,
    subtitle: String
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(badgeColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = badgeNumber,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = CardInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = CardMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
