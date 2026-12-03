package com.example.dacs_3_composer.feature.admin.complaint

import android.widget.Toast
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
import androidx.compose.material.icons.automirrored.filled.Chat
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
import com.example.dacs_3_composer.core.model.ComplaintDto
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.remote.FoodHubClient
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

private val PrimaryBlue = Color(0xFF2159BC)

private fun vnd(amount: Double): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount.toLong()) + " đ"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminComplaintScreen(
    onOpenChat: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Hồ sơ khiếu nại, 1 = Can thiệp đơn hàng thật
    var complaints by remember { mutableStateOf<List<ComplaintDto>>(emptyList()) }
    var orders by remember { mutableStateOf<List<Order>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var complaintStatusFilter by remember { mutableStateOf("ALL") }
    var orderStatusFilter by remember { mutableStateOf("ALL") }

    var selectedComplaint by remember { mutableStateOf<ComplaintDto?>(null) }
    var interveningOrder by remember { mutableStateOf<Order?>(null) }

    fun loadAll() {
        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                val cFilters = mutableMapOf<String, String>()
                if (complaintStatusFilter != "ALL") cFilters["status"] = complaintStatusFilter.lowercase()
                if (searchQuery.isNotBlank()) cFilters["q"] = searchQuery.trim()
                val loadedComplaints = runCatching { FoodHubClient.list<ComplaintDto>("complaints", cFilters) }.getOrDefault(emptyList())
                val loadedOrders = FoodHubClient.list<Order>("orders")
                complaints = loadedComplaints
                orders = loadedOrders
            } catch (e: Exception) {
                errorMessage = FoodHubClient.extractReadableError(e, "Không tải được dữ liệu khiếu nại & đơn hàng.")
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(complaintStatusFilter) {
        loadAll()
    }

    val openComplaintCount = complaints.count { it.status in setOf("OPEN", "IN_REVIEW", "REOPENED") }
    val filteredOrders = remember(orders, orderStatusFilter, searchQuery) {
        orders.filter { o ->
            val matchStatus = orderStatusFilter == "ALL" || o.status.equals(orderStatusFilter, ignoreCase = true)
            val q = searchQuery.trim()
            val matchQuery = q.isEmpty() ||
                o.id.contains(q, ignoreCase = true) ||
                o.code.contains(q, ignoreCase = true) ||
                o.customerName.contains(q, ignoreCase = true) ||
                o.restaurantName.contains(q, ignoreCase = true)
            matchStatus && matchQuery
        }
    }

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
                        Text("Khiếu nại & Đơn hàng", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Color.White)
                        Text(
                            "$openComplaintCount khiếu nại mở · ${orders.size} đơn hệ thống",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.86f)
                        )
                    }
                    com.example.dacs_3_composer.feature.admin.components.AdminHeaderIconButton(
                        onClick = { loadAll() },
                        enabled = !isLoading
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Tải lại", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            TabRow(selectedTabIndex = selectedTab, containerColor = Color.White, contentColor = PrimaryBlue) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Khiếu nại ($openComplaintCount đang mở / ${complaints.size})", fontWeight = FontWeight.SemiBold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Đơn toàn hệ thống (${orders.size})", fontWeight = FontWeight.SemiBold) }
                )
            }

            Surface(color = Color.White, shadowElevation = 1.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Tìm mã KN, mã đơn, tên khách, nhà hàng...", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (selectedTab == 0) {
                                TextButton(onClick = { loadAll() }) { Text("Tìm", fontWeight = FontWeight.Bold) }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )

                    if (selectedTab == 0) {
                        val filters = listOf(
                            "ALL" to "Tất cả",
                            "ACTIVE" to "Cần xử lý",
                            "OPEN" to "Mới gửi",
                            "IN_REVIEW" to "Đang kiểm tra",
                            "RESPONDED" to "Đã phản hồi",
                            "RESOLVED" to "Đã giải quyết",
                            "CLOSED" to "Đã đóng",
                            "REOPENED" to "Mở lại"
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filters, key = { it.first }) { (code, label) ->
                                FilterChip(
                                    selected = complaintStatusFilter == code,
                                    onClick = { complaintStatusFilter = code },
                                    label = { Text(label, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = PrimaryBlue, selectedLabelColor = Color.White)
                                )
                            }
                        }
                    } else {
                        val oFilters = listOf("ALL" to "Tất cả") + OrderStatus.entries.map { it.name to it.displayName }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(oFilters, key = { it.first }) { (code, label) ->
                                FilterChip(
                                    selected = orderStatusFilter == code,
                                    onClick = { orderStatusFilter = code },
                                    label = { Text(label, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = PrimaryBlue, selectedLabelColor = Color.White)
                                )
                            }
                        }
                    }
                }
            }

            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryBlue)
                    }
                }
                errorMessage != null -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(errorMessage!!, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { loadAll() }, colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)) {
                            Text("Thử lại")
                        }
                    }
                }
                selectedTab == 0 && complaints.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("Chưa có hồ sơ khiếu nại nào trong mục này.", color = Color.Gray)
                    }
                }
                selectedTab == 0 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(complaints, key = { it.id }) { comp ->
                            ComplaintItemCard(
                                comp = comp,
                                onClick = { selectedComplaint = comp },
                                onOpenChat = {
                                    comp.conversationId?.takeIf { it.isNotBlank() }?.let(onOpenChat)
                                }
                            )
                        }
                    }
                }
                filteredOrders.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("Không có đơn hàng nào khớp điều kiện lọc.", color = Color.Gray)
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filteredOrders, key = { it.id }) { ord ->
                            AdminRealOrderCard(
                                order = ord,
                                onIntervene = { interveningOrder = ord }
                            )
                        }
                    }
                }
            }
        }
    }

    selectedComplaint?.let { comp ->
        AdminComplaintDetailDialog(
            complaint = comp,
            onDismiss = { selectedComplaint = null },
            onOpenChat = {
                val cid = comp.conversationId
                if (!cid.isNullOrBlank()) {
                    selectedComplaint = null
                    onOpenChat(cid)
                }
            },
            onAction = { payload ->
                scope.launch {
                    runCatching {
                        FoodHubClient.updateObject("complaints", comp.id, payload)
                        FoodHubClient.get<ComplaintDto>("complaints", comp.id)
                    }.onSuccess { updated ->
                        selectedComplaint = updated
                        loadAll()
                        Toast.makeText(context, "Đã cập nhật hồ sơ khiếu nại!", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    interveningOrder?.let { ord ->
        AdminOrderInterventionDialog(
            order = ord,
            onDismiss = { interveningOrder = null },
            onConfirm = { nextStatus, reason ->
                scope.launch {
                    runCatching {
                        FoodHubClient.updateObject(
                            "orders",
                            ord.id,
                            mapOf("status" to nextStatus, "note" to reason, "cancelReason" to reason)
                        )
                    }.onSuccess {
                        Toast.makeText(context, "Đã cập nhật trạng thái đơn & lưu nhật ký Admin!", Toast.LENGTH_SHORT).show()
                        interveningOrder = null
                        loadAll()
                    }.onFailure {
                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
private fun ComplaintItemCard(
    comp: ComplaintDto,
    onClick: () -> Unit,
    onOpenChat: () -> Unit
) {
    val badgeColor = when (comp.status) {
        "OPEN", "REOPENED" -> Color(0xFFDC2626)
        "IN_REVIEW" -> Color(0xFFD97706)
        "RESPONDED" -> Color(0xFF2563EB)
        "RESOLVED" -> Color(0xFF16A34A)
        else -> Color(0xFF6B7280)
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("#${comp.code} · Đơn #${comp.orderCode}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = PrimaryBlue)
                Surface(color = badgeColor.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                    Text(comp.status, color = badgeColor, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            Text("${comp.categoryLabel}: ${comp.title}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(comp.description, fontSize = 13.sp, color = Color(0xFF374151), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "Khách: ${comp.customerName} (${comp.customerPhone}) · Quán: ${comp.storeName} · Phụ trách: ${comp.assignedAdminName ?: "Chưa phân công"}",
                fontSize = 12.sp,
                color = Color.Gray
            )
            Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Đơn: ${comp.orderStatus} · TT: ${comp.paymentStatus} (${vnd(comp.orderTotalAmount)})", fontSize = 11.sp, color = Color(0xFF4B5563))
                Row {
                    if (!comp.conversationId.isNullOrBlank()) {
                        IconButton(onClick = onOpenChat, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Mở hội thoại hỗ trợ", tint = PrimaryBlue, modifier = Modifier.size(18.dp))
                        }
                    }
                    TextButton(onClick = onClick) { Text("Xử lý", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
            }
        }
    }
}

@Composable
private fun AdminComplaintDetailDialog(
    complaint: ComplaintDto,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
    onAction: (Map<String, Any?>) -> Unit
) {
    val context = LocalContext.current
    var replyMessage by remember(complaint.id, complaint.updatedAt) { mutableStateOf("") }
    var resolutionType by remember(complaint.id) { mutableStateOf("explanation") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hồ sơ #${complaint.code} (${complaint.status})", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Đơn #${complaint.orderCode} (${complaint.orderStatus} · ${complaint.paymentStatus} · ${vnd(complaint.orderTotalAmount)})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = PrimaryBlue)
                Text("Khách: ${complaint.customerName} (${complaint.customerPhone}) · Quán: ${complaint.storeName}", fontSize = 12.sp)
                Text("Phân công: ${complaint.assignedAdminName ?: "Chưa phân công"}", fontSize = 12.sp, color = Color(0xFF0F766E))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onAction(mapOf("action" to "assign", "message" to "Nhận phụ trách xử lý khiếu nại")) }) {
                        Text("Nhận xử lý", fontSize = 12.sp)
                    }
                    if (!complaint.conversationId.isNullOrBlank()) {
                        OutlinedButton(onClick = onOpenChat) {
                            Text("Mở Chat hỗ trợ", fontSize = 12.sp)
                        }
                    }
                }

                Surface(color = Color(0xFFFFF8E1), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(complaint.categoryLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFFE65100))
                        Text(complaint.description, fontSize = 13.sp)
                        if (complaint.images.isNotEmpty()) {
                            Text("Ảnh đính kèm (${complaint.images.size}): ${complaint.images.joinToString()}", fontSize = 11.sp, color = PrimaryBlue)
                        }
                    }
                }

                if (complaint.logs.isNotEmpty()) {
                    Text("Nhật ký xử lý (${complaint.logs.size}):", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    complaint.logs.forEach { log ->
                        Surface(color = Color(0xFFF3F4F6), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text("${log.createdAt} · ${log.actorName} (${log.actorRole}) → ${log.toStatus}", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                if (log.message.isNotBlank()) Text(log.message, fontSize = 12.sp)
                            }
                        }
                    }
                }

                HorizontalDivider()

                if (complaint.status == "CLOSED") {
                    OutlinedTextField(
                        value = replyMessage,
                        onValueChange = { replyMessage = it.take(500) },
                        label = { Text("Lý do mở lại khiếu nại *") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (replyMessage.trim().length < 5) {
                                Toast.makeText(context, "Nhập lý do mở lại tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            onAction(mapOf("action" to "reopen", "message" to replyMessage.trim()))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Mở lại hồ sơ khiếu nại") }
                } else {
                    OutlinedTextField(
                        value = replyMessage,
                        onValueChange = { replyMessage = it.take(1500) },
                        label = { Text("Nội dung phản hồi / Kết luận giải quyết *") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val resTypes = listOf(
                            "explanation" to "Giải thích / Xin lỗi",
                            "refund_requested" to "Chuyển đối soát hoàn tiền",
                            "voucher_compensation" to "Hỗ trợ mã giảm giá",
                            "rejected" to "Từ chối có căn cứ"
                        )
                        items(resTypes, key = { it.first }) { (code, lb) ->
                            FilterChip(
                                selected = resolutionType == code,
                                onClick = { resolutionType = code },
                                label = { Text(lb, fontSize = 11.sp) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                if (replyMessage.trim().length < 2) {
                                    Toast.makeText(context, "Nhập nội dung phản hồi cho khách.", Toast.LENGTH_SHORT).show()
                                    return@OutlinedButton
                                }
                                onAction(mapOf("action" to "respond", "message" to replyMessage.trim()))
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Gửi phản hồi", fontSize = 12.sp) }

                        Button(
                            onClick = {
                                if (replyMessage.trim().length < 5) {
                                    Toast.makeText(context, "Nhập kết quả giải quyết tối thiểu 5 ký tự.", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                onAction(
                                    mapOf(
                                        "action" to "resolve",
                                        "resolutionType" to resolutionType,
                                        "message" to replyMessage.trim(),
                                        "closeImmediately" to true
                                    )
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                            modifier = Modifier.weight(1f)
                        ) { Text("Giải quyết & Đóng", fontSize = 12.sp) }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}

@Composable
private fun AdminRealOrderCard(
    order: Order,
    onIntervene: () -> Unit
) {
    val canIntervene = order.status !in setOf("COMPLETED", "CANCELLED")
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("#${order.code.ifBlank { order.id }} · ${order.restaurantName}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(order.status, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = PrimaryBlue)
            }
            Text("Khách: ${order.customerName} (${order.customerPhone}) · ${order.items.sumOf { it.quantity }} món · ${vnd(order.totalPrice)}", fontSize = 13.sp)
            if (!order.scheduledFor.isNullOrBlank()) {
                Text("⏰ Đơn hẹn giờ giao: ${order.scheduledFor}", fontSize = 12.sp, color = Color(0xFFE65100), fontWeight = FontWeight.Medium)
            }
            Text("Thanh toán: ${order.paymentMethod} (${order.paymentStatus}) · Đặt lúc: ${order.time}", fontSize = 12.sp, color = Color.Gray)
            if (canIntervene) {
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onIntervene, shape = RoundedCornerShape(8.dp)) {
                        Text("Admin can thiệp (có nhật ký)", fontSize = 12.sp, color = Color(0xFFDC2626))
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminOrderInterventionDialog(
    order: Order,
    onDismiss: () -> Unit,
    onConfirm: (nextStatus: String, reason: String) -> Unit
) {
    val context = LocalContext.current
    var reason by remember(order.id) { mutableStateOf("") }
    val allowedNext = remember(order.status, order.shipperId, order.isPaid, order.paymentMethod) {
        val list = mutableListOf("CANCELLED" to "Hủy đơn khẩn cấp")
        val onlineUnpaid = order.paymentMethod.equals("PAYOS", ignoreCase = true) && !order.isPaid
        if (!onlineUnpaid) {
            when (order.status) {
                "PENDING" -> list += "PROCESSING" to "Chuyển sang Đang chuẩn bị"
                "PROCESSING" -> list += "ACCEPTED" to "Chuyển sang Đã nấu xong"
                "ACCEPTED" -> if (order.shipperId.isNotBlank()) list += "SHIPPING" to "Chuyển sang Đang giao"
                "SHIPPING" -> if (order.shipperId.isNotBlank()) list += "COMPLETED" to "Xác nhận Đã giao hàng"
            }
        }
        list
    }
    var selectedTarget by remember(order.id) { mutableStateOf(allowedNext.first().first) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Can thiệp đơn #${order.code.ifBlank { order.id }}", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Trạng thái hiện tại: ${order.status}. Mọi thao tác can thiệp của Admin đều ghi vào nhật ký kiểm toán.", fontSize = 13.sp)
                allowedNext.forEach { (st, lb) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { selectedTarget = st }
                    ) {
                        RadioButton(selected = selectedTarget == st, onClick = { selectedTarget = st })
                        Text(lb, fontSize = 14.sp)
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(400) },
                    label = { Text("Lý do can thiệp bắt buộc *") },
                    placeholder = { Text("VD: Quán mất điện đột xuất, khách báo hủy qua tổng đài...") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (reason.trim().length < 3) {
                        Toast.makeText(context, "Bắt buộc nhập lý do can thiệp tối thiểu 3 ký tự.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    onConfirm(selectedTarget, reason.trim())
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
            ) { Text("Xác nhận can thiệp") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}
