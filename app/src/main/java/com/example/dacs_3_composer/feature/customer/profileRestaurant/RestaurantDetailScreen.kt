package com.example.dacs_3_composer.feature.customer.profileRestaurant

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.ReviewDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerOperationalStatusBadge
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.profileRestaurant.components.DishRowUserItem
import com.example.dacs_3_composer.feature.customer.profileRestaurant.components.RestaurantInfoUserCard
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

@Composable
fun RestaurantDetailScreen(
    restaurantId: String,
    onBackClick: () -> Unit,
    onOpenDish: (String) -> Unit = {},
    onAddToCart: (DishItem) -> Unit,
    onViewCartClick: () -> Unit,
    onNavigateToChat: (String) -> Unit = {},
    sessionViewModel: CustomerSessionViewModel? = null,
    viewModel: UserStoreViewModel = viewModel(),
    cartViewModel: CartViewModel = viewModel()
) {
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val sessionState = sessionViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val activeCoords = sessionState?.activeCoordinates
    val isFavorite = sessionState?.favoriteStoreIds?.contains(restaurantId) == true

    var storeReviews by remember(restaurantId) { mutableStateOf<List<ReviewDto>>(emptyList()) }
    var menuSearchQuery by remember(restaurantId) { mutableStateOf("") }
    var selectedMenuCategory by remember(restaurantId) { mutableStateOf<String?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, restaurantId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.fetchStoreDataForUser(restaurantId)
            runCatching {
                storeReviews = FoodHubClient.list("reviews", mapOf("restaurantId" to restaurantId))
            }
            try {
                awaitCancellation()
            } finally {
                viewModel.stopStoreDataObservation()
            }
        }
    }

    val rawRestaurant = viewModel.restaurantDetail.value
    val restaurant = remember(rawRestaurant, activeCoords) {
        rawRestaurant?.let { DeliveryEstimate.enrichRestaurant(it, activeCoords?.first, activeCoords?.second) }
    }
    val allDishes = viewModel.dishesList.value
    val menuCategories = remember(allDishes) {
        allDishes.map { it.category.trim().ifBlank { "Khác" } }.distinct()
    }
    val filteredDishes = remember(allDishes, menuSearchQuery, selectedMenuCategory) {
        val q = menuSearchQuery.trim().lowercase()
        allDishes.filter { d ->
            val matchCat = selectedMenuCategory == null ||
                d.category.trim().ifBlank { "Khác" }.equals(selectedMenuCategory, ignoreCase = true)
            val matchQ = q.isBlank() || d.name.lowercase().contains(q) || d.description.lowercase().contains(q)
            matchCat && matchQ
        }
    }

    LaunchedEffect(restaurant) {
        if (restaurant != null) {
            cartViewModel.setCurrentRestaurant(restaurant.id, restaurant.name)
        }
    }

    val cartUiState by cartViewModel.uiState.collectAsStateWithLifecycle()
    val cartItems = cartUiState.cartItems
    val totalQuantity = cartItems.sumOf { it.quantity }
    val totalPrice = cartViewModel.getTotalPrice()

    cartUiState.pendingRestaurantSwitch?.let { pending ->
        AlertDialog(
            onDismissRequest = { cartViewModel.dismissSwitchRestaurant() },
            title = { Text("Đổi nhà hàng trong giỏ?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Giỏ hàng hiện đang có món từ \"${cartUiState.currentRestaurantName.ifBlank { "quán khác" }}\". Bạn có muốn làm mới giỏ để thêm \"${pending.dish.name}\" từ quán này không?")
            },
            confirmButton = {
                Button(
                    onClick = { cartViewModel.confirmSwitchRestaurant() },
                    colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary)
                ) { Text("Đồng ý") }
            },
            dismissButton = {
                TextButton(onClick = { cartViewModel.dismissSwitchRestaurant() }) { Text("Giữ giỏ cũ") }
            }
        )
    }

    Scaffold(
        containerColor = CustomerColors.Background,
        bottomBar = {
            if (totalQuantity > 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    color = Color.White
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Xem giỏ · $totalQuantity món · ${formatCustomerVnd(totalPrice)}",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = CustomerColors.Ink
                            )
                            Text(
                                text = "Tiền món tạm tính (chưa gồm phí giao & ưu đãi)",
                                fontSize = 11.sp,
                                color = CustomerColors.MutedText
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = onViewCartClick,
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
                        ) {
                            Text(text = "Xem giỏ", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (restaurant == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CustomerColors.Primary)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(CustomerColors.Background),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (viewModel.refreshFailed) {
                    item(key = "cached-data-notice") {
                        Text(
                            "Chưa thể làm mới; đang hiển thị thực đơn đã tải gần nhất.",
                            color = CustomerColors.MutedText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                item(key = "store-hero") {
                    Box(
                        modifier = Modifier
                            .height(210.dp)
                            .fillMaxWidth()
                    ) {
                        AsyncImage(
                            model = restaurant.coverImage,
                            contentDescription = "Ảnh bìa nhà hàng",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier.background(Color.White.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.Black)
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                IconButton(
                                    onClick = {
                                        if (sessionViewModel != null) {
                                            sessionViewModel.toggleFavorite(restaurant.id) { msg ->
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.background(Color.White.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                                ) {
                                    Icon(
                                        imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        contentDescription = if (isFavorite) "Bỏ lưu quán" else "Lưu quán",
                                        tint = if (isFavorite) Color(0xFFE53935) else Color(0xFF374151)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            runCatching { ChatRepository().createConversation(restaurant.id, "restaurant") }
                                                .onSuccess(onNavigateToChat)
                                                .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                        }
                                    },
                                    modifier = Modifier.background(Color.White.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Nhắn tin với quán", tint = CustomerColors.Primary)
                                }
                            }
                        }

                        // Real operational status badge overlaid clearly at bottom-left
                        CustomerOperationalStatusBadge(
                            store = restaurant,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp)
                        )
                    }
                }

                item(key = "store-info") {
                    RestaurantInfoUserCard(restaurant = restaurant)
                }

                // Store open hours & status clarity
                if (restaurant.openTime.isNotBlank() && restaurant.closeTime.isNotBlank()) {
                    item(key = "store-hours-strip") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, CustomerColors.Border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Giờ bán: ${restaurant.openTime.take(5)} – ${restaurant.closeTime.take(5)}",
                                    fontSize = 13.sp,
                                    color = CustomerColors.SecondaryText,
                                    fontWeight = FontWeight.Medium
                                )
                                CustomerOperationalStatusBadge(store = restaurant)
                            }
                        }
                    }
                }

                // In-store menu search + category filter chips
                item(key = "store-menu-search") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Thực đơn (${filteredDishes.size})",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = CustomerColors.Ink
                        )
                        OutlinedTextField(
                            value = menuSearchQuery,
                            onValueChange = { menuSearchQuery = it },
                            placeholder = { Text("Tìm món trong quán...", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CustomerColors.Primary) },
                            trailingIcon = {
                                if (menuSearchQuery.isNotBlank()) {
                                    IconButton(onClick = { menuSearchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "Xóa")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Color.White,
                                unfocusedContainerColor = Color.White,
                                focusedBorderColor = CustomerColors.Primary,
                                unfocusedBorderColor = CustomerColors.Border
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (menuCategories.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(
                                        selected = selectedMenuCategory == null,
                                        onClick = { selectedMenuCategory = null },
                                        label = { Text("Tất cả", fontSize = 12.sp) }
                                    )
                                }
                                items(menuCategories, key = { "mcat-$it" }) { cat ->
                                    FilterChip(
                                        selected = selectedMenuCategory == cat,
                                        onClick = { selectedMenuCategory = if (selectedMenuCategory == cat) null else cat },
                                        label = { Text(cat, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }
                }

                if (filteredDishes.isEmpty()) {
                    item(key = "store-menu-empty") {
                        Text(
                            text = if (menuSearchQuery.isNotBlank()) "Không tìm thấy món phù hợp trong quán." else "Quán chưa cập nhật món ăn.",
                            color = CustomerColors.MutedText,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                        )
                    }
                } else {
                    items(filteredDishes, key = { it.id }) { dish ->
                        DishRowUserItem(
                            dish = dish,
                            onDishClick = { onOpenDish(dish.id) },
                            onAddToCartClick = {
                                if (dish.hasRequiredOptions) {
                                    onOpenDish(dish.id)
                                } else {
                                    onAddToCart(dish.copy(restaurantId = restaurant.id, restaurantName = restaurant.name))
                                }
                            }
                        )
                    }
                }

                if (storeReviews.isNotEmpty()) {
                    item(key = "store-reviews-header") {
                        Text(
                            text = "Đánh giá từ khách hàng (${storeReviews.size})",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = CustomerColors.Ink,
                            modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 8.dp)
                        )
                    }
                    itemsIndexed(
                        storeReviews.take(10),
                        key = { idx, rev -> "rev-${rev.reviewType}-${rev.id}-$idx" }
                    ) { _, rev ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 5.dp),
                            color = Color.White,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, CustomerColors.Border)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text(rev.customerName.ifBlank { "Khách hàng" }, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    val stars = (if (rev.reviewType == "DISH") rev.rating else rev.storeRating).coerceIn(1, 5)
                                    Text("★".repeat(stars), color = Color(0xFFFFB300), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                                if (!rev.dishName.isNullOrBlank()) {
                                    Surface(color = CustomerColors.PrimarySoft, shape = RoundedCornerShape(6.dp)) {
                                        Text(
                                            text = "Món đã đặt: ${rev.dishName}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CustomerColors.Primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                if (rev.comment.isNotBlank()) {
                                    Text(rev.comment, fontSize = 13.sp, color = Color(0xFF374151))
                                }
                                if (!rev.sellerReply.isNullOrBlank()) {
                                    Surface(color = CustomerColors.Background, shape = RoundedCornerShape(8.dp)) {
                                        Text(
                                            "Phản hồi của quán: ${rev.sellerReply}",
                                            fontSize = 12.sp,
                                            color = CustomerColors.Primary,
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
    }
}
