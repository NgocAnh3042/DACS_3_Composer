package com.example.dacs_3_composer.feature.restaurant.home

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderFinancialDetailDto
import com.example.dacs_3_composer.core.model.StoreFinanceOverviewDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.admin.analytics.AdminPeriod
import com.example.dacs_3_composer.feature.admin.analytics.adminRevenueSummary
import com.example.dacs_3_composer.feature.admin.analytics.components.AdminRevenueBars
import com.example.dacs_3_composer.feature.admin.analytics.components.AdminRevenueLine
import com.example.dacs_3_composer.feature.admin.components.*
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestaurantRevenueDetailScreen(
    onBackClick: () -> Unit,
    homeViewModel: RestaurantHomeViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val orders by homeViewModel.orders.collectAsState()
    val isLoading by homeViewModel.isLoading.collectAsState()

    var storeFinance by remember { mutableStateOf<StoreFinanceOverviewDto?>(null) }
    var financeReloadKey by remember { mutableIntStateOf(0) }
    var showInquiryDialog by remember { mutableStateOf(false) }

    var periodName by rememberSaveable { mutableStateOf(AdminPeriod.WEEK.name) }
    var anchor by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var selectedDate by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var detailOrder by remember { mutableStateOf<Order?>(null) }
    var detailOrderFinance by remember { mutableStateOf<OrderFinancialDetailDto?>(null) }

    LaunchedEffect(financeReloadKey, orders.size) {
        runCatching {
            FoodHubClient.getSingle<StoreFinanceOverviewDto>("stores/mine/finance")
        }.onSuccess { storeFinance = it }
    }

    LaunchedEffect(detailOrder?.id) {
        detailOrderFinance = null
        val id = detailOrder?.id ?: return@LaunchedEffect
        runCatching {
            FoodHubClient.getSingle<OrderFinancialDetailDto>("orders/$id/finance")
        }.onSuccess { detailOrderFinance = it }
    }

    val period = AdminPeriod.valueOf(periodName)
    val today = LocalDate.now()
    val report = remember(orders, anchor, period, today) {
        adminRevenueSummary(orders, LocalDate.ofEpochDay(anchor), period, today)
    }
    val selected = report.days.firstOrNull { it.date.toEpochDay() == selectedDate }
        ?: report.days.firstOrNull { it.date == today }
        ?: report.days.first()

    fun move(amount: Long) {
        val date = if (period == AdminPeriod.WEEK) report.start.plusWeeks(amount) else report.start.plusMonths(amount)
        anchor = date.toEpochDay()
        selectedDate = anchor
    }

    Scaffold(
        containerColor = AdminBackground,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Doanh thu & Đối soát Quán", color = AdminInk, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        if (homeViewModel.restaurantName.isNotBlank()) {
                            Text(homeViewModel.restaurantName, color = AdminMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = AdminInk)
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            homeViewModel.refreshNow()
                            financeReloadKey++
                        },
                        enabled = !isLoading
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = AdminBlue)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isLoading) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = AdminBlue) }
            }

            // SỔ ĐỐI SOÁT MINH BẠCH NHÀ HÀNG (Mục 9)
            storeFinance?.let { fin ->
                val pol = fin.activePolicy
                val sum = fin.summary
                item {
                    AdminPanel {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Đối soát tiền thực nhận với FoodHub", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                            Surface(color = Color(0xFFE8F0FE), shape = RoundedCornerShape(8.dp)) {
                                Text(
                                    text = "HH ${pol.commissionRatePercent}% (${pol.policyCode})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AdminBlue,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Text(
                            text = adminMoney(sum.totalNetPayableVnd.toDouble()),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = AdminBlue
                        )
                        Text("Tổng tiền thực nhận ròng tích lũy", fontSize = 12.sp, color = AdminMuted)
                        HorizontalDivider(color = Color(0xFFEDF1F7))
                        StoreLineRow("Tổng tiền bán món trước giảm", sum.itemsGrossVnd)
                        if (sum.merchantDiscountVnd > 0) {
                            StoreLineRow("Khuyến mãi do quán tài trợ", -sum.merchantDiscountVnd)
                        }
                        StoreLineRow("Hoa hồng nền tảng FoodHub", -sum.commissionVnd)
                        if (sum.refundDeductionVnd > 0) {
                            StoreLineRow("Khấu trừ hoàn tiền quán chịu", -sum.refundDeductionVnd)
                        }
                        StoreLineRow("Đã được FoodHub chuyển trả", sum.totalPaidVnd)
                        StoreLineRow("Số dư chờ thanh toán", sum.totalRemainingPayableVnd, bold = true)
                        OutlinedButton(
                            onClick = { showInquiryDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Gửi yêu cầu kiểm tra chênh lệch đối soát", fontSize = 12.sp)
                        }
                    }
                }

                if (fin.payouts.isNotEmpty()) {
                    item {
                        AdminPanel {
                            Text("Lịch sử nhận chi trả từ FoodHub (${fin.payouts.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = AdminInk)
                            fin.payouts.take(5).forEach { p ->
                                Text(
                                    text = "• ${p.paidAt}: ${adminMoney(p.amountVnd.toDouble())} (${p.status}) · Mã GD: ${p.referenceCode}",
                                    fontSize = 12.sp,
                                    color = AdminMuted
                                )
                            }
                        }
                    }
                }

                if (fin.inquiries.isNotEmpty()) {
                    item {
                        AdminPanel {
                            Text("Yêu cầu đối soát đã gửi (${fin.inquiries.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFFB45309))
                            fin.inquiries.take(5).forEach { inq ->
                                Text("• [${inq.status}] ${inq.subject}: ${inq.message}", fontSize = 12.sp, color = AdminInk)
                                if (!inq.adminReply.isNullOrBlank()) {
                                    Text("  ↳ Phản hồi kế toán: ${inq.adminReply}", fontSize = 12.sp, color = Color(0xFF15803D), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // Chuyển đổi Tuần / Tháng theo dõi sản lượng đơn
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    AdminPeriod.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = option == period,
                            onClick = {
                                periodName = option.name
                                selectedDate = anchor
                            },
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = AdminBlue,
                                activeContentColor = Color.White,
                                inactiveContainerColor = Color.White,
                                inactiveContentColor = AdminInk,
                                activeBorderColor = AdminBlue,
                                inactiveBorderColor = Color(0xFFD8E2F1)
                            ),
                            shape = SegmentedButtonDefaults.itemShape(index, 2),
                            label = { Text(if (option == AdminPeriod.WEEK) "Tuần" else "Tháng") }
                        )
                    }
                }
            }

            item {
                Surface(color = Color.White, shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { move(-1) }) { Icon(Icons.Default.ChevronLeft, "Kỳ trước") }
                        Text(
                            text = if (period == AdminPeriod.MONTH) {
                                "Tháng ${report.start.monthValue}/${report.start.year}"
                            } else {
                                "${report.start.format(AdminShortDate)} – ${report.end.format(AdminShortDate)}/${report.end.year}"
                            },
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.SemiBold,
                            color = AdminInk
                        )
                        IconButton(onClick = { move(1) }, enabled = report.end.isBefore(LocalDate.now())) {
                            Icon(Icons.Default.ChevronRight, "Kỳ sau")
                        }
                    }
                }
            }

            item {
                AdminPanel {
                    Text("Tổng giá trị đơn hoàn tất trong kỳ (gồm phí giao)", color = AdminMuted)
                    Text(adminMoney(report.total), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = AdminInk)
                    Text(
                        text = "Lưu ý: Số này bao gồm phí vận chuyển khách trả cho shipper; tiền quán thực nhận xem ở bảng Đối soát phía trên.",
                        color = AdminMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AdminMetric("Đơn tạo trong kỳ", report.createdOrders.size.toString(), "Theo ngày đặt", Modifier.weight(1f))
                        AdminMetric("Giao thành công", report.completedCount.toString(), "Theo ngày hoàn tất", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AdminMetric("Giá trị đơn TB", adminMoney(report.averageOrder), "Đơn giao thành công", Modifier.weight(1f))
                        AdminMetric(
                            "Tỷ lệ hủy",
                            String.format(AdminLocale, "%.1f%%", report.cancellationRate),
                            "${report.cancelledCount} / ${report.createdOrders.size} đơn",
                            Modifier.weight(1f)
                        )
                    }
                }
            }

            item {
                AdminPanel {
                    Text("Sản lượng giá trị đơn theo ngày", color = AdminInk, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    AdminRevenueBars(report, period, selected.date) { selectedDate = it.toEpochDay() }
                    Text(
                        text = "${selected.date.format(AdminShortDate)} · ${selected.orders.size} đơn · ${adminMoney(selected.revenue)}",
                        color = AdminBlue,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            item {
                AdminPanel {
                    Text("Lũy kế giá trị đơn trong kỳ", color = AdminInk, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    AdminRevenueLine(report, selected.date)
                }
            }

            item {
                Text(
                    text = "Đơn hoàn tất ngày ${selected.date.format(AdminShortDate)}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = AdminInk
                )
            }

            items(selected.orders, key = { "day-${it.id}" }) { order ->
                RestaurantRevenueOrderRow(order = order, onClick = { detailOrder = order })
            }
        }
    }

    detailOrder?.let { order ->
        val fin = detailOrderFinance
        AlertDialog(
            onDismissRequest = { detailOrder = null },
            title = { Text("Đối soát đơn #${order.code.ifBlank { order.id }}", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(restaurantOrderStatusLabel(order.status), color = AdminBlue, fontWeight = FontWeight.Bold)
                    Text("Đặt lúc: ${order.time}")
                    order.completedAt?.let { Text("Giao xong: $it") }
                    order.items.forEach {
                        Text("• ${it.quantity} × ${it.name} · ${adminMoney(it.price * it.quantity)}", fontSize = 13.sp)
                    }
                    HorizontalDivider()
                    if (fin != null && !fin.isLegacyUnallocated) {
                        val commPct = fin.commissionRateBps / 100.0
                        StoreLineRow("Tiền bán món (gộp)", fin.itemsGrossVnd)
                        if (fin.merchantFundedDiscountVnd > 0) StoreLineRow("Giảm giá quán tài trợ", -fin.merchantFundedDiscountVnd)
                        StoreLineRow("Hoa hồng FoodHub ($commPct%)", -fin.merchantCommissionVnd)
                        StoreLineRow("Quán thực nhận từ đơn này", fin.merchantPayableVnd, bold = true)
                    } else {
                        Text("Tổng giá món: ${adminMoney(order.totalDishPrice)}")
                        Text("Phí giao hàng (trả shipper): ${adminMoney(order.shippingFee)}")
                        Text("Tổng khách thanh toán: ${adminMoney(order.totalPrice)}", fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailOrder = null }) { Text("Đóng") }
            }
        )
    }

    if (showInquiryDialog) {
        var subject by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!sending) showInquiryDialog = false },
            title = { Text("Yêu cầu kiểm tra chênh lệch đối soát", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it.take(140) },
                        label = { Text("Tiêu đề (VD: Kiểm tra kỳ đối soát tuần 4)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = message,
                        onValueChange = { message = it.take(800) },
                        label = { Text("Nội dung chi tiết mã đơn / số tiền cần kiểm tra *") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !sending,
                    onClick = {
                        if (message.trim().length < 5) {
                            Toast.makeText(context, "Vui lòng mô tả chi tiết tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        sending = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.post<Any>(
                                    "stores/mine/settlement-inquiries",
                                    mapOf(
                                        "subject" to subject.ifBlank { "Yêu cầu kiểm tra đối soát" },
                                        "message" to message.trim()
                                    )
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã gửi yêu cầu đối soát tới kế toán FoodHub!", Toast.LENGTH_SHORT).show()
                                showInquiryDialog = false
                                financeReloadKey++
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            sending = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                ) { Text(if (sending) "Đang gửi..." else "Gửi yêu cầu") }
            },
            dismissButton = {
                TextButton(onClick = { showInquiryDialog = false }, enabled = !sending) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun StoreLineRow(label: String, amountVnd: Long, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 13.sp, color = if (bold) AdminInk else AdminMuted, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
        val sign = if (amountVnd < 0) "-" else ""
        Text(
            text = sign + adminMoney(kotlin.math.abs(amountVnd).toDouble()),
            fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            color = if (amountVnd < 0) Color(0xFFDC2626) else if (bold) AdminBlue else AdminInk
        )
    }
}

@Composable
private fun RestaurantRevenueOrderRow(order: Order, onClick: () -> Unit) {
    AdminPanel(Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "#${order.code.ifBlank { order.id }} · ${restaurantOrderStatusLabel(order.status)}",
                    color = AdminBlue,
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    text = order.customerName.ifBlank { "Khách hàng" },
                    color = AdminInk,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(order.time, style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(adminMoney(order.totalDishPrice.takeIf { it > 0 } ?: order.totalPrice), color = AdminInk, fontWeight = FontWeight.Bold)
                Text("Xem đối soát →", fontSize = 11.sp, color = AdminBlue)
            }
        }
    }
}

private fun restaurantOrderStatusLabel(status: String) = when (status) {
    "PENDING_PAYMENT" -> "Chờ thanh toán"
    "PENDING" -> "Chờ xác nhận"
    "PROCESSING" -> "Đang chuẩn bị"
    "ACCEPTED" -> "Sẵn sàng giao"
    "SHIPPING" -> "Đang giao"
    "COMPLETED" -> "Giao thành công"
    "CANCELLED" -> "Đã hủy"
    else -> "Chưa xác định"
}
