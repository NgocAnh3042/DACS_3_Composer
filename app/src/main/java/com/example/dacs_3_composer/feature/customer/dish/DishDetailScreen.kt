package com.example.dacs_3_composer.feature.customer.dish

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.DishOption
import com.example.dacs_3_composer.core.model.DishOptionGroup
import com.example.dacs_3_composer.core.model.DishReviewEligibilityDto
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.SelectedDishOption
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel
import com.example.dacs_3_composer.feature.customer.home.components.DeliciousDishItem
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

private val FoodHubBlue = Color(0xFF2159BC)
private val SoftBg = Color(0xFFF5F7FA)
private val InkDark = Color(0xFF191C1D)
private val MutedText = Color(0xFF6B7280)

private fun formatVnd(amount: Double): String {
    val nf = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"))
    return "${nf.format(amount)} đ"
}

@Composable
fun DishDetailScreen(
    dishId: String,
    initialDish: Dish?,
    initialRestaurant: RestaurantDetail?,
    relatedStoreDishes: List<Dish>,
    cartViewModel: CartViewModel,
    onBackClick: () -> Unit,
    onOpenRestaurant: (String) -> Unit,
    onOpenDish: (String) -> Unit,
    onViewCartClick: () -> Unit
) {
    val cartUiState by cartViewModel.uiState.collectAsStateWithLifecycle()
    var dish by remember(dishId) { mutableStateOf(initialDish) }
    var restaurantName by remember(dishId) { mutableStateOf(initialRestaurant?.name.orEmpty()) }
    var restaurantAddress by remember(dishId) { mutableStateOf(initialRestaurant?.address.orEmpty()) }
    var storeRatingAvg by remember(dishId) { mutableDoubleStateOf(initialRestaurant?.rating ?: 0.0) }
    var storeRatingCount by remember(dishId) { mutableIntStateOf(initialRestaurant?.ratingCount ?: 0) }
    var dishReviewState by remember(dishId) { mutableStateOf<DishReviewEligibilityDto?>(null) }
    var reviewReloadKey by remember(dishId) { mutableIntStateOf(0) }
    var selectedEligibleOrderId by remember(dishId) { mutableStateOf<String?>(null) }
    var draftDishRating by remember(dishId) { mutableIntStateOf(5) }
    var draftDishComment by remember(dishId) { mutableStateOf("") }
    var isSubmittingDishReview by remember(dishId) { mutableStateOf(false) }
    var otherDishes by remember(dishId) { mutableStateOf(relatedStoreDishes) }
    var isLoading by remember(dishId) { mutableStateOf(initialDish == null) }
    var errorMessage by remember(dishId) { mutableStateOf<String?>(null) }

    var quantity by remember(dishId) { mutableIntStateOf(1) }
    var itemNote by remember(dishId) { mutableStateOf("") }
    // Map groupId -> Set of selected optionIds
    var selectedByGroup by remember(dishId) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var showSwitchRestaurantDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(dishId) {
        errorMessage = null
        try {
            val detailResp = runCatching { FoodHubClient.api.get("dishes", dishId) }.getOrNull()
            val detailData = if (detailResp != null && detailResp.isSuccessful) {
                detailResp.body()?.getAsJsonObject("data")
            } else null

            if (detailData != null) {
                val loaded = FoodHubClient.gson.fromJson(detailData, Dish::class.java)
                dish = loaded
                val rName = detailData.get("restaurantName")?.asString.orEmpty()
                val rAddr = detailData.get("restaurantAddress")?.asString.orEmpty()
                if (rName.isNotBlank()) restaurantName = rName
                if (rAddr.isNotBlank()) restaurantAddress = rAddr

                // Pre-select first available option for single-choice required groups if none selected yet
                if (selectedByGroup.isEmpty() && loaded.optionGroups.isNotEmpty()) {
                    val defaults = mutableMapOf<String, Set<String>>()
                    loaded.optionGroups.forEach { g ->
                        if (g.minSelect == 1 && g.maxSelect == 1) {
                            g.options.firstOrNull { it.available }?.let { firstOpt ->
                                defaults[g.id] = setOf(firstOpt.id)
                            }
                        }
                    }
                    selectedByGroup = defaults
                }
            } else if (dish == null) {
                val allDishes = FoodHubClient.list<Dish>("dishes")
                dish = allDishes.firstOrNull { it.id == dishId }
            }

            val resolvedDish = dish
            if (resolvedDish == null) {
                errorMessage = "Không tìm thấy thông tin món ăn này."
            } else {
                if (resolvedDish.restaurantId.isNotBlank()) {
                    runCatching {
                        val store = FoodHubClient.get<RestaurantDetail>("stores", resolvedDish.restaurantId)
                        if (store.name.isNotBlank()) restaurantName = store.name
                        if (store.address.isNotBlank()) restaurantAddress = store.address
                        storeRatingAvg = store.rating
                        storeRatingCount = store.ratingCount
                    }
                }
                if (otherDishes.isEmpty() && resolvedDish.restaurantId.isNotBlank()) {
                    runCatching {
                        val storeDishes = FoodHubClient.list<Dish>(
                            "dishes",
                            mapOf("restaurantId" to resolvedDish.restaurantId)
                        )
                        otherDishes = storeDishes.filter { it.id != resolvedDish.id }
                    }
                }
            }
        } catch (_: Exception) {
            if (dish == null) {
                errorMessage = "Chưa tải được thông tin món ăn. Vui lòng thử lại."
            }
        } finally {
            isLoading = false
        }
    }

    LaunchedEffect(dishId, reviewReloadKey) {
        if (dishId.isBlank()) return@LaunchedEffect
        runCatching {
            FoodHubClient.getSingle<DishReviewEligibilityDto>("dishes/$dishId/reviews")
        }.onSuccess { elig ->
            dishReviewState = elig
            if (selectedEligibleOrderId == null || elig.eligibleOrders.none { it.orderId == selectedEligibleOrderId }) {
                selectedEligibleOrderId = elig.eligibleOrders.firstOrNull()?.orderId
            }
            dish = dish?.copy(ratingAvg = elig.ratingAvg, ratingCount = elig.ratingCount)
        }
    }

    val totalCartQuantity = cartUiState.cartItems.sumOf { it.quantity }

    val resolvedSelectedOptions: List<SelectedDishOption> = remember(dish, selectedByGroup) {
        val d = dish ?: return@remember emptyList()
        d.optionGroups.flatMap { group ->
            val chosenIds = selectedByGroup[group.id].orEmpty()
            group.options.filter { it.id in chosenIds && it.available }.map { opt ->
                SelectedDishOption(optionId = opt.id, name = opt.name, extraPrice = opt.extraPrice)
            }
        }
    }

    val missingRequiredGroup: DishOptionGroup? = remember(dish, selectedByGroup) {
        dish?.optionGroups?.firstOrNull { group ->
            val count = selectedByGroup[group.id].orEmpty().count { id ->
                group.options.any { it.id == id && it.available }
            }
            count < group.minSelect
        }
    }

    val optionsExtraPerUnit = resolvedSelectedOptions.sumOf { it.extraPrice }

    fun toggleOption(group: DishOptionGroup, opt: DishOption) {
        if (!opt.available) return
        val currentSet = selectedByGroup[group.id].orEmpty()
        val nextSet = if (group.maxSelect <= 1) {
            if (opt.id in currentSet && group.minSelect == 0) emptySet() else setOf(opt.id)
        } else {
            if (opt.id in currentSet) {
                currentSet - opt.id
            } else if (currentSet.size < group.maxSelect) {
                currentSet + opt.id
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar("Nhóm \"${group.name}\" chỉ cho chọn tối đa ${group.maxSelect} mục.")
                }
                currentSet
            }
        }
        selectedByGroup = selectedByGroup + (group.id to nextSet)
    }

    fun performAddToCart(target: Dish, qty: Int, clearExisting: Boolean) {
        val resolvedRestaurantName = restaurantName.ifBlank { "Nhà hàng đối tác" }
        val dishItem = DishItem(
            id = target.id,
            name = target.name,
            price = target.price,
            description = target.description,
            imageUrl = target.imageUrl,
            category = target.category,
            isAvailable = target.available,
            restaurantId = target.restaurantId,
            restaurantName = resolvedRestaurantName
        )
        val added = cartViewModel.addToCart(
            dish = dishItem,
            quantity = qty,
            selectedOptions = resolvedSelectedOptions,
            note = itemNote,
            forceReplaceRestaurant = clearExisting
        )
        if (!added) {
            showSwitchRestaurantDialog = true
            return
        }
        scope.launch {
            val res = snackbarHostState.showSnackbar(
                message = "Đã thêm $qty phần ${target.name} vào giỏ hàng",
                actionLabel = "Xem giỏ",
                duration = SnackbarDuration.Short
            )
            if (res == SnackbarResult.ActionPerformed) {
                onViewCartClick()
            }
        }
    }

    if (showSwitchRestaurantDialog && dish != null) {
        AlertDialog(
            onDismissRequest = {
                showSwitchRestaurantDialog = false
                cartViewModel.dismissSwitchRestaurant()
            },
            title = { Text("Đổi nhà hàng trong giỏ?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Giỏ hàng hiện đang có món từ quán khác. Bạn có muốn xóa giỏ cũ để thêm ${dish!!.name} không?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSwitchRestaurantDialog = false
                        performAddToCart(dish!!, quantity, clearExisting = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FoodHubBlue)
                ) { Text("Đồng ý") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showSwitchRestaurantDialog = false
                    cartViewModel.dismissSwitchRestaurant()
                }) { Text("Hủy") }
            }
        )
    }

    Scaffold(
        containerColor = SoftBg,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            val currentDish = dish
            if (currentDish != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    shadowElevation = 10.dp,
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .navigationBarsPadding(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFFF1F5FB)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                            ) {
                                IconButton(
                                    onClick = { if (quantity > 1) quantity-- },
                                    enabled = quantity > 1,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(Icons.Filled.Remove, contentDescription = "Giảm số lượng", tint = if (quantity > 1) FoodHubBlue else Color.Gray)
                                }
                                Text(
                                    text = "$quantity",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = InkDark,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                                IconButton(
                                    onClick = { if (quantity < 99) quantity++ },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = "Tăng số lượng", tint = FoodHubBlue)
                                }
                            }
                        }

                        Button(
                            onClick = {
                                if (missingRequiredGroup != null) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("Vui lòng chọn tối thiểu ${missingRequiredGroup.minSelect} mục cho nhóm \"${missingRequiredGroup.name}\".")
                                    }
                                    return@Button
                                }
                                performAddToCart(currentDish, quantity, clearExisting = false)
                            },
                            enabled = currentDish.available && missingRequiredGroup == null,
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = FoodHubBlue)
                        ) {
                            val total = (currentDish.price + optionsExtraPerUnit) * quantity
                            Text(
                                text = when {
                                    !currentDish.available -> "Tạm hết món"
                                    missingRequiredGroup != null -> "Chọn ${missingRequiredGroup.name}"
                                    else -> "Thêm vào giỏ — ${formatVnd(total)}"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (isLoading && dish == null) {
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = FoodHubBlue)
            }
        } else if (dish == null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = errorMessage ?: "Không tìm thấy món ăn.", style = MaterialTheme.typography.bodyLarge, color = MutedText)
                Spacer(modifier = Modifier.height(14.dp))
                Button(onClick = onBackClick, colors = ButtonDefaults.buttonColors(containerColor = FoodHubBlue), shape = RoundedCornerShape(12.dp)) {
                    Text("Quay lại")
                }
            }
        } else {
            val currentDish = dish!!
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().height(265.dp)) {
                        AsyncImage(
                            model = currentDish.imageUrl.ifBlank { R.drawable.food_pho_v2 },
                            contentDescription = currentDish.name,
                            placeholder = painterResource(id = R.drawable.food_pho_v2),
                            error = painterResource(id = R.drawable.food_pho_v2),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(onClick = onBackClick, shape = CircleShape, color = Color.White.copy(alpha = 0.92f), shadowElevation = 4.dp, modifier = Modifier.size(42.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = InkDark)
                                }
                            }
                            Surface(onClick = onViewCartClick, shape = CircleShape, color = Color.White.copy(alpha = 0.92f), shadowElevation = 4.dp, modifier = Modifier.size(42.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    BadgedBox(
                                        badge = {
                                            if (totalCartQuantity > 0) {
                                                Badge(containerColor = FoodHubBlue) { Text("$totalCartQuantity", color = Color.White) }
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Filled.ShoppingCart, contentDescription = "Giỏ hàng", tint = FoodHubBlue)
                                    }
                                }
                            }
                        }
                    }
                }

                // Thông tin món ăn
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(22.dp),
                        color = Color.White,
                        shadowElevation = 1.dp
                    ) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (currentDish.category.isNotBlank()) {
                                    Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFE8F0FE)) {
                                        Text(currentDish.category, style = MaterialTheme.typography.labelMedium, color = FoodHubBlue, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                    }
                                }
                                Surface(shape = RoundedCornerShape(10.dp), color = if (currentDish.available) Color(0xFFE6F4EA) else Color(0xFFFCE8E6)) {
                                    Text(
                                        text = if (currentDish.available) "Đang phục vụ" else "Tạm hết món",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (currentDish.available) Color(0xFF137333) else Color(0xFFC5221F),
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                if (currentDish.ratingCount > 0) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text("${String.format(Locale.US, "%.1f", currentDish.ratingAvg)} (${currentDish.ratingCount})", fontSize = 12.sp, color = MutedText)
                                    }
                                }
                            }

                            Text(text = currentDish.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = InkDark)
                            Text(text = formatVnd(currentDish.price), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = FoodHubBlue)

                            HorizontalDivider(color = Color(0xFFEDF1F7))

                            Text(text = "Mô tả món ăn", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = InkDark)
                            Text(
                                text = currentDish.description.ifBlank { "Quán chưa bổ sung mô tả chi tiết cho món này." },
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF465568),
                                lineHeight = 22.sp
                            )
                        }
                    }
                }

                // Stage 3.2: Tùy chọn món (Size, Topping, Bắt buộc / Không bắt buộc, Phụ thu)
                items(currentDish.optionGroups, key = { "group-${it.id}" }) { group ->
                    val chosenIds = selectedByGroup[group.id].orEmpty()
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White,
                        shadowElevation = 1.dp
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(group.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = InkDark)
                                    val ruleText = when {
                                        group.minSelect > 0 && group.maxSelect == 1 -> "Bắt buộc · Chọn 1"
                                        group.minSelect > 0 -> "Bắt buộc · Chọn từ ${group.minSelect} đến ${group.maxSelect}"
                                        group.maxSelect == 1 -> "Không bắt buộc · Chọn tối đa 1"
                                        else -> "Không bắt buộc · Chọn tối đa ${group.maxSelect}"
                                    }
                                    Text(ruleText, fontSize = 12.sp, color = MutedText)
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (group.minSelect > 0) Color(0xFFFFF3E0) else Color(0xFFF1F5FB)
                                ) {
                                    Text(
                                        text = if (group.minSelect > 0) "Bắt buộc" else "Tùy chọn",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (group.minSelect > 0) Color(0xFFE65100) else FoodHubBlue,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            HorizontalDivider(color = Color(0xFFF1F3F4))

                            group.options.forEach { opt ->
                                val isSelected = opt.id in chosenIds
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isSelected) Color(0xFFEFF5FF) else Color.Transparent)
                                        .border(1.dp, if (isSelected) FoodHubBlue.copy(alpha = 0.4f) else Color(0xFFEEEEEE), RoundedCornerShape(10.dp))
                                        .clickable(enabled = opt.available) { toggleOption(group, opt) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        if (group.maxSelect <= 1) {
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = null,
                                                enabled = opt.available,
                                                colors = RadioButtonDefaults.colors(selectedColor = FoodHubBlue)
                                            )
                                        } else {
                                            Checkbox(
                                                checked = isSelected,
                                                onCheckedChange = null,
                                                enabled = opt.available,
                                                colors = CheckboxDefaults.colors(checkedColor = FoodHubBlue)
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = opt.name,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                fontSize = 14.sp,
                                                color = if (opt.available) InkDark else Color.Gray
                                            )
                                            if (!opt.available) {
                                                Text("Tạm hết", fontSize = 11.sp, color = Color(0xFFC5221F))
                                            }
                                        }
                                    }
                                    Text(
                                        text = if (opt.extraPrice > 0) "+${formatVnd(opt.extraPrice)}" else "Miễn phí",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (opt.extraPrice > 0) FoodHubBlue else MutedText
                                    )
                                }
                            }
                        }
                    }
                }

                // Ghi chú riêng cho món
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White,
                        shadowElevation = 1.dp
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Ghi chú cho món này", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = InkDark)
                            OutlinedTextField(
                                value = itemNote,
                                onValueChange = { itemNote = it.take(180) },
                                placeholder = { Text("VD: Không hành, ít đá, nước sốt để riêng...", fontSize = 13.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    }
                }

                // Thẻ nhà hàng
                if (currentDish.restaurantId.isNotBlank()) {
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .clickable {
                                    cartViewModel.setCurrentRestaurant(currentDish.restaurantId, restaurantName)
                                    onOpenRestaurant(currentDish.restaurantId)
                                },
                            shape = RoundedCornerShape(20.dp),
                            color = Color.White,
                            shadowElevation = 1.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFFE8F0FE)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Filled.Storefront, contentDescription = null, tint = FoodHubBlue, modifier = Modifier.size(22.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = restaurantName.ifBlank { "Nhà hàng đối tác" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = InkDark,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = restaurantAddress.ifBlank { "Xem toàn bộ thực đơn của quán" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MutedText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                                        Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        val storeStarLabel = if (storeRatingCount > 0 && storeRatingAvg > 0.0) {
                                            "Điểm trung bình quán: ${String.format(Locale.US, "%.1f", storeRatingAvg)}/5 ($storeRatingCount đánh giá)"
                                        } else if (storeRatingAvg > 0.0) {
                                            "Điểm trung bình quán: ${String.format(Locale.US, "%.1f", storeRatingAvg)}/5"
                                        } else {
                                            "Quán mới · Chưa có đánh giá"
                                        }
                                        Text(storeStarLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkDark)
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Xem quán", style = MaterialTheme.typography.labelLarge, color = FoodHubBlue, fontWeight = FontWeight.SemiBold)
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = FoodHubBlue)
                                }
                            }
                        }
                    }
                }

                // Khu vực đánh giá món ăn (chỉ mở cho khách đã đặt & nhận món thành công)
                item {
                    val revState = dishReviewState
                    val avgDisplay = revState?.ratingAvg ?: currentDish.ratingAvg
                    val cntDisplay = revState?.ratingCount ?: currentDish.ratingCount
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White,
                        shadowElevation = 1.dp
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Đánh giá món ăn", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = InkDark)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (cntDisplay > 0) "${String.format(Locale.US, "%.1f", avgDisplay)} ($cntDisplay lượt)" else "Chưa có đánh giá",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = InkDark
                                    )
                                }
                            }

                            if (revState?.canReview == true && revState.eligibleOrders.isNotEmpty()) {
                                Surface(color = Color(0xFFF0F6FF), shape = RoundedCornerShape(14.dp)) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "Bạn đã đặt và nhận món này thành công — hãy chấm điểm để giúp người mua sau lựa chọn nhé!",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = FoodHubBlue
                                        )
                                        if (revState.eligibleOrders.size > 1) {
                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                items(revState.eligibleOrders, key = { it.orderId }) { eo ->
                                                    val chosen = selectedEligibleOrderId == eo.orderId
                                                    FilterChip(
                                                        selected = chosen,
                                                        onClick = { selectedEligibleOrderId = eo.orderId },
                                                        label = { Text("Đơn #${eo.orderCode.ifBlank { eo.orderId }}", fontSize = 12.sp) }
                                                    )
                                                }
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            (1..5).forEach { star ->
                                                Text(
                                                    text = "★",
                                                    fontSize = 28.sp,
                                                    color = if (star <= draftDishRating) Color(0xFFFFB300) else Color(0xFFD1D5DB),
                                                    modifier = Modifier.clickable(enabled = !isSubmittingDishReview) { draftDishRating = star }.padding(horizontal = 2.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(6.dp))
                                            Text("$draftDishRating/5 sao", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                        }
                                        OutlinedTextField(
                                            value = draftDishComment,
                                            onValueChange = { draftDishComment = it.take(800) },
                                            placeholder = { Text("Chia sẻ hương vị, độ nóng sốt, đóng gói...", fontSize = 13.sp) },
                                            minLines = 2,
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = Color.White,
                                                unfocusedContainerColor = Color.White
                                            )
                                        )
                                        Button(
                                            enabled = !isSubmittingDishReview,
                                            onClick = {
                                                val targetOrderId = selectedEligibleOrderId ?: revState.eligibleOrders.firstOrNull()?.orderId ?: return@Button
                                                isSubmittingDishReview = true
                                                scope.launch {
                                                    runCatching {
                                                        FoodHubClient.createObject(
                                                            "dishes/$dishId/reviews",
                                                            mapOf(
                                                                "orderId" to targetOrderId,
                                                                "rating" to draftDishRating,
                                                                "comment" to draftDishComment.trim()
                                                            )
                                                        )
                                                        if (currentDish.restaurantId.isNotBlank()) {
                                                            val refreshedStore = FoodHubClient.get<RestaurantDetail>("stores", currentDish.restaurantId)
                                                            storeRatingAvg = refreshedStore.rating
                                                            storeRatingCount = refreshedStore.ratingCount
                                                        }
                                                    }.onSuccess {
                                                        draftDishComment = ""
                                                        reviewReloadKey++
                                                        snackbarHostState.showSnackbar("Đã ghi nhận đánh giá món ăn và cập nhật điểm sao cửa hàng!")
                                                    }.onFailure { err ->
                                                        snackbarHostState.showSnackbar(FoodHubClient.extractReadableError(err))
                                                    }
                                                    isSubmittingDishReview = false
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = FoodHubBlue),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(if (isSubmittingDishReview) "Đang gửi đánh giá..." else "Gửi đánh giá món ăn", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            } else {
                                val infoText = if ((revState?.alreadyReviewedCompletedCount ?: 0) > 0) {
                                    "Bạn đã đánh giá món ăn này cho đơn hàng đã nhận thành công. Cảm ơn phản hồi của bạn!"
                                } else {
                                    "Chỉ khách hàng đã đặt và nhận món thành công mới được đánh giá món ăn này."
                                }
                                Surface(
                                    color = if ((revState?.alreadyReviewedCompletedCount ?: 0) > 0) Color(0xFFE6F4EA) else Color(0xFFF5F7FA),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = infoText,
                                        fontSize = 12.sp,
                                        color = if ((revState?.alreadyReviewedCompletedCount ?: 0) > 0) Color(0xFF137333) else MutedText,
                                        modifier = Modifier.fillMaxWidth().padding(10.dp)
                                    )
                                }
                            }

                            val visibleReviews = revState?.reviews.orEmpty()
                            if (visibleReviews.isNotEmpty()) {
                                HorizontalDivider(color = Color(0xFFF1F3F4))
                                visibleReviews.take(10).forEach { rev ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(rev.customerName.ifBlank { "Khách hàng" }, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = InkDark)
                                            Text("★".repeat(rev.rating.coerceIn(1, 5)), color = Color(0xFFFFB300), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                        if (rev.comment.isNotBlank()) {
                                            Text(rev.comment, fontSize = 13.sp, color = Color(0xFF374151))
                                        }
                                        if (!rev.sellerReply.isNullOrBlank()) {
                                            Surface(color = Color(0xFFF0F5FD), shape = RoundedCornerShape(8.dp)) {
                                                Text(
                                                    text = "Phản hồi của quán: ${rev.sellerReply}",
                                                    fontSize = 12.sp,
                                                    color = FoodHubBlue,
                                                    modifier = Modifier.padding(8.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (otherDishes.isNotEmpty()) {
                    item {
                        Text(
                            text = "Món khác từ quán này",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = InkDark,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                    item {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(otherDishes.take(10), key = { "same-store-" + it.id }) { related ->
                                DeliciousDishItem(dish = related, modifier = Modifier.width(166.dp)) {
                                    onOpenDish(related.id)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
