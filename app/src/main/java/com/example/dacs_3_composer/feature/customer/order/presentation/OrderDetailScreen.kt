package com.example.dacs_3_composer.feature.customer.order.presentation

import android.annotation.SuppressLint
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.dacs_3_composer.core.model.ComplaintDto
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderItem
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.remote.ImageUploadService
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.mapComplaintStatusVi
import com.example.dacs_3_composer.feature.customer.common.mapRefundStatusVi
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.gson.JsonObject
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

@SuppressLint("NonObservableLocale")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderDetailScreen(
    orderId: String,
    orderViewModel: OrderViewModel,
    onBackClick: () -> Unit,
    onNavigateToPayment: (String, String) -> Unit,
    onNavigateToChat: (String) -> Unit = {},
    onReorderOrder: (Order) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    var orderComplaints by remember(orderId) { mutableStateOf<List<ComplaintDto>>(emptyList()) }
    var orderRefreshTrigger by remember(orderId) { mutableIntStateOf(0) }
    var showComplaintDialog by remember { mutableStateOf(false) }
    var showReviewDialog by remember { mutableStateOf(false) }
    var dishItemToReview by remember { mutableStateOf<OrderItem?>(null) }
    var showCancelDialog by remember { mutableStateOf(false) }
    var deliveryOtpCode by remember(orderId) { mutableStateOf<String?>(null) }
    var deliveryOtpExpires by remember(orderId) { mutableStateOf<String?>(null) }
    var otpLoading by remember(orderId) { mutableStateOf(false) }
    var driverGpsUpdatedAtMs by remember(orderId) { mutableStateOf<Long?>(null) }

    // Observe RTDB live driver GPS freshness when order is SHIPPING/ACCEPTED
    DisposableEffect(orderId) {
        val ref = runCatching {
            FirebaseDatabase.getInstance().reference.child("delivery_tracking").child(orderId)
        }.getOrNull()
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val ts = snapshot.child("updatedAt").getValue(Long::class.java)
                    ?: snapshot.child("timestamp").getValue(Long::class.java)
                driverGpsUpdatedAtMs = ts
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        ref?.addValueEventListener(listener)
        onDispose { ref?.removeEventListener(listener) }
    }

    fun refreshComplaints() {
        scope.launch {
            runCatching { FoodHubClient.list<ComplaintDto>("complaints", mapOf("orderId" to orderId)) }
                .onSuccess { orderComplaints = it }
        }
    }

    LaunchedEffect(lifecycle, orderId, orderRefreshTrigger) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refreshComplaints()
            orderViewModel.observeOrderDetails(orderId)
        }
    }

    val orderState by orderViewModel.currentTrackingOrder.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Chi tiết đơn hàng", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Quay lại")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        bottomBar = {
            val order = orderState
            if (order != null && order.status == OrderStatus.PENDING_PAYMENT.name) {
                Surface(modifier = Modifier.fillMaxWidth(), tonalElevation = 8.dp, shadowElevation = 8.dp, color = Color.White) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showCancelDialog = true },
                            modifier = Modifier.weight(0.42f).height(50.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Hủy đơn", color = Color(0xFFDC3545), fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { onNavigateToPayment(order.id, order.totalPrice.toString()) },
                            modifier = Modifier.weight(0.58f).height(50.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("THANH TOÁN NGAY", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFFF8F9FA))
                .padding(paddingValues)
        ) {
            val order = orderState
            if (order == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(0xFF2159BC))
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "Mã đơn hàng: #${order.code.ifBlank { order.id.takeLast(8).uppercase(Locale.getDefault()) }}",
                                    fontSize = 14.sp,
                                    color = Color.Gray,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(modifier = Modifier.height(8.dp))

                                val statusEnum = runCatching { OrderStatus.valueOf(order.status) }.getOrNull()
                                val statusText = statusEnum?.displayName ?: order.status
                                val statusColor = when (order.status) {
                                    "PENDING" -> Color(0xFFFF9800)
                                    "PROCESSING" -> Color(0xFF00B0FF)
                                    "ACCEPTED" -> Color(0xFF9C27B0)
                                    "SHIPPING" -> Color(0xFF2159BC)
                                    "COMPLETED" -> Color(0xFF4CAF50)
                                    "CANCELLED" -> Color(0xFFDC3545)
                                    else -> Color.Gray
                                }

                                Surface(color = statusColor.copy(alpha = 0.12f), shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        text = statusText,
                                        color = statusColor,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                    )
                                }

                                // Nhãn Đơn hẹn giờ giao (Stage 5.1)
                                if (!order.scheduledFor.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(color = Color(0xFFFFF3E0), shape = RoundedCornerShape(8.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                        ) {
                                            Icon(Icons.Default.Schedule, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Hẹn giao lúc: ${order.scheduledFor}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE65100))
                                        }
                                    }
                                }

                                // 5-step progress tracker matching backend statuses
                                if (order.status != OrderStatus.CANCELLED.name) {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    val steps = listOf("Chờ xác nhận", "Đang làm", "Đã xong", "Đang giao", "Hoàn tất")
                                    val activeIdx = when (order.status.uppercase()) {
                                        "PENDING_PAYMENT", "PENDING" -> 0
                                        "PROCESSING" -> 1
                                        "ACCEPTED" -> 2
                                        "SHIPPING" -> 3
                                        "COMPLETED" -> 4
                                        else -> 0
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        steps.forEachIndexed { idx, label ->
                                            val done = idx <= activeIdx
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .background(
                                                            if (done) CustomerColors.Primary else CustomerColors.Divider,
                                                            RoundedCornerShape(11.dp)
                                                        ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = "${idx + 1}",
                                                        color = if (done) Color.White else CustomerColors.MutedText,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    text = label,
                                                    fontSize = 10.sp,
                                                    color = if (done) CustomerColors.Primary else CustomerColors.MutedText,
                                                    fontWeight = if (idx == activeIdx) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }

                                // Merchant estimated ready time when PROCESSING
                                if (order.status == OrderStatus.PROCESSING.name && !order.estimatedReadyAt.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(color = CustomerColors.PrimarySoft, shape = RoundedCornerShape(8.dp)) {
                                        Text(
                                            text = "Quán dự kiến chuẩn bị xong lúc: ${order.estimatedReadyAt}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CustomerColors.Primary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }

                                // Stale driver GPS notice during SHIPPING
                                if (order.status == OrderStatus.SHIPPING.name) {
                                    val nowMs = System.currentTimeMillis()
                                    val staleLocation = driverGpsUpdatedAtMs == null || (nowMs - (driverGpsUpdatedAtMs ?: 0L)) > 90_000L
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(
                                        color = if (staleLocation) CustomerColors.WarningBg else CustomerColors.SuccessBg,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text(
                                            text = if (staleLocation)
                                                "Vị trí tài xế chưa cập nhật mới nhất (> 90 giây). Bạn có thể nhắn tin cho tài xế nếu cần."
                                            else
                                                "Vị trí tài xế đang được cập nhật trực tiếp.",
                                            fontSize = 12.sp,
                                            color = if (staleLocation) CustomerColors.Warning else CustomerColors.Success,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }

                                    // Customer Delivery OTP card
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(color = CustomerColors.Background, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("Mã OTP xác nhận nhận hàng", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = CustomerColors.Ink)
                                                if (!deliveryOtpCode.isNullOrBlank()) {
                                                    Text("Mã của bạn: $deliveryOtpCode", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Primary)
                                                    deliveryOtpExpires?.let { Text("Hiệu lực đến: $it", fontSize = 11.sp, color = CustomerColors.MutedText) }
                                                } else {
                                                    Text("Bấm lấy mã khi tài xế giao món đến tay bạn", fontSize = 11.sp, color = CustomerColors.MutedText)
                                                }
                                            }
                                            TextButton(
                                                enabled = !otpLoading,
                                                onClick = {
                                                    otpLoading = true
                                                    scope.launch {
                                                        runCatching { FoodHubClient.api.create("deliveries/${order.id}/otp", JsonObject()) }
                                                            .onSuccess { resp ->
                                                                val body = resp.body()
                                                                val data = body?.getAsJsonObject("data") ?: body
                                                                val otp = data?.get("otpCode")?.asString ?: data?.get("otp")?.asString
                                                                val exp = data?.get("expiresAt")?.asString
                                                                if (!otp.isNullOrBlank()) {
                                                                    deliveryOtpCode = otp
                                                                    deliveryOtpExpires = exp
                                                                } else {
                                                                    Toast.makeText(context, "Chưa có mã OTP cho chuyến giao này.", Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                            .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                                        otpLoading = false
                                                    }
                                                }
                                            ) {
                                                Text(if (otpLoading) "Đang lấy..." else if (deliveryOtpCode != null) "Lấy lại" else "Lấy mã OTP")
                                            }
                                        }
                                    }
                                }

                                // Phân biệt rõ trạng thái thanh toán & hoàn tiền bằng tiếng Việt chuẩn
                                Spacer(modifier = Modifier.height(8.dp))
                                val payLabel = when {
                                    order.paymentStatus.equals("REFUNDED", ignoreCase = true) -> "Thanh toán: Đã hoàn tiền"
                                    !order.refundStatus.isNullOrBlank() -> {
                                        val (refVi, _, _) = mapRefundStatusVi(order.refundStatus!!)
                                        "Thanh toán: Đã thu (${order.paymentMethod}) · Hoàn tiền: $refVi"
                                    }
                                    order.isPaid || order.paymentStatus.equals("PAID", ignoreCase = true) -> "Thanh toán: Đã thanh toán (${order.paymentMethod})"
                                    else -> "Thanh toán: Chưa thu (${order.paymentMethod})"
                                }
                                Text(text = payLabel, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFF2159BC))

                                if (!order.cancelReason.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text("Lý do hủy: ${order.cancelReason}", fontSize = 12.sp, color = Color(0xFFDC3545))
                                }

                                Spacer(modifier = Modifier.height(6.dp))
                                Text(text = "Thời gian đặt: ${order.time}", fontSize = 13.sp, color = Color(0xFF727785))

                                // Proof of Delivery photo from driver (1.3 POD)
                                if (!order.proofImageUrl.isNullOrBlank()) {
                                    var zoomProof by remember { mutableStateOf(false) }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Surface(
                                        color = CustomerColors.SuccessBg,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Verified,
                                                    contentDescription = null,
                                                    tint = CustomerColors.Success,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Text(
                                                    "Ảnh xác nhận giao hàng từ tài xế",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = CustomerColors.Success
                                                )
                                            }
                                            if (!order.proofUploadedAt.isNullOrBlank()) {
                                                Text(
                                                    "Ghi nhận lúc: ${order.proofUploadedAt} · Chạm để phóng to",
                                                    fontSize = 11.sp,
                                                    color = CustomerColors.MutedText
                                                )
                                            }
                                            AsyncImage(
                                                model = order.proofImageUrl,
                                                contentDescription = "Ảnh xác nhận giao hàng",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(160.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { zoomProof = true }
                                            )
                                        }
                                    }
                                    if (zoomProof) {
                                        Dialog(
                                            onDismissRequest = { zoomProof = false },
                                            properties = DialogProperties(usePlatformDefaultWidth = false)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.Black.copy(alpha = 0.92f))
                                                    .clickable { zoomProof = false }
                                            ) {
                                                AsyncImage(
                                                    model = order.proofImageUrl,
                                                    contentDescription = "Ảnh xác nhận giao hàng phóng to",
                                                    contentScale = ContentScale.Fit,
                                                    modifier = Modifier.fillMaxSize().padding(16.dp)
                                                )
                                                IconButton(
                                                    onClick = { zoomProof = false },
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .statusBarsPadding()
                                                        .padding(12.dp)
                                                        .size(48.dp)
                                                ) {
                                                    Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White)
                                                }
                                            }
                                        }
                                    }
                                }

                                // Thao tác Hủy đơn, Đánh giá, Đặt lại & Khiếu nại
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (order.status == OrderStatus.PENDING.name) {
                                        OutlinedButton(onClick = { showCancelDialog = true }, shape = RoundedCornerShape(10.dp)) {
                                            Text("Hủy đơn", color = Color(0xFFDC3545), fontSize = 13.sp)
                                        }
                                    }
                                    if (order.status in setOf(OrderStatus.COMPLETED.name, OrderStatus.CANCELLED.name)) {
                                        Button(
                                            onClick = { onReorderOrder(order) },
                                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text("Đặt lại", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                    if (order.status == OrderStatus.COMPLETED.name && !order.hasReview) {
                                        Button(
                                            onClick = { showReviewDialog = true },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB300)),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Đánh giá", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                    OutlinedButton(onClick = { showComplaintDialog = true }, shape = RoundedCornerShape(10.dp)) {
                                        Icon(Icons.Default.ReportProblem, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Hỗ trợ", color = Color(0xFFE65100), fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }

                    // Hiển thị trạng thái khiếu nại & phản hồi từ Admin nếu đơn đã có khiếu nại (Stage 4)
                    if (orderComplaints.isNotEmpty()) {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Hồ sơ khiếu nại của đơn này (${orderComplaints.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color(0xFFE65100))
                                    orderComplaints.forEach { comp ->
                                        Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    Text("#${comp.code} · ${comp.categoryLabel}", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                                    val (compVi, compTxt, compBg) = mapComplaintStatusVi(comp.status)
                                                    CustomerStatusBadge(label = compVi, textColor = compTxt, bgColor = compBg)
                                                }
                                                Text(comp.description, fontSize = 13.sp, color = Color(0xFF374151))
                                                comp.logs.filter { it.actorRole == "ADMIN" }.forEach { adminLog ->
                                                    Text("CSKH phản hồi: ${adminLog.message}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF16A34A))
                                                }
                                                if (comp.status in setOf("RESOLVED", "CLOSED") && comp.reopenedCount < 2) {
                                                    TextButton(onClick = {
                                                        scope.launch {
                                                            runCatching {
                                                                FoodHubClient.updateObject(
                                                                    "complaints",
                                                                    comp.id,
                                                                    mapOf("action" to "reopen", "message" to "Khách hàng yêu cầu kiểm tra bổ sung kết quả khiếu nại")
                                                                )
                                                            }.onSuccess {
                                                                refreshComplaints()
                                                                Toast.makeText(context, "Đã mở lại hồ sơ khiếu nại!", Toast.LENGTH_SHORT).show()
                                                            }.onFailure {
                                                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                                            }
                                                        }
                                                    }) {
                                                        Text("Chưa hài lòng? Mở lại khiếu nại", fontSize = 12.sp, color = Color(0xFFE65100))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(text = "Liên hệ & Giao hàng", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                    TextButton(onClick = {
                                        scope.launch { runCatching { ChatRepository().createConversation(order.restaurantId, "restaurant", order.id) }.onSuccess(onNavigateToChat) }
                                    }) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Chat với Quán", fontSize = 12.sp)
                                    }
                                }

                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0xFFEEEEEE))

                                if (order.shipperId.isNotBlank()) {
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Person, null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(text = "Tài xế phụ trách đơn", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        IconButton(onClick = {
                                            scope.launch { runCatching { ChatRepository().createConversation(order.shipperId, "shipper", order.id) }.onSuccess(onNavigateToChat) }
                                        }) {
                                            Icon(Icons.AutoMirrored.Filled.Chat, null, tint = Color(0xFF2159BC), modifier = Modifier.size(20.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Person, null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(text = order.customerName, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Phone, null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(text = order.customerPhone, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.DarkGray)
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(Icons.Default.LocationOn, null, tint = Color.Red, modifier = Modifier.size(18.dp).padding(top = 2.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(text = order.customerAddress, fontSize = 14.sp, color = Color.DarkGray, lineHeight = 20.sp)
                                }
                            }
                        }
                    }

                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                            Icon(Icons.Default.ReceiptLong, null, tint = Color.Gray, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = "Chi tiết món ăn đã đặt", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                        }
                    }

                    items(order.items, key = { "${it.dishId}-${it.optionsSummary}-${it.note}" }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = item.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1A1A1A))
                                        if (item.optionsSummary.isNotBlank()) {
                                            Text(text = "Tùy chọn: ${item.optionsSummary}", fontSize = 12.sp, color = Color(0xFF2159BC))
                                        }
                                        if (item.note.isNotBlank()) {
                                            Text(text = "Ghi chú: ${item.note}", fontSize = 12.sp, color = Color.Gray)
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Đơn giá: ${String.format(Locale("vi", "VN"), "%,.0fđ", item.price)}",
                                            fontSize = 13.sp,
                                            color = Color.Gray
                                        )
                                    }
                                    Text(text = "x${item.quantity}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.DarkGray, modifier = Modifier.padding(horizontal = 16.dp))
                                    Text(text = String.format(Locale("vi", "VN"), "%,.0fđ", item.price * item.quantity), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                                }
                                if (item.userRating != null) {
                                    Surface(color = Color(0xFFFFF8E1), shape = RoundedCornerShape(8.dp)) {
                                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                                            Text(
                                                text = "Đã đánh giá món: ${"★".repeat(item.userRating!!.coerceIn(1, 5))} (${item.userRating}/5)",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFFE65100)
                                            )
                                            if (!item.userReviewComment.isNullOrBlank()) {
                                                Text(text = item.userReviewComment!!, fontSize = 12.sp, color = Color(0xFF4B5563))
                                            }
                                        }
                                    }
                                } else if (order.status == OrderStatus.COMPLETED.name && item.dishId.isNotBlank()) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        OutlinedButton(
                                            onClick = { dishItemToReview = item },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Đánh giá món này", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF2159BC))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(text = "Tóm tắt thanh toán", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                HorizontalDivider(color = Color(0xFFF5F5F5), thickness = 1.dp)
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Tổng giá món ăn", color = Color.DarkGray, fontSize = 14.sp)
                                    Text(String.format(Locale("vi", "VN"), "%,.0f đ", order.totalDishPrice), fontSize = 14.sp)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Phí giao hàng", color = Color.DarkGray, fontSize = 14.sp)
                                    Text("+ ${String.format(Locale("vi", "VN"), "%,.0f đ", order.shippingFee)}", fontSize = 14.sp)
                                }
                                if (order.serviceFee > 0) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Phí dịch vụ nền tảng", color = Color.DarkGray, fontSize = 14.sp)
                                        Text("+ ${String.format(Locale("vi", "VN"), "%,.0f đ", order.serviceFee)}", fontSize = 14.sp)
                                    }
                                }
                                val effectiveDiscount = maxOf(order.discountAmount, order.promotionDiscount)
                                if (!order.appliedPromotionId.isNullOrBlank() || effectiveDiscount > 0) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("Khuyến mãi áp dụng", color = Color.DarkGray, fontSize = 14.sp)
                                        Text(text = "- ${String.format(Locale("vi", "VN"), "%,.0f đ", effectiveDiscount)}", fontSize = 14.sp, color = Color.Red, fontWeight = FontWeight.Medium)
                                    }
                                }
                                HorizontalDivider(color = Color(0xFFEEEEEE), thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("Tổng thanh toán thực tế", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    Text(text = String.format(Locale("vi", "VN"), "%,.0f đ", order.totalPrice), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color(0xFF2159BC))
                                }
                            }
                        }
                    }
                    item { Spacer(modifier = Modifier.height(24.dp)) }
                }
            }
        }
    }

    if (showCancelDialog && orderState != null) {
        var cancelReason by remember { mutableStateOf("") }
        var isCancelling by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!isCancelling) showCancelDialog = false },
            title = { Text("Xác nhận hủy đơn hàng", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Bạn chỉ có thể hủy khi nhà hàng chưa bắt đầu chế biến. Nếu đơn đã thanh toán PayOS, hệ thống sẽ tạo yêu cầu hoàn tiền tự động.", fontSize = 13.sp)
                    OutlinedTextField(
                        value = cancelReason,
                        onValueChange = { cancelReason = it.take(300) },
                        label = { Text("Lý do hủy đơn") },
                        placeholder = { Text("VD: Đặt nhầm địa chỉ, muốn đổi món...") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isCancelling,
                    onClick = {
                        isCancelling = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.updateObject(
                                    "orders",
                                    orderId,
                                    mapOf("status" to "CANCELLED", "cancelReason" to cancelReason.ifBlank { "Khách hàng chủ động hủy đơn" })
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã hủy đơn hàng.", Toast.LENGTH_SHORT).show()
                                showCancelDialog = false
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            isCancelling = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC3545))
                ) { Text("Đồng ý hủy") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }, enabled = !isCancelling) { Text("Quay lại") }
            }
        )
    }

    if (showComplaintDialog && orderState != null) {
        CustomerCreateComplaintDialog(
            order = orderState!!,
            onDismiss = { showComplaintDialog = false },
            onCreated = {
                showComplaintDialog = false
                refreshComplaints()
                Toast.makeText(context, "Đã gửi khiếu nại! Bộ phận hỗ trợ sẽ phản hồi sớm nhất.", Toast.LENGTH_LONG).show()
            }
        )
    }

    if (showReviewDialog && orderState != null) {
        CustomerReviewDialog(
            order = orderState!!,
            onDismiss = { showReviewDialog = false },
            onSubmitted = {
                showReviewDialog = false
                orderRefreshTrigger++
                Toast.makeText(context, "Cảm ơn bạn đã đánh giá đơn hàng và món ăn!", Toast.LENGTH_LONG).show()
            }
        )
    }

    if (dishItemToReview != null && orderState != null) {
        SingleDishReviewDialog(
            orderId = orderState!!.id,
            orderCode = orderState!!.code,
            item = dishItemToReview!!,
            onDismiss = { dishItemToReview = null },
            onSubmitted = {
                dishItemToReview = null
                orderRefreshTrigger++
                Toast.makeText(context, "Đã ghi nhận đánh giá món ăn!", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun CustomerCreateComplaintDialog(
    order: Order,
    onDismiss: () -> Unit,
    onCreated: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val categories = listOf(
        "missing_item" to "Thiếu món / thiếu phần",
        "wrong_item" to "Giao sai món / tùy chọn",
        "food_quality" to "Chất lượng món ăn",
        "late_delivery" to "Giao hàng trễ",
        "driver_behavior" to "Thái độ tài xế",
        "payment_issue" to "Thanh toán / trừ tiền",
        "other" to "Vấn đề khác"
    )
    var selectedCategory by remember { mutableStateOf(categories.first().first) }
    var description by remember { mutableStateOf("") }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var isSubmitting by remember { mutableStateOf(false) }
    val stableIdemKey = remember(order.id) { "cmp_${order.id}_${UUID.randomUUID()}" }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        selectedUris = uris.take(5)
    }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("Khiếu nại đơn #${order.code.ifBlank { order.id }}", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Chọn nhóm lý do:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(categories, key = { it.first }) { (code, lb) ->
                        FilterChip(
                            selected = selectedCategory == code,
                            onClick = { selectedCategory = code },
                            label = { Text(lb, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(1500) },
                    label = { Text("Nội dung chi tiết * (tối thiểu 8 ký tự)") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { imagePicker.launch("image/*") },
                    enabled = !isSubmitting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (selectedUris.isEmpty()) "Đính kèm ảnh minh họa (tối đa 5 ảnh)" else "Đã chọn ${selectedUris.size} ảnh minh họa")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    if (description.trim().length < 8) {
                        Toast.makeText(context, "Vui lòng mô tả chi tiết vấn đề (tối thiểu 8 ký tự).", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    isSubmitting = true
                    scope.launch {
                        try {
                            val uploadedUrls = mutableListOf<String>()
                            for (uri in selectedUris.take(5)) {
                                uploadedUrls += ImageUploadService.uploadImage(context, uri)
                            }
                            FoodHubClient.createObject(
                                "complaints",
                                mapOf(
                                    "orderId" to order.id,
                                    "category" to selectedCategory,
                                    "description" to description.trim(),
                                    "images" to uploadedUrls,
                                    "idempotencyKey" to stableIdemKey
                                )
                            )
                            onCreated()
                        } catch (e: Exception) {
                            Toast.makeText(context, FoodHubClient.extractReadableError(e), Toast.LENGTH_LONG).show()
                        } finally {
                            isSubmitting = false
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC))
            ) {
                Text(if (isSubmitting) "Đang gửi..." else "Gửi khiếu nại")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text("Đóng") }
        }
    )
}

@Composable
private fun SingleDishReviewDialog(
    orderId: String,
    orderCode: String,
    item: OrderItem,
    onDismiss: () -> Unit,
    onSubmitted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rating by remember { mutableIntStateOf(5) }
    var comment by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("Đánh giá món: ${item.name}", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Đơn hoàn tất #${orderCode.ifBlank { orderId }}", fontSize = 12.sp, color = Color.Gray)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (1..5).forEach { star ->
                        Text(
                            text = "★",
                            fontSize = 28.sp,
                            color = if (star <= rating) Color(0xFFFFB300) else Color.LightGray,
                            modifier = Modifier.clickable { rating = star }.padding(horizontal = 4.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it.take(800) },
                    label = { Text("Nhận xét về món ăn") },
                    placeholder = { Text("Hương vị vừa miệng, nóng sốt...") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    isSubmitting = true
                    scope.launch {
                        runCatching {
                            FoodHubClient.createObject(
                                "dishes/${item.dishId}/reviews",
                                mapOf(
                                    "orderId" to orderId,
                                    "rating" to rating,
                                    "comment" to comment.trim()
                                )
                            )
                        }.onSuccess {
                            onSubmitted()
                        }.onFailure {
                            Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                        }
                        isSubmitting = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC))
            ) { Text(if (isSubmitting) "Đang gửi..." else "Gửi đánh giá") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text("Đóng") }
        }
    )
}

@Composable
private fun CustomerReviewDialog(
    order: Order,
    onDismiss: () -> Unit,
    onSubmitted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val distinctUnratedDishes = remember(order.items) {
        order.items.filter { it.dishId.isNotBlank() && it.userRating == null }.distinctBy { it.dishId }
    }
    var dishRatings by remember(distinctUnratedDishes) {
        mutableStateOf(distinctUnratedDishes.associate { it.dishId to 5 })
    }
    var storeRating by remember { mutableIntStateOf(5) }
    var storeComment by remember { mutableStateOf("") }
    var driverRating by remember { mutableIntStateOf(5) }
    var driverComment by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("Đánh giá đơn #${order.code.ifBlank { order.id }}", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Khối 1: Đánh giá riêng cho Nhà hàng & món ăn
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFF6F9FF),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "1. Đánh giá Nhà hàng (${order.restaurantName})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = Color(0xFF2159BC)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            (1..5).forEach { star ->
                                Text(
                                    text = "★",
                                    fontSize = 28.sp,
                                    color = if (star <= storeRating) Color(0xFFFFB300) else Color.LightGray,
                                    modifier = Modifier.clickable { storeRating = star }.padding(horizontal = 4.dp)
                                )
                            }
                        }
                        if (distinctUnratedDishes.isNotEmpty()) {
                            Text("Chấm sao từng món đã nhận:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = Color(0xFF374151))
                            distinctUnratedDishes.forEach { dItem ->
                                val curStars = dishRatings[dItem.dishId] ?: 5
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(dItem.name, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Row {
                                        (1..5).forEach { star ->
                                            Text(
                                                text = "★",
                                                fontSize = 20.sp,
                                                color = if (star <= curStars) Color(0xFFFFB300) else Color.LightGray,
                                                modifier = Modifier.clickable {
                                                    dishRatings = dishRatings + (dItem.dishId to star)
                                                }.padding(horizontal = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = storeComment,
                            onValueChange = { storeComment = it.take(800) },
                            label = { Text("Nhận xét gửi Nhà hàng") },
                            placeholder = { Text("Món nóng hổi, hương vị ngon, đóng gói kỹ...") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Khối 2: Đánh giá riêng cho Tài xế giao hàng
                if (order.shipperId.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFF3FAF7),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "2. Đánh giá Tài xế giao hàng",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = Color(0xFF0F766E)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                (1..5).forEach { star ->
                                    Text(
                                        text = "★",
                                        fontSize = 28.sp,
                                        color = if (star <= driverRating) Color(0xFFFFB300) else Color.LightGray,
                                        modifier = Modifier.clickable { driverRating = star }.padding(horizontal = 4.dp)
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = driverComment,
                                onValueChange = { driverComment = it.take(800) },
                                label = { Text("Nhận xét gửi Tài xế") },
                                placeholder = { Text("Tài xế thân thiện, giao hàng nhanh, đúng hẹn...") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    isSubmitting = true
                    scope.launch {
                        runCatching {
                            val trimmedStoreComment = storeComment.trim()
                            val trimmedDriverComment = driverComment.trim()
                            val dishRatingsPayload = dishRatings.map { (dId, stars) ->
                                mapOf("dishId" to dId, "rating" to stars, "comment" to trimmedStoreComment)
                            }
                            val payload = mutableMapOf<String, Any?>(
                                "orderId" to order.id,
                                "storeRating" to storeRating,
                                "comment" to trimmedStoreComment,
                                "storeComment" to trimmedStoreComment,
                                "dishRatings" to dishRatingsPayload
                            )
                            if (order.shipperId.isNotBlank()) {
                                payload["driverRating"] = driverRating
                                payload["driverComment"] = trimmedDriverComment
                            }
                            FoodHubClient.createObject("reviews", payload)
                        }.onSuccess {
                            onSubmitted()
                        }.onFailure {
                            Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                        }
                        isSubmitting = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC))
            ) { Text(if (isSubmitting) "Đang gửi..." else "Gửi đánh giá") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text("Để sau") }
        }
    )
}
