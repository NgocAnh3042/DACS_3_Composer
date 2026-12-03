package com.example.dacs_3_composer.feature.customer.cart.presentation

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Money
import androidx.compose.material.icons.filled.Payment
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.OrderQuoteDto
import com.example.dacs_3_composer.core.model.Promotion
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.User
import com.example.dacs_3_composer.core.model.UserAddress
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerDeliveryAddressPolicy
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.profile.AddressFormDialog
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.floor

data class SavedAddress(
    val id: String = "",
    val name: String = "",
    val phone: String = "",
    val address: String = "",
    val addressDetail: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val isDefault: Boolean = false
)

private data class ScheduleSlotOption(
    val label: String,
    val isoDateTime: String?
)

private fun buildScheduleSlotOptions(): List<ScheduleSlotOption> {
    val now = ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"))
    val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    val disp = DateTimeFormatter.ofPattern("HH:mm dd/MM")
    val rounded = now.plusMinutes(45).let { base ->
        val rem = base.minute % 15
        if (rem == 0) base.withSecond(0).withNano(0)
        else base.plusMinutes((15 - rem).toLong()).withSecond(0).withNano(0)
    }
    val slots = mutableListOf(ScheduleSlotOption("Giao ngay", null))
    listOf(0L, 30L, 60L, 120L, 180L).forEach { addMins ->
        val dt = rounded.plusMinutes(addMins)
        if (dt.hour in 8..21) {
            slots += ScheduleSlotOption("Hẹn ${dt.format(disp)}", dt.format(fmt))
        }
    }
    return slots
}

private fun calculatePromoSavings(promo: Promotion, subtotal: Double, shippingFee: Double): Double {
    if (subtotal < promo.minOrderValue) return 0.0
    return when (promo.type) {
        "percentage" -> {
            val raw = floor((subtotal * promo.value) / 100.0)
            val capped = if (promo.maxDiscount > 0) raw.coerceAtMost(promo.maxDiscount) else raw
            capped.coerceAtMost(subtotal)
        }
        "fixed" -> promo.value.coerceAtMost(subtotal + shippingFee)
        "free_shipping" -> if (promo.maxDiscount > 0) shippingFee.coerceAtMost(promo.maxDiscount) else shippingFee
        else -> 0.0
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CartScreen(
    cartViewModel: CartViewModel,
    onBackClick: () -> Unit,
    onNavigateToPayment: (String, Double) -> Unit,
    sessionViewModel: CustomerSessionViewModel? = null
) {
    val cartUiState by cartViewModel.uiState.collectAsStateWithLifecycle()
    val sessionState = sessionViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val context = LocalContext.current
    val screenScope = rememberCoroutineScope()
    val cartItems = cartUiState.cartItems
    val totalDishPrice = cartViewModel.getTotalPrice()

    var currentName by remember { mutableStateOf("Chưa cập nhật tên") }
    var currentPhone by remember { mutableStateOf("Chưa có số điện thoại") }
    var currentAddress by remember { mutableStateOf("Chưa có địa chỉ giao hàng. Vui lòng thêm!") }
    var currentAddressDetail by remember { mutableStateOf("") }
    var currentLat by remember { mutableStateOf(0.0) }
    var currentLng by remember { mutableStateOf(0.0) }
    var currentStore by remember { mutableStateOf<RestaurantDetail?>(null) }
    var orderNote by remember { mutableStateOf("") }

    // P2: Đặt hộ người khác (separate recipient name/phone for this order snapshot only)
    var orderForOther by remember { mutableStateOf(false) }
    var otherRecipientName by remember { mutableStateOf("") }
    var otherRecipientPhone by remember { mutableStateOf("") }

    // 409 PRICE_CHANGED confirmation dialog state (oldTotal -> newTotal)
    var pendingPriceChangedOldTotal by remember { mutableStateOf<Double?>(null) }
    var pendingPriceChangedMessage by remember { mutableStateOf<String?>(null) }
    var incompatibleAddressDistanceKm by remember { mutableStateOf<Double?>(null) }

    val scheduleSlots = remember { buildScheduleSlotOptions() }
    var selectedScheduleIso by remember { mutableStateOf<String?>(null) }

    var savedAddressesList by remember { mutableStateOf<List<SavedAddress>>(emptyList()) }
    var showMapDialog by remember { mutableStateOf(false) }
    var editingAddressIndex by remember { mutableStateOf<Int?>(null) }
    var addressToEditData by remember { mutableStateOf<SavedAddress?>(null) }

    val activeRestaurantId = cartUiState.currentRestaurantId.ifBlank {
        cartItems.firstOrNull()?.dish?.restaurantId.orEmpty()
    }

    LaunchedEffect(activeRestaurantId) {
        if (activeRestaurantId.isNotBlank() && activeRestaurantId != "RES_DEFAULT") {
            runCatching { FoodHubClient.get<RestaurantDetail>("stores", activeRestaurantId) }
                .onSuccess { currentStore = it }
        }
    }

    LaunchedEffect(Unit) {
        cartViewModel.fetchPromotionsFromFirebase()
        cartViewModel.revalidateRestoredCart()

        if (FirebaseAuth.getInstance().currentUser != null) runCatching {
            val user = FoodHubClient.get<User>("users", "me")
            currentName = user.getDisplayName().ifBlank { "Chưa cập nhật tên" }
            currentPhone = user.phoneNumber.ifBlank { user.phone.ifBlank { "Chưa có số điện thoại" } }
            savedAddressesList = FoodHubClient.list("addresses")
            val activeSession = sessionState?.sessionAddress
            if (activeSession != null && activeSession.addressLine.isNotBlank() && activeSession.hasValidCoordinates) {
                if (activeSession.receiverName.isNotBlank()) currentName = activeSession.receiverName
                if (activeSession.receiverPhone.isNotBlank()) currentPhone = activeSession.receiverPhone
                currentAddress = activeSession.addressLine
                currentAddressDetail = activeSession.addressDetail
                currentLat = activeSession.latitude ?: 0.0
                currentLng = activeSession.longitude ?: 0.0
            } else {
                (savedAddressesList.firstOrNull { it.isDefault } ?: savedAddressesList.firstOrNull())?.let {
                    currentName = it.name; currentPhone = it.phone; currentAddress = it.address
                    currentAddressDetail = it.addressDetail; currentLat = it.latitude; currentLng = it.longitude
                }
            }
        }.onFailure { android.util.Log.e("CartScreen", "Không tải được dữ liệu MySQL: ${it.message}") }
    }

    LaunchedEffect(currentStore, currentLat, currentLng) {
        val (compatible, dist) = CustomerDeliveryAddressPolicy.checkCartCompatibility(
            currentStore?.latitude,
            currentStore?.longitude,
            currentLat.takeIf { it != 0.0 },
            currentLng.takeIf { it != 0.0 }
        )
        incompatibleAddressDistanceKm = if (!compatible) dist else null
    }

    // Hộp thoại xác nhận thay giỏ hàng khi chọn món từ quán khác
    cartUiState.pendingRestaurantSwitch?.let { pending ->
        AlertDialog(
            onDismissRequest = { cartViewModel.dismissSwitchRestaurant() },
            title = { Text("Thay đổi nhà hàng trong giỏ?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Giỏ hàng của bạn đang có món từ \"${cartUiState.currentRestaurantName.ifBlank { "quán khác" }}\". Mỗi đơn hàng chỉ đặt từ một nhà hàng — bạn có muốn làm mới giỏ để thêm \"${pending.dish.name}\" không?")
            },
            confirmButton = {
                Button(
                    onClick = { cartViewModel.confirmSwitchRestaurant() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC))
                ) { Text("Đồng ý đổi quán") }
            },
            dismissButton = {
                TextButton(onClick = { cartViewModel.dismissSwitchRestaurant() }) { Text("Giữ giỏ hiện tại") }
            }
        )
    }

    var showAddressBottomSheet by remember { mutableStateOf(false) }
    val addressSheetState = rememberModalBottomSheetState()

    val orderDistanceKm = remember(currentStore, currentLat, currentLng) {
        DeliveryEstimate.distanceKm(currentStore?.latitude, currentStore?.longitude, currentLat, currentLng)
    }
    val orderEtaText = remember(orderDistanceKm, currentStore) {
        DeliveryEstimate.estimateDeliveryMinutes(orderDistanceKm, currentStore?.deliveryTime)
    }
    val shippingFee = remember(orderDistanceKm) {
        DeliveryEstimate.shippingFee(orderDistanceKm)
    }

    var paymentMethod by remember { mutableStateOf("CASH") }

    val listPromotionsFromFirebase = cartUiState.availablePromotions
    var selectedPromotion by remember { mutableStateOf<Promotion?>(null) }
    var showVoucherBottomSheet by remember { mutableStateOf(false) }
    val voucherSheetState = rememberModalBottomSheetState()

    // Đồng nhất công thức tính voucher với OrderDomainService::calculateVoucherDiscount trên server
    val discount = remember(selectedPromotion, totalDishPrice, shippingFee) {
        val promo = selectedPromotion
        if (promo != null && totalDishPrice >= promo.minOrderValue) {
            when (promo.type) {
                "percentage" -> {
                    val raw = floor((totalDishPrice * promo.value) / 100.0)
                    val capped = if (promo.maxDiscount > 0) raw.coerceAtMost(promo.maxDiscount) else raw
                    capped.coerceAtMost(totalDishPrice)
                }
                "fixed" -> promo.value.coerceAtMost(totalDishPrice + shippingFee)
                "free_shipping" -> {
                    if (promo.maxDiscount > 0) shippingFee.coerceAtMost(promo.maxDiscount) else shippingFee
                }
                else -> 0.0
            }
        } else 0.0
    }

    val finalTotalFallback = (totalDishPrice + shippingFee - discount).coerceAtLeast(0.0)
    var serverQuote by remember { mutableStateOf<OrderQuoteDto?>(null) }
    var quoteReloadTrigger by remember { mutableIntStateOf(0) }

    val cartQuoteSignature = remember(cartItems, activeRestaurantId, currentLat, currentLng, selectedPromotion?.id, paymentMethod, quoteReloadTrigger) {
        buildString {
            append(activeRestaurantId).append('|')
            append(cartItems.joinToString(";") { "${it.lineKey}x${it.quantity}@${it.unitPriceWithOptions}" }).append('|')
            append(currentLat).append(',').append(currentLng).append('|')
            append(selectedPromotion?.id.orEmpty()).append('|')
            append(paymentMethod).append('|')
            append(quoteReloadTrigger)
        }
    }

    LaunchedEffect(cartQuoteSignature) {
        if (cartItems.isEmpty() || activeRestaurantId.isBlank() || activeRestaurantId == "RES_DEFAULT") {
            serverQuote = null
            return@LaunchedEffect
        }
        val itemsPayload = cartItems.map { item ->
            mapOf(
                "dishId" to item.dish.id,
                "quantity" to item.quantity,
                "optionIds" to item.selectedOptions.mapNotNull { it.optionId.toIntOrNull() }
            )
        }
        val quoteReq = mutableMapOf<String, Any?>(
            "restaurantId" to activeRestaurantId,
            "customerLat" to currentLat,
            "customerLng" to currentLng,
            "paymentMethod" to paymentMethod,
            "appliedPromotionId" to selectedPromotion?.id,
            "items" to itemsPayload
        )
        runCatching {
            FoodHubClient.post<OrderQuoteDto>("orders/quote", quoteReq)
        }.onSuccess { q ->
            serverQuote = q
        }
    }

    val effectiveServiceFee = serverQuote?.serviceFeeVnd?.toDouble() ?: 0.0
    val effectiveShippingFee = serverQuote?.shippingFeeVnd?.toDouble() ?: shippingFee
    val effectiveDiscount = serverQuote?.discountVnd?.toDouble() ?: discount
    val finalTotal = serverQuote?.totalVnd?.toDouble() ?: (totalDishPrice + effectiveShippingFee + effectiveServiceFee - effectiveDiscount).coerceAtLeast(0.0)
    val hasUnavailableItems = cartItems.any { !it.dish.isAvailable }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Xác nhận đặt hàng", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) { Icon(Icons.Default.ArrowBack, contentDescription = "Quay lại") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        bottomBar = {
            if (cartItems.isNotEmpty()) {
                Surface(modifier = Modifier.fillMaxWidth(), tonalElevation = 8.dp, shadowElevation = 8.dp, color = Color.White) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding()) {
                        Button(
                            enabled = !cartUiState.isPlacingOrder && !hasUnavailableItems && cartUiState.storeClosedNotice == null && incompatibleAddressDistanceKm == null,
                            onClick = {
                                if (currentAddress.contains("Chưa có địa chỉ")) {
                                    Toast.makeText(context, "Vui lòng chọn địa chỉ giao hàng trước!", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                if (currentLat == 0.0 && currentLng == 0.0) {
                                    Toast.makeText(context, "Địa chỉ này chưa có tọa độ trên bản đồ. Hãy sửa và ghim lại vị trí.", Toast.LENGTH_LONG).show()
                                    return@Button
                                }
                                if (selectedPromotion != null && totalDishPrice < selectedPromotion!!.minOrderValue) {
                                    Toast.makeText(context, "Đơn hàng chưa đạt mức tối thiểu của voucher đã chọn!", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }

                                val finalRecipientName = if (orderForOther) otherRecipientName.trim() else currentName
                                val finalRecipientPhone = if (orderForOther) otherRecipientPhone.trim() else currentPhone
                                if (orderForOther && (finalRecipientName.isBlank() || finalRecipientPhone.length < 9)) {
                                    Toast.makeText(context, "Vui lòng nhập đầy đủ tên và số điện thoại người nhận hộ.", Toast.LENGTH_LONG).show()
                                    return@Button
                                }
                                val submittedTotal = finalTotal
                                val finalNoteWithRecipientHint = if (orderForOther) {
                                    ("[Đặt hộ người nhận: $finalRecipientName - $finalRecipientPhone] " + orderNote.trim()).trim()
                                } else orderNote.trim()

                                cartViewModel.placeOrder(
                                    customerName = finalRecipientName,
                                    customerPhone = finalRecipientPhone,
                                    customerAddress = if (currentAddressDetail.isNotBlank() && currentAddressDetail != currentAddress) "$currentAddressDetail, $currentAddress" else currentAddress,
                                    customerLat = currentLat,
                                    customerLng = currentLng,
                                    restaurantId = activeRestaurantId.ifBlank { "RES_DEFAULT" },
                                    restaurantName = cartUiState.currentRestaurantName.ifBlank { currentStore?.name.orEmpty() }.ifBlank { "Cửa hàng đối tác" },
                                    shippingFee = effectiveShippingFee,
                                    totalDishPrice = totalDishPrice,
                                    finalTotal = submittedTotal,
                                    appliedPromotionId = selectedPromotion?.id,
                                    appliedPromotionTitle = selectedPromotion?.title.orEmpty(),
                                    promotionDiscount = effectiveDiscount,
                                    paymentMethod = paymentMethod,
                                    scheduledFor = selectedScheduleIso,
                                    orderNote = finalNoteWithRecipientHint,
                                    expectedPolicyCode = serverQuote?.feePolicyCode,
                                    onSuccess = { orderId ->
                                        if (paymentMethod == "ONLINE") {
                                            onNavigateToPayment(orderId, submittedTotal)
                                        } else {
                                            Toast.makeText(context, "Đặt hàng thành công!", Toast.LENGTH_LONG).show()
                                            onBackClick()
                                        }
                                    },
                                    onFailure = { error ->
                                        quoteReloadTrigger++
                                        if (error.contains("giá", ignoreCase = true) || error.contains("tổng tiền", ignoreCase = true) || error.contains("chính sách phí", ignoreCase = true)) {
                                            pendingPriceChangedOldTotal = submittedTotal
                                            pendingPriceChangedMessage = error
                                        } else {
                                            Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (cartUiState.isPlacingOrder) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Đang xử lý đơn hàng...", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            } else {
                                val buttonText = when {
                                    cartUiState.storeClosedNotice != null -> "Quán đang tạm đóng cửa"
                                    hasUnavailableItems -> "Vui lòng xóa món đã hết bán"
                                    incompatibleAddressDistanceKm != null -> "Địa chỉ quá phạm vi giao hàng"
                                    paymentMethod == "ONLINE" -> "Đặt và thanh toán — ${formatCustomerVnd(finalTotal)}"
                                    else -> "Đặt hàng — ${formatCustomerVnd(finalTotal)}"
                                }
                                Text(buttonText, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding).background(Color(0xFFF8F9FA))) {
            if (cartItems.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("Giỏ hàng của bạn đang trống", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color(0xFF1A1A1A))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Hãy chọn món ngon yêu thích từ thực đơn nhà hàng nhé!", fontSize = 14.sp, color = Color.Gray)
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(onClick = onBackClick, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC))) {
                        Text("Tiếp tục chọn món")
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Cảnh báo thay đổi giá / ngừng bán sau khi khôi phục giỏ hàng
                    if (cartUiState.revalidationWarnings.isNotEmpty()) {
                        item(key = "revalidation-warnings") {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Cập nhật mới nhất từ cửa hàng", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFFE65100))
                                        }
                                        TextButton(onClick = { cartViewModel.dismissRevalidationWarnings() }) {
                                            Text("Đã hiểu", fontSize = 12.sp)
                                        }
                                    }
                                    cartUiState.revalidationWarnings.forEach { warn ->
                                        Text("• $warn", fontSize = 13.sp, color = Color(0xFF5D4037))
                                    }
                                }
                            }
                        }
                    }

                    // Thông tin giao hàng
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = "Thông tin giao hàng", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                    Row(modifier = Modifier.clickable { showAddressBottomSheet = true }, verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Edit, contentDescription = null, tint = Color(0xFF2159BC), modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(text = "Thay đổi / Quản lý", fontSize = 13.sp, color = Color(0xFF2159BC), fontWeight = FontWeight.Medium)
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(text = currentName, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Phone, contentDescription = null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(text = currentPhone, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.DarkGray)
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(Icons.Default.LocationOn, contentDescription = null, tint = Color.Red, modifier = Modifier.size(18.dp).padding(top = 2.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        if (currentAddressDetail.isNotBlank() && currentAddressDetail != currentAddress) {
                                            Text(text = "Chi tiết: $currentAddressDetail", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color(0xFF2159BC))
                                            Spacer(modifier = Modifier.height(2.dp))
                                        }
                                        Text(text = currentAddress, fontSize = 14.sp, color = Color.DarkGray)
                                    }
                                }

                                if (incompatibleAddressDistanceKm != null) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Surface(color = CustomerColors.DangerBg, shape = RoundedCornerShape(10.dp)) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = "Địa chỉ nhận cách quán khoảng ${DeliveryEstimate.formatDistance(incompatibleAddressDistanceKm!!)}, vượt phạm vi giao (${CustomerDeliveryAddressPolicy.MAX_DELIVERY_DISTANCE_KM.toInt()} km).",
                                                fontSize = 12.sp,
                                                color = CustomerColors.Danger,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { showAddressBottomSheet = true }) {
                                                    Text("Đổi địa chỉ khác", fontSize = 12.sp, color = CustomerColors.Primary)
                                                }
                                                TextButton(onClick = { cartViewModel.clearCart() }) {
                                                    Text("Xóa giỏ để chọn quán gần hơn", fontSize = 12.sp, color = CustomerColors.Danger)
                                                }
                                            }
                                        }
                                    }
                                }

                                HorizontalDivider(color = CustomerColors.Divider, modifier = Modifier.padding(vertical = 10.dp))

                                // P2: Đặt hộ người khác (không cấp quyền truy cập tài khoản hay lịch sử người đặt)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Đặt hộ người khác", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CustomerColors.Ink)
                                        Text("Chỉ áp dụng tên & SĐT người nhận cho đơn này", fontSize = 11.sp, color = CustomerColors.MutedText)
                                    }
                                    Switch(checked = orderForOther, onCheckedChange = { orderForOther = it })
                                }
                                if (orderForOther) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = otherRecipientName,
                                        onValueChange = { otherRecipientName = it.take(80) },
                                        label = { Text("Tên người nhận hộ") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = otherRecipientPhone,
                                        onValueChange = { otherRecipientPhone = it.filter { ch -> ch.isDigit() || ch == '+' }.take(15) },
                                        label = { Text("Số điện thoại người nhận hộ") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Khung chọn Thời gian nhận món (Giao ngay / Hẹn giờ giao - Stage 5.1)
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Schedule, contentDescription = null, tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Thời gian giao hàng", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(scheduleSlots, key = { it.isoDateTime ?: "now" }) { slot ->
                                        val selected = selectedScheduleIso == slot.isoDateTime
                                        FilterChip(
                                            selected = selected,
                                            onClick = { selectedScheduleIso = slot.isoDateTime },
                                            label = { Text(slot.label, fontSize = 13.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFF2159BC),
                                                selectedLabelColor = Color.White
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Phương thức thanh toán
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(text = "Phương thức thanh toán", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                Spacer(modifier = Modifier.height(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (paymentMethod == "CASH") Color(0xFFE8F0FE) else Color(0xFFF1F3F4))
                                            .border(1.dp, if (paymentMethod == "CASH") Color(0xFF2159BC) else Color.Transparent, RoundedCornerShape(8.dp))
                                            .clickable { paymentMethod = "CASH" }
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Money, contentDescription = null, tint = if (paymentMethod == "CASH") Color(0xFF2159BC) else Color.Gray)
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Thanh toán khi nhận hàng (COD)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (paymentMethod == "CASH") Color(0xFF2159BC) else Color.Black)
                                            Text("Thanh toán bằng tiền mặt khi shipper giao hàng", fontSize = 12.sp, color = Color.Gray)
                                        }
                                        RadioButton(selected = paymentMethod == "CASH", onClick = { paymentMethod = "CASH" })
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (paymentMethod == "ONLINE") Color(0xFFE8F0FE) else Color(0xFFF1F3F4))
                                            .border(1.dp, if (paymentMethod == "ONLINE") Color(0xFF2159BC) else Color.Transparent, RoundedCornerShape(8.dp))
                                            .clickable { paymentMethod = "ONLINE" }
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Payment, contentDescription = null, tint = if (paymentMethod == "ONLINE") Color(0xFF2159BC) else Color.Gray)
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Chuyển khoản / Mã QR PayOS", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (paymentMethod == "ONLINE") Color(0xFF2159BC) else Color.Black)
                                            Text("Thanh toán trực tuyến an toàn qua PayOS", fontSize = 12.sp, color = Color.Gray)
                                        }
                                        RadioButton(selected = paymentMethod == "ONLINE", onClick = { paymentMethod = "ONLINE" })
                                    }
                                }
                            }
                        }
                    }

                    // Món ăn đã chọn (tách dòng theo tùy chọn lineKey)
                    item {
                        Text(
                            text = "Món ăn đã chọn (${cartUiState.currentRestaurantName.ifBlank { "Cửa hàng" }})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.Gray,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    items(cartItems, key = { it.lineKey }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = if (item.dish.isAvailable) Color.White else Color(0xFFFCE8E6)),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                AsyncImage(model = item.dish.imageUrl, contentDescription = null, modifier = Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = item.dish.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1A1A1A), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (item.selectedOptions.isNotEmpty()) {
                                        Text(
                                            text = item.optionsSummary,
                                            fontSize = 12.sp,
                                            color = Color(0xFF4B5563),
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                    if (item.note.isNotBlank()) {
                                        Text(
                                            text = "Ghi chú: ${item.note}",
                                            fontSize = 11.sp,
                                            color = Color.Gray,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                    if (!item.dish.isAvailable) {
                                        Text("Tạm ngừng bán — vui lòng xóa món này", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFC5221F), modifier = Modifier.padding(top = 2.dp))
                                    } else {
                                        Text(
                                            text = "${String.format("%,.0f", item.unitPriceWithOptions)} đ",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF2159BC),
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedIconButton(
                                        onClick = { cartViewModel.minusFromCartLine(item.lineKey) },
                                        modifier = Modifier.size(28.dp),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        if (item.quantity == 1) Icon(Icons.Default.Delete, contentDescription = "Xóa", modifier = Modifier.size(14.dp), tint = Color.Red)
                                        else Text("-", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                                    }
                                    Text(text = "${item.quantity}", modifier = Modifier.padding(horizontal = 6.dp), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    if (item.dish.isAvailable) {
                                        OutlinedIconButton(
                                            onClick = { cartViewModel.incrementCartLine(item.lineKey) },
                                            modifier = Modifier.size(28.dp),
                                            shape = RoundedCornerShape(6.dp)
                                        ) { Text("+", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Black) }
                                    }
                                }
                            }
                        }
                    }

                    // Ghi chú cho nhà hàng / tài xế
                    item {
                        OutlinedTextField(
                            value = orderNote,
                            onValueChange = { orderNote = it.take(300) },
                            label = { Text("Ghi chú đơn hàng (không bắt buộc)") },
                            placeholder = { Text("VD: Ít cay, không lấy đũa nhựa, gọi khi tới sảnh...") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = Color.White,
                                focusedContainerColor = Color.White
                            )
                        )
                    }

                    // Khuyến mãi
                    item {
                        Card(modifier = Modifier.fillMaxWidth().clickable { showVoucherBottomSheet = true }, colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = "🎟️ ", fontSize = 18.sp)
                                    if (selectedPromotion == null) Text(text = "Thêm mã khuyến mãi", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    else Text(text = "Áp dụng: ${selectedPromotion!!.code}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                                }
                                Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = Color.Gray)
                            }
                        }
                    }

                    // Chi tiết hóa đơn
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(text = "Chi tiết hóa đơn", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Tổng giá món (kèm tùy chọn)", color = Color.DarkGray, fontSize = 14.sp)
                                    Text("${String.format("%,.0f", totalDishPrice)} đ", fontSize = 14.sp)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (orderDistanceKm != null) {
                                                "Phí giao hàng (${DeliveryEstimate.formatDistance(orderDistanceKm)} · ~$orderEtaText)"
                                            } else {
                                                "Phí giao hàng"
                                            },
                                            color = Color.DarkGray,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = "1–3 km: 15.000đ · Mỗi 1 km tiếp theo: +10.000đ (chốt cố định khi đặt)",
                                            color = Color.Gray,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Text("+ ${String.format("%,.0f", effectiveShippingFee)} đ", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                }
                                if (effectiveServiceFee > 0) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Phí dịch vụ nền tảng", color = Color.DarkGray, fontSize = 14.sp)
                                            Text("Phí vận hành & chăm sóc đơn hàng FoodHub", color = Color.Gray, fontSize = 11.sp)
                                        }
                                        Text("+ ${String.format("%,.0f", effectiveServiceFee)} đ", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                                if (selectedPromotion != null && effectiveDiscount > 0) {
                                    val sourceHint = when (serverQuote?.voucherFundingSource) {
                                        "MERCHANT" -> " · Cửa hàng tài trợ"
                                        "PLATFORM" -> " · FoodHub tài trợ"
                                        else -> ""
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Khuyến mãi (${selectedPromotion!!.code}$sourceHint)", color = Color.DarkGray, fontSize = 14.sp)
                                        Text("- ${String.format("%,.0f", effectiveDiscount)} đ", fontSize = 14.sp, color = Color.Red)
                                    }
                                }
                                HorizontalDivider(color = Color(0xFFEEEEEE), thickness = 1.dp, modifier = Modifier.padding(vertical = 4.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("Tổng thanh toán", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    Text(text = "${String.format("%,.0f", finalTotal)} đ", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color(0xFF2159BC))
                                }
                            }
                        }
                    }
                }
            }

            if (showAddressBottomSheet) {
                ModalBottomSheet(onDismissRequest = { showAddressBottomSheet = false }, sheetState = addressSheetState, containerColor = Color.White) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "Thay đổi thông tin nhận hàng", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { editingAddressIndex = null; addressToEditData = null; showMapDialog = true }) {
                                Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Thêm mới", fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        if (savedAddressesList.isEmpty()) {
                            Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Text("Bạn chưa lưu địa chỉ nào.", color = Color.Gray) }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(savedAddressesList.size, key = { savedAddressesList[it].id.ifBlank { "address-$it" } }) { index ->
                                    val info = savedAddressesList[index]
                                    val isSelected = currentAddress == info.address && currentPhone == info.phone && currentName == info.name
                                    Card(
                                        modifier = Modifier.fillMaxWidth().border(1.dp, if (isSelected) Color(0xFF2159BC) else Color(0xFFEEEEEE), RoundedCornerShape(12.dp)).clickable {
                                            currentName = info.name; currentPhone = info.phone; currentAddress = info.address; currentAddressDetail = info.addressDetail; currentLat = info.latitude; currentLng = info.longitude
                                            showAddressBottomSheet = false
                                        },
                                        colors = CardDefaults.cardColors(containerColor = if (isSelected) Color(0xFFE8F0FE) else Color(0xFFFAFAFA))
                                    ) {
                                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(text = "👤 ${info.name}", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                                Text(text = "📞 ${info.phone}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.DarkGray)
                                                if (info.addressDetail.isNotBlank() && info.addressDetail != info.address) Text(text = "🏠 Chi tiết: ${info.addressDetail}", fontSize = 13.sp, color = Color(0xFF2159BC), fontWeight = FontWeight.Medium)
                                                Text(text = "📍 Định vị: ${info.address}", fontSize = 13.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                IconButton(onClick = { editingAddressIndex = index; addressToEditData = info; showMapDialog = true }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Edit, contentDescription = "Sửa", tint = Color(0xFF2159BC), modifier = Modifier.size(18.dp)) }
                                                IconButton(onClick = {
                                                    screenScope.launch {
                                                        runCatching { FoodHubClient.delete("addresses", info.id) }.onSuccess {
                                                            savedAddressesList = savedAddressesList.filterIndexed { i, _ -> i != index }
                                                            if (isSelected) {
                                                                val next = savedAddressesList.firstOrNull { it.isDefault } ?: savedAddressesList.firstOrNull()
                                                                currentName = next?.name ?: "Chưa cập nhật tên"
                                                                currentPhone = next?.phone ?: "Chưa có số điện thoại"
                                                                currentAddress = next?.address ?: "Chưa có địa chỉ giao hàng. Vui lòng thêm!"
                                                                currentAddressDetail = next?.addressDetail.orEmpty()
                                                                currentLat = next?.latitude ?: 0.0
                                                                currentLng = next?.longitude ?: 0.0
                                                            }
                                                            Toast.makeText(context, "Đã xóa địa chỉ!", Toast.LENGTH_SHORT).show()
                                                        }.onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                                    }
                                                }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.DeleteOutline, contentDescription = "Xóa", tint = Color.Red, modifier = Modifier.size(18.dp)) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(32.dp))
                    }
                }
            }

            if (showMapDialog) {
                AddressFormDialog(
                    addressToEdit = addressToEditData?.let {
                        UserAddress(
                            id = it.id, name = it.name, phone = it.phone, address = it.address,
                            addressDetail = it.addressDetail, latitude = it.latitude, longitude = it.longitude,
                            isDefault = it.isDefault
                        )
                    },
                    onDismiss = { showMapDialog = false },
                    onSave = { chosen ->
                        val updatedAddress = SavedAddress(
                            id = chosen.id, name = chosen.name, phone = chosen.phone,
                            address = chosen.address, addressDetail = chosen.addressDetail,
                            latitude = chosen.latitude, longitude = chosen.longitude, isDefault = chosen.isDefault
                        )
                        screenScope.launch {
                            val old = editingAddressIndex?.let { savedAddressesList.getOrNull(it) }
                            runCatching {
                                if (old == null) FoodHubClient.create("addresses", updatedAddress.copy(isDefault = updatedAddress.isDefault || savedAddressesList.isEmpty()))
                                else FoodHubClient.update("addresses", old.id, updatedAddress)
                                FoodHubClient.list<SavedAddress>("addresses")
                            }.onSuccess { addresses ->
                                savedAddressesList = addresses
                                val selectedAddress = addresses.firstOrNull { it.id == old?.id }
                                    ?: addresses.firstOrNull {
                                        it.address == updatedAddress.address &&
                                            it.name == updatedAddress.name && it.phone == updatedAddress.phone
                                    }
                                selectedAddress?.let { saved ->
                                    currentName = saved.name; currentPhone = saved.phone
                                    currentAddress = saved.address; currentAddressDetail = saved.addressDetail
                                    currentLat = saved.latitude; currentLng = saved.longitude
                                }
                                showMapDialog = false
                            }.onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                        }
                    }
                )
            }

            if (pendingPriceChangedOldTotal != null) {
                AlertDialog(
                    onDismissRequest = { pendingPriceChangedOldTotal = null; pendingPriceChangedMessage = null },
                    containerColor = Color.White,
                    title = { Text("Tổng tiền đơn hàng vừa thay đổi", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = pendingPriceChangedMessage ?: "Giá món hoặc chính sách phí vừa được cập nhật từ máy chủ.",
                                fontSize = 13.sp,
                                color = CustomerColors.SecondaryText
                            )
                            Surface(color = CustomerColors.Background, shape = RoundedCornerShape(10.dp)) {
                                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Tổng cũ:", fontSize = 13.sp, color = CustomerColors.MutedText)
                                        Text(formatCustomerVnd(pendingPriceChangedOldTotal!!), fontSize = 13.sp, color = CustomerColors.MutedText)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Tổng mới cập nhật:", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = CustomerColors.Ink)
                                        Text(formatCustomerVnd(finalTotal), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = CustomerColors.Primary)
                                    }
                                }
                            }
                            Text(
                                text = "Vui lòng kiểm tra lại hóa đơn trước khi bấm đặt lại đơn hàng.",
                                fontSize = 12.sp,
                                color = CustomerColors.MutedText
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = { pendingPriceChangedOldTotal = null; pendingPriceChangedMessage = null },
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary)
                        ) {
                            Text("Đã hiểu, kiểm tra lại")
                        }
                    }
                )
            }

            if (showVoucherBottomSheet) {
                val eligibleVouchers = listPromotionsFromFirebase.filter { promo ->
                    val storeOk = promo.storeId.isNullOrBlank() || promo.storeId == activeRestaurantId
                    val minOk = totalDishPrice >= promo.minOrderValue
                    val limitOk = promo.usageLimit <= 0 || promo.usageCount < promo.usageLimit
                    storeOk && minOk && limitOk
                }.sortedByDescending { calculatePromoSavings(it, totalDishPrice, effectiveShippingFee) }
                val ineligibleVouchers = listPromotionsFromFirebase.filterNot { p -> eligibleVouchers.any { it.id == p.id } }
                val bestPromo = eligibleVouchers.firstOrNull()

                ModalBottomSheet(onDismissRequest = { showVoucherBottomSheet = false }, sheetState = voucherSheetState, containerColor = Color.White) {
                    LazyColumn(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(text = "Chọn mã ưu đãi", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                if (selectedPromotion != null) {
                                    TextButton(onClick = { selectedPromotion = null; showVoucherBottomSheet = false }) { Text("Bỏ chọn", color = CustomerColors.Danger, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }

                        if (bestPromo != null) {
                            val bestSavings = calculatePromoSavings(bestPromo, totalDishPrice, effectiveShippingFee)
                            item(key = "best-voucher-banner") {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selectedPromotion = bestPromo
                                        showVoucherBottomSheet = false
                                    },
                                    color = CustomerColors.SuccessBg,
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Gợi ý tiết kiệm nhất cho giỏ này", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = CustomerColors.Success)
                                            Text("${bestPromo.code} — Tiết kiệm ${formatCustomerVnd(bestSavings)}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = CustomerColors.Ink)
                                        }
                                        Text("Áp dụng", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = CustomerColors.Primary)
                                    }
                                }
                            }
                        }

                        if (eligibleVouchers.isNotEmpty()) {
                            item(key = "eligible-hdr") {
                                Text("Có thể áp dụng (${eligibleVouchers.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = CustomerColors.SecondaryText)
                            }
                            items(eligibleVouchers, key = { "elig-${it.id}" }) { promo ->
                                val isSelected = selectedPromotion?.id == promo.id
                                val savings = calculatePromoSavings(promo, totalDishPrice, effectiveShippingFee)
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(width = 1.dp, color = if (isSelected) CustomerColors.Primary else CustomerColors.Border, shape = RoundedCornerShape(12.dp))
                                        .clickable {
                                            selectedPromotion = promo
                                            showVoucherBottomSheet = false
                                        },
                                    colors = CardDefaults.cardColors(containerColor = if (isSelected) CustomerColors.PrimarySoft else Color.White)
                                ) {
                                    Row(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(text = promo.code, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = CustomerColors.Primary)
                                                CustomerStatusBadge(
                                                    label = "Giảm ${formatCustomerVnd(savings)}",
                                                    textColor = CustomerColors.Success,
                                                    bgColor = CustomerColors.SuccessBg
                                                )
                                            }
                                            Text(text = promo.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = CustomerColors.Ink)
                                            if (promo.minOrderValue > 0) {
                                                Text("Đơn tối thiểu ${formatCustomerVnd(promo.minOrderValue)}", fontSize = 11.sp, color = CustomerColors.MutedText)
                                            }
                                        }
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = { selectedPromotion = promo; showVoucherBottomSheet = false }
                                        )
                                    }
                                }
                            }
                        }

                        if (ineligibleVouchers.isNotEmpty()) {
                            item(key = "ineligible-hdr") {
                                Text("Chưa đủ điều kiện (${ineligibleVouchers.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = CustomerColors.MutedText, modifier = Modifier.padding(top = 6.dp))
                            }
                            items(ineligibleVouchers, key = { "inelig-${it.id}" }) { promo ->
                                val reason = when {
                                    !promo.storeId.isNullOrBlank() && promo.storeId != activeRestaurantId -> "Chỉ áp dụng cho cửa hàng khác"
                                    promo.usageLimit > 0 && promo.usageCount >= promo.usageLimit -> "Đã hết lượt sử dụng"
                                    totalDishPrice < promo.minOrderValue -> "Cần thêm ${formatCustomerVnd(promo.minOrderValue - totalDishPrice)} tiền món"
                                    else -> "Chưa đủ điều kiện áp dụng"
                                }
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = CustomerColors.Background
                                ) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(text = "${promo.code} · ${promo.title}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CustomerColors.MutedText)
                                        Text(text = reason, fontSize = 12.sp, color = CustomerColors.Danger, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                        item { Spacer(modifier = Modifier.height(20.dp)) }
                    }
                }
            }
        }
    }
}
