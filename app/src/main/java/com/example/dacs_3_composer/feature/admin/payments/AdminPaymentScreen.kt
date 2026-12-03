package com.example.dacs_3_composer.feature.admin.payments

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.DriverLedgerReportDto
import com.example.dacs_3_composer.core.model.MerchantSettlementBundleDto
import com.example.dacs_3_composer.core.model.MerchantSettlementPeriodDto
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.Payment
import com.example.dacs_3_composer.core.model.RefundRequestDto
import com.example.dacs_3_composer.core.model.User
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.admin.analytics.components.OrderFinancialDetailDialog
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.UUID

private val AdminBlue = Color(0xFF2159BC)
private val BgSoft = Color(0xFFF5F8FC)

private fun formatVnd(amount: Double): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount.toLong()) + " đ"

private fun formatTimeMs(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault()).format(Date(ms))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminPaymentScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Giao dịch, 1 = Hoàn tiền, 2 = Đối soát Quán, 3 = Công nợ Shipper
    var payments by remember { mutableStateOf<List<Payment>>(emptyList()) }
    var refundRequests by remember { mutableStateOf<List<RefundRequestDto>>(emptyList()) }
    var merchantBundle by remember { mutableStateOf(MerchantSettlementBundleDto()) }
    var driverLedger by remember { mutableStateOf(DriverLedgerReportDto()) }
    var selectedDriverIdFilter by remember { mutableStateOf("") }

    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var methodFilter by remember { mutableStateOf("ALL") }
    var statusFilter by remember { mutableStateOf("ALL") }
    var dateFrom by remember { mutableStateOf("") }
    var dateTo by remember { mutableStateOf("") }

    var linkedOrderDetail by remember { mutableStateOf<Order?>(null) }
    var financeOrderId by remember { mutableStateOf<String?>(null) }
    var isOrderLoading by remember { mutableStateOf(false) }
    var activeRefundDialog by remember { mutableStateOf<RefundRequestDto?>(null) }
    var payoutPeriodTarget by remember { mutableStateOf<MerchantSettlementPeriodDto?>(null) }
    var showClosePeriodDialogForStore by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showDriverReconcileDialog by remember { mutableStateOf(false) }

    fun loadData() {
        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                val queryMap = mutableMapOf<String, String>()
                if (methodFilter != "ALL") queryMap["method"] = methodFilter.lowercase()
                if (statusFilter != "ALL") queryMap["status"] = statusFilter.lowercase()
                if (dateFrom.trim().matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) queryMap["dateFrom"] = dateFrom.trim()
                if (dateTo.trim().matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) queryMap["dateTo"] = dateTo.trim()
                if (searchQuery.isNotBlank()) queryMap["q"] = searchQuery.trim()

                val loadedPayments = FoodHubClient.list<Payment>("payments", queryMap)
                val loadedRefunds = runCatching { FoodHubClient.list<RefundRequestDto>("refund-requests") }.getOrDefault(emptyList())
                val loadedMerchant = runCatching {
                    FoodHubClient.getSingle<MerchantSettlementBundleDto>("admin/merchant-settlements")
                }.getOrDefault(MerchantSettlementBundleDto())

                val drvQuery = if (selectedDriverIdFilter.isNotBlank()) mapOf("driverId" to selectedDriverIdFilter) else emptyMap()
                val loadedDrvLedger = runCatching {
                    FoodHubClient.getSingle<DriverLedgerReportDto>("drivers/ledger", drvQuery)
                }.getOrDefault(DriverLedgerReportDto())

                payments = loadedPayments
                refundRequests = loadedRefunds
                merchantBundle = loadedMerchant
                driverLedger = loadedDrvLedger
            } catch (e: Exception) {
                errorMessage = FoodHubClient.extractReadableError(e, "Không tải được dữ liệu đối soát.")
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(methodFilter, statusFilter, selectedDriverIdFilter) {
        loadData()
    }

    val pendingRefundCount = refundRequests.count { it.status in setOf("PENDING_REVIEW", "APPROVED") }

    Scaffold(
        containerColor = com.example.dacs_3_composer.feature.admin.components.AdminBackground,
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            com.example.dacs_3_composer.feature.admin.components.AdminTopHeader {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Thanh toán & Đối soát", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Color.White)
                        Text(
                            "Giao dịch, hoàn tiền, chi trả quán & công nợ shipper",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.86f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    com.example.dacs_3_composer.feature.admin.components.AdminHeaderIconButton(
                        onClick = { loadData() },
                        enabled = !isLoading
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Làm mới", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            ScrollableTabRow(selectedTabIndex = selectedTab, containerColor = Color.White, contentColor = AdminBlue, edgePadding = 8.dp) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Giao dịch (${payments.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        val badge = if (pendingRefundCount > 0) " ($pendingRefundCount chờ)" else " (${refundRequests.size})"
                        Text("Hoàn tiền$badge", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Đối soát Quán (${merchantBundle.storeBalances.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                )
                Tab(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    text = { Text("Công nợ Shipper", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                )
            }

            if (selectedTab == 0) {
                Surface(color = Color.White, shadowElevation = 1.dp) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Tìm mã đơn, mã GD PayOS, khách hàng, quán...", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                TextButton(onClick = { loadData() }) { Text("Lọc", fontWeight = FontWeight.Bold) }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(value = dateFrom, onValueChange = { dateFrom = it.take(10) }, label = { Text("Từ ngày (YYYY-MM-DD)", fontSize = 11.sp) }, singleLine = true, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
                            OutlinedTextField(value = dateTo, onValueChange = { dateTo = it.take(10) }, label = { Text("Đến ngày (YYYY-MM-DD)", fontSize = 11.sp) }, singleLine = true, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("ALL" to "Mọi PTTT", "PAYOS" to "PayOS Online", "CASH" to "Tiền mặt COD").forEach { (code, label) ->
                                item(key = "m-$code") {
                                    FilterChip(
                                        selected = methodFilter == code,
                                        onClick = { methodFilter = code },
                                        label = { Text(label, fontSize = 12.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AdminBlue, selectedLabelColor = Color.White)
                                    )
                                }
                            }
                            listOf("ALL" to "Mọi trạng thái", "PAID" to "Đã thu tiền", "PENDING" to "Chờ TT", "REFUND_PENDING" to "Chờ hoàn", "REFUNDED" to "Đã hoàn").forEach { (code, label) ->
                                item(key = "s-$code") {
                                    FilterChip(
                                        selected = statusFilter == code,
                                        onClick = { statusFilter = code },
                                        label = { Text(label, fontSize = 12.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF0F766E), selectedLabelColor = Color.White)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = AdminBlue)
                    }
                }
                errorMessage != null -> {
                    Column(modifier = Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(errorMessage!!, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { loadData() }, colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)) { Text("Thử lại") }
                    }
                }
                selectedTab == 0 -> {
                    if (payments.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text("Không có giao dịch nào khớp bộ lọc hiện tại.", color = Color.Gray)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(payments, key = { it.id }) { p ->
                                PaymentTransactionCard(
                                    payment = p,
                                    onViewOrder = {
                                        scope.launch {
                                            isOrderLoading = true
                                            runCatching { FoodHubClient.get<Order>("orders", p.orderId) }
                                                .onSuccess { linkedOrderDetail = it }
                                                .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                            isOrderLoading = false
                                        }
                                    },
                                    onViewFinance = { financeOrderId = p.orderId },
                                    onOpenRefund = {
                                        val found = refundRequests.firstOrNull { it.orderId == p.orderId }
                                        if (found != null) {
                                            activeRefundDialog = found
                                        } else if (p.paymentStatus == "PAID") {
                                            scope.launch {
                                                runCatching {
                                                    FoodHubClient.createObject(
                                                        "refund-requests",
                                                        mapOf("orderId" to p.orderId, "reason" to "Quản trị viên mở hồ sơ đối soát hoàn tiền từ bảng giao dịch")
                                                    )
                                                }.onSuccess {
                                                    Toast.makeText(context, "Đã mở hồ sơ yêu cầu hoàn tiền!", Toast.LENGTH_SHORT).show()
                                                    loadData()
                                                    selectedTab = 1
                                                }.onFailure {
                                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                selectedTab == 1 -> {
                    if (refundRequests.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text("Hiện chưa có yêu cầu hoàn tiền nào cần xử lý.", color = Color.Gray)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(refundRequests, key = { it.id }) { req ->
                                RefundRequestCard(
                                    req = req,
                                    onProcess = { activeRefundDialog = req },
                                    onViewOrder = { financeOrderId = req.orderId }
                                )
                            }
                        }
                    }
                }
                selectedTab == 2 -> {
                    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Text("Số dư công nợ phải trả theo Nhà hàng", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("Chốt kỳ tạo bản ghi closed_pending_payout; chỉ giảm công nợ khi ghi nhận lệnh chi thực tế có mã giao dịch.", fontSize = 11.sp, color = Color.Gray)
                        }
                        items(merchantBundle.storeBalances, key = { "sb-${it.storeId}" }) { sb ->
                            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(sb.storeName.ifBlank { "Nhà hàng #${sb.storeId}" }, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        Text("Chưa trả: ${formatVnd(sb.unpaidBalanceVnd.toDouble())}", fontWeight = FontWeight.Bold, color = AdminBlue)
                                    }
                                    Text(
                                        text = "Tiền món: ${formatVnd(sb.itemsGrossVnd.toDouble())} · HH FoodHub: ${formatVnd(sb.commissionVnd.toDouble())} · Đã chi: ${formatVnd(sb.totalPaidNetVnd.toDouble())}",
                                        fontSize = 12.sp,
                                        color = Color.DarkGray
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        OutlinedButton(
                                            onClick = { showClosePeriodDialogForStore = sb.storeId to sb.storeName },
                                            shape = RoundedCornerShape(8.dp)
                                        ) { Text("Chốt kỳ đối soát", fontSize = 12.sp) }
                                    }
                                }
                            }
                        }

                        if (merchantBundle.periods.isNotEmpty()) {
                            item {
                                Text("Các kỳ đối soát đã chốt (${merchantBundle.periods.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            }
                            items(merchantBundle.periods, key = { "mp-${it.id}" }) { per ->
                                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${per.storeName} · ${per.periodCode}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Text(per.status.uppercase(), fontWeight = FontWeight.Bold, fontSize = 11.sp, color = AdminBlue)
                                        }
                                        Text("Khoảng kỳ: ${per.periodStart} → ${per.periodEnd}", fontSize = 12.sp, color = Color.Gray)
                                        Text(
                                            text = "Phải trả ròng: ${formatVnd(per.netPayableVnd.toDouble())} · Đã chi: ${formatVnd(per.paidAmountVnd.toDouble())} · Còn lại: ${formatVnd(per.remainingPayableVnd.toDouble())}",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AdminBlue
                                        )
                                        if (per.remainingPayableVnd > 0) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                Button(
                                                    onClick = { payoutPeriodTarget = per },
                                                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) { Text("Ghi nhận chi trả", fontSize = 12.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (merchantBundle.inquiries.isNotEmpty()) {
                            item {
                                Text("Yêu cầu kiểm tra chênh lệch từ Nhà hàng (${merchantBundle.inquiries.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color(0xFFB45309))
                            }
                            items(merchantBundle.inquiries, key = { "inq-${it.id}" }) { inq ->
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${inq.storeName} · ${inq.subject} (${inq.status})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text(inq.message, fontSize = 12.sp, color = Color.DarkGray)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val sum = driverLedger.summary
                    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Tổng hợp Sổ công nợ & Thu hộ COD Shipper", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    val knownDrivers = remember(driverLedger) {
                                        (driverLedger.settlementPeriods.map { it.driverId to it.driverName.ifBlank { "Tài xế #${it.driverId}" } } +
                                            driverLedger.entries.map { it.driverId to "Tài xế #${it.driverId}" })
                                            .filter { it.first.isNotBlank() }
                                            .distinctBy { it.first }
                                    }
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        item {
                                            FilterChip(
                                                selected = selectedDriverIdFilter.isBlank(),
                                                onClick = { selectedDriverIdFilter = "" },
                                                label = { Text("Tất cả Shipper", fontSize = 12.sp) }
                                            )
                                        }
                                        items(knownDrivers, key = { "drv-${it.first}" }) { (dId, dLabel) ->
                                            FilterChip(
                                                selected = selectedDriverIdFilter == dId,
                                                onClick = { selectedDriverIdFilter = dId },
                                                label = { Text(dLabel, fontSize = 12.sp) }
                                            )
                                        }
                                    }
                                    Text("Số chuyến hoàn tất: ${sum.completedTrips} · Phí giao khách trả: ${formatVnd(sum.shippingFeeCustomerPaid)}", fontSize = 12.sp)
                                    Text("Tổng thù lao shipper tích lũy: ${formatVnd(sum.driverEarning)}", fontSize = 12.sp)
                                    Text("COD chưa nộp về FoodHub (phải thu): ${formatVnd(sum.driverPayableToPlatform)}", fontWeight = FontWeight.Bold, color = Color(0xFFD97706))
                                    Text("Thù lao FoodHub còn nợ shipper (phải trả): ${formatVnd(sum.platformPayableToDriver)}", fontWeight = FontWeight.Bold, color = AdminBlue)
                                    Button(
                                        onClick = { showDriverReconcileDialog = true },
                                        colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Ghi nhận Nộp COD / Chi trả thù lao / Đảo bút toán")
                                    }
                                }
                            }
                        }

                        items(driverLedger.entries.take(40), key = { "dle-${it.id}" }) { e ->
                            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("#${e.id} · ${e.entryType} · Tài xế #${e.driverId}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text(e.createdAt, fontSize = 11.sp, color = Color.Gray)
                                    }
                                    Text(e.description, fontSize = 12.sp, color = Color.DarkGray)
                                    Text(
                                        text = "Δ Phải thu COD: ${formatVnd(e.driverPayableDelta)} · Δ Phải trả Shipper: ${formatVnd(e.platformPayableDelta)}" +
                                            (e.referenceCode?.let { " · Mã GD: $it" } ?: ""),
                                        fontSize = 11.sp,
                                        color = AdminBlue,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (isOrderLoading) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = AdminBlue)
                    Text("Đang tải chi tiết đơn hàng liên kết...")
                }
            }
        )
    }

    financeOrderId?.let { ordId ->
        OrderFinancialDetailDialog(
            orderId = ordId,
            onDismiss = { financeOrderId = null },
            onUpdated = { loadData() }
        )
    }

    linkedOrderDetail?.let { ord ->
        AlertDialog(
            onDismissRequest = { linkedOrderDetail = null },
            title = { Text("Đơn liên kết #${ord.code.ifBlank { ord.id }}", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Quán: ${ord.restaurantName}", fontWeight = FontWeight.SemiBold)
                    Text("Khách hàng: ${ord.customerName} (${ord.customerPhone})")
                    Text("Địa chỉ: ${ord.customerAddress}", fontSize = 13.sp)
                    Text("Trạng thái đơn: ${ord.status} · Thanh toán: ${ord.paymentStatus} (${ord.paymentMethod})", fontSize = 13.sp, color = AdminBlue)
                    HorizontalDivider()
                    ord.items.forEach { it ->
                        val optText = if (it.optionsSummary.isNotBlank()) " (${it.optionsSummary})" else ""
                        Text("• ${it.quantity}x ${it.name}$optText — ${formatVnd(it.price * it.quantity)}", fontSize = 13.sp)
                    }
                    HorizontalDivider()
                    Text("Tổng thanh toán: ${formatVnd(ord.totalPrice)}", fontWeight = FontWeight.Bold, color = AdminBlue)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = ord.id
                    linkedOrderDetail = null
                    financeOrderId = id
                }) { Text("Xem phân bổ tài chính") }
            },
            dismissButton = {
                TextButton(onClick = { linkedOrderDetail = null }) { Text("Đóng") }
            }
        )
    }

    activeRefundDialog?.let { req ->
        ProcessRefundDialog(
            req = req,
            onDismiss = { activeRefundDialog = null },
            onSubmit = { targetStatus, refundAmount, refundScope, merchantBorne, platformBorne, referenceCode, note ->
                scope.launch {
                    val payload = mutableMapOf<String, Any?>(
                        "status" to targetStatus,
                        "amount" to refundAmount,
                        "refundScope" to refundScope,
                        "refundReference" to referenceCode,
                        "note" to note
                    )
                    if (refundScope == "SPLIT") {
                        payload["merchantBorneVnd"] = merchantBorne
                        payload["platformBorneVnd"] = platformBorne
                    }
                    runCatching {
                        FoodHubClient.updateObject("refund-requests", req.id, payload)
                    }.onSuccess {
                        Toast.makeText(context, "Đã cập nhật trạng thái & phân bổ hoàn tiền!", Toast.LENGTH_SHORT).show()
                        activeRefundDialog = null
                        loadData()
                    }.onFailure {
                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    showClosePeriodDialogForStore?.let { (storeId, storeName) ->
        var periodStart by remember(storeId) { mutableStateOf(LocalDate.now().withDayOfMonth(1).toString()) }
        var periodEnd by remember(storeId) { mutableStateOf(LocalDate.now().toString()) }
        var note by remember(storeId) { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!saving) showClosePeriodDialogForStore = null },
            title = { Text("Chốt kỳ đối soát: $storeName", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Kỳ chốt sẽ gom các bút toán chưa tất toán vào trạng thái closed_pending_payout (chờ chi trả thực tế).", fontSize = 12.sp, color = Color.Gray)
                    OutlinedTextField(value = periodStart, onValueChange = { periodStart = it.take(10) }, label = { Text("Từ ngày (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = periodEnd, onValueChange = { periodEnd = it.take(10) }, label = { Text("Đến ngày (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = note, onValueChange = { note = it.take(240) }, label = { Text("Ghi chú kỳ đối soát") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.post<Any>(
                                    "admin/merchant-settlements",
                                    mapOf("storeId" to storeId.toIntOrNull(), "periodStart" to periodStart.trim(), "periodEnd" to periodEnd.trim(), "note" to note.trim())
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã chốt kỳ đối soát chờ chi trả!", Toast.LENGTH_SHORT).show()
                                showClosePeriodDialogForStore = null
                                loadData()
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            saving = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                ) { Text("Xác nhận chốt kỳ") }
            },
            dismissButton = {
                TextButton(onClick = { showClosePeriodDialogForStore = null }, enabled = !saving) { Text("Đóng") }
            }
        )
    }

    payoutPeriodTarget?.let { per ->
        var amountInput by remember(per.id) { mutableStateOf(per.remainingPayableVnd.toString()) }
        var refCode by remember(per.id) { mutableStateOf("") }
        var note by remember(per.id) { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        val idemKey = remember(per.id) { "mpay_${per.id}_${UUID.randomUUID()}" }

        AlertDialog(
            onDismissRequest = { if (!saving) payoutPeriodTarget = null },
            title = { Text("Chi trả kỳ ${per.periodCode} · ${per.storeName}", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Còn phải chi tối đa: ${formatVnd(per.remainingPayableVnd.toDouble())}", fontWeight = FontWeight.SemiBold, color = AdminBlue)
                    OutlinedTextField(value = amountInput, onValueChange = { amountInput = it.filter { c -> c.isDigit() }.take(11) }, label = { Text("Số tiền chi thực tế (VND) *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = refCode, onValueChange = { refCode = it.take(120) }, label = { Text("Mã giao dịch ngân hàng / UNC *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = note, onValueChange = { note = it.take(240) }, label = { Text("Ghi chú đối soát") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    onClick = {
                        val amt = amountInput.toLongOrNull() ?: 0L
                        if (amt <= 0L || refCode.trim().length < 3) {
                            Toast.makeText(context, "Nhập số tiền hợp lệ và mã giao dịch ngân hàng (>= 3 ký tự).", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        saving = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.post<Any>(
                                    "admin/merchant-settlements/${per.id}/payouts",
                                    mapOf(
                                        "idempotencyKey" to idemKey,
                                        "amountVnd" to amt,
                                        "referenceCode" to refCode.trim(),
                                        "paymentChannel" to "bank_transfer",
                                        "note" to note.trim()
                                    )
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã ghi nhận lệnh chi trả nhà hàng!", Toast.LENGTH_SHORT).show()
                                payoutPeriodTarget = null
                                loadData()
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            saving = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                ) { Text("Lưu lệnh chi") }
            },
            dismissButton = {
                TextButton(onClick = { payoutPeriodTarget = null }, enabled = !saving) { Text("Đóng") }
            }
        )
    }

    if (showDriverReconcileDialog) {
        var driverIdInput by remember { mutableStateOf(driverLedger.entries.firstOrNull()?.driverId.orEmpty()) }
        var action by remember { mutableStateOf("remit_cod") }
        var amountInput by remember { mutableStateOf("") }
        var reversalEntryId by remember { mutableStateOf("") }
        var refCode by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        val idemKey = remember { "drvrec_${UUID.randomUUID()}" }

        AlertDialog(
            onDismissRequest = { if (!saving) showDriverReconcileDialog = false },
            title = { Text("Đối soát Shipper (Chống ghi trùng)", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = driverIdInput, onValueChange = { driverIdInput = it.filter { c -> c.isDigit() }.take(9) }, label = { Text("Mã hồ sơ Tài xế (drivers.id) *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "remit_cod" to "Thu nộp COD",
                            "payout_driver" to "Chi trả thù lao",
                            "incentive" to "Thưởng hỗ trợ",
                            "reversal" to "Đảo bút toán"
                        ).forEach { (act, lb) ->
                            item(key = act) {
                                FilterChip(selected = action == act, onClick = { action = act }, label = { Text(lb, fontSize = 11.sp) })
                            }
                        }
                    }
                    if (action == "reversal") {
                        OutlinedTextField(value = reversalEntryId, onValueChange = { reversalEntryId = it.filter { c -> c.isDigit() }.take(10) }, label = { Text("ID bút toán cần đảo *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    } else {
                        OutlinedTextField(value = amountInput, onValueChange = { amountInput = it.filter { c -> c.isDigit() }.take(11) }, label = { Text("Số tiền (VND) *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    OutlinedTextField(value = refCode, onValueChange = { refCode = it.take(120) }, label = { Text("Mã chứng từ / biên nhận *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = note, onValueChange = { note = it.take(240) }, label = { Text("Ghi chú kiểm toán *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    onClick = {
                        val dId = driverIdInput.toIntOrNull() ?: 0
                        if (dId <= 0 || refCode.trim().length < 2) {
                            Toast.makeText(context, "Nhập mã hồ sơ tài xế và mã chứng từ hợp lệ.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        saving = true
                        scope.launch {
                            val payload = mutableMapOf<String, Any?>(
                                "idempotencyKey" to idemKey,
                                "driverId" to dId,
                                "action" to action,
                                "referenceCode" to refCode.trim(),
                                "note" to note.trim()
                            )
                            if (action == "reversal") {
                                payload["reversalOfEntryId"] = reversalEntryId.toIntOrNull() ?: 0
                            } else {
                                payload["amount"] = amountInput.toLongOrNull() ?: 0L
                            }
                            runCatching {
                                FoodHubClient.post<Any>("drivers/reconcile", payload)
                            }.onSuccess {
                                Toast.makeText(context, "Đã ghi nhận đối soát Shipper thành công!", Toast.LENGTH_SHORT).show()
                                showDriverReconcileDialog = false
                                loadData()
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            saving = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                ) { Text("Xác nhận lưu") }
            },
            dismissButton = {
                TextButton(onClick = { showDriverReconcileDialog = false }, enabled = !saving) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun PaymentTransactionCard(
    payment: Payment,
    onViewOrder: () -> Unit,
    onViewFinance: () -> Unit,
    onOpenRefund: () -> Unit
) {
    val statusColor = when (payment.paymentStatus) {
        "PAID" -> Color(0xFF16A34A)
        "REFUNDED" -> Color(0xFF7C3AED)
        "PROCESSING", "PENDING" -> Color(0xFFD97706)
        else -> Color(0xFFDC2626)
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onViewFinance() },
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Đơn #${payment.orderCode.ifBlank { payment.orderId }} · ${payment.paymentMethod}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFF111827)
                )
                Surface(color = statusColor.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = payment.paymentStatus,
                        color = statusColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "${payment.customerName.ifBlank { "Khách hàng" }} → ${payment.storeName.ifBlank { "Nhà hàng" }}",
                    fontSize = 13.sp,
                    color = Color(0xFF4B5563),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(formatVnd(payment.amount), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = AdminBlue)
            }
            Text(
                text = "Trạng thái đơn: ${payment.orderStatus.ifBlank { "—" }} · Thời gian: ${formatTimeMs(payment.createdAt)}",
                fontSize = 12.sp,
                color = Color.Gray
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onViewFinance) { Text("Phân bổ phí", fontSize = 12.sp, color = AdminBlue) }
                TextButton(onClick = onViewOrder) { Text("Xem đơn", fontSize = 12.sp) }
                if (payment.paymentStatus == "PAID" || !payment.refundRequestId.isNullOrBlank()) {
                    TextButton(onClick = onOpenRefund) {
                        Text(
                            if (payment.refundRequestId != null) "Xử lý hoàn tiền" else "Mở hoàn tiền",
                            fontSize = 12.sp,
                            color = Color(0xFFC2410C)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RefundRequestCard(
    req: RefundRequestDto,
    onProcess: () -> Unit,
    onViewOrder: () -> Unit
) {
    val badgeColor = when (req.status) {
        "REFUNDED" -> Color(0xFF16A34A)
        "APPROVED" -> Color(0xFF2563EB)
        "REJECTED" -> Color(0xFFDC2626)
        else -> Color(0xFFD97706)
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("YC Hoàn tiền #${req.id} · Đơn #${req.orderCode}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Surface(color = badgeColor.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                    Text(req.status, color = badgeColor, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            Text("Số tiền cần đối soát: ${formatVnd(req.amount)} (${req.paymentMethod})", fontWeight = FontWeight.Bold, color = AdminBlue)
            Text("Khách: ${req.customerName} (${req.customerPhone}) · Quán: ${req.storeName}", fontSize = 13.sp)
            Text("Nguồn: ${req.triggerSource} · Lý do: ${req.reason}", fontSize = 12.sp, color = Color(0xFF374151))
            if (!req.refundReference.isNullOrBlank()) {
                Text("Bằng chứng / Mã GD hoàn: ${req.refundReference}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF16A34A))
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onViewOrder) { Text("Phân bổ đơn") }
                Button(
                    onClick = onProcess,
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(if (req.status in setOf("REFUNDED", "REJECTED")) "Xem nhật ký" else "Duyệt / Hoàn tiền", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ProcessRefundDialog(
    req: RefundRequestDto,
    onDismiss: () -> Unit,
    onSubmit: (
        status: String,
        refundAmount: Long,
        refundScope: String,
        merchantBorne: Long,
        platformBorne: Long,
        referenceCode: String,
        note: String
    ) -> Unit
) {
    val context = LocalContext.current
    val finalized = req.status in setOf("REFUNDED", "REJECTED")
    var actionStatus by remember(req.id) { mutableStateOf("REFUNDED") }
    var amountInput by remember(req.id) { mutableStateOf(req.amount.toLong().toString()) }
    var refundScope by remember(req.id) { mutableStateOf("PLATFORM_FAULT") }
    var merchantBorneInput by remember(req.id) { mutableStateOf("0") }
    var platformBorneInput by remember(req.id) { mutableStateOf(req.amount.toLong().toString()) }
    var referenceCode by remember(req.id) { mutableStateOf(req.refundReference.orEmpty()) }
    var note by remember(req.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hồ sơ hoàn tiền #${req.id} · Đơn #${req.orderCode}", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Tối đa được hoàn: ${formatVnd(req.amount)} · Mã GD gốc: ${req.gatewayTxnId ?: req.paymentLinkId ?: "—"}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text("Lý do: ${req.reason}", fontSize = 12.sp)

                if (req.logs.isNotEmpty()) {
                    Text("Lịch sử đối soát:", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    req.logs.forEach { l ->
                        Surface(color = Color(0xFFF3F4F6), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text("${l.createdAt} · ${l.actorName} → ${l.toStatus}", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                if (l.note.isNotBlank()) Text(l.note, fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (!finalized) {
                    HorizontalDivider()
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("APPROVED" to "Duyệt chờ", "REFUNDED" to "Đã hoàn", "REJECTED" to "Từ chối").forEach { (st, lb) ->
                            FilterChip(selected = actionStatus == st, onClick = { actionStatus = st }, label = { Text(lb, fontSize = 11.sp) })
                        }
                    }
                    OutlinedTextField(
                        value = amountInput,
                        onValueChange = { amountInput = it.filter { c -> c.isDigit() }.take(10) },
                        label = { Text("Số tiền hoàn thực tế (hỗ trợ hoàn 1 phần) *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Bên chịu chi phí bồi hoàn:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "PLATFORM_FAULT" to "FoodHub chịu",
                            "MERCHANT_FAULT" to "Quán chịu (khấu trừ)",
                            "BEFORE_PREP" to "Hủy trước chế biến",
                            "SPLIT" to "Chia sẻ trách nhiệm"
                        ).forEach { (sc, lb) ->
                            item(key = sc) {
                                FilterChip(selected = refundScope == sc, onClick = { refundScope = sc }, label = { Text(lb, fontSize = 11.sp) })
                            }
                        }
                    }
                    if (refundScope == "SPLIT") {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(value = merchantBorneInput, onValueChange = { merchantBorneInput = it.filter { c -> c.isDigit() } }, label = { Text("Quán chịu (đ)") }, singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(value = platformBorneInput, onValueChange = { platformBorneInput = it.filter { c -> c.isDigit() } }, label = { Text("Sàn chịu (đ)") }, singleLine = true, modifier = Modifier.weight(1f))
                        }
                    }
                    if (actionStatus == "REFUNDED") {
                        OutlinedTextField(
                            value = referenceCode,
                            onValueChange = { referenceCode = it.take(160) },
                            label = { Text("Mã giao dịch / Bằng chứng hoàn tiền *") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(450) },
                        label = { Text("Ghi chú đối soát bắt buộc *") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            if (!finalized) {
                Button(
                    onClick = {
                        val amt = amountInput.toLongOrNull() ?: 0L
                        if (amt <= 0L || amt > req.amount.toLong()) {
                            Toast.makeText(context, "Số tiền hoàn phải > 0 và không vượt số tiền đã thu!", Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        if (note.trim().length < 3) {
                            Toast.makeText(context, "Nhập ghi chú đối soát tối thiểu 3 ký tự.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        if (actionStatus == "REFUNDED" && referenceCode.trim().length < 3) {
                            Toast.makeText(context, "Bắt buộc nhập Mã giao dịch hoàn tiền!", Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        onSubmit(
                            actionStatus,
                            amt,
                            refundScope,
                            merchantBorneInput.toLongOrNull() ?: 0L,
                            platformBorneInput.toLongOrNull() ?: 0L,
                            referenceCode.trim(),
                            note.trim()
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                ) { Text("Xác nhận lưu") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}
