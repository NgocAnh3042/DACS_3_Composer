package com.example.dacs_3_composer.feature.admin.analytics.components

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.FeePolicyVersionDto
import com.example.dacs_3_composer.core.model.OrderFinancialDetailDto
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.StoreCommissionAgreementDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.admin.components.*
import kotlinx.coroutines.launch

@Composable
fun OrderFinancialDetailDialog(
    orderId: String,
    onDismiss: () -> Unit,
    onUpdated: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var detail by remember(orderId) { mutableStateOf<OrderFinancialDetailDto?>(null) }
    var isLoading by remember(orderId) { mutableStateOf(true) }
    var errorMsg by remember(orderId) { mutableStateOf<String?>(null) }

    var gatewayCostInput by remember(orderId) { mutableStateOf("") }
    var gatewayCostReason by remember(orderId) { mutableStateOf("") }
    var isSavingCost by remember(orderId) { mutableStateOf(false) }

    fun load() {
        scope.launch {
            isLoading = true
            errorMsg = null
            runCatching {
                FoodHubClient.getSingle<OrderFinancialDetailDto>("admin/finance/orders/$orderId")
            }.onSuccess { res ->
                detail = res
                gatewayCostInput = res.paymentProcessingCostVnd?.toString().orEmpty()
            }.onFailure { err ->
                errorMsg = FoodHubClient.extractReadableError(err)
            }
            isLoading = false
        }
    }

    LaunchedEffect(orderId) { load() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Phân bổ tài chính đơn #${detail?.orderCode?.ifBlank { orderId } ?: orderId}",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            when {
                isLoading -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), color = AdminBlue)
                        Text("Đang tải snapshot & sổ tài chính...")
                    }
                }
                errorMsg != null -> {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error)
                }
                detail != null -> {
                    val d = detail!!
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${d.storeName.ifBlank { "Nhà hàng #${d.storeId}" }} · Trạng thái: ${d.orderStatus.ifBlank { d.status }} · PTTT: ${d.paymentMethod}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AdminBlue
                        )

                        if (d.isLegacyUnallocated) {
                            Surface(color = Color(0xFFFFF8E1), shape = RoundedCornerShape(10.dp)) {
                                Text(
                                    text = d.message ?: "Đơn lịch sử trước nâng cấp (legacy_unallocated) — chưa có snapshot phân bổ phí, không gán 0đ giả.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFB45309),
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                            BreakdownRow("Tổng giá trị đơn khách trả", d.customerPayableVnd)
                        } else {
                            val commPct = d.commissionRateBps / 100.0
                            val drvPct = d.driverPayoutRateBps / 100.0
                            val merchDisc = d.merchantFundedItemDiscountVnd + d.merchantFundedShippingDiscountVnd
                            val grossPlatformFee = d.merchantCommissionVnd + d.customerServiceFeeGrossVnd + d.deliverySpreadVnd

                            Surface(color = Color(0xFFF0F5FD), shape = RoundedCornerShape(10.dp)) {
                                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "Chính sách chốt lúc đặt: ${d.feePolicyCode} · Trạng thái: ${d.recognitionState}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AdminBlue
                                    )
                                    Text(
                                        text = "Hoa hồng quán: $commPct% · Tỷ lệ trả shipper: $drvPct% · Đối soát quán: ${d.merchantSettlementStatus ?: "—"}",
                                        fontSize = 11.sp,
                                        color = AdminMuted
                                    )
                                }
                            }

                            Text("1. Tiền khách thanh toán & Quy mô món", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AdminInk)
                            BreakdownRow("Giá trị món (kèm tùy chọn)", d.itemsGrossVnd)
                            if (merchDisc > 0) BreakdownRow("Giảm giá quán tài trợ", -merchDisc)
                            if (d.platformFundedDiscountVnd > 0) BreakdownRow("Voucher FoodHub tài trợ", -d.platformFundedDiscountVnd)
                            BreakdownRow("Phí giao hàng khách trả", d.shippingFeeGrossVnd)
                            BreakdownRow("Phí dịch vụ khách hàng", d.customerServiceFeeGrossVnd)
                            if (d.taxAmountVnd > 0) BreakdownRow("Thuế GTGT", d.taxAmountVnd)
                            BreakdownRow("Tổng khách phải trả", d.customerPayableVnd, bold = true, highlight = AdminBlue)

                            HorizontalDivider()
                            Text("2. Phân bổ Đối tác vs Thu phí FoodHub", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AdminInk)
                            BreakdownRow("Cơ sở tính hoa hồng quán", d.commissionBaseVnd)
                            BreakdownRow("Hoa hồng nhà hàng ($commPct%)", d.merchantCommissionVnd, highlight = AdminBlue)
                            BreakdownRow("Phải trả ròng cho nhà hàng", d.merchantPayableVnd, bold = true)
                            BreakdownRow("Phải trả thù lao shipper ($drvPct%)", d.driverPayableVnd, bold = true)
                            BreakdownRow("Chênh lệch phí giao FoodHub giữ", d.deliverySpreadVnd, highlight = AdminBlue)
                            BreakdownRow("Tổng thu phí gộp FoodHub", grossPlatformFee, bold = true, highlight = AdminBlue)

                            HorizontalDivider()
                            Text("3. Chi phí biến đổi & Lãi đóng góp đơn", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AdminInk)
                            BreakdownRow("Chi phí voucher FoodHub chịu", d.platformFundedDiscountVnd)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Phí cổng thanh toán trực tuyến", fontSize = 12.sp, color = AdminMuted)
                                Text(
                                    text = if (d.paymentCostStatus.equals("KNOWN", ignoreCase = true)) {
                                        adminMoney((d.paymentProcessingCostVnd ?: 0L).toDouble())
                                    } else {
                                        "Chưa đối soát (UNKNOWN)"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (d.paymentCostStatus.equals("KNOWN", ignoreCase = true)) AdminInk else Color(0xFFD97706)
                                )
                            }
                            BreakdownRow("Lãi đóng góp tạm tính", d.provisionalContributionMarginVnd ?: 0L, bold = true)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Lãi đóng góp chốt", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AdminInk)
                                Text(
                                    text = d.finalContributionMarginVnd?.let { adminMoney(it.toDouble()) } ?: "Chờ đối soát phí cổng",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (d.finalContributionMarginVnd != null) Color(0xFF15803D) else Color(0xFFD97706)
                                )
                            }
                            Text(
                                text = "Kiểm tra cân bằng kế toán (delta = 0): ${d.balanceCheckDeltaVnd} đ",
                                fontSize = 11.sp,
                                color = if (d.balanceCheckDeltaVnd == 0L) Color(0xFF15803D) else MaterialTheme.colorScheme.error
                            )

                            if (d.paymentMethod.equals("PAYOS", ignoreCase = true) || d.paymentCostStatus.equals("UNKNOWN", ignoreCase = true)) {
                                HorizontalDivider()
                                Text("Đối soát phí cổng thanh toán thực tế:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                OutlinedTextField(
                                    value = gatewayCostInput,
                                    onValueChange = { gatewayCostInput = it.filter { ch -> ch.isDigit() }.take(9) },
                                    label = { Text("Phí cổng thực tế (VND)", fontSize = 12.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = gatewayCostReason,
                                    onValueChange = { gatewayCostReason = it.take(240) },
                                    label = { Text("Ghi chú / Mã bảng kê cổng TT", fontSize = 12.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    enabled = !isSavingCost,
                                    onClick = {
                                        val costVal = gatewayCostInput.toLongOrNull()
                                        if (costVal == null || costVal < 0L) {
                                            Toast.makeText(context, "Vui lòng nhập số phí cổng hợp lệ (>= 0).", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        isSavingCost = true
                                        scope.launch {
                                            runCatching {
                                                FoodHubClient.patch<Any>(
                                                    "admin/finance/orders/$orderId",
                                                    "payment-cost",
                                                    mapOf(
                                                        "paymentProcessingCostVnd" to costVal,
                                                        "reason" to gatewayCostReason.ifBlank { "Đối soát bảng kê cổng thanh toán" }
                                                    )
                                                )
                                            }.onSuccess {
                                                Toast.makeText(context, "Đã cập nhật phí cổng thanh toán!", Toast.LENGTH_SHORT).show()
                                                load()
                                                onUpdated()
                                            }.onFailure {
                                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                            }
                                            isSavingCost = false
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (isSavingCost) "Đang lưu..." else "Lưu phí cổng thanh toán", fontSize = 12.sp)
                                }
                            }
                        }

                        if (d.ledgerHistory.isNotEmpty()) {
                            HorizontalDivider()
                            Text("Sổ bút toán nền tảng (${d.ledgerHistory.size}):", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            d.ledgerHistory.forEach { e ->
                                Text(
                                    text = "• [${e.effectiveAt}] ${e.category} (${e.direction}): ${adminMoney(e.amountVnd.toDouble())}",
                                    fontSize = 11.sp,
                                    color = AdminMuted
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}

@Composable
fun FeePolicyManagementDialog(
    policies: List<FeePolicyVersionDto>,
    stores: List<RestaurantDetail>,
    onDismiss: () -> Unit,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0 = Chính sách chung, 1 = Hoa hồng riêng theo quán

    var newCode by remember { mutableStateOf("") }
    var newTitle by remember { mutableStateOf("") }
    var newCommPct by remember { mutableStateOf("10") }
    var newServiceFee by remember { mutableStateOf("2000") }
    var newDriverPct by remember { mutableStateOf("85") }
    var newReason by remember { mutableStateOf("") }
    var activateReason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    var selectedStoreId by remember { mutableStateOf(stores.firstOrNull()?.id.orEmpty()) }
    var storeAgreements by remember { mutableStateOf<List<StoreCommissionAgreementDto>>(emptyList()) }
    var customCommPct by remember { mutableStateOf("8") }
    var contractRef by remember { mutableStateOf("") }
    var customNote by remember { mutableStateOf("") }

    LaunchedEffect(selectedStoreId, tab) {
        if (tab == 1 && selectedStoreId.isNotBlank()) {
            runCatching {
                FoodHubClient.list<StoreCommissionAgreementDto>("admin/stores/$selectedStoreId/commission-agreements")
            }.onSuccess { storeAgreements = it }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Quản trị Chính sách phí & Hoa hồng", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Chính sách sàn", fontSize = 12.sp) })
                    FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Hoa hồng riêng quán", fontSize = 12.sp) })
                }

                if (tab == 0) {
                    Text(
                        text = "Quy tắc bất biến: Chính sách mới chỉ áp dụng cho đơn đặt từ thời điểm hiệu lực; không sửa ngược snapshot các đơn cũ.",
                        fontSize = 11.sp,
                        color = Color(0xFFB45309)
                    )
                    policies.forEach { pol ->
                        Surface(
                            color = if (pol.status.equals("ACTIVE", ignoreCase = true)) Color(0xFFE8F5E9) else Color(0xFFF5F8FC),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${pol.policyCode} · ${pol.status.uppercase()}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AdminInk)
                                Text(pol.title, fontSize = 12.sp, color = AdminMuted)
                                Text(
                                    text = "Hoa hồng quán: ${pol.merchantCommissionPercent}% · Phí DV khách: ${adminMoney(pol.customerServiceFeeFlatVnd.toDouble())} · Trả shipper: ${pol.driverPayoutPercent}%",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AdminBlue
                                )
                                Text("Hiệu lực từ: ${pol.effectiveFrom}", fontSize = 11.sp, color = AdminMuted)
                                if (!pol.status.equals("ACTIVE", ignoreCase = true) && !pol.status.equals("SUPERSEDED", ignoreCase = true)) {
                                    OutlinedTextField(
                                        value = activateReason,
                                        onValueChange = { activateReason = it.take(240) },
                                        label = { Text("Lý do phê duyệt kích hoạt *", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        enabled = !busy,
                                        onClick = {
                                            if (activateReason.trim().length < 5) {
                                                Toast.makeText(context, "Nhập lý do phê duyệt tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                                                return@Button
                                            }
                                            busy = true
                                            scope.launch {
                                                runCatching {
                                                    FoodHubClient.post<Any>(
                                                        "admin/fee-policies/${pol.id}/activate",
                                                        mapOf("reason" to activateReason.trim())
                                                    )
                                                }.onSuccess {
                                                    Toast.makeText(context, "Đã kích hoạt chính sách ${pol.policyCode}!", Toast.LENGTH_SHORT).show()
                                                    onChanged()
                                                }.onFailure {
                                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                                }
                                                busy = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                                    ) { Text("Phê duyệt & Kích hoạt ${pol.policyCode}", fontSize = 12.sp) }
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text("Tạo phiên bản chính sách mới (chờ duyệt):", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    OutlinedTextField(value = newCode, onValueChange = { newCode = it.uppercase().take(48) }, label = { Text("Mã phiên bản (VD: FH_PROMO_Q4)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newTitle, onValueChange = { newTitle = it.take(140) }, label = { Text("Tên chính sách") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = newCommPct, onValueChange = { newCommPct = it.take(5) }, label = { Text("% HH quán") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = newServiceFee, onValueChange = { newServiceFee = it.filter { c -> c.isDigit() }.take(7) }, label = { Text("Phí DV (đ)") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = newDriverPct, onValueChange = { newDriverPct = it.take(5) }, label = { Text("% Shipper") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(value = newReason, onValueChange = { newReason = it.take(240) }, label = { Text("Lý do ban hành *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(
                        enabled = !busy,
                        onClick = {
                            val commBps = ((newCommPct.toDoubleOrNull() ?: -1.0) * 100).toInt()
                            val drvBps = ((newDriverPct.toDoubleOrNull() ?: -1.0) * 100).toInt()
                            val srvFee = newServiceFee.toLongOrNull() ?: -1L
                            if (newCode.isBlank() || newReason.trim().length < 5 || commBps !in 0..5000 || drvBps !in 0..10000 || srvFee < 0) {
                                Toast.makeText(context, "Vui lòng kiểm tra mã chính sách, tỷ lệ % và lý do (>= 5 ký tự).", Toast.LENGTH_LONG).show()
                                return@Button
                            }
                            busy = true
                            scope.launch {
                                runCatching {
                                    FoodHubClient.post<Any>(
                                        "admin/fee-policies",
                                        mapOf(
                                            "policyCode" to newCode.trim(),
                                            "title" to newTitle.ifBlank { "Chính sách phí $newCode" },
                                            "merchantCommissionBps" to commBps,
                                            "customerServiceFeeFlatVnd" to srvFee,
                                            "driverPayoutBps" to drvBps,
                                            "status" to "pending_approval",
                                            "changeReason" to newReason.trim()
                                        )
                                    )
                                }.onSuccess {
                                    Toast.makeText(context, "Đã lưu phiên bản chính sách chờ phê duyệt!", Toast.LENGTH_SHORT).show()
                                    newCode = ""; newTitle = ""; newReason = ""
                                    onChanged()
                                }.onFailure {
                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                }
                                busy = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Lưu phiên bản chờ phê duyệt", fontSize = 12.sp) }
                } else {
                    Text("Chọn cửa hàng để xem/thiết lập hoa hồng riêng:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    stores.take(15).chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            pair.forEach { st ->
                                FilterChip(
                                    selected = selectedStoreId == st.id,
                                    onClick = { selectedStoreId = st.id },
                                    label = { Text(st.name, fontSize = 11.sp, maxLines = 1) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    storeAgreements.forEach { ag ->
                        Surface(color = Color(0xFFF5F8FC), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("HĐ: ${ag.contractReference ?: "#${ag.id}"} · ${ag.commissionPercent}% · ${ag.status}", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                if (ag.status.equals("PENDING_CONFIRMATION", ignoreCase = true)) {
                                    Button(
                                        enabled = !busy,
                                        onClick = {
                                            busy = true
                                            scope.launch {
                                                runCatching {
                                                    FoodHubClient.post<Any>("admin/commission-agreements/${ag.id}/confirm", mapOf("reason" to "Xác nhận biên bản thỏa thuận đối tác"))
                                                    FoodHubClient.list<StoreCommissionAgreementDto>("admin/stores/$selectedStoreId/commission-agreements")
                                                }.onSuccess {
                                                    storeAgreements = it
                                                    Toast.makeText(context, "Đã xác nhận thỏa thuận hoa hồng quán!", Toast.LENGTH_SHORT).show()
                                                }.onFailure {
                                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                                }
                                                busy = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
                                    ) { Text("Xác nhận hiệu lực thỏa thuận", fontSize = 11.sp) }
                                }
                            }
                        }
                    }

                    OutlinedTextField(value = customCommPct, onValueChange = { customCommPct = it.take(5) }, label = { Text("Tỷ lệ hoa hồng riêng (%)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = contractRef, onValueChange = { contractRef = it.take(90) }, label = { Text("Số hợp đồng / Biên bản") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = customNote, onValueChange = { customNote = it.take(240) }, label = { Text("Lý do áp dụng *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(
                        enabled = !busy && selectedStoreId.isNotBlank(),
                        onClick = {
                            val bps = ((customCommPct.toDoubleOrNull() ?: -1.0) * 100).toInt()
                            if (bps !in 0..5000 || customNote.trim().length < 5) {
                                Toast.makeText(context, "Nhập tỷ lệ hợp lệ (0–50%) và lý do tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            busy = true
                            scope.launch {
                                runCatching {
                                    FoodHubClient.post<Any>(
                                        "admin/stores/$selectedStoreId/commission-agreements",
                                        mapOf(
                                            "commissionBps" to bps,
                                            "contractReference" to contractRef.trim(),
                                            "note" to customNote.trim(),
                                            "status" to "pending_confirmation"
                                        )
                                    )
                                    FoodHubClient.list<StoreCommissionAgreementDto>("admin/stores/$selectedStoreId/commission-agreements")
                                }.onSuccess {
                                    storeAgreements = it
                                    Toast.makeText(context, "Đã tạo thỏa thuận hoa hồng (chờ xác nhận)!", Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                }
                                busy = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AdminBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Tạo thỏa thuận hoa hồng riêng", fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}

@Composable
private fun BreakdownRow(label: String, amountVnd: Long, bold: Boolean = false, highlight: Color? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            color = if (bold) AdminInk else AdminMuted
        )
        val sign = if (amountVnd < 0) "-" else ""
        Text(
            text = sign + adminMoney(kotlin.math.abs(amountVnd).toDouble()),
            fontSize = 12.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            color = highlight ?: if (amountVnd < 0) Color(0xFFDC2626) else AdminInk
        )
    }
}
