package com.example.dacs_3_composer.feature.admin.analytics

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import com.example.dacs_3_composer.core.model.CsvExportDto
import com.example.dacs_3_composer.feature.admin.analytics.components.*
import com.example.dacs_3_composer.feature.admin.components.*
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardContent(
    data: AnalyticsState,
    onRefresh: () -> Unit,
    onUpdateFilters: (
        window: AdminFinanceWindow,
        anchorEpochDay: Long,
        customStartDate: String,
        customEndDate: String,
        selectedStoreId: String,
        paymentMethodFilter: String,
        settlementStatusFilter: String
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onExportCsv: (suspend (String) -> CsvExportDto)? = null,
    onUsers: () -> Unit = {},
    onPromotions: () -> Unit = {},
    onPayments: () -> Unit = {},
    onChat: () -> Unit = {},
    onProfile: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val (rangeStart, rangeEnd) = remember(data.window, data.anchorEpochDay, data.customStartDate, data.customEndDate) {
        resolveAdminFinanceDateRange(
            data.window,
            LocalDate.ofEpochDay(data.anchorEpochDay),
            data.customStartDate,
            data.customEndDate
        )
    }

    var selectedDailyDate by rememberSaveable(data.financeDaily) {
        mutableStateOf(data.financeDaily.lastOrNull()?.date ?: rangeEnd.toString())
    }
    var customStartInput by remember(data.customStartDate) { mutableStateOf(data.customStartDate) }
    var customEndInput by remember(data.customEndDate) { mutableStateOf(data.customEndDate) }

    var showFeePolicyDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var inspectOrderId by remember { mutableStateOf<String?>(null) }

    fun shiftAnchor(step: Long) {
        val anchor = LocalDate.ofEpochDay(data.anchorEpochDay)
        val next = when (data.window) {
            AdminFinanceWindow.DAY -> anchor.plusDays(step)
            AdminFinanceWindow.WEEK -> anchor.plusWeeks(step)
            AdminFinanceWindow.MONTH -> anchor.plusMonths(step)
            AdminFinanceWindow.CUSTOM -> anchor
        }
        onUpdateFilters(
            data.window,
            next.toEpochDay(),
            data.customStartDate,
            data.customEndDate,
            data.selectedStoreId,
            data.paymentMethodFilter,
            data.settlementStatusFilter
        )
    }

    val summary = data.financeSummary
    val scale = summary.scale
    val feeRev = summary.platformFeeRevenue
    val costs = summary.variableCosts
    val eff = summary.efficiency
    val wc = summary.workingCapitalAndCash
    val activePolicy = data.feePolicies.firstOrNull { it.status.equals("ACTIVE", ignoreCase = true) }

    Scaffold(
        containerColor = AdminBackground,
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            AdminTopHeader {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Quản trị FoodHub",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (data.lastUpdated.isBlank()) "Tổng hợp trực tiếp từ máy chủ" else "Cập nhật lúc ${data.lastUpdated}",
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    AdminHeaderIconButton(onClick = { showExportDialog = true }) {
                        Icon(Icons.Default.Download, "Xuất báo cáo CSV", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    AdminHeaderIconButton(onClick = onRefresh, enabled = !data.isLoading) {
                        if (data.isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Default.Refresh, "Làm mới", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                    AdminHeaderIconButton(onClick = onChat) {
                        Icon(Icons.Default.ChatBubbleOutline, "Hộp thư hỗ trợ", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Xin chào, ${data.adminName.ifBlank { "Quản trị viên" }}",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = AdminInk
                        )
                        val polBadge = activePolicy?.let {
                            "Chính sách đang chạy: ${it.policyCode} (HH ${it.merchantCommissionPercent}% · DV ${adminMoney(it.customerServiceFeeFlatVnd.toDouble())} · Shipper ${it.driverPayoutPercent}%)"
                        } ?: "Chưa tải thông tin chính sách phí"
                        Text(polBadge, fontSize = 11.sp, color = AdminBlue, fontWeight = FontWeight.Medium)
                    }
                    OutlinedButton(
                        onClick = { showFeePolicyDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Chính sách phí", fontSize = 12.sp)
                    }
                }
            }

            if (data.isLoading) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = AdminBlue) }
            }

            if (data.error != null) {
                item {
                    AdminPanel {
                        Text(data.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                        TextButton(onClick = onRefresh) { Text("Thử lại") }
                    }
                }
            }

            // Bộ lọc thời gian, nhà hàng, phương thức thanh toán & đối soát
            item {
                AdminPanel {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        AdminFinanceWindow.entries.forEachIndexed { idx, option ->
                            SegmentedButton(
                                selected = option == data.window,
                                onClick = {
                                    onUpdateFilters(
                                        option,
                                        data.anchorEpochDay,
                                        data.customStartDate,
                                        data.customEndDate,
                                        data.selectedStoreId,
                                        data.paymentMethodFilter,
                                        data.settlementStatusFilter
                                    )
                                },
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = AdminBlue,
                                    activeContentColor = Color.White,
                                    inactiveContainerColor = Color.White,
                                    inactiveContentColor = AdminInk
                                ),
                                shape = SegmentedButtonDefaults.itemShape(idx, AdminFinanceWindow.entries.size),
                                label = { Text(option.label, fontSize = 12.sp) }
                            )
                        }
                    }

                    if (data.window != AdminFinanceWindow.CUSTOM) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { shiftAnchor(-1) }) { Icon(Icons.Default.ChevronLeft, "Kỳ trước") }
                            Text(
                                text = when (data.window) {
                                    AdminFinanceWindow.DAY -> "Ngày ${rangeStart.format(AdminShortDate)}/${rangeStart.year}"
                                    AdminFinanceWindow.MONTH -> "Tháng ${rangeStart.monthValue}/${rangeStart.year}"
                                    else -> "${rangeStart.format(AdminShortDate)} – ${rangeEnd.format(AdminShortDate)}/${rangeEnd.year}"
                                },
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.SemiBold,
                                color = AdminInk
                            )
                            IconButton(
                                onClick = { shiftAnchor(1) },
                                enabled = rangeEnd.isBefore(LocalDate.now())
                            ) { Icon(Icons.Default.ChevronRight, "Kỳ sau") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = customStartInput,
                                onValueChange = { customStartInput = it.take(10) },
                                label = { Text("Từ (YYYY-MM-DD)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = customEndInput,
                                onValueChange = { customEndInput = it.take(10) },
                                label = { Text("Đến (YYYY-MM-DD)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    onUpdateFilters(
                                        AdminFinanceWindow.CUSTOM,
                                        data.anchorEpochDay,
                                        customStartInput,
                                        customEndInput,
                                        data.selectedStoreId,
                                        data.paymentMethodFilter,
                                        data.settlementStatusFilter
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                            ) { Text("Áp dụng", fontSize = 12.sp) }
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = data.selectedStoreId.isBlank(),
                                onClick = {
                                    onUpdateFilters(
                                        data.window, data.anchorEpochDay, data.customStartDate, data.customEndDate,
                                        "", data.paymentMethodFilter, data.settlementStatusFilter
                                    )
                                },
                                label = { Text("Mọi nhà hàng", fontSize = 11.sp) }
                            )
                        }
                        items(data.stores.take(12), key = { "st-${it.id}" }) { st ->
                            FilterChip(
                                selected = data.selectedStoreId == st.id,
                                onClick = {
                                    onUpdateFilters(
                                        data.window, data.anchorEpochDay, data.customStartDate, data.customEndDate,
                                        st.id, data.paymentMethodFilter, data.settlementStatusFilter
                                    )
                                },
                                label = { Text(st.name, fontSize = 11.sp, maxLines = 1) }
                            )
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ALL" to "Mọi PTTT", "COD" to "COD", "PAYOS" to "PayOS Online").forEach { (code, lb) ->
                            item(key = "pm-$code") {
                                FilterChip(
                                    selected = data.paymentMethodFilter == code,
                                    onClick = {
                                        onUpdateFilters(
                                            data.window, data.anchorEpochDay, data.customStartDate, data.customEndDate,
                                            data.selectedStoreId, code, data.settlementStatusFilter
                                        )
                                    },
                                    label = { Text(lb, fontSize = 11.sp) }
                                )
                            }
                        }
                        listOf("ALL" to "Mọi đối soát", "UNSETTLED" to "Chưa tất toán", "SETTLED" to "Đã tất toán").forEach { (code, lb) ->
                            item(key = "ss-$code") {
                                FilterChip(
                                    selected = data.settlementStatusFilter == code,
                                    onClick = {
                                        onUpdateFilters(
                                            data.window, data.anchorEpochDay, data.customStartDate, data.customEndDate,
                                            data.selectedStoreId, data.paymentMethodFilter, code
                                        )
                                    },
                                    label = { Text(lb, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // NHÓM 2 (HERO): THU NHẬP PHÍ CỦA FOODHUB (Không gọi tiền khách trả là doanh thu FoodHub!)
            item {
                AdminPanel {
                    Text("Thu nhập phí ròng của FoodHub", color = AdminMuted, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = adminMoney(feeRev.netPlatformFeeRevenueVnd.toDouble()),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = AdminBlue
                    )
                    Text(
                        text = feeRev.growthPercent?.let {
                            "${if (it > 0) "+" else ""}${String.format(AdminLocale, "%.1f", it)}% so với cùng số ngày kỳ trước (${adminMoney(feeRev.comparisonCurrentVnd.toDouble())} / ${adminMoney(feeRev.comparisonPreviousVnd.toDouble())})"
                        } ?: "Kỳ liền trước chưa phát sinh thu phí để tính % tăng trưởng",
                        fontSize = 12.sp,
                        color = AdminBlue,
                        fontWeight = FontWeight.Medium
                    )
                    HorizontalDivider(color = Color(0xFFEDF1F7))
                    FinanceLineRow("Hoa hồng nhà hàng", feeRev.merchantCommissionVnd)
                    FinanceLineRow("Phí dịch vụ khách hàng", feeRev.customerServiceFeeVnd)
                    FinanceLineRow("Chênh lệch phí giao hàng FoodHub giữ", feeRev.deliverySpreadVnd)
                    Text(
                        text = "↳ Tách rõ phí vận chuyển: Khách trả ${adminMoney(feeRev.shippingFeeCustomerPaidVnd.toDouble())} − Trả shipper ${adminMoney(feeRev.driverPayableOnCompletedVnd.toDouble())} (không cộng trùng).",
                        fontSize = 11.sp,
                        color = AdminMuted
                    )
                    if (feeRev.feeReversalsVnd > 0) {
                        FinanceLineRow("Đảo thu phí do hoàn tiền", -feeRev.feeReversalsVnd)
                    }
                    AdminFeeCompositionCard(feeRev)
                }
            }

            // NHÓM 1: QUY MÔ SÀN (Đổi tên rõ ràng: Tổng giá trị đơn hoàn tất)
            item {
                AdminPanel {
                    Text("Quy mô giao dịch qua sàn (bao gồm tiền thu hộ)", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                    Text(
                        text = "Đây là quy mô tiền hàng & tiền khách thanh toán qua sàn, bao gồm khoản phải trả nhà hàng và shipper — KHÔNG phải doanh thu của FoodHub.",
                        fontSize = 11.sp,
                        color = AdminMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AdminMetric(
                            label = "Tổng giá trị món bán",
                            value = adminCompactMoney(scale.itemsGrossVnd.toDouble()),
                            detail = adminMoney(scale.itemsGrossVnd.toDouble()),
                            modifier = Modifier.weight(1f)
                        )
                        AdminMetric(
                            label = "Tổng giá trị đơn hoàn tất",
                            value = adminCompactMoney(scale.completedOrderValueVnd.toDouble()),
                            detail = "${scale.completedOrdersCount} đơn hoàn tất",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    FinanceLineRow("Giá trị trung bình đơn hoàn tất", scale.averageCompletedOrderVnd)
                }
            }

            // NHÓM 3 & NHÓM 4: CHI PHÍ BIẾN ĐỔI & LÃI ĐÓNG GÓP (Tạm tính vs Chốt)
            item {
                AdminPanel {
                    Text("Chi phí biến đổi & Hiệu quả vận hành", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                    FinanceLineRow("Khuyến mãi FoodHub tài trợ", costs.platformPromoCostVnd)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Phí xử lý cổng thanh toán", fontSize = 13.sp, color = AdminMuted)
                        Text(
                            text = if (eff.unknownPaymentCostOrderCount > 0) {
                                "${adminMoney(costs.knownPaymentProcessingCostVnd.toDouble())} (+${eff.unknownPaymentCostOrderCount} đơn chưa đối soát)"
                            } else {
                                adminMoney(costs.knownPaymentProcessingCostVnd.toDouble())
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (eff.unknownPaymentCostOrderCount > 0) Color(0xFFD97706) else AdminInk
                        )
                    }
                    FinanceLineRow("Thưởng / hỗ trợ shipper", costs.driverIncentiveCostVnd)
                    FinanceLineRow("Chi phí bồi hoàn FoodHub chịu", costs.platformRefundCostVnd)
                    if (costs.otherVariableCostVnd > 0) {
                        FinanceLineRow("Chi phí biến đổi khác", costs.otherVariableCostVnd)
                    }
                    HorizontalDivider(color = Color(0xFFEDF1F7))
                    FinanceLineRow("Lãi đóng góp tạm tính", eff.provisionalContributionMarginVnd, bold = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Lãi đóng góp chốt", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AdminInk)
                        Text(
                            text = eff.finalContributionMarginVnd?.let { adminMoney(it.toDouble()) }
                                ?: "Chưa chốt (${eff.unknownPaymentCostOrderCount} đơn chờ phí cổng)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (eff.finalContributionMarginVnd != null) Color(0xFF15803D) else Color(0xFFD97706)
                        )
                    }
                    FinanceLineRow("Lãi đóng góp tạm tính / đơn", eff.provisionalMarginPerOrderVnd)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Tỷ lệ thu phí / giá trị món (Take-rate)", fontSize = 13.sp, color = AdminMuted)
                        Text(eff.takeRatePercent?.let { "${String.format(AdminLocale, "%.2f", it)}%" } ?: "—", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AdminBlue)
                    }
                    Text(
                        text = "Lưu ý quản trị: Lãi đóng góp chưa trừ chi phí cố định (nhân sự, máy chủ, marketing thương hiệu, thuế TNDN) nên KHÔNG gọi là lợi nhuận ròng.",
                        fontSize = 11.sp,
                        color = AdminMuted
                    )
                    if (eff.legacyUnallocatedCompletedCount > 0) {
                        Surface(color = Color(0xFFFFF8E1), shape = RoundedCornerShape(10.dp)) {
                            Text(
                                text = "Cảnh báo dữ liệu lịch sử: Có ${eff.legacyUnallocatedCompletedCount} đơn hoàn tất cũ (${adminMoney(eff.legacyUnallocatedGmvVnd.toDouble())}) thuộc diện legacy_unallocated (trước khi có snapshot phí). Các đơn này được tách riêng, không giả định 0đ hay trộn vào thu phí.",
                                fontSize = 11.sp,
                                color = Color(0xFFB45309),
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // BIỂU ĐỒ 1 & 2: THU PHÍ VS CHI PHÍ THEO NGÀY + LÃI ĐÓNG GÓP THEO NGÀY
            item {
                AdminPanel {
                    Text("Thu phí ròng vs Chi phí biến đổi theo ngày", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                    Text("Chạm cột ngày để xem số liệu khớp trực tiếp với tổng hợp kỳ", fontSize = 11.sp, color = AdminMuted)
                    AdminFeeVsCostBarsChart(
                        points = data.financeDaily,
                        selectedDate = selectedDailyDate,
                        onSelectDate = { selectedDailyDate = it }
                    )
                    data.financeDaily.firstOrNull { it.date == selectedDailyDate }?.let { day ->
                        Text(
                            text = "${day.date} · ${day.completedOrdersCount} đơn · Thu phí: ${adminMoney(day.netPlatformFeeRevenueVnd.toDouble())} · Chi phí: ${adminMoney(day.totalKnownVariableCostsVnd.toDouble())} · Lãi ĐG: ${adminMoney(day.provisionalContributionMarginVnd.toDouble())}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AdminBlue
                        )
                    }
                }
            }

            item {
                AdminPanel {
                    Text("Xu hướng Lãi đóng góp tạm tính theo ngày", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                    AdminDailyMarginLineChart(points = data.financeDaily, selectedDate = selectedDailyDate)
                }
            }

            // NHÓM 5 & BIỂU ĐỒ 4: CÔNG NỢ ĐỐI TÁC & DÒNG TIỀN THỰC TẾ
            item {
                AdminPanel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Công nợ đối tác & Dòng tiền thực tế", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = AdminInk)
                        TextButton(onClick = onPayments) { Text("Mở sổ đối soát →", fontSize = 12.sp) }
                    }
                    AdminPartnerPayablesBars(wc)
                    HorizontalDivider(color = Color(0xFFEDF1F7))
                    FinanceLineRow("Tiền thực thu vào quỹ trong kỳ (PayOS + nộp COD)", wc.actualCashCollectedInPeriodVnd)
                    FinanceLineRow("Tiền thực chi ra trong kỳ (Trả quán + Shipper + Hoàn)", wc.actualCashDisbursedInPeriodVnd)
                    FinanceLineRow("Chênh lệch cần đối soát", wc.reconciliationGapVnd, bold = true)
                    Text(
                        text = "Tiền COD chưa nộp đang do tài xế giữ hộ (khoản phải thu), không được tính là tiền mặt đã thu về ngân hàng của FoodHub.",
                        fontSize = 11.sp,
                        color = AdminMuted
                    )
                }
            }

            // HOẠT ĐỘNG HỆ THỐNG & LỐI TẮT
            item {
                AdminPanel {
                    Text("Trạng thái vận hành thời gian thực", fontWeight = FontWeight.Bold, color = AdminInk)
                    FinanceCountRow("Đơn đang chế biến / đang giao", data.shippingOrders.toString())
                    FinanceCountRow("Cửa hàng đang mở cửa", "${data.activeStores} / ${data.stores.size}")
                    FinanceCountRow("Tổng người dùng / Shipper", "${data.totalUsers} / ${data.totalShippers}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onPayments, modifier = Modifier.weight(1f)) { Text("Đối soát", fontSize = 12.sp) }
                        OutlinedButton(onClick = onPromotions, modifier = Modifier.weight(1f)) { Text("Voucher", fontSize = 12.sp) }
                        OutlinedButton(onClick = onUsers, modifier = Modifier.weight(1f)) { Text("Tài khoản", fontSize = 12.sp) }
                    }
                }
            }

            // ĐƠN GẦN ĐÂY — CHẠM ĐỂ XEM PHÂN BỔ TIỀN TỪNG ĐƠN
            item {
                Text("Phân bổ tiền theo từng đơn gần đây", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = AdminInk)
                Text("Chạm vào bất kỳ đơn nào để kiểm tra snapshot hoa hồng, phí giao, voucher & lãi đóng góp", style = MaterialTheme.typography.bodySmall, color = AdminMuted)
            }

            if (data.orders.isEmpty()) {
                item { AdminPanel { Text("Chưa có đơn hàng nào để hiển thị.", color = AdminMuted) } }
            } else {
                items(data.orders.take(10), key = { "fin-ord-${it.id}" }) { order ->
                    AdminPanel(Modifier.clickable { inspectOrderId = order.id }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "#${order.code.ifBlank { order.id }} · ${adminStatusLabel(order.status)} · ${order.paymentMethod}",
                                    color = AdminBlue,
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Text(
                                    text = order.restaurantName.ifBlank { "Nhà hàng đối tác" },
                                    color = AdminInk,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(order.time, style = MaterialTheme.typography.bodySmall, color = AdminMuted)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(adminMoney(order.totalPrice), color = AdminInk, fontWeight = FontWeight.Bold)
                                Text("Xem phân bổ →", fontSize = 11.sp, color = AdminBlue)
                            }
                        }
                    }
                }
            }
        }
    }

    inspectOrderId?.let { ordId ->
        OrderFinancialDetailDialog(
            orderId = ordId,
            onDismiss = { inspectOrderId = null },
            onUpdated = onRefresh
        )
    }

    if (showFeePolicyDialog) {
        FeePolicyManagementDialog(
            policies = data.feePolicies,
            stores = data.stores,
            onDismiss = { showFeePolicyDialog = false },
            onChanged = onRefresh
        )
    }

    if (showExportDialog && onExportCsv != null) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Xuất báo cáo tài chính (CSV UTF-8)", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Báo cáo xuất theo đúng khoảng ngày & bộ lọc đang chọn trên Dashboard:", fontSize = 12.sp, color = AdminMuted)
                    listOf(
                        "summary_daily" to "1. Tổng hợp tài chính theo ngày",
                        "orders" to "2. Chi tiết phân bổ tài chính từng đơn",
                        "merchant_settlements" to "3. Kỳ đối soát & công nợ Nhà hàng",
                        "driver_ledger" to "4. Sổ thu hộ COD & thù lao Shipper"
                    ).forEach { (typeCode, label) ->
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching { onExportCsv(typeCode) }
                                        .onSuccess { csvDto ->
                                            val contentStr = csvDto.resolvedCsv
                                            val outFile = File(context.cacheDir, csvDto.filename.ifBlank { "foodhub_${typeCode}.csv" })
                                            outFile.writeText(contentStr, Charsets.UTF_8)
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/csv"
                                                putExtra(Intent.EXTRA_SUBJECT, csvDto.filename)
                                                putExtra(Intent.EXTRA_TEXT, contentStr)
                                            }
                                            context.startActivity(Intent.createChooser(share, "Chia sẻ / Lưu ${csvDto.filename} (${csvDto.rowsCount} dòng)"))
                                            showExportDialog = false
                                        }
                                        .onFailure { err ->
                                            Toast.makeText(context, err.message ?: "Không xuất được CSV", Toast.LENGTH_LONG).show()
                                        }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(label, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun FinanceLineRow(label: String, amountVnd: Long, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = label,
            color = if (bold) AdminInk else AdminMuted,
            fontSize = if (bold) 14.sp else 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
        )
        val prefix = if (amountVnd < 0) "-" else ""
        Text(
            text = prefix + adminMoney(kotlin.math.abs(amountVnd).toDouble()),
            color = if (amountVnd < 0) Color(0xFFDC2626) else AdminInk,
            fontSize = if (bold) 14.sp else 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold
        )
    }
}

@Composable
private fun FinanceCountRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = AdminMuted, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = AdminInk, fontWeight = FontWeight.SemiBold)
    }
}

private fun adminStatusLabel(status: String) = when (status) {
    "PENDING_PAYMENT" -> "Chờ thanh toán"
    "PENDING" -> "Chờ xác nhận"
    "PROCESSING" -> "Đang chuẩn bị"
    "ACCEPTED" -> "Sẵn sàng giao"
    "SHIPPING" -> "Đang giao"
    "COMPLETED" -> "Giao thành công"
    "CANCELLED" -> "Đã hủy"
    else -> "Chưa xác định"
}
