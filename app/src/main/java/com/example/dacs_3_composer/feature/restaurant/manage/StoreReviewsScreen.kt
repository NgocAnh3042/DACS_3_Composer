package com.example.dacs_3_composer.feature.restaurant.manage

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.ReviewDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.RestCard
import com.example.dacs_3_composer.feature.restaurant.common.RestColors
import com.example.dacs_3_composer.feature.restaurant.common.formatDateTimeShortVn
import kotlinx.coroutines.launch

private enum class StoreReviewFilter(val label: String) {
    ALL("Tất cả"),
    UNANSWERED("Chưa phản hồi"),
    DISH("Theo món"),
    STORE("Theo quán")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreReviewsScreen(
    canReply: Boolean,
    onBackClick: () -> Unit,
    onReplied: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reviews by remember { mutableStateOf<List<ReviewDto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf(StoreReviewFilter.ALL) }
    var replyingReview by remember { mutableStateOf<ReviewDto?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadNonce) {
        isLoading = true
        runCatching { FoodHubClient.list<ReviewDto>("reviews", mapOf("scope" to "restaurant")) }
            .onSuccess { reviews = it }
            .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
        isLoading = false
    }

    val filtered = remember(reviews, filter) {
        reviews.filter { rev ->
            when (filter) {
                StoreReviewFilter.ALL -> true
                StoreReviewFilter.UNANSWERED -> rev.sellerReply.isNullOrBlank()
                StoreReviewFilter.DISH -> rev.reviewType.equals("DISH", ignoreCase = true)
                StoreReviewFilter.STORE -> !rev.reviewType.equals("DISH", ignoreCase = true)
            }
        }
    }

    Scaffold(
        containerColor = RestColors.Bg,
        topBar = {
            TopAppBar(
                title = { Text("Đánh giá khách hàng (${reviews.size})", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RestColors.Blue)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().background(RestColors.Surface).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(StoreReviewFilter.entries) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(f.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RestColors.Blue,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
            HorizontalDivider(color = RestColors.Divider)

            if (isLoading && reviews.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = RestColors.Blue)
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("Không có đánh giá nào ở mục này.", color = RestColors.Muted, fontSize = 14.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(filtered, key = { idx, rev -> "srev-${rev.reviewType}-${rev.id}-$idx" }) { _, rev ->
                        val stars = (if (rev.reviewType.equals("DISH", ignoreCase = true)) rev.rating else rev.storeRating).coerceIn(1, 5)
                        RestCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(rev.customerName.ifBlank { "Khách hàng" }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                                    Text(formatDateTimeShortVn(rev.createdAt), fontSize = 11.sp, color = RestColors.Muted)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    repeat(5) { starIdx ->
                                        Icon(
                                            imageVector = Icons.Default.Star,
                                            contentDescription = null,
                                            tint = if (starIdx < stars) Color(0xFFF59E0B) else Color(0xFFCBD5E1),
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }

                            if (!rev.dishName.isNullOrBlank()) {
                                Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(6.dp)) {
                                    Text(
                                        text = "Món: ${rev.dishName}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = RestColors.Blue,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Text(
                                text = rev.comment.ifBlank { "Khách hàng đã đánh giá $stars sao." },
                                fontSize = 13.sp,
                                color = RestColors.InkSecondary
                            )

                            if (!rev.sellerReply.isNullOrBlank()) {
                                Surface(color = RestColors.SurfaceSubtle, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Phản hồi của quán:", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                                        Text(rev.sellerReply, fontSize = 12.sp, color = RestColors.Ink)
                                    }
                                }
                            } else if (canReply) {
                                OutlinedButton(
                                    onClick = { replyingReview = rev },
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.heightIn(min = 40.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, modifier = Modifier.size(16.dp), tint = RestColors.Blue)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Phản hồi khách hàng", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RestColors.Blue)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    replyingReview?.let { rev ->
        var replyText by remember(rev.id) { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!sending) replyingReview = null },
            title = { Text("Phản hồi đánh giá của ${rev.customerName.ifBlank { "khách" }}", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = { replyText = it.take(800) },
                    label = { Text("Nội dung phản hồi *") },
                    placeholder = { Text("Cảm ơn quý khách đã ủng hộ quán...") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = !sending,
                    onClick = {
                        if (replyText.trim().length < 2) {
                            Toast.makeText(context, "Vui lòng nhập nội dung phản hồi.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        sending = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.updateObject(
                                    "reviews",
                                    rev.id,
                                    mapOf(
                                        "sellerReply" to replyText.trim(),
                                        "reviewType" to rev.reviewType
                                    )
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã gửi phản hồi đánh giá.", Toast.LENGTH_SHORT).show()
                                replyingReview = null
                                reloadNonce++
                                onReplied()
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            sending = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text(if (sending) "Đang gửi..." else "Gửi phản hồi") }
            },
            dismissButton = { TextButton(onClick = { replyingReview = null }, enabled = !sending) { Text("Hủy") } }
        )
    }
}
