package com.example.dacs_3_composer.feature.restaurant.manage

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.CopilotUnansweredReviewDto
import com.example.dacs_3_composer.core.model.MerchantCopilotReportDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.*
import kotlinx.coroutines.launch

@Composable
fun RestaurantCopilotScreen(
    onBackClick: () -> Unit,
    onActionNavigate: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var report by remember { mutableStateOf<MerchantCopilotReportDto?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var replyingId by remember { mutableStateOf<String?>(null) }

    fun loadReport() {
        scope.launch {
            isLoading = true
            runCatching { FoodHubClient.getSingle<MerchantCopilotReportDto>("stores/mine/copilot") }
                .onSuccess { report = it }
                .onFailure {
                    Toast.makeText(
                        context,
                        FoodHubClient.extractReadableError(it, "Không tải được dữ liệu Trợ lý vận hành."),
                        Toast.LENGTH_LONG
                    ).show()
                }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { loadReport() }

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
                    Text("Trợ lý Vận hành AI", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Phân tích 30 ngày gần nhất · Gợi ý phản hồi đánh giá",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                }
                RestHeaderIconButton(
                    onClick = { loadReport() },
                    contentDescription = "Làm mới",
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

        if (isLoading && report == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RestColors.Blue)
            }
        } else if (report == null) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopCenter) {
                RestEmptyStateCard(
                    icon = Icons.Default.AutoAwesome,
                    title = "Chưa tải được báo cáo Trợ lý AI",
                    subtitle = "Vui lòng kiểm tra kết nối mạng và thử tải lại.",
                    actionLabel = "Thử lại",
                    onActionClick = { loadReport() }
                )
            }
        } else {
            val data = report!!
            val kpi = data.kpis
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. 30-day operational KPI summary
                item(key = "copilot-kpi") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        CopilotKpiTile(
                            label = "Hoàn tất 30 ngày",
                            value = "${kpi.completionRatePercent}%",
                            sub = "${kpi.completedOrders30d}/${kpi.totalOrders30d} đơn",
                            valueColor = RestColors.Green,
                            modifier = Modifier.weight(1f)
                        )
                        CopilotKpiTile(
                            label = "Tỷ lệ hủy",
                            value = "${kpi.cancelRatePercent}%",
                            sub = "${kpi.cancelledOrders30d} đơn hủy",
                            valueColor = if (kpi.cancelRatePercent >= 10.0) RestColors.Red else RestColors.Ink,
                            modifier = Modifier.weight(1f)
                        )
                        CopilotKpiTile(
                            label = "Đánh giá quán",
                            value = if (kpi.storeRatingCount > 0) "${kpi.storeRatingAvg}★" else "—",
                            sub = "${kpi.unansweredReviewsCount} chưa trả lời",
                            valueColor = RestColors.Blue,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 2. Actionable AI Insights
                item(key = "copilot-insights-header") {
                    RestSectionHeader(title = "Đề xuất vận hành (${data.insights.size})")
                }
                itemsIndexed(data.insights, key = { idx, ins -> "ins-${ins.actionType}-$idx" }) { _, insight ->
                    val (bg, fg, icon) = when (insight.severity.lowercase()) {
                        "warning" -> Triple(RestColors.AmberSoft, RestColors.Amber, Icons.Default.WarningAmber)
                        "success" -> Triple(RestColors.GreenSoft, RestColors.Green, Icons.Default.Verified)
                        else -> Triple(RestColors.BlueSoft, RestColors.Blue, Icons.Default.AutoAwesome)
                    }
                    RestCard(borderColor = fg.copy(alpha = 0.30f)) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(bg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(insight.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                                Text(insight.detail, fontSize = 12.sp, color = RestColors.InkSecondary, lineHeight = 18.sp)
                            }
                        }
                        if (insight.actionType.isNotBlank()) {
                            val ctaLabel = when (insight.actionType) {
                                "menu" -> "Mở Thực đơn"
                                "orders" -> "Xem Đơn hàng"
                                "vouchers" -> "Tạo Voucher quán"
                                "schedule" -> "Chỉnh Giờ mở cửa"
                                "reviews" -> "Xem Đánh giá"
                                else -> "Mở ngay"
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { onActionNavigate(insight.actionType) }) {
                                    Text(ctaLabel, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                                }
                            }
                        }
                    }
                }

                // 3. Peak Hours
                if (data.peakHours.isNotEmpty()) {
                    item(key = "copilot-peak-hours") {
                        RestCard {
                            Text("Khung giờ cao điểm", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                            val maxCnt = data.peakHours.maxOf { it.orderCount }.coerceAtLeast(1)
                            data.peakHours.forEach { ph ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(ph.windowLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Ink)
                                        Text("${ph.orderCount} đơn", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                                    }
                                    LinearProgressIndicator(
                                        progress = { ph.orderCount.toFloat() / maxCnt.toFloat() },
                                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                                        color = RestColors.Blue,
                                        trackColor = RestColors.BlueSoft
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Unanswered Reviews with 1-tap AI Reply Drafts
                if (data.unansweredReviews.isNotEmpty()) {
                    item(key = "copilot-reviews-header") {
                        RestSectionHeader(title = "Gợi ý phản hồi đánh giá (${data.unansweredReviews.size})")
                    }
                    itemsIndexed(data.unansweredReviews, key = { idx, r -> "crev-${r.reviewId}-$idx" }) { _, rev ->
                        CopilotReviewReplyCard(
                            review = rev,
                            isSending = replyingId == rev.reviewId,
                            onSendReply = { replyText ->
                                scope.launch {
                                    replyingId = rev.reviewId
                                    runCatching {
                                        FoodHubClient.create("reviews/${rev.reviewId}/reply", mapOf("reply" to replyText))
                                    }.onSuccess {
                                        Toast.makeText(context, "Đã gửi phản hồi đánh giá", Toast.LENGTH_SHORT).show()
                                        loadReport()
                                    }.onFailure {
                                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                    }
                                    replyingId = null
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CopilotKpiTile(
    label: String,
    value: String,
    sub: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    RestCard(modifier = modifier, contentPadding = PaddingValues(12.dp)) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = RestColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = valueColor, maxLines = 1)
        Text(sub, fontSize = 11.sp, color = RestColors.InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CopilotReviewReplyCard(
    review: CopilotUnansweredReviewDto,
    isSending: Boolean,
    onSendReply: (String) -> Unit
) {
    var draftText by remember(review.reviewId) { mutableStateOf(review.suggestedReply) }
    var selectedToneIdx by remember(review.reviewId) { mutableIntStateOf(0) }

    RestCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(review.customerName.ifBlank { "Khách hàng" }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                Text(formatDateTimeShortVn(review.createdAt), fontSize = 11.sp, color = RestColors.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                repeat(5) { i ->
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = null,
                        tint = if (i < review.rating) Color(0xFFF59E0B) else Color(0xFFCBD5E1),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        if (review.comment.isNotBlank()) {
            Surface(color = RestColors.SurfaceSubtle, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "\"${review.comment}\"",
                    fontSize = 13.sp,
                    color = RestColors.Ink,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (review.draftOptions.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(review.draftOptions, key = { idx, d -> "${review.reviewId}-tone-$idx" }) { idx, opt ->
                    FilterChip(
                        selected = selectedToneIdx == idx,
                        onClick = {
                            selectedToneIdx = idx
                            draftText = opt.text
                        },
                        label = { Text(opt.tone, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RestColors.BlueSoft,
                            selectedLabelColor = RestColors.Blue
                        )
                    )
                }
            }
        }

        OutlinedTextField(
            value = draftText,
            onValueChange = { draftText = it.take(400) },
            label = { Text("Nội dung phản hồi (có thể sửa trước khi gửi)") },
            maxLines = 4,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = { if (draftText.trim().isNotEmpty()) onSendReply(draftText.trim()) },
            enabled = !isSending && draftText.trim().length >= 3,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
        ) {
            if (isSending) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                Spacer(Modifier.width(6.dp))
                Text("Đang gửi...", fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Gửi phản hồi ngay", fontWeight = FontWeight.Bold)
            }
        }
    }
}
