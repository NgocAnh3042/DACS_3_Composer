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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.home.components.RestaurantItem
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate

/**
 * Dedicated "Tất cả quán" screen (fixes "Xem tất cả quán" previously opening `all_dishes`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllRestaurantsScreen(
    homeViewModel: HomeViewModel,
    sessionViewModel: CustomerSessionViewModel,
    onBackClick: () -> Unit,
    onRestaurantClick: (String) -> Unit,
    onChangeAddressClick: () -> Unit
) {
    val homeState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val coords = sessionState.activeCoordinates

    var query by remember { mutableStateOf("") }
    var onlyOpen by remember { mutableStateOf(false) }
    var minRating4 by remember { mutableStateOf(false) }
    var sortByNearest by remember { mutableStateOf(false) }

    val enrichedAndFiltered: List<RestaurantDetail> = remember(
        homeState.restaurantsList,
        coords,
        query,
        onlyOpen,
        minRating4,
        sortByNearest
    ) {
        val enriched = homeState.restaurantsList.map { store ->
            DeliveryEstimate.enrichRestaurant(store, coords?.first, coords?.second)
        }
        val q = query.trim().lowercase()
        val filtered = enriched.filter { s ->
            val matchQ = q.isBlank() ||
                s.name.lowercase().contains(q) ||
                s.description.lowercase().contains(q) ||
                s.address.lowercase().contains(q)
            val matchOpen = !onlyOpen || (s.isOpen && s.isAcceptingImmediate)
            val matchRating = !minRating4 || s.rating >= 4.0
            matchQ && matchOpen && matchRating
        }
        if (sortByNearest) {
            filtered.sortedBy { it.distanceKm ?: Double.MAX_VALUE }
        } else {
            filtered.sortedWith(
                compareByDescending<RestaurantDetail> { it.isOpen && it.isAcceptingImmediate }
                    .thenBy { it.distanceKm ?: Double.MAX_VALUE }
                    .thenByDescending { it.rating }
            )
        }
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
                title = {
                    Column {
                        Text("Tất cả quán", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CustomerColors.Ink)
                        Row(
                            modifier = Modifier.clickable(onClick = onChangeAddressClick),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = sessionState.activeAddressLabel,
                                fontSize = 12.sp,
                                color = CustomerColors.Primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "all-stores-search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Tìm tên quán hoặc khu vực...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotBlank()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Xóa")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                        focusedBorderColor = CustomerColors.Primary,
                        unfocusedBorderColor = CustomerColors.Border
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item(key = "all-stores-filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = onlyOpen,
                            onClick = { onlyOpen = !onlyOpen },
                            label = { Text("Đang nhận đơn") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = minRating4,
                            onClick = { minRating4 = !minRating4 },
                            label = { Text("Từ 4.0★") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = sortByNearest,
                            onClick = { sortByNearest = !sortByNearest },
                            label = { Text("Gần nhất") }
                        )
                    }
                    if (onlyOpen || minRating4 || sortByNearest || query.isNotBlank()) {
                        item {
                            TextButton(onClick = {
                                query = ""
                                onlyOpen = false
                                minRating4 = false
                                sortByNearest = false
                            }) {
                                Text("Xóa lọc", color = CustomerColors.Primary)
                            }
                        }
                    }
                }
            }

            item(key = "all-stores-count") {
                Text(
                    text = "${enrichedAndFiltered.size} cửa hàng phù hợp",
                    style = MaterialTheme.typography.bodySmall,
                    color = CustomerColors.SecondaryText
                )
            }

            if (enrichedAndFiltered.isEmpty()) {
                item(key = "all-stores-empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, CustomerColors.Border)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Chưa có quán phù hợp với bộ lọc hiện tại", fontWeight = FontWeight.SemiBold, color = CustomerColors.Ink)
                            OutlinedButton(onClick = {
                                query = ""
                                onlyOpen = false
                                minRating4 = false
                                sortByNearest = false
                            }) {
                                Text("Xóa bộ lọc")
                            }
                        }
                    }
                }
            } else {
                items(enrichedAndFiltered, key = { it.id }) { store ->
                    RestaurantItem(
                        restaurant = store,
                        isFavorite = store.id in sessionState.favoriteStoreIds,
                        onToggleFavorite = { sessionViewModel.toggleFavorite(store.id) },
                        modifier = Modifier.clickable { onRestaurantClick(store.id) }
                    )
                }
            }
        }
    }
}
