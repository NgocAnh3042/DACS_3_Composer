package com.example.dacs_3_composer.feature.shipper.dashboard.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Order
import java.text.NumberFormat
import java.util.Locale

@Composable
fun ActiveDeliveryDetailCard(
    order: Order,
    onUpdateStatusClick: (String) -> Unit,
    onCardClick: () -> Unit,
    isUpdating: Boolean = false,
    onMapTouchChange: (Boolean) -> Unit = {}
) {
    val nf = remember { NumberFormat.getNumberInstance(Locale("vi", "VN")) }
    val driverEarning = order.effectiveDriverEarning()
    val isPrepaid = order.isPrepaidTransfer()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCardClick() },
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "#${order.code.ifBlank { order.id.takeLast(6).uppercase() }}",
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2159BC),
                    fontSize = 14.sp
                )

                val statusText = if (order.status == "ACCEPTED") "ĐANG ĐẾN ① QUÁN" else "ĐANG GIAO TỚI ② KHÁCH"
                val badgeColor = if (order.status == "ACCEPTED") Color(0xFFEFF6FF) else Color(0xFFDCFCE7)
                val textColor = if (order.status == "ACCEPTED") Color(0xFF2159BC) else Color(0xFF15803D)

                Box(modifier = Modifier.background(badgeColor, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(text = statusText, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = textColor)
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(text = order.restaurantName.ifBlank { "Nhà hàng" }, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF172333))
            Text(text = "Giao cho ${order.customerName.ifBlank { "Khách hàng" }} • ${order.customerAddress}", fontSize = 13.sp, color = Color(0xFF66758A), maxLines = 2)

            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "Bạn nhận: +${nf.format(driverEarning.toLong())}đ",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color(0xFF2159BC)
                )
                Text(
                    text = if (isPrepaid) "Đã chuyển khoản (0đ)" else "Thu hộ COD: ${nf.format(order.codCollectAmount().toLong())}đ",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPrepaid) Color(0xFF15803D) else Color(0xFFC2410C)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            ShipperMapView(
                order = order,
                onMapTouchChange = onMapTouchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(400.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCardClick,
                    modifier = Modifier.weight(0.85f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color(0xFF2159BC).copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2159BC))
                ) {
                    Text(text = "Chi tiết", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }

                if (order.status == "ACCEPTED") {
                    Button(
                        onClick = { onUpdateStatusClick("SHIPPING") },
                        enabled = !isUpdating,
                        modifier = Modifier.weight(1.4f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isUpdating) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Text(text = "Đã lấy hàng tại quán", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                } else {
                    Button(
                        onClick = { onUpdateStatusClick("COMPLETED") },
                        enabled = !isUpdating,
                        modifier = Modifier.weight(1.4f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isUpdating) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Text(text = "Đã giao xong cho khách", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}
