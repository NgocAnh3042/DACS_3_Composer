package com.example.dacs_3_composer.feature.customer.voucher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.Promotion
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerVouchersScreen(
    onBackClick: () -> Unit,
    onOpenCart: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var vouchers by remember { mutableStateOf<List<Promotion>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadVouchers() {
        isLoading = true
        errorMessage = null
        scope.launch {
            runCatching { FoodHubClient.list<Promotion>("promotions") }
                .onSuccess { vouchers = it; isLoading = false }
                .onFailure {
                    errorMessage = FoodHubClient.extractReadableError(it, "Chưa tải được danh sách ưu đãi.")
                    isLoading = false
                }
        }
    }

    LaunchedEffect(Unit) { loadVouchers() }

    val usableVouchers = remember(vouchers) {
        vouchers.filter { it.status.equals("active", true) && (it.usageLimit <= 0 || it.usageCount < it.usageLimit) }
    }
    val exhaustedVouchers = remember(vouchers) {
        vouchers.filterNot { p -> usableVouchers.any { it.id == p.id } }
    }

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
                title = { Text("Ưu đãi & Mã giảm giá", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CustomerColors.Ink) }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(CustomerColors.Background)
        ) {
            when {
                isLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = CustomerColors.Primary)
                }
                errorMessage != null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(errorMessage!!, color = CustomerColors.Danger)
                        Button(onClick = { loadVouchers() }, colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary)) {
                            Text("Thử lại")
                        }
                    }
                }
                vouchers.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.LocalOffer, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(40.dp))
                        Text("Hiện chưa có mã ưu đãi mới", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                        Text("Các mã giảm giá từ FoodHub và cửa hàng sẽ xuất hiện tại đây.", fontSize = 13.sp, color = CustomerColors.SecondaryText)
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (usableVouchers.isNotEmpty()) {
                            item(key = "v-usable-hdr") {
                                Text("Đang có hiệu lực (${usableVouchers.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CustomerColors.SecondaryText)
                            }
                            items(usableVouchers, key = { "u-${it.id}" }) { voucher ->
                                VoucherItemCard(
                                    voucher = voucher,
                                    usable = true,
                                    onCopyCode = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("FoodHub Voucher", voucher.code))
                                        Toast.makeText(context, "Đã sao chép mã ${voucher.code}", Toast.LENGTH_SHORT).show()
                                    },
                                    onUseInCart = onOpenCart
                                )
                            }
                        }
                        if (exhaustedVouchers.isNotEmpty()) {
                            item(key = "v-exh-hdr") {
                                Text("Hết lượt hoặc ngừng áp dụng (${exhaustedVouchers.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CustomerColors.MutedText, modifier = Modifier.padding(top = 6.dp))
                            }
                            items(exhaustedVouchers, key = { "e-${it.id}" }) { voucher ->
                                VoucherItemCard(
                                    voucher = voucher,
                                    usable = false,
                                    onCopyCode = {},
                                    onUseInCart = {}
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoucherItemCard(
    voucher: Promotion,
    usable: Boolean,
    onCopyCode: () -> Unit,
    onUseInCart: () -> Unit
) {
    val discountLabel = when (voucher.type) {
        "percentage" -> "Giảm ${voucher.value.toInt()}%" + if (voucher.maxDiscount > 0) " (tối đa ${formatCustomerVnd(voucher.maxDiscount)})" else ""
        "free_shipping" -> "Giảm phí giao" + if (voucher.maxDiscount > 0) " tới ${formatCustomerVnd(voucher.maxDiscount)}" else ""
        else -> "Giảm ${formatCustomerVnd(voucher.value)}"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (usable) Color.White else CustomerColors.Background,
        border = BorderStroke(1.dp, if (usable) CustomerColors.Border else CustomerColors.Divider)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.LocalOffer, contentDescription = null, tint = if (usable) CustomerColors.Primary else CustomerColors.MutedText, modifier = Modifier.size(18.dp))
                    Text(voucher.code, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = if (usable) CustomerColors.Primary else CustomerColors.MutedText)
                }
                CustomerStatusBadge(
                    label = if (usable) discountLabel else "Hết hiệu lực",
                    textColor = if (usable) CustomerColors.Success else CustomerColors.MutedText,
                    bgColor = if (usable) CustomerColors.SuccessBg else CustomerColors.Divider
                )
            }
            Text(voucher.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CustomerColors.Ink)
            if (voucher.description.isNotBlank()) {
                Text(voucher.description, fontSize = 12.sp, color = CustomerColors.SecondaryText)
            }
            val scopeText = if (!voucher.storeId.isNullOrBlank()) "Áp dụng tại cửa hàng tài trợ" else "Áp dụng toàn nền tảng FoodHub"
            val minText = if (voucher.minOrderValue > 0) "Đơn tối thiểu ${formatCustomerVnd(voucher.minOrderValue)}" else "Không yêu cầu giá trị tối thiểu"
            Text("$minText · $scopeText", fontSize = 12.sp, color = CustomerColors.MutedText)
            if (usable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onCopyCode,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sao chép mã", fontSize = 12.sp)
                    }
                    Button(
                        onClick = onUseInCart,
                        colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("Dùng trong giỏ hàng", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
