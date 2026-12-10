package com.example.dacs_3_composer.feature.restaurant.manage

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Promotion
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.*
import kotlinx.coroutines.launch

@Composable
fun RestaurantVouchersScreen(
    canManageVouchers: Boolean,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var vouchers by remember { mutableStateOf<List<Promotion>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingTarget by remember { mutableStateOf<Promotion?>(null) }
    var deletingTarget by remember { mutableStateOf<Promotion?>(null) }

    fun loadVouchers() {
        scope.launch {
            isLoading = true
            runCatching { FoodHubClient.list<Promotion>("stores/mine/vouchers") }
                .onSuccess { vouchers = it }
                .onFailure {
                    Toast.makeText(
                        context,
                        FoodHubClient.extractReadableError(it, "Không tải được danh sách voucher của quán."),
                        Toast.LENGTH_LONG
                    ).show()
                }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { loadVouchers() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
    ) {
        RestTopHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RestHeaderIconButton(onClick = onBackClick, contentDescription = "Quay lại") {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Voucher của quán", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "${vouchers.count { it.status.equals("active", true) }} đang chạy · ${vouchers.size} mã của quán",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                }
                if (canManageVouchers) {
                    Button(
                        onClick = { showCreateDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = RestColors.Blue),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Tạo mã", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (isLoading && vouchers.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RestColors.Blue)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "merchant-voucher-info") {
                    Surface(
                        color = RestColors.BlueSoft,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, RestColors.Blue.copy(alpha = 0.25f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.LocalOffer, contentDescription = null, tint = RestColors.Blue, modifier = Modifier.size(20.dp))
                            Text(
                                text = "Mã do quán tài trợ chỉ áp dụng tại cửa hàng của bạn, tự động hiển thị trên Trang quán & Trang chủ Khách hàng và được hạch toán riêng trong sổ tài chính.",
                                fontSize = 12.sp,
                                color = RestColors.InkSecondary
                            )
                        }
                    }
                }

                if (vouchers.isEmpty()) {
                    item(key = "merchant-voucher-empty") {
                        RestEmptyStateCard(
                            icon = Icons.Default.ConfirmationNumber,
                            title = "Quán chưa có mã giảm giá nào",
                            subtitle = "Tạo mã giảm theo % hoặc số tiền cố định để thu hút khách đặt đơn từ quán của bạn.",
                            actionLabel = if (canManageVouchers) "Tạo mã giảm giá đầu tiên" else null,
                            onActionClick = if (canManageVouchers) { { showCreateDialog = true } } else null
                        )
                    }
                } else {
                    itemsIndexed(vouchers, key = { idx, v -> "mv-${v.id}-$idx" }) { _, v ->
                        val isActive = v.status.equals("active", ignoreCase = true)
                        val discountSummary = when (v.type.lowercase()) {
                            "percentage" -> "Giảm ${v.value.toInt()}%" + (if (v.maxDiscount > 0) " (tối đa ${formatVnd(v.maxDiscount)})" else "")
                            "free_shipping" -> "Hỗ trợ phí giao ${formatVnd(v.value)}"
                            else -> "Giảm ${formatVnd(v.value)}"
                        }
                        RestCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(8.dp)) {
                                        Text(
                                            text = v.code,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = RestColors.Blue,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                    Surface(
                                        color = if (isActive) RestColors.GreenSoft else RestColors.AmberSoft,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text(
                                            text = if (isActive) "Đang chạy" else "Tạm dừng",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isActive) RestColors.Green else RestColors.Amber,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }

                                if (canManageVouchers) {
                                    Switch(
                                        checked = isActive,
                                        enabled = !isSaving,
                                        onCheckedChange = { checked ->
                                            scope.launch {
                                                isSaving = true
                                                runCatching {
                                                    FoodHubClient.update(
                                                        "stores/mine/vouchers",
                                                        v.id,
                                                        mapOf("status" to if (checked) "active" else "expired")
                                                    )
                                                }.onSuccess { loadVouchers() }
                                                    .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
                                                isSaving = false
                                            }
                                        },
                                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = RestColors.Blue)
                                    )
                                }
                            }

                            Text(
                                text = v.title.ifBlank { discountSummary },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = RestColors.Ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            Text(
                                text = "$discountSummary · Đơn từ ${formatVnd(v.minOrderValue)}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = RestColors.Blue
                            )

                            val usageText = if (v.usageLimit > 0) "Đã dùng ${v.usageCount}/${v.usageLimit} lượt" else "Đã dùng ${v.usageCount} lượt · Không giới hạn"
                            val endText = v.endDate?.let { ts ->
                                val d = java.time.Instant.ofEpochSecond(ts.seconds).atZone(VN_ZONE).toLocalDate().toString()
                                " · Hạn $d"
                            }.orEmpty()
                            Text(
                                text = usageText + endText,
                                fontSize = 12.sp,
                                color = RestColors.Muted
                            )

                            if (canManageVouchers) {
                                HorizontalDivider(color = RestColors.Divider)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = { editingTarget = v }, enabled = !isSaving) {
                                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Chỉnh sửa", fontWeight = FontWeight.SemiBold)
                                    }
                                    TextButton(
                                        onClick = { deletingTarget = v },
                                        enabled = !isSaving,
                                        colors = ButtonDefaults.textButtonColors(contentColor = RestColors.Red)
                                    ) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Xóa", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog || editingTarget != null) {
        val current = editingTarget
        MerchantVoucherFormDialog(
            initial = current,
            isSaving = isSaving,
            onDismiss = {
                if (!isSaving) {
                    showCreateDialog = false
                    editingTarget = null
                }
            },
            onSave = { payload ->
                scope.launch {
                    isSaving = true
                    val res = runCatching {
                        if (current == null) {
                            FoodHubClient.create("stores/mine/vouchers", payload)
                        } else {
                            FoodHubClient.update("stores/mine/vouchers", current.id, payload)
                        }
                    }
                    res.onSuccess {
                        showCreateDialog = false
                        editingTarget = null
                        loadVouchers()
                        Toast.makeText(
                            context,
                            if (current == null) "Đã tạo voucher cho quán" else "Đã cập nhật voucher",
                            Toast.LENGTH_SHORT
                        ).show()
                    }.onFailure {
                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                    }
                    isSaving = false
                }
            }
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isSaving) deletingTarget = null },
            title = { Text("Xóa mã \"${target.code}\"?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Mã sẽ không còn áp dụng được cho đơn mới. Các đơn đã dùng mã trước đó vẫn được giữ nguyên trong lịch sử đối soát.",
                    fontSize = 13.sp,
                    color = RestColors.InkSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            isSaving = true
                            runCatching { FoodHubClient.delete("stores/mine/vouchers", target.id) }
                                .onSuccess {
                                    deletingTarget = null
                                    loadVouchers()
                                    Toast.makeText(context, "Đã xóa mã khuyến mãi", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
                            isSaving = false
                        }
                    },
                    enabled = !isSaving,
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Red)
                ) { Text("Xóa mã") }
            },
            dismissButton = {
                TextButton(onClick = { deletingTarget = null }, enabled = !isSaving) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun MerchantVoucherFormDialog(
    initial: Promotion?,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (Map<String, Any?>) -> Unit
) {
    val context = LocalContext.current
    var code by remember(initial?.id) { mutableStateOf(initial?.code.orEmpty()) }
    var title by remember(initial?.id) { mutableStateOf(initial?.title.orEmpty()) }
    var type by remember(initial?.id) { mutableStateOf(initial?.type?.ifBlank { "percentage" } ?: "percentage") }
    var valueStr by remember(initial?.id) { mutableStateOf(initial?.value?.takeIf { it > 0 }?.toLong()?.toString().orEmpty()) }
    var maxDiscountStr by remember(initial?.id) { mutableStateOf(initial?.maxDiscount?.takeIf { it > 0 }?.toLong()?.toString().orEmpty()) }
    var minOrderStr by remember(initial?.id) { mutableStateOf(initial?.minOrderValue?.takeIf { it > 0 }?.toLong()?.toString().orEmpty()) }
    var usageLimitStr by remember(initial?.id) { mutableStateOf(initial?.usageLimit?.takeIf { it > 0 }?.toString().orEmpty()) }
    var endDate by remember(initial?.id) {
        mutableStateOf(
            initial?.endDate?.let { ts ->
                java.time.Instant.ofEpochSecond(ts.seconds).atZone(VN_ZONE).toLocalDate().toString()
            }.orEmpty()
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial == null) "Tạo voucher riêng của quán" else "Chỉnh sửa voucher ${initial.code}",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (initial == null) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '-' }.take(24) },
                        label = { Text("Mã voucher * (VD: QUANGIAM20)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(120) },
                    label = { Text("Tiêu đề ưu đãi *") },
                    placeholder = { Text("VD: Giảm 20% đơn trưa quán Phở") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("percentage" to "Giảm %", "fixed" to "Giảm tiền", "free_shipping" to "Freeship").forEach { (k, lbl) ->
                        FilterChip(
                            selected = type == k,
                            onClick = { type = k },
                            label = { Text(lbl, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RestColors.Blue,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = valueStr,
                    onValueChange = { valueStr = it.filter(Char::isDigit).take(9) },
                    label = { Text(if (type == "percentage") "Phần trăm giảm (1–90%) *" else "Số tiền giảm (VNĐ) *") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (type == "percentage") {
                    OutlinedTextField(
                        value = maxDiscountStr,
                        onValueChange = { maxDiscountStr = it.filter(Char::isDigit).take(9) },
                        label = { Text("Giảm tối đa (VNĐ, tùy chọn)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = minOrderStr,
                        onValueChange = { minOrderStr = it.filter(Char::isDigit).take(9) },
                        label = { Text("Đơn tối thiểu (đ)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = usageLimitStr,
                        onValueChange = { usageLimitStr = it.filter(Char::isDigit).take(6) },
                        label = { Text("Giới hạn lượt") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = endDate,
                    onValueChange = { endDate = it.take(10) },
                    label = { Text("Ngày hết hạn (YYYY-MM-DD, tùy chọn)") },
                    placeholder = { Text("VD: 2026-12-31") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val vVal = valueStr.toDoubleOrNull() ?: 0.0
                    if (initial == null && code.trim().length < 3) {
                        Toast.makeText(context, "Mã voucher cần ít nhất 3 ký tự.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (title.trim().isEmpty()) {
                        Toast.makeText(context, "Vui lòng nhập tiêu đề ưu đãi.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (vVal <= 0 || (type == "percentage" && vVal > 90)) {
                        Toast.makeText(context, if (type == "percentage") "Mức giảm % phải từ 1 đến 90." else "Giá trị giảm phải lớn hơn 0.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val map = mutableMapOf<String, Any?>(
                        "title" to title.trim(),
                        "type" to type,
                        "value" to vVal,
                        "minOrderValue" to (minOrderStr.toDoubleOrNull() ?: 0.0),
                        "status" to (initial?.status ?: "active")
                    )
                    if (initial == null) map["code"] = code.trim()
                    maxDiscountStr.toDoubleOrNull()?.takeIf { it > 0 }?.let { map["maxDiscount"] = it }
                    usageLimitStr.toIntOrNull()?.takeIf { it > 0 }?.let { map["usageLimit"] = it }
                    if (endDate.trim().matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) map["endDate"] = endDate.trim()
                    onSave(map)
                },
                enabled = !isSaving,
                colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
            ) {
                Text(if (isSaving) "Đang lưu..." else "Lưu voucher")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Hủy") }
        }
    )
}
