package com.example.dacs_3_composer.feature.shipper.dashboard.components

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

private val DashBlue = Color(0xFF2159BC)
private val DashGreen = Color(0xFF15803D)
private val DashAmber = Color(0xFFC2410C)
private val DashInk = Color(0xFF172333)
private val DashMuted = Color(0xFF64748B)

@Composable
fun DashboardAvailableOrderCard(
    order: Order,
    onCardClick: () -> Unit,
    onAcceptClick: () -> Unit,
    onDetailClick: () -> Unit = onCardClick,
    isSelected: Boolean = false,
    orderIndexLabel: String? = null,
    isAccepting: Boolean = false,
    canAccept: Boolean = true,
    modifier: Modifier = Modifier
) {
    val nf = remember { NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")) }
    val driverEarning = order.effectiveDriverEarning()
    val distanceKm = order.effectiveDistanceKm()
    val estMins = order.effectiveEstimatedMinutes()
    val isPrepaid = order.isPrepaidTransfer()
    val codAmount = order.codCollectAmount()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCardClick() },
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) Color(0xFFF5F9FF) else Color.White
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 4.dp else 1.5.dp),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) DashBlue else Color(0xFFE2E8F0)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (!orderIndexLabel.isNullOrBlank()) {
                        Surface(
                            color = if (isSelected) DashBlue else Color(0xFFEFF6FF),
                            shape = RoundedCornerShape(7.dp)
                        ) {
                            Text(
                                text = orderIndexLabel,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isSelected) Color.White else DashBlue,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Text(
                        text = "#${order.code.ifBlank { order.id.takeLast(6).uppercase(Locale.getDefault()) }}",
                        fontWeight = FontWeight.Bold,
                        color = DashBlue,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.width(6.dp))

                Surface(
                    color = if (isPrepaid) Color(0xFFDCFCE7) else Color(0xFFFFEDD5),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = if (isPrepaid) "Đã CK" else "Thu hộ COD",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isPrepaid) DashGreen else DashAmber,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (isSelected) {
                Surface(
                    color = Color(0xFFDBEAFE),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Đang hiển thị tuyến ① Quán → ② Khách trên bản đồ phía trên",
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DashBlue,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Chỉ số: Tiền shipper nhận • Quãng đường (km) • Thu hộ COD / Đã CK
            Surface(
                color = Color(0xFFF5F8FD),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bạn nhận", fontSize = 11.sp, color = DashMuted)
                        Text(
                            "+${nf.format(driverEarning.toLong())}đ",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DashBlue,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Quãng đường", fontSize = 11.sp, color = DashMuted)
                        Text(
                            text = if (distanceKm != null) {
                                "${String.format(Locale.US, "%.1f", distanceKm)} km" + (estMins?.let { " • ${it}p" } ?: "")
                            } else {
                                "Đang tính"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = DashInk,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text(if (isPrepaid) "Thu hộ" else "Thu hộ COD", fontSize = 11.sp, color = DashMuted)
                        Text(
                            text = if (isPrepaid) "0đ" else "${nf.format(codAmount.toLong())}đ",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (isPrepaid) DashGreen else DashAmber,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Điểm ① Quán và ② Khách
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier.size(20.dp).clip(CircleShape).background(DashBlue),
                    contentAlignment = Alignment.Center
                ) { Text("1", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold) }
                Text(
                    text = listOf(order.restaurantName, order.restaurantAddress).filter { it.isNotBlank() }.joinToString(" • "),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DashInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier.size(20.dp).clip(CircleShape).background(Color(0xFFDC2626)),
                    contentAlignment = Alignment.Center
                ) { Text("2", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold) }
                Text(
                    text = order.customerAddress.ifBlank { "Chưa rõ địa chỉ khách" },
                    fontSize = 13.sp,
                    color = DashMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDetailClick,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, DashBlue.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = DashBlue),
                    modifier = Modifier.weight(1f).height(44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Chi tiết", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }

                Button(
                    onClick = onAcceptClick,
                    enabled = canAccept && !isAccepting,
                    modifier = Modifier.weight(1.25f).height(44.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DashBlue),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    if (isAccepting) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Đang nhận...", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    } else {
                        Text("Nhận đơn này", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}
