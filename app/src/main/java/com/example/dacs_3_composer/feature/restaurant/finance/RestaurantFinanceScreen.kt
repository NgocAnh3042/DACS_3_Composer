package com.example.dacs_3_composer.feature.restaurant.finance

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.MerchantLedgerEntryDto
import com.example.dacs_3_composer.core.model.MerchantSettlementPeriodDto
import com.example.dacs_3_composer.core.model.OrderFinancialDetailDto
import com.example.dacs_3_composer.core.model.StoreFinanceOverviewDto
import com.example.dacs_3_composer.data.remote.FoodHubApiException
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class FinanceRangePreset(val label: String) {
    TODAY("Hôm nay"),
    LAST_7_DAYS("7 ngày"),
    THIS_MONTH("Tháng này"),
    CUSTOM("Tùy chọn")
}

@Composable
fun RestaurantFinanceScreen(
    workspaceViewModel: RestaurantWorkspaceViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspaceState by workspaceViewModel.uiState.collectAsState()
    val canViewFinance = workspaceState.store?.capabilities?.canViewFinance ?: !workspaceState.financePermissionDenied

    val today = remember { LocalDate.now(VN_ZONE) }
    val isoFmt = remember { DateTimeFormatter.ISO_LOCAL_DATE }

    var presetName by rememberSaveable { mutableStateOf(FinanceRangePreset.TODAY.name) }
    var customFrom by rememberSaveable { mutableStateOf(today.minusDays(6).format(isoFmt)) }
    var customTo by rememberSaveable { mutableStateOf(today.format(isoFmt)) }
    var showCustomDialog by remember { mutableStateOf(false) }

    val preset = remember(presetName) { FinanceRangePreset.valueOf(presetName) }
    val (fromDate, toDate) = remember(preset, customFrom, customTo, today) {
        when (preset) {
            FinanceRangePreset.TODAY -> today.format(isoFmt) to today.format(isoFmt)
            FinanceRangePreset.LAST_7_DAYS -> today.minusDays(6).format(isoFmt) to today.format(isoFmt)
            FinanceRangePreset.THIS_MONTH -> today.withDayOfMonth(1).format(isoFmt) to today.format(isoFmt)
            FinanceRangePreset.CUSTOM -> customFrom to customTo
        }
    }

    var financeData by remember { mutableStateOf<StoreFinanceOverviewDto?>(workspaceState.financeOverview) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var permissionDenied by remember { mutableStateOf(!canViewFinance) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var selectedEntryOrderId by remember { mutableStateOf<String?>(null) }
    var orderFinanceDetail by remember { mutableStateOf<OrderFinancialDetailDto?>(null) }
    var showInquiryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(fromDate, toDate, reloadNonce, canViewFinance) {
        if (!canViewFinance) {
            permissionDenied = true
            return@LaunchedEffect
        }
        isLoading = true
        errorMsg = null
        runCatching {
            FoodHubClient.getSingle<StoreFinanceOverviewDto>(
                "stores/mine/finance",
                mapOf("from" to fromDate, "to" to toDate)
            )
        }.onSuccess {
            financeData = it
            permissionDenied = false
        }.onFailure { err ->
            if (err is FoodHubApiException && err.statusCode == 403) {
                permissionDenied = true
            } else {
                errorMsg = FoodHubClient.extractReadableError(err, "Không tải được báo cáo tài chính.")
            }
        }
        isLoading = false
    }

    LaunchedEffect(selectedEntryOrderId) {
        orderFinanceDetail = null
        val oid = selectedEntryOrderId ?: return@LaunchedEffect
        runCatching {
            FoodHubClient.getSingle<OrderFinancialDetailDto>("orders/$oid/finance")
        }.onSuccess { orderFinanceDetail = it }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
    ) {
        // Header FoodHub Blue thống nhất
        RestTopHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Tài chính", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Kỳ đối soát: $fromDate → $toDate (+07:00)",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                }
                RestHeaderIconButton(
                    onClick = { reloadNonce++ },
                    contentDescription = "Làm mới",
                    enabled = !isLoading
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = Color.White, modifier = Modifier.size(21.dp))
                    }
                }
            }
        }

        if (!permissionDenied) {
            Surface(color = RestColors.Surface, modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(FinanceRangePreset.entries, key = { it.name }) { option ->
                        val selected = preset == option
                        FilterChip(
                            selected = selected,
                            onClick = {
                                if (option == FinanceRangePreset.CUSTOM) {
                                    showCustomDialog = true
                                } else {
                                    presetName = option.name
                                }
                            },
                            label = {
                                Text(
                                    option.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = RestColors.Surface,
                                labelColor = RestColors.InkSecondary,
                                selectedContainerColor = RestColors.Blue,
                                selectedLabelColor = Color.White
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = RestColors.Border,
                                selectedBorderColor = RestColors.Blue
                            )
                        )
                    }
                }
            }
            HorizontalDivider(color = RestColors.Divider)
        }

        when {
            permissionDenied -> {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    RestCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = RestColors.Amber)
                            Text("Không có quyền xem tài chính", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = RestColors.Ink)
                        }
                        Text(
                            "Tài khoản nhân viên của bạn chưa được chủ quán cấp quyền \"Xem tài chính\". Vui lòng liên hệ chủ cửa hàng nếu cần quyền này.",
                            fontSize = 13.sp,
                            color = RestColors.Muted
                        )
                    }
                }
            }
            isLoading && financeData == null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = RestColors.Blue)
                }
            }
            else -> {
                val fin = financeData
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (!errorMsg.isNullOrBlank()) {
                        item {
                            RestSyncWarningBanner(
                                message = errorMsg!!,
                                lastSyncedAt = workspaceState.lastSyncedAt,
                                onRetry = { reloadNonce++ }
                            )
                        }
                    }

                    if (fin != null) {
                        val period = fin.periodSummary
                        val allTime = fin.summary

                        // 1. Thẻ Hero FoodHub Blue + bóc tách đối soát
                        item(key = "finance-hero-summary") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                color = RestColors.Surface,
                                border = BorderStroke(1.dp, RestColors.Border)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                Brush.linearGradient(
                                                    colors = listOf(RestColors.Blue, RestColors.BlueDark)
                                                )
                                            )
                                            .padding(16.dp)
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "Thực nhận dự kiến trong kỳ",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color.White.copy(alpha = 0.90f)
                                                )
                                                Surface(
                                                    color = Color.White.copy(alpha = 0.18f),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Text(
                                                        text = "HH ${fin.activePolicy.commissionRatePercent}% · ${fin.activePolicy.policyCode}",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color.White,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = formatVnd(period.netPayableVnd),
                                                fontSize = 30.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = Color.White
                                            )
                                            Text(
                                                text = "Không bao gồm phí giao hàng (trả tài xế) và phí dịch vụ khách trả cho sàn.",
                                                fontSize = 12.sp,
                                                color = Color.White.copy(alpha = 0.85f)
                                            )
                                        }
                                    }

                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            BalanceBox("Đã chi trả", formatVnd(allTime.totalPaidVnd), RestColors.Green, Modifier.weight(1f))
                                            BalanceBox("Chờ chi trả", formatVnd(allTime.totalRemainingPayableVnd), RestColors.Amber, Modifier.weight(1f))
                                            BalanceBox("Đơn kỳ này", period.completedOrdersCount.toString(), RestColors.Ink, Modifier.weight(0.75f))
                                        }

                                        HorizontalDivider(color = RestColors.Divider)

                                        FinanceBreakdownRow("Tiền bán món trước giảm giá", period.itemsGrossVnd)
                                        if (period.merchantDiscountVnd > 0L) {
                                            FinanceBreakdownRow("Giảm giá do quán tài trợ", -period.merchantDiscountVnd)
                                        }
                                        FinanceBreakdownRow("Hoa hồng FoodHub", -period.commissionVnd)
                                        if (period.refundDeductionVnd > 0L) {
                                            FinanceBreakdownRow("Khấu trừ hoàn tiền quán chịu", -period.refundDeductionVnd)
                                        }
                                        if (period.adjustmentVnd != 0L) {
                                            FinanceBreakdownRow("Điều chỉnh đối soát", period.adjustmentVnd)
                                        }
                                        HorizontalDivider(color = RestColors.Divider)
                                        FinanceBreakdownRow("Thực nhận dự kiến trong kỳ", period.netPayableVnd, bold = true)

                                        if (period.legacyUnallocatedOrdersCount > 0) {
                                            Surface(color = RestColors.AmberSoft, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                                Text(
                                                    text = "Có ${period.legacyUnallocatedOrdersCount} đơn lịch sử chưa có snapshot hoa hồng (tổng tiền món ${formatVnd(period.legacyUnallocatedSubtotalVnd)}) — không tự áp lại tỷ lệ hoa hồng hiện tại.",
                                                    fontSize = 11.sp,
                                                    color = RestColors.Amber,
                                                    modifier = Modifier.padding(8.dp)
                                                )
                                            }
                                        }

                                        OutlinedButton(
                                            onClick = { showInquiryDialog = true },
                                            modifier = Modifier.fillMaxWidth().height(48.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, RestColors.Blue.copy(alpha = 0.45f))
                                        ) {
                                            Text("Gửi yêu cầu kiểm tra chênh lệch", fontWeight = FontWeight.Bold, color = RestColors.Blue)
                                        }
                                    }
                                }
                            }
                        }

                        // 2. Danh sách kỳ đối soát
                        item { RestSectionHeader(title = "Kỳ đối soát (${fin.periods.size})") }
                        if (fin.periods.isEmpty()) {
                            item {
                                RestCard {
                                    Text("Chưa phát sinh kỳ đối soát nào.", fontSize = 13.sp, color = RestColors.Muted)
                                }
                            }
                        } else {
                            item {
                                RestCard(contentPadding = PaddingValues(0.dp)) {
                                    fin.periods.forEachIndexed { idx, p ->
                                        SettlementPeriodRow(p)
                                        if (idx < fin.periods.lastIndex) {
                                            HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                        }
                                    }
                                }
                            }
                        }

                        // 3. Lịch sử chi trả (mã tham chiếu + thời điểm)
                        if (fin.payouts.isNotEmpty()) {
                            item { RestSectionHeader(title = "Lịch sử chi trả (${fin.payouts.size})") }
                            item {
                                RestCard(contentPadding = PaddingValues(0.dp)) {
                                    fin.payouts.forEachIndexed { idx, payout ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = "Mã tham chiếu: ${payout.referenceCode.ifBlank { "—" }}",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = RestColors.Ink
                                                )
                                                Text(
                                                    text = "Chi trả lúc ${formatDateTimeShortVn(payout.paidAt)} · ${payoutStatusLabel(payout.status)}",
                                                    fontSize = 12.sp,
                                                    color = RestColors.Muted
                                                )
                                            }
                                            Text(
                                                text = formatVnd(payout.amountVnd),
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (payout.amountVnd < 0) RestColors.Red else RestColors.Green
                                            )
                                        }
                                        if (idx < fin.payouts.lastIndex) {
                                            HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                        }
                                    }
                                }
                            }
                        }

                        // 4. Chi tiết các đơn tạo thành số tiền trong kỳ
                        item { RestSectionHeader(title = "Chi tiết đơn trong kỳ (${fin.recentEntries.size})") }
                        if (fin.recentEntries.isEmpty()) {
                            item {
                                RestCard {
                                    Text("Chưa có bút toán đơn hàng nào trong khoảng thời gian đã chọn.", fontSize = 13.sp, color = RestColors.Muted)
                                }
                            }
                        } else {
                            item {
                                RestCard(contentPadding = PaddingValues(0.dp)) {
                                    fin.recentEntries.forEachIndexed { idx, entry ->
                                        LedgerEntryRow(
                                            entry = entry,
                                            onClick = { entry.orderId?.let { selectedEntryOrderId = it } }
                                        )
                                        if (idx < fin.recentEntries.lastIndex) {
                                            HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                        }
                                    }
                                }
                            }
                        }

                        // 5. Yêu cầu kiểm tra chênh lệch đã gửi
                        if (fin.inquiries.isNotEmpty()) {
                            item { RestSectionHeader(title = "Yêu cầu kiểm tra đã gửi (${fin.inquiries.size})") }
                            item {
                                RestCard(contentPadding = PaddingValues(0.dp)) {
                                    fin.inquiries.forEachIndexed { idx, inq ->
                                        Column(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(inq.subject, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink, modifier = Modifier.weight(1f))
                                                Text(inq.status, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RestColors.Amber)
                                            }
                                            Text(inq.message, fontSize = 12.sp, color = RestColors.InkSecondary)
                                            if (!inq.adminReply.isNullOrBlank()) {
                                                Text("Phản hồi kế toán: ${inq.adminReply}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Green)
                                            }
                                        }
                                        if (idx < fin.inquiries.lastIndex) {
                                            HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    // Dialog chọn khoảng ngày tùy chọn
    if (showCustomDialog) {
        var fInput by remember { mutableStateOf(customFrom) }
        var tInput by remember { mutableStateOf(customTo) }
        val dateRegex = remember { Regex("^\\d{4}-\\d{2}-\\d{2}$") }
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            title = { Text("Chọn khoảng thời gian", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Nhập ngày theo định dạng YYYY-MM-DD (giờ Việt Nam +07:00).", fontSize = 12.sp, color = RestColors.Muted)
                    OutlinedTextField(value = fInput, onValueChange = { fInput = it.take(10) }, label = { Text("Từ ngày") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = tInput, onValueChange = { tInput = it.take(10) }, label = { Text("Đến ngày") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!dateRegex.matches(fInput.trim()) || !dateRegex.matches(tInput.trim()) || fInput.trim() > tInput.trim()) {
                            Toast.makeText(context, "Khoảng ngày chưa hợp lệ (YYYY-MM-DD).", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        customFrom = fInput.trim()
                        customTo = tInput.trim()
                        presetName = FinanceRangePreset.CUSTOM.name
                        showCustomDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text("Áp dụng") }
            },
            dismissButton = { TextButton(onClick = { showCustomDialog = false }) { Text("Hủy") } }
        )
    }

    // Chi tiết phân bổ 1 đơn (chỉ hiển thị thông tin quán được phân quyền — không bao giờ hiện biên lợi nhuận nội bộ)
    selectedEntryOrderId?.let { oid ->
        val det = orderFinanceDetail
        AlertDialog(
            onDismissRequest = { selectedEntryOrderId = null },
            title = { Text("Chi tiết đối soát đơn #${det?.orderCode?.ifBlank { oid } ?: oid}", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                if (det == null) {
                    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = RestColors.Blue)
                    }
                } else {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Chính sách khóa đơn: ${det.feePolicyCode.ifBlank { "Đơn lịch sử" }}", fontSize = 12.sp, color = RestColors.Muted)
                        FinanceBreakdownRow("Tiền bán món (gộp)", det.itemsGrossVnd)
                        if (det.merchantFundedDiscountVnd > 0) {
                            FinanceBreakdownRow("Giảm giá quán tài trợ", -det.merchantFundedDiscountVnd)
                        }
                        FinanceBreakdownRow("Hoa hồng FoodHub (${det.commissionRateBps / 100.0}%)", -det.merchantCommissionVnd)
                        HorizontalDivider(color = RestColors.Divider)
                        FinanceBreakdownRow("Quán thực nhận từ đơn này", det.merchantPayableVnd, bold = true)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectedEntryOrderId = null }) { Text("Đóng") } }
        )
    }

    // Dialog gửi yêu cầu kiểm tra chênh lệch
    if (showInquiryDialog) {
        var subject by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }
        val idemKey = remember { "inq-${UUID.randomUUID()}" }
        AlertDialog(
            onDismissRequest = { if (!sending) showInquiryDialog = false },
            title = { Text("Yêu cầu kiểm tra chênh lệch", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it.take(140) },
                        label = { Text("Tiêu đề") },
                        placeholder = { Text("VD: Kiểm tra kỳ đối soát tuần này") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = message,
                        onValueChange = { message = it.take(800) },
                        label = { Text("Mô tả mã đơn / số tiền cần đối chiếu *") },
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
                            Toast.makeText(context, "Vui lòng nhập nội dung tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        sending = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.post<Any>(
                                    "stores/mine/settlement-inquiries",
                                    mapOf(
                                        "subject" to subject.trim().ifBlank { "Kiểm tra chênh lệch đối soát" },
                                        "message" to message.trim(),
                                        "idempotencyKey" to idemKey
                                    )
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã gửi yêu cầu kiểm tra tới bộ phận đối soát.", Toast.LENGTH_SHORT).show()
                                showInquiryDialog = false
                                reloadNonce++
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            sending = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text(if (sending) "Đang gửi..." else "Gửi yêu cầu") }
            },
            dismissButton = { TextButton(onClick = { showInquiryDialog = false }, enabled = !sending) { Text("Hủy") } }
        )
    }
}

@Composable
private fun BalanceBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(RestColors.SurfaceSubtle)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(label, fontSize = 11.sp, color = RestColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FinanceBreakdownRow(label: String, amountVnd: Long, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            color = if (bold) RestColors.Ink else RestColors.InkSecondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatVnd(amountVnd),
            fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = when {
                amountVnd < 0L -> RestColors.Red
                bold -> RestColors.Blue
                else -> RestColors.Ink
            }
        )
    }
}

@Composable
private fun SettlementPeriodRow(p: MerchantSettlementPeriodDto) {
    val (statusText, bg, fg) = when (p.status.uppercase()) {
        "PAID" -> Triple("Đã chi trả", RestColors.GreenSoft, RestColors.Green)
        "PARTIALLY_PAID" -> Triple("Chi trả một phần", RestColors.BlueSoft, RestColors.Blue)
        "CLOSED_PENDING_PAYOUT" -> Triple("Chờ chi trả", RestColors.AmberSoft, RestColors.Amber)
        else -> Triple("Đang mở", RestColors.SurfaceSubtle, RestColors.InkSecondary)
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Kỳ ${p.periodCode}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
            Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
                Text(statusText, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = fg, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
            }
        }
        Text(
            text = "Thực nhận: ${formatVnd(p.netPayableVnd)} · Đã chi: ${formatVnd(p.paidAmountVnd)} · Còn chờ: ${formatVnd(p.remainingPayableVnd)}",
            fontSize = 12.sp,
            color = RestColors.Muted
        )
    }
}

@Composable
private fun LedgerEntryRow(entry: MerchantLedgerEntryDto, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !entry.orderId.isNullOrBlank(), onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (!entry.orderCode.isNullOrBlank()) "Đơn #${entry.orderCode}" else entry.description.trim(),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${formatDateTimeShortVn(entry.effectiveAt)} · Món ${formatVnd(entry.itemsGrossVnd)} · HH ${formatVnd(-entry.commissionVnd)}",
                fontSize = 11.sp,
                color = RestColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = formatVnd(entry.payableDeltaVnd),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (entry.payableDeltaVnd < 0) RestColors.Red else RestColors.Blue
            )
            if (!entry.orderId.isNullOrBlank()) {
                Text("Chi tiết →", fontSize = 11.sp, color = RestColors.Blue)
            }
        }
    }
}

private fun payoutStatusLabel(status: String): String = when (status.uppercase()) {
    "RECORDED_PAID" -> "Đã chuyển khoản"
    "REVERSED" -> "Đã hoàn tác"
    else -> status
}
