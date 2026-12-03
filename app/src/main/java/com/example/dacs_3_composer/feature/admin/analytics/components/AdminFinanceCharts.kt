package com.example.dacs_3_composer.feature.admin.analytics.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.AdminFinanceDailyPointDto
import com.example.dacs_3_composer.core.model.FinanceFeeRevenueDto
import com.example.dacs_3_composer.core.model.FinanceWorkingCapitalDto
import com.example.dacs_3_composer.feature.admin.components.*

private val CostCoral = Color(0xFFE05252)
private val MarginGreen = Color(0xFF15803D)
private val AmberWarn = Color(0xFFD97706)

@Composable
fun AdminFeeVsCostBarsChart(
    points: List<AdminFinanceDailyPointDto>,
    selectedDate: String,
    onSelectDate: (String) -> Unit
) {
    if (points.isEmpty()) {
        Text("Chưa có dữ liệu chuỗi ngày cho bộ lọc này.", color = AdminMuted, style = MaterialTheme.typography.bodySmall)
        return
    }
    val maxVal = points.maxOf { maxOf(it.netPlatformFeeRevenueVnd, it.totalKnownVariableCostsVnd) }.coerceAtLeast(1L)
    val scroll = rememberScrollState()

    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendDot(color = AdminBlue, label = "Thu phí ròng FoodHub")
        LegendDot(color = CostCoral, label = "Chi phí biến đổi đã biết")
    }

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(scroll).padding(top = 6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        points.forEach { pt ->
            val active = pt.date == selectedDate
            val shortLabel = pt.date.takeLast(5).replace('-', '/')
            Column(
                modifier = Modifier
                    .width(46.dp)
                    .height(175.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) Color(0xFFEFF5FF) else Color.Transparent)
                    .selectable(selected = active, role = Role.RadioButton, onClick = { onSelectDate(pt.date) })
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Canvas(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val feeRatio = (pt.netPlatformFeeRevenueVnd.coerceAtLeast(0L).toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val costRatio = (pt.totalKnownVariableCostsVnd.coerceAtLeast(0L).toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val barW = (size.width - 4.dp.toPx()).coerceAtLeast(4f) / 2f
                    val feeH = if (pt.netPlatformFeeRevenueVnd > 0) (size.height * feeRatio).coerceAtLeast(3.dp.toPx()) else 2.dp.toPx()
                    val costH = if (pt.totalKnownVariableCostsVnd > 0) (size.height * costRatio).coerceAtLeast(3.dp.toPx()) else 2.dp.toPx()

                    drawRect(
                        color = if (active) AdminBlue else Color(0xFF6B96DF),
                        topLeft = Offset(0f, size.height - feeH),
                        size = Size(barW, feeH)
                    )
                    drawRect(
                        color = if (active) CostCoral else CostCoral.copy(alpha = 0.65f),
                        topLeft = Offset(barW + 4.dp.toPx(), size.height - costH),
                        size = Size(barW, costH)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = shortLabel,
                    fontSize = 10.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = if (active) AdminBlue else AdminMuted,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun AdminDailyMarginLineChart(
    points: List<AdminFinanceDailyPointDto>,
    selectedDate: String
) {
    if (points.isEmpty()) {
        Text("Chưa có dữ liệu lãi đóng góp theo ngày.", color = AdminMuted, style = MaterialTheme.typography.bodySmall)
        return
    }
    val values = points.map { it.provisionalContributionMarginVnd.toDouble() }
    val minVal = (values.minOrNull() ?: 0.0).coerceAtMost(0.0)
    val maxVal = (values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    val span = (maxVal - minVal).coerceAtLeast(1.0)
    val selectedIdx = points.indexOfFirst { it.date == selectedDate }

    Row(modifier = Modifier.fillMaxWidth().height(150.dp)) {
        Column(modifier = Modifier.width(52.dp).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(adminCompactMoney(maxVal), fontSize = 10.sp, color = AdminMuted)
            Text("0", fontSize = 10.sp, color = AdminMuted)
            if (minVal < 0.0) {
                Text("-" + adminCompactMoney(-minVal), fontSize = 10.sp, color = CostCoral)
            }
        }
        Canvas(modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp)) {
            val zeroY = size.height * ((maxVal - 0.0) / span).toFloat()
            drawLine(Color(0xFFDCE4EF), Offset(0f, zeroY), Offset(size.width, zeroY), strokeWidth = 1.dp.toPx())

            val divisions = (points.size - 1).coerceAtLeast(1)
            fun ptOffset(idx: Int, v: Double): Offset {
                val x = if (points.size == 1) size.width / 2f else size.width * idx / divisions
                val y = size.height * ((maxVal - v) / span).toFloat()
                return Offset(x, y)
            }

            val path = Path()
            values.forEachIndexed { idx, v ->
                val p = ptOffset(idx, v)
                if (idx == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, color = MarginGreen, style = Stroke(width = 2.5.dp.toPx()))
            if (selectedIdx in values.indices) {
                val sp = ptOffset(selectedIdx, values[selectedIdx])
                drawCircle(Color.White, radius = 5.dp.toPx(), center = sp)
                drawCircle(MarginGreen, radius = 3.5.dp.toPx(), center = sp)
            }
        }
    }
}

@Composable
fun AdminFeeCompositionCard(fee: FinanceFeeRevenueDto) {
    val grossPositive = (
        fee.merchantCommissionVnd.coerceAtLeast(0L) +
            fee.customerServiceFeeVnd.coerceAtLeast(0L) +
            fee.deliverySpreadVnd.coerceAtLeast(0L)
        ).coerceAtLeast(1L)

    val rows = listOf(
        Triple("Hoa hồng nhà hàng", fee.merchantCommissionVnd, AdminBlue),
        Triple("Phí dịch vụ khách hàng", fee.customerServiceFeeVnd, Color(0xFF0284C7)),
        Triple("Chênh lệch phí giao hàng", fee.deliverySpreadVnd, MarginGreen)
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { (label, amount, color) ->
            val pct = (amount.coerceAtLeast(0L).toDouble() / grossPositive.toDouble()).toFloat().coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, fontSize = 13.sp, color = AdminInk)
                    Text("${adminMoney(amount.toDouble())} (${String.format(AdminLocale, "%.1f%%", pct * 100f)})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AdminInk)
                }
                LinearProgressIndicator(
                    progress = { pct },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    color = color,
                    trackColor = Color(0xFFEFF3F9)
                )
            }
        }
    }
}

@Composable
fun AdminPartnerPayablesBars(wc: FinanceWorkingCapitalDto) {
    val maxDebt = maxOf(wc.merchantUnpaidPayableVnd, wc.driverUnpaidPayableVnd, wc.driverUnremittedCodReceivableVnd, 1L)
    val items = listOf(
        Triple("Phải trả nhà hàng (chưa tất toán)", wc.merchantUnpaidPayableVnd, AdminBlue),
        Triple("Phải trả shipper (thù lao ròng)", wc.driverUnpaidPayableVnd, Color(0xFF0F766E)),
        Triple("COD phải thu từ shipper (tiền giữ hộ)", wc.driverUnremittedCodReceivableVnd, AmberWarn)
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (label, amount, color) ->
            val ratio = (amount.coerceAtLeast(0L).toFloat() / maxDebt.toFloat()).coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, fontSize = 12.sp, color = AdminMuted)
                    Text(adminMoney(amount.toDouble()), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = color)
                }
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                    color = color,
                    trackColor = Color(0xFFEFF3F9)
                )
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(label, fontSize = 11.sp, color = AdminMuted)
    }
}
