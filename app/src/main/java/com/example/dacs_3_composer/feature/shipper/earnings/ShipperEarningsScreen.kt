package com.example.dacs_3_composer.feature.shipper.earnings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.DriverLedgerReportDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.shipper.common.ShipperColors
import com.example.dacs_3_composer.feature.shipper.common.ShipperPanel
import com.example.dacs_3_composer.feature.shipper.dashboard.ShipperViewModel
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val vi = Locale.forLanguageTag("vi-VN")
private val shortDate = DateTimeFormatter.ofPattern("dd/MM", vi)
private val fullDate = DateTimeFormatter.ofPattern("EEEE, dd/MM/yyyy", vi)
private fun money(value: Double) = NumberFormat.getNumberInstance(vi).apply { maximumFractionDigits = 0 }.format(value) + " đ"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShipperEarningsScreen(viewModel: ShipperViewModel, onBack: () -> Unit) {
    val orders by viewModel.historyOrders.collectAsState()
    val loading by viewModel.historyLoading.collectAsState()
    val error by viewModel.historyError.collectAsState()
    var ledgerReport by remember { mutableStateOf<DriverLedgerReportDto?>(null) }

    LaunchedEffect(orders.size) {
        runCatching { FoodHubClient.get<DriverLedgerReportDto>("drivers/me", "ledger") }
            .onSuccess { ledgerReport = it }
    }
    var periodName by rememberSaveable { mutableStateOf(EarningsPeriod.WEEK.name) }
    var anchorDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var selectedDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    val period = EarningsPeriod.valueOf(periodName)
    val summary = remember(orders, anchorDay, period, viewModel.currentShipperId) {
        earningsSummary(orders, viewModel.currentShipperId, LocalDate.ofEpochDay(anchorDay), period)
    }
    val chosen = summary.days.firstOrNull { it.date.toEpochDay() == selectedDay } ?: summary.days.first()
    fun movePeriod(amount: Long) {
        val next = if (period == EarningsPeriod.WEEK) summary.start.plusWeeks(amount) else summary.start.plusMonths(amount)
        anchorDay = next.toEpochDay()
        selectedDay = next.toEpochDay()
    }
    Scaffold(
        containerColor = ShipperColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Thu nhập giao hàng",
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại", tint = Color.White)
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshEarnings() }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, "Làm mới thu nhập", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ShipperColors.Primary)
            )
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "earnings-period-tabs") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFE6EEF9),
                    border = BorderStroke(1.dp, ShipperColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.fillMaxWidth().padding(4.dp)) {
                        EarningsPeriod.entries.forEach { option ->
                            val active = option == period
                            Box(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) ShipperColors.Primary else Color.Transparent)
                                    .selectable(active, role = Role.Tab, onClick = {
                                        periodName = option.name
                                        selectedDay = anchorDay
                                    }),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    if (option == EarningsPeriod.WEEK) "Theo tuần" else "Theo tháng",
                                    color = if (active) Color.White else ShipperColors.Ink,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
            item(key = "earnings-date-nav") {
                ShipperPanel(contentPadding = 6.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { movePeriod(-1) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Kỳ trước", tint = ShipperColors.Ink)
                        }
                        Text(
                            if (period == EarningsPeriod.MONTH) "Tháng ${summary.start.monthValue}/${summary.start.year}"
                            else "${summary.start.format(shortDate)} – ${summary.end.format(shortDate)}/${summary.end.year}",
                            Modifier.weight(1f),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = ShipperColors.Ink,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        IconButton(
                            onClick = { movePeriod(1) },
                            enabled = summary.end.isBefore(LocalDate.now()),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Kỳ sau")
                        }
                    }
                }
            }
            if (loading) item(key = "earnings-loading") {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = ShipperColors.Primary)
            }
            if (error != null) item(key = "earnings-error") {
                ShipperPanel {
                    Text(error.orEmpty(), color = ShipperColors.DangerRed, fontWeight = FontWeight.Medium)
                    TextButton(onClick = { viewModel.refreshEarnings() }) { Text("Thử lại") }
                }
            }
            item(key = "earnings-hero") {
                val comparison = if (summary.previousTotal == 0.0) "Kỳ trước: 0 đ" else {
                    val change = (summary.total - summary.previousTotal) / summary.previousTotal * 100
                    "${if (change > 0) "+" else ""}${String.format(vi, "%.1f", change)}% so với trọn kỳ trước"
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(ShipperColors.Primary, ShipperColors.PrimaryDark)
                            )
                        )
                        .padding(18.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccountBalanceWallet,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                "Thu nhập thực nhận (85%)",
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            money(summary.total),
                            fontSize = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                        Surface(
                            color = Color.White.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                comparison,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            "Phí giao khách trả trong kỳ: ${money(summary.grossShippingFeeTotal)}. Tiền mặt thu hộ COD được tách riêng ở bảng đối soát bên dưới.",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                        Text(
                            summary.bestDay?.let { "Ngày cao nhất: ${it.date.format(shortDate)} · ${money(it.total)}" }
                                ?: "Chưa có đơn giao thành công trong kỳ này.",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFBFDBFE)
                        )
                    }
                }
            }
            item(key = "earnings-kpi-pair") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShipperPanel(modifier = Modifier.weight(1f), contentPadding = 14.dp) {
                        Text("Tổng số đơn", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ShipperColors.Secondary)
                        Text("${summary.orderCount} đơn", fontWeight = FontWeight.ExtraBold, fontSize = 21.sp, color = ShipperColors.Ink)
                    }
                    ShipperPanel(modifier = Modifier.weight(1f), contentPadding = 14.dp) {
                        Text("Trung bình / đơn", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ShipperColors.Secondary)
                        Text(money(summary.averagePerOrder), fontWeight = FontWeight.ExtraBold, fontSize = 19.sp, color = ShipperColors.Primary, maxLines = 1)
                    }
                }
            }
            ledgerReport?.let { ledger ->
                val s = ledger.summary
                item(key = "cod-ledger-reconciliation") {
                    ShipperPanel {
                        Text(
                            "Đối soát Thu nhập ròng & Tiền mặt COD",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = ShipperColors.Ink
                        )
                        Text(
                            "Tách biệt rõ thu nhập chuyến giao, tiền thu hộ COD và công nợ kỳ đối soát",
                            fontSize = 12.sp,
                            color = ShipperColors.Secondary
                        )
                        HorizontalDivider(color = ShipperColors.Border)
                        LedgerMetricRow("Phí giao khách trả", money(s.shippingFeeCustomerPaid), ShipperColors.Ink)
                        LedgerMetricRow("Thu nhập ròng Shipper", money(s.driverEarning), ShipperColors.OnlineGreen, boldValue = true)
                        LedgerMetricRow("Tiền COD đã thu hộ", money(s.codCollected), ShipperColors.CodAmber, boldValue = true)
                        LedgerMetricRow("Khoản Shipper cần nộp COD", money(s.driverPayableToPlatform), ShipperColors.DangerRed, boldValue = true)
                        LedgerMetricRow("Khoản hệ thống trả Shipper", money(s.platformPayableToDriver), ShipperColors.Primary, boldValue = true)
                        if (s.adjustments != 0.0) {
                            LedgerMetricRow("Điều chỉnh đối soát", money(s.adjustments), ShipperColors.Ink)
                        }
                    }
                }
            }
            item(key = "earnings-chart") {
                ShipperPanel {
                    Text("Thu nhập theo ngày", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = ShipperColors.Ink)
                    Text(
                        if (period == EarningsPeriod.MONTH) "Vuốt ngang và chạm cột để xem từng ngày" else "Chạm cột để xem đơn giao trong ngày",
                        fontSize = 12.sp,
                        color = ShipperColors.Secondary
                    )
                    EarningsChart(summary, period, chosen.date) { selectedDay = it.toEpochDay() }
                }
            }
            if (summary.undatedCount > 0) item(key = "earnings-undated") {
                Text(
                    "Có ${summary.undatedCount} đơn chưa có ngày hoàn tất nên chưa được đưa vào biểu đồ.",
                    fontSize = 12.sp,
                    color = ShipperColors.Secondary
                )
            }
            item(key = "earnings-day-header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Chi tiết ${chosen.date.format(fullDate)}", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = ShipperColors.Ink)
                    Text("${chosen.orders.size} đơn · ${money(chosen.total)}", fontSize = 12.sp, color = ShipperColors.Secondary)
                }
            }
            if (chosen.orders.isEmpty()) item(key = "earnings-day-empty") {
                ShipperPanel {
                    Text("Chưa có đơn giao thành công trong ngày này.", fontSize = 13.sp, color = ShipperColors.Secondary)
                }
            }
            itemsIndexed(chosen.orders, key = { idx, o -> "earn-${o.id}-$idx" }) { _, order ->
                ShipperPanel(contentPadding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "#${order.id} · ${order.completedAt?.drop(11)?.take(5).orEmpty()}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = ShipperColors.Secondary
                            )
                            Text(
                                order.restaurantName.ifBlank { "Nhà hàng" },
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = ShipperColors.Ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "Giao thành công · Phí ship khách: ${money(order.shippingFee)}",
                                color = ShipperColors.OnlineGreen,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            "+${money(order.effectiveDriverEarning())}",
                            Modifier.padding(start = 8.dp),
                            color = ShipperColors.Primary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerMetricRow(
    label: String,
    value: String,
    valueColor: Color,
    boldValue: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.sp, color = ShipperColors.Secondary)
        Text(
            text = value,
            fontSize = if (boldValue) 14.sp else 13.sp,
            fontWeight = if (boldValue) FontWeight.Bold else FontWeight.SemiBold,
            color = valueColor
        )
    }
}

@Composable
private fun EarningsChart(summary: EarningsSummary, period: EarningsPeriod, selected: LocalDate, onSelect: (LocalDate) -> Unit) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val maximum = summary.days.maxOf { it.total }.coerceAtLeast(1.0)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columnWidth = if (period == EarningsPeriod.WEEK) maxOf(48.dp, maxWidth / 7) else 48.dp
        LaunchedEffect(summary.start, period) {
            val index = summary.days.indexOfFirst { it.date == selected }.coerceAtLeast(0)
            scroll.scrollTo(with(density) { (columnWidth * index - maxWidth / 2 + columnWidth / 2).roundToPx() }.coerceAtLeast(0))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll), verticalAlignment = Alignment.Bottom) {
            summary.days.forEach { day ->
                val active = day.date == selected
                Column(
                    Modifier
                        .width(columnWidth)
                        .height(220.dp)
                        .semantics { contentDescription = "${day.date.format(fullDate)}, ${money(day.total)}, ${day.orders.size} đơn" }
                        .selectable(active, role = Role.RadioButton, onClick = { onSelect(day.date) })
                        .padding(horizontal = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (active) shortMoney(day.total) else "",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = ShipperColors.Primary,
                        maxLines = 1
                    )
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(if (day.total == 0.0) 3.dp else (148 * day.total / maximum).dp)
                                .clip(RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp))
                                .background(if (active) ShipperColors.Primary else Color(0xFFD5E1F2))
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (period == EarningsPeriod.WEEK) {
                            if (day.date.dayOfWeek.value == 7) "CN" else "T${day.date.dayOfWeek.value + 1}"
                        } else day.date.dayOfMonth.toString(),
                        color = if (active) ShipperColors.Primary else ShipperColors.Secondary,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp
                    )
                    if (period == EarningsPeriod.WEEK) {
                        Text(day.date.format(shortDate), color = ShipperColors.Muted, fontSize = 9.sp)
                    }
                }
            }
        }
    }
}

private fun shortMoney(value: Double) = when {
    value >= 1_000_000 -> String.format(vi, "%.1ftr", value / 1_000_000)
    value >= 1_000 -> String.format(vi, "%.0fk", value / 1_000)
    else -> value.toInt().toString()
}
