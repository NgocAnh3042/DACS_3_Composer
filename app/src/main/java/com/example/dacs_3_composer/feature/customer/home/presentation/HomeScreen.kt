package com.example.dacs_3_composer.feature.customer.home.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.ui.FoodHubPullToRefresh
import com.example.dacs_3_composer.data.repository.RecommendationRefreshBus
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.common.mapOrderStatusShortVi
import com.example.dacs_3_composer.feature.customer.home.components.HomeStoreQuickTab
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleCategoryGrid
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleDishCard
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleHomeHeader
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleRestaurantRowCard
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleStoreQuickTabs
import com.example.dacs_3_composer.feature.customer.home.components.ShopeeStyleVoucherBanner
import com.example.dacs_3_composer.feature.customer.order.presentation.OrderViewModel
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import com.example.dacs_3_composer.feature.shared.location.rememberUserCoordinates

@Composable
fun HomeScreen(
    onSearch: (String) -> Unit,
    onRestaurantClick: (String) -> Unit,
    onDishClick: (String) -> Unit = {},
    onSeeAllRestaurantsClick: () -> Unit = {},
    onSeeAllDishesClick: () -> Unit = {},
    onChatClick: () -> Unit = {},
    onNotificationsClick: () -> Unit = {},
    onAiAdvisorClick: () -> Unit = {},
    onChangeAddressClick: () -> Unit = {},
    onOpenOrderDetail: (String) -> Unit = {},
    onPayOrderClick: (String, Double) -> Unit = { _, _ -> },
    onReorderOrderClick: (Order) -> Unit = {},
    onOpenVouchersClick: () -> Unit = {},
    homeViewModel: HomeViewModel = hiltViewModel(),
    sessionViewModel: CustomerSessionViewModel,
    orderViewModel: OrderViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val ongoingOrders by orderViewModel.ongoingOrders.collectAsStateWithLifecycle()
    val historyOrders by orderViewModel.historyOrders.collectAsStateWithLifecycle()

    // Passive OS GPS update: NEVER silently overrides a user-selected saved/default/map address
    val gpsCoords = rememberUserCoordinates(requestPermissionIfNeeded = false)
    LaunchedEffect(gpsCoords) {
        if (gpsCoords != null) {
            sessionViewModel.updatePassiveDeviceGps(gpsCoords.first, gpsCoords.second)
        }
    }

    val activeCoords = sessionState.activeCoordinates
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (RecommendationRefreshBus.consumeDirty()) {
                homeViewModel.refreshDeliciousDishes()
            }
            sessionViewModel.refreshUnreadNotifications()
            orderViewModel.refreshOrders()
        }
    }

    LaunchedEffect(Unit) {
        homeViewModel.loadHome()
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedStoreTab by remember { mutableStateOf(HomeStoreQuickTab.NEAR_ME) }

    val restaurantsList = uiState.restaurantsList
    val deliciousDishes = uiState.deliciousDishes
    val selectedCategory = uiState.selectedCategory

    val filteredDishes = remember(deliciousDishes, selectedCategory) {
        HomeViewModel.filterDishesByCategory(deliciousDishes, selectedCategory)
    }
    val filteredRestaurants = remember(restaurantsList, deliciousDishes, selectedCategory) {
        HomeViewModel.filterRestaurantsByCategory(restaurantsList, deliciousDishes, selectedCategory)
    }
    val sortedFeedRestaurants = remember(filteredRestaurants, activeCoords, selectedStoreTab) {
        val enriched = filteredRestaurants.map {
            DeliveryEstimate.enrichRestaurant(it, activeCoords?.first, activeCoords?.second)
        }
        when (selectedStoreTab) {
            HomeStoreQuickTab.NEAR_ME -> enriched.sortedWith(
                compareByDescending<RestaurantDetail> { it.isOpen && it.isAcceptingImmediate }
                    .thenBy { it.distanceKm ?: Double.MAX_VALUE }
                    .thenByDescending { it.rating }
            )
            HomeStoreQuickTab.OPEN_NOW -> enriched
                .filter { it.isOpen && it.isAcceptingImmediate }
                .sortedWith(compareBy<RestaurantDetail> { it.distanceKm ?: Double.MAX_VALUE }.thenByDescending { it.rating })
            HomeStoreQuickTab.TOP_RATED -> enriched.sortedWith(
                compareByDescending<RestaurantDetail> { it.rating }
                    .thenByDescending { it.ratingCount }
            )
            HomeStoreQuickTab.LOW_SHIP_FEE -> enriched.sortedWith(
                compareBy<RestaurantDetail> { it.shippingFee }
                    .thenBy { it.distanceKm ?: Double.MAX_VALUE }
            )
        }
    }
    val homeRestaurantsPreview = remember(sortedFeedRestaurants) { sortedFeedRestaurants.take(10) }
    val homeDishesPreview = remember(filteredDishes) { filteredDishes.take(8) }

    // Map real store-sponsored vouchers to show authentic promo badge on matching store rows
    val storeVoucherBadgeMap = remember(uiState.activeVouchers) {
        uiState.activeVouchers
            .filter { !it.storeId.isNullOrBlank() }
            .groupBy { it.storeId!! }
            .mapValues { (_, list) ->
                val v = list.first()
                when (v.type) {
                    "percentage" -> "Mã ${v.code}: Giảm ${v.value.toInt()}%"
                    "free_shipping" -> "Mã ${v.code}: Giảm phí giao"
                    else -> "Mã ${v.code}: Giảm ${formatCustomerVnd(v.value)}"
                }
            }
    }

    val recentCompletedForReorder = remember(historyOrders) {
        historyOrders
            .filter { it.status.equals("COMPLETED", ignoreCase = true) && it.items.isNotEmpty() }
            .distinctBy { "${it.restaurantId}:${it.items.firstOrNull()?.dishId}" }
            .take(6)
    }

    FoodHubPullToRefresh(
        refreshing = uiState.isRefreshing,
        onRefresh = {
            homeViewModel.refreshAll()
            sessionViewModel.refreshSessionData()
            orderViewModel.refreshOrders()
        },
        modifier = modifier
            .fillMaxSize()
            .background(CustomerColors.Background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 84.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. SHOPEEFOOD-STYLE CURVED FOODHUB BLUE HEADER + ELEVATED PILL SEARCH BAR
            item(key = "home-shopee-header") {
                Column {
                    ShopeeStyleHomeHeader(
                        addressLabel = sessionState.activeAddressLabel,
                        unreadNotificationCount = sessionState.unreadNotificationCount,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        onSearchSubmit = onSearch,
                        onAddressClick = onChangeAddressClick,
                        onChatClick = onChatClick,
                        onNotificationsClick = onNotificationsClick,
                        onAiAdvisorClick = onAiAdvisorClick
                    )
                    Spacer(Modifier.height(14.dp))
                }
            }

            // 2. ALL ACTIVE ORDERS LIVE STRIP (never collapses to firstOrNull)
            if (ongoingOrders.isNotEmpty()) {
                item(key = "home-active-orders") {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Đơn hàng đang xử lý (${ongoingOrders.size})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = CustomerColors.Ink
                        )
                        if (ongoingOrders.size == 1) {
                            ActiveOrderCompactCard(
                                order = ongoingOrders.first(),
                                onOpenDetail = { onOpenOrderDetail(ongoingOrders.first().id) },
                                onPayNow = { onPayOrderClick(ongoingOrders.first().id, ongoingOrders.first().totalPrice) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(ongoingOrders, key = { "active-${it.id}" }) { ord ->
                                    ActiveOrderCompactCard(
                                        order = ord,
                                        onOpenDetail = { onOpenOrderDetail(ord.id) },
                                        onPayNow = { onPayOrderClick(ord.id, ord.totalPrice) },
                                        modifier = Modifier.width(290.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. COMPACT REAL-VOUCHER PROMO CAROUSEL (vibrant food imagery; hidden if empty)
            if (uiState.activeVouchers.isNotEmpty() && selectedCategory == null) {
                item(key = "home-voucher-banner") {
                    ShopeeStyleVoucherBanner(
                        vouchers = uiState.activeVouchers.take(6),
                        dishes = deliciousDishes,
                        onVoucherClick = onOpenVouchersClick
                    )
                }
            }

            // 4. SHOPEEFOOD 2-ROW ICON CATEGORY GRID (real categories & thumbnails)
            if (uiState.categories.isNotEmpty()) {
                item(key = "home-category-grid") {
                    ShopeeStyleCategoryGrid(
                        categories = uiState.categories,
                        selectedCategory = selectedCategory,
                        onCategoryClick = { homeViewModel.toggleCategory(it) },
                        onSeeAllClick = onSeeAllDishesClick
                    )
                }
            }

            // 5. ĐẶT LẠI MÓN QUEN (real completed orders -> ReorderPreviewDialog -> Cart review)
            if (recentCompletedForReorder.isNotEmpty() && selectedCategory == null) {
                item(key = "home-reorder-strip") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeaderRow(
                            title = "Đặt lại món quen",
                            actionLabel = "Đơn hàng",
                            onActionClick = { recentCompletedForReorder.firstOrNull()?.let { onOpenOrderDetail(it.id) } },
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(recentCompletedForReorder, key = { "reorder-${it.id}" }) { pastOrder ->
                                ReorderQuickCard(
                                    order = pastOrder,
                                    onReorderClick = { onReorderOrderClick(pastOrder) },
                                    onStoreClick = { onRestaurantClick(pastOrder.restaurantId) }
                                )
                            }
                        }
                    }
                }
            }

            // 6. HORIZONTAL DISH PICKS RAIL ("Gợi ý hôm nay" — max 8 compact square cards)
            if (homeDishesPreview.isNotEmpty()) {
                item(key = "home-dishes-rail") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeaderRow(
                            title = if (selectedCategory != null) "Món $selectedCategory nổi bật"
                            else if (uiState.isPersonalizedFeed) "Gợi ý dành riêng cho bạn"
                            else "Món ngon hôm nay",
                            actionLabel = "Xem tất cả món",
                            onActionClick = onSeeAllDishesClick,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(homeDishesPreview, key = { "home-dish-${it.id}" }) { dish ->
                                ShopeeStyleDishCard(
                                    dish = dish,
                                    isPersonalized = dish.id in uiState.personalizedDishIds,
                                    onClick = { onDishClick(dish.id) }
                                )
                            }
                        }
                    }
                }
            }

            // 7. SHOPEEFOOD RESTAURANT FEED HEADER + 4 QUICK-SORT/FILTER TABS
            item(key = "home-stores-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeaderRow(
                        title = if (selectedCategory != null) "Quán phục vụ $selectedCategory" else "Quán ngon quanh bạn",
                        actionLabel = "Xem tất cả quán",
                        onActionClick = onSeeAllRestaurantsClick,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    ShopeeStyleStoreQuickTabs(
                        selectedTab = selectedStoreTab,
                        onSelectTab = { selectedStoreTab = it }
                    )
                }
            }

            // 8. SHOPEEFOOD HORIZONTAL-LAYOUT STORE CARDS (high scannability, crisp whitespace)
            if (uiState.isLoading && restaurantsList.isEmpty()) {
                items(4, key = { "home-store-skel-$it" }) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .height(114.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFE9EDF3)
                    ) {}
                }
            } else if (uiState.restaurantsFailed && restaurantsList.isEmpty()) {
                item(key = "home-stores-error") {
                    ErrorNoticeCard(
                        message = "Chưa tải được danh sách cửa hàng.",
                        onRetry = { homeViewModel.refreshAll() },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            } else if (homeRestaurantsPreview.isEmpty()) {
                item(key = "home-stores-empty") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, CustomerColors.Border)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = when {
                                    selectedStoreTab == HomeStoreQuickTab.OPEN_NOW -> "Hiện chưa có quán nào đang mở nhận đơn."
                                    selectedCategory != null -> "Chưa có quán nào phục vụ \"$selectedCategory\"."
                                    else -> "Chưa có cửa hàng phù hợp."
                                },
                                color = CustomerColors.SecondaryText,
                                fontSize = 14.sp
                            )
                            TextButton(onClick = {
                                selectedStoreTab = HomeStoreQuickTab.NEAR_ME
                                homeViewModel.setCategoryFilter(null)
                            }) {
                                Text("Xem tất cả quán", color = CustomerColors.Primary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            } else {
                items(homeRestaurantsPreview, key = { "home-store-${it.id}" }) { store ->
                    ShopeeStyleRestaurantRowCard(
                        restaurant = store,
                        isFavorite = store.id in sessionState.favoriteStoreIds,
                        storeVoucherLabel = storeVoucherBadgeMap[store.id],
                        onToggleFavorite = { sessionViewModel.toggleFavorite(store.id) },
                        onClick = { onRestaurantClick(store.id) },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                if (sortedFeedRestaurants.size > homeRestaurantsPreview.size) {
                    item(key = "home-see-all-stores-btn") {
                        OutlinedButton(
                            onClick = onSeeAllRestaurantsClick,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CustomerColors.Primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = "Xem tất cả ${sortedFeedRestaurants.size} quán",
                                color = CustomerColors.Primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    actionLabel: String,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = CustomerColors.Ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TextButton(
            onClick = onActionClick,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Text(actionLabel, color = CustomerColors.Primary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun ActiveOrderCompactCard(
    order: Order,
    onOpenDetail: () -> Unit,
    onPayNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (label, textColor, bgColor) = mapOrderStatusShortVi(order.status)
    val isPendingPayment = order.status.equals("PENDING_PAYMENT", ignoreCase = true)
    Surface(
        modifier = modifier.clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Primary.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = order.restaurantName.ifBlank { "Đơn #${order.code.ifBlank { order.id }}" },
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = CustomerColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                CustomerStatusBadge(label = label, textColor = textColor, bgColor = bgColor)
            }

            val summary = order.items.joinToString(", ") { "${it.quantity}x ${it.name}" }
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    fontSize = 12.sp,
                    color = CustomerColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val hint = when {
                    !order.estimatedReadyAt.isNullOrBlank() && order.status == "PROCESSING" ->
                        "Dự kiến xong: ${order.estimatedReadyAt?.takeLast(8)?.take(5)}"
                    !order.scheduledFor.isNullOrBlank() -> "Hẹn giao: ${order.scheduledFor}"
                    else -> formatCustomerVnd(order.totalPrice)
                }
                Text(
                    text = hint,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CustomerColors.Primary
                )
                if (isPendingPayment) {
                    Button(
                        onClick = onPayNow,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Thanh toán", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(
                        text = "Theo dõi ›",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CustomerColors.Primary
                    )
                }
            }
        }
    }
}

@Composable
private fun ReorderQuickCard(
    order: Order,
    onReorderClick: () -> Unit,
    onStoreClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .width(224.dp)
            .clickable(onClick = onStoreClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AsyncImage(
                    model = order.restaurantCoverImage.ifBlank { order.items.firstOrNull()?.imageUrl.orEmpty() },
                    contentDescription = order.restaurantName,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CustomerColors.Background),
                    contentScale = ContentScale.Crop
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = order.restaurantName.ifBlank { "Cửa hàng" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = CustomerColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = order.items.joinToString(", ") { "${it.quantity}x ${it.name}" },
                        fontSize = 11.sp,
                        color = CustomerColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatCustomerVnd(order.totalPrice),
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = CustomerColors.Primary
                )
                OutlinedButton(
                    onClick = onReorderClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, CustomerColors.Primary),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.Replay, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Đặt lại", fontSize = 12.sp, color = CustomerColors.Primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ErrorNoticeCard(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CustomerColors.DangerBg,
        border = BorderStroke(1.dp, CustomerColors.Danger.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = message, color = CustomerColors.Danger, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) {
                Text("Thử lại", color = CustomerColors.Primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}
