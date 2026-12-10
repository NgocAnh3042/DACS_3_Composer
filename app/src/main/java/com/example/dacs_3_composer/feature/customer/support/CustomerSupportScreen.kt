package com.example.dacs_3_composer.feature.customer.support

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.ComplaintDto
import com.example.dacs_3_composer.core.model.RefundRequestDto
import com.example.dacs_3_composer.core.ui.FoodHubPullToRefresh
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.common.mapComplaintStatusVi
import com.example.dacs_3_composer.feature.customer.common.mapRefundStatusVi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerSupportScreen(
    onBackClick: () -> Unit,
    onOpenOrderDetail: (String) -> Unit,
    onNavigateToChat: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Khiếu nại, 1 = Hoàn tiền
    var complaints by remember { mutableStateOf<List<ComplaintDto>>(emptyList()) }
    var refunds by remember { mutableStateOf<List<RefundRequestDto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadData(isRefresh: Boolean = false) {
        if (isRefresh) isRefreshing = true else isLoading = true
        errorMessage = null
        scope.launch {
            runCatching {
                coroutineScope {
                    val cDef = async { FoodHubClient.list<ComplaintDto>("complaints") }
                    val rDef = async { FoodHubClient.list<RefundRequestDto>("refund-requests") }
                    cDef.await() to rDef.await()
                }
            }.onSuccess { (c, r) ->
                complaints = c
                refunds = r
            }.onFailure { err ->
                errorMessage = FoodHubClient.extractReadableError(err, "Chưa tải được dữ liệu hỗ trợ và hoàn tiền.")
            }
            isLoading = false
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) { loadData() }

    Scaffold(
        containerColor = CustomerColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                },
                title = { Text("Hỗ trợ, khiếu nại & hoàn tiền", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CustomerColors.Ink) },
                actions = {
                    TextButton(onClick = {
                        scope.launch {
                            runCatching { ChatRepository().contactSupport("user") }
                                .onSuccess(onNavigateToChat)
                                .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                        }
                    }) {
                        Icon(Icons.Default.SupportAgent, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Chat CSKH", color = CustomerColors.Primary, fontWeight = FontWeight.SemiBold)
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(CustomerColors.Background)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.White,
                contentColor = CustomerColors.Primary
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Khiếu nại (${complaints.size})", fontWeight = FontWeight.SemiBold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Hoàn tiền (${refunds.size})", fontWeight = FontWeight.SemiBold) }
                )
            }

            FoodHubPullToRefresh(
                refreshing = isRefreshing,
                onRefresh = { loadData(isRefresh = true) },
                modifier = Modifier.fillMaxSize()
            ) {
                when {
                    isLoading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CustomerColors.Primary)
                        }
                    }
                    errorMessage != null && complaints.isEmpty() && refunds.isEmpty() -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(errorMessage!!, color = CustomerColors.Danger)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { loadData() }, colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary)) {
                                Text("Thử lại")
                            }
                        }
                    }
                    selectedTab == 0 -> {
                        if (complaints.isEmpty()) {
                            EmptySupportPlaceholder(
                                title = "Chưa có yêu cầu khiếu nại nào",
                                subtitle = "Nếu đơn hàng gặp vấn đề, bạn có thể gửi khiếu nại trực tiếp trong trang Chi tiết đơn hàng."
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(complaints, key = { "c-${it.id}" }) { comp ->
                                    val (stLabel, stText, stBg) = mapComplaintStatusVi(comp.status)
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { if (comp.orderId.isNotBlank()) onOpenOrderDetail(comp.orderId) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = Color.White,
                                        border = BorderStroke(1.dp, CustomerColors.Border)
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "#${comp.code.ifBlank { comp.id }} · Đơn #${comp.orderCode.ifBlank { comp.orderId }}",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp,
                                                    color = CustomerColors.Ink
                                                )
                                                CustomerStatusBadge(label = stLabel, textColor = stText, bgColor = stBg)
                                            }
                                            Text(comp.categoryLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CustomerColors.Primary)
                                            Text(comp.description, fontSize = 13.sp, color = CustomerColors.SecondaryText)
                                            if (!comp.resolutionNote.isNullOrBlank()) {
                                                Surface(color = CustomerColors.SuccessBg, shape = RoundedCornerShape(8.dp)) {
                                                    Text(
                                                        text = "Kết quả xử lý: ${comp.resolutionNote}",
                                                        fontSize = 12.sp,
                                                        color = CustomerColors.Success,
                                                        modifier = Modifier.padding(8.dp)
                                                    )
                                                }
                                            }
                                            Text("Cập nhật: ${comp.updatedAt.ifBlank { comp.createdAt }}", fontSize = 11.sp, color = CustomerColors.MutedText)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        if (refunds.isEmpty()) {
                            EmptySupportPlaceholder(
                                title = "Chưa có yêu cầu hoàn tiền nào",
                                subtitle = "Các đơn thanh toán PayOS bị hủy hoặc được duyệt hoàn tiền sẽ hiển thị trạng thái rõ ràng tại đây."
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(refunds, key = { "r-${it.id}" }) { req ->
                                    val (stLabel, stText, stBg) = mapRefundStatusVi(req.status)
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { if (req.orderId.isNotBlank()) onOpenOrderDetail(req.orderId) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = Color.White,
                                        border = BorderStroke(1.dp, CustomerColors.Border)
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Đơn #${req.orderCode.ifBlank { req.orderId }}",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp,
                                                    color = CustomerColors.Ink
                                                )
                                                CustomerStatusBadge(label = stLabel, textColor = stText, bgColor = stBg)
                                            }
                                            Text(
                                                text = "Số tiền yêu cầu hoàn: ${formatCustomerVnd(req.amount)}",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = CustomerColors.Primary
                                            )
                                            if (req.reason.isNotBlank()) {
                                                Text("Lý do: ${req.reason}", fontSize = 13.sp, color = CustomerColors.SecondaryText)
                                            }
                                            if (!req.refundReference.isNullOrBlank()) {
                                                Text("Mã tham chiếu hoàn tiền: ${req.refundReference}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CustomerColors.Success)
                                            }
                                            if (!req.resolutionNote.isNullOrBlank()) {
                                                Text("Ghi chú xử lý: ${req.resolutionNote}", fontSize = 12.sp, color = CustomerColors.SecondaryText)
                                            }
                                            Text("Tạo lúc: ${req.createdAt}", fontSize = 11.sp, color = CustomerColors.MutedText)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptySupportPlaceholder(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, fontSize = 13.sp, color = CustomerColors.SecondaryText)
    }
}
