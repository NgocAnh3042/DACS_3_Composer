package com.example.dacs_3_composer.feature.customer.search.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.home.components.RestaurantItem
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    searchQuery: String,
    navController: NavController,
    onBackClick: () -> Unit = {},
    sessionViewModel: CustomerSessionViewModel? = null,
    onChangeAddressClick: () -> Unit = {},
    searchViewModel: SearchViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val uiState by searchViewModel.uiState.collectAsStateWithLifecycle()
    val sessionState = sessionViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val activeCoords = sessionState?.activeCoordinates

    var draftQuery by remember { mutableStateOf(searchQuery) }
    var initializedRouteQuery by remember { mutableStateOf(false) }

    LaunchedEffect(activeCoords) {
        searchViewModel.updateCoordinates(activeCoords)
    }

    LaunchedEffect(searchQuery) {
        if (!initializedRouteQuery || (searchQuery.isNotBlank() && searchQuery != uiState.query && uiState.query.isBlank())) {
            initializedRouteQuery = true
            draftQuery = searchQuery
            if (searchQuery.isNotBlank()) {
                searchViewModel.searchRestaurantsAndDishes(searchQuery, recordHistory = true)
            }
        }
    }

    var showPriceSheet by remember { mutableStateOf(false) }
    var showDistanceSheet by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }

    val restaurantResults = uiState.restaurantResults
    val dishResults = uiState.dishResults
    val filters = uiState.filters
    val showingSearchResults = uiState.query.isNotBlank() || filters.activeFilterCount > 0

    Scaffold(
        containerColor = CustomerColors.Background,
        topBar = {
            Surface(color = Color.White, shadowElevation = 1.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(onClick = onBackClick) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                        }
                        OutlinedTextField(
                            value = draftQuery,
                            onValueChange = {
                                draftQuery = it
                                searchViewModel.searchRestaurantsAndDishes(it, recordHistory = false)
                            },
                            placeholder = { Text("Tìm phở, cơm tấm, tên quán...", fontSize = 14.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CustomerColors.Primary) },
                            trailingIcon = {
                                if (draftQuery.isNotBlank()) {
                                    IconButton(onClick = {
                                        draftQuery = ""
                                        searchViewModel.searchRestaurantsAndDishes("", recordHistory = false)
                                    }) {
                                        Icon(Icons.Default.Close, contentDescription = "Xóa từ khóa")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CustomerColors.Primary,
                                unfocusedBorderColor = CustomerColors.Border,
                                focusedContainerColor = CustomerColors.Background,
                                unfocusedContainerColor = CustomerColors.Background
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { searchViewModel.searchRestaurantsAndDishes(draftQuery, recordHistory = true) }
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (sessionState != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onChangeAddressClick)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Giao đến: ${sessionState.activeAddressLabel}",
                                fontSize = 12.sp,
                                color = CustomerColors.Primary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Working interactive filter & sort chips
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = filters.onlyOpen,
                                onClick = { searchViewModel.updateFilters { it.copy(onlyOpen = !it.onlyOpen) } },
                                label = { Text("Đang nhận đơn", fontSize = 12.sp) }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filters.priceRange != SearchPriceRange.ANY,
                                onClick = { showPriceSheet = true },
                                label = {
                                    Text(
                                        if (filters.priceRange == SearchPriceRange.ANY) "Giá món" else filters.priceRange.label,
                                        fontSize = 12.sp
                                    )
                                }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filters.maxDistanceKm != null,
                                onClick = { showDistanceSheet = true },
                                label = {
                                    Text(
                                        filters.maxDistanceKm?.let { "≤ ${it.toInt()} km" } ?: "Khoảng cách",
                                        fontSize = 12.sp
                                    )
                                }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filters.minRating != null,
                                onClick = {
                                    searchViewModel.updateFilters {
                                        it.copy(minRating = if (it.minRating == null) 4.0 else null)
                                    }
                                },
                                label = { Text("Từ 4.0★", fontSize = 12.sp) }
                            )
                        }
                        item {
                            FilterChip(
                                selected = filters.sort != SearchSortOption.RELEVANT,
                                onClick = { showSortSheet = true },
                                label = { Text("Sắp xếp: ${filters.sort.label}", fontSize = 12.sp) }
                            )
                        }
                        if (filters.activeFilterCount > 0) {
                            item {
                                TextButton(onClick = { searchViewModel.clearAllFilters() }) {
                                    Text("Xóa bộ lọc (${filters.activeFilterCount})", color = CustomerColors.Danger, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!showingSearchResults) {
                // Recent Search History with delete 1 / delete all
                if (uiState.searchHistory.isNotEmpty()) {
                    item(key = "search-history-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Tìm kiếm gần đây", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CustomerColors.Ink)
                            TextButton(onClick = { searchViewModel.clearSearchHistory() }) {
                                Text("Xóa tất cả", color = CustomerColors.Danger, fontSize = 12.sp)
                            }
                        }
                    }
                    items(uiState.searchHistory, key = { "hist-${it.id}" }) { entry ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    draftQuery = entry.query
                                    searchViewModel.searchRestaurantsAndDishes(entry.query, recordHistory = true)
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, CustomerColors.Border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.History, contentDescription = null, tint = CustomerColors.MutedText, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(entry.query, modifier = Modifier.weight(1f), color = CustomerColors.Ink, fontSize = 14.sp)
                                IconButton(
                                    onClick = { searchViewModel.deleteHistoryItem(entry.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Xóa mục này", tint = CustomerColors.MutedText, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                // Keyword suggestions
                item(key = "search-suggestions") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Gợi ý phổ biến", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CustomerColors.Ink)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(uiState.keywordSuggestions, key = { "sug-$it" }) { keyword ->
                                AssistChip(
                                    onClick = {
                                        draftQuery = keyword
                                        searchViewModel.searchRestaurantsAndDishes(keyword, recordHistory = true)
                                    },
                                    label = { Text(keyword) }
                                )
                            }
                        }
                    }
                }
            } else {
                // Result split tabs: Tất cả · Món ăn · Nhà hàng
                item(key = "search-result-tabs") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val tabs = listOf(
                            SearchResultTab.ALL to "Tất cả (${dishResults.size + restaurantResults.size})",
                            SearchResultTab.DISHES to "Món ăn (${dishResults.size})",
                            SearchResultTab.RESTAURANTS to "Nhà hàng (${restaurantResults.size})"
                        )
                        tabs.forEach { (tab, text) ->
                            val sel = uiState.selectedTab == tab
                            FilterChip(
                                selected = sel,
                                onClick = { searchViewModel.setTab(tab) },
                                label = { Text(text, fontSize = 12.sp) }
                            )
                        }
                    }
                }

                if (uiState.refreshFailed) {
                    item(key = "search-refresh-warn") {
                        Text(
                            text = "Chưa thể làm mới từ máy chủ; đang hiển thị dữ liệu đã tải gần nhất.",
                            color = CustomerColors.MutedText,
                            fontSize = 12.sp
                        )
                    }
                }

                if (activeCoords != null && filters.maxDistanceKm != null) {
                    item(key = "search-distance-note") {
                        Text(
                            text = "Khoảng cách hiển thị ước tính theo tọa độ từ địa chỉ nhận hiện tại.",
                            color = CustomerColors.MutedText,
                            fontSize = 11.sp
                        )
                    }
                }

                if (uiState.isLoading) {
                    items(3, key = { "search-skel-$it" }) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(104.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFFE9EDF3)
                        ) {}
                    }
                } else {
                    val showStores = uiState.selectedTab != SearchResultTab.DISHES
                    val showDishes = uiState.selectedTab != SearchResultTab.RESTAURANTS
                    val emptyForTab = (!showStores || restaurantResults.isEmpty()) && (!showDishes || dishResults.isEmpty())

                    if (emptyForTab) {
                        item(key = "search-empty-state") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, CustomerColors.Border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = "Không tìm thấy kết quả phù hợp",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = CustomerColors.Ink
                                    )
                                    Text(
                                        text = "Thử nới lỏng bộ lọc, mở rộng khoảng cách hoặc đổi từ khóa khác.",
                                        fontSize = 13.sp,
                                        color = CustomerColors.SecondaryText
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (filters.activeFilterCount > 0) {
                                            Button(
                                                onClick = { searchViewModel.clearAllFilters() },
                                                colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Xóa bộ lọc")
                                            }
                                        }
                                        if (filters.maxDistanceKm != null) {
                                            OutlinedButton(
                                                onClick = { searchViewModel.updateFilters { it.copy(maxDistanceKm = null) } },
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Bỏ giới hạn km")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (showStores && restaurantResults.isNotEmpty()) {
                            item(key = "sec-stores-title") {
                                Text(
                                    text = "Nhà hàng (${restaurantResults.size})",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CustomerColors.Ink
                                )
                            }
                            items(restaurantResults, key = { "res-${it.id}" }) { restaurant ->
                                RestaurantItem(
                                    restaurant = restaurant,
                                    isFavorite = sessionState?.favoriteStoreIds?.contains(restaurant.id),
                                    onToggleFavorite = sessionViewModel?.let { vm -> { vm.toggleFavorite(restaurant.id) } },
                                    modifier = Modifier.clickable {
                                        navController.navigate("restaurant_detail/${restaurant.id}")
                                    }
                                )
                            }
                        }

                        if (showDishes && dishResults.isNotEmpty()) {
                            item(key = "sec-dishes-title") {
                                Text(
                                    text = "Món ăn (${dishResults.size})",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CustomerColors.Ink,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                            items(dishResults, key = { "dish-${it.dish.id}" }) { wrapper ->
                                SearchDishItem(
                                    wrapper = wrapper,
                                    onItemClick = { navController.navigate("dish_detail/${wrapper.dish.id}") }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Price range filter sheet
    if (showPriceSheet) {
        ModalBottomSheet(onDismissRequest = { showPriceSheet = false }, containerColor = Color.White) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Lọc theo giá món", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                SearchPriceRange.entries.forEach { range ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                searchViewModel.updateFilters { it.copy(priceRange = range) }
                                showPriceSheet = false
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = filters.priceRange == range, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(range.label, fontSize = 14.sp, color = CustomerColors.Ink)
                    }
                }
            }
        }
    }

    // Max distance filter sheet
    if (showDistanceSheet) {
        ModalBottomSheet(onDismissRequest = { showDistanceSheet = false }, containerColor = Color.White) {
            val options = listOf<Pair<String, Double?>>("Mọi khoảng cách" to null, "Trong 2 km" to 2.0, "Trong 5 km" to 5.0, "Trong 10 km" to 10.0)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Giới hạn khoảng cách", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                if (activeCoords == null) {
                    Text(
                        text = "Hãy chọn địa chỉ nhận hàng để hệ thống tính khoảng cách chính xác.",
                        fontSize = 12.sp,
                        color = CustomerColors.Warning
                    )
                }
                options.forEach { (label, km) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                searchViewModel.updateFilters { it.copy(maxDistanceKm = km) }
                                showDistanceSheet = false
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = filters.maxDistanceKm == km, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(label, fontSize = 14.sp, color = CustomerColors.Ink)
                    }
                }
            }
        }
    }

    // Sort options sheet
    if (showSortSheet) {
        ModalBottomSheet(onDismissRequest = { showSortSheet = false }, containerColor = Color.White) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Sắp xếp kết quả", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                SearchSortOption.entries.forEach { opt ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                searchViewModel.updateFilters { it.copy(sort = opt) }
                                showSortSheet = false
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = filters.sort == opt, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(opt.label, fontSize = 14.sp, color = CustomerColors.Ink)
                    }
                }
            }
        }
    }
}

@Composable
fun SearchDishItem(
    wrapper: SearchDishWrapper,
    onItemClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dish = wrapper.dish
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onItemClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = dish.imageUrl.ifBlank { R.drawable.banner1 },
                contentDescription = dish.name,
                placeholder = painterResource(id = R.drawable.banner1),
                error = painterResource(id = R.drawable.banner1),
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(12.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = dish.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = CustomerColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = wrapper.restaurantName,
                        fontSize = 12.sp,
                        color = CustomerColors.Primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!wrapper.restaurantOpen) {
                        CustomerStatusBadge(
                            label = "Quán tạm nghỉ",
                            textColor = CustomerColors.Warning,
                            bgColor = CustomerColors.WarningBg
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Giá món: ${formatCustomerVnd(dish.price)}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = CustomerColors.Ink
                    )
                    if (dish.ratingCount > 0 && dish.ratingAvg > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFFFB200), modifier = Modifier.size(13.dp))
                            Text(
                                text = " ${String.format(Locale.US, "%.1f", dish.ratingAvg)}",
                                fontSize = 12.sp,
                                color = CustomerColors.SecondaryText
                            )
                        }
                    }
                }
                val extraHint = buildString {
                    wrapper.distanceKm?.let { append(DeliveryEstimate.formatDistance(it)).append(" · ") }
                    append("Phí giao dự kiến ${formatCustomerVnd(wrapper.estimatedShippingFee)}")
                }
                Text(
                    text = extraHint,
                    fontSize = 11.sp,
                    color = CustomerColors.MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
