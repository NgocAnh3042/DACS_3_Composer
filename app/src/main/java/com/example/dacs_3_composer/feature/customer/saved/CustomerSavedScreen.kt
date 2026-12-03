package com.example.dacs_3_composer.feature.customer.saved

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dacs_3_composer.core.ui.FoodHubPullToRefresh
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.home.components.RestaurantItem
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerSavedScreen(
    sessionViewModel: CustomerSessionViewModel,
    onOpenRestaurant: (String) -> Unit,
    onExploreRestaurants: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coords = sessionState.activeCoordinates

    LaunchedEffect(Unit) {
        sessionViewModel.loadFavorites()
    }

    val enrichedFavorites = remember(sessionState.favoriteStores, coords) {
        sessionState.favoriteStores.map { store ->
            DeliveryEstimate.enrichRestaurant(store, coords?.first, coords?.second)
        }
    }

    Scaffold(
        containerColor = CustomerColors.Background,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0.dp),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
                title = {
                    Column {
                        Text("Quán đã lưu", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = CustomerColors.Ink)
                        Text(
                            text = if (enrichedFavorites.isEmpty()) "Lưu quán quen để đặt lại nhanh hơn"
                            else "${enrichedFavorites.size} cửa hàng yêu thích",
                            fontSize = 12.sp,
                            color = CustomerColors.MutedText
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        FoodHubPullToRefresh(
            refreshing = sessionState.favoritesLoading,
            onRefresh = { sessionViewModel.loadFavorites() },
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(CustomerColors.Background)
        ) {
            when {
                sessionState.favoritesLoading && enrichedFavorites.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CustomerColors.Primary)
                    }
                }
                sessionState.favoritesError != null && enrichedFavorites.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(sessionState.favoritesError!!, color = CustomerColors.Danger, fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { sessionViewModel.loadFavorites() },
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary)
                        ) { Text("Thử lại") }
                    }
                }
                enrichedFavorites.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            modifier = Modifier.size(64.dp),
                            shape = RoundedCornerShape(20.dp),
                            color = CustomerColors.PrimarySoft
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.FavoriteBorder, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(30.dp))
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("Chưa có quán nào được lưu", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Bấm biểu tượng trái tim trên quán yêu thích để tìm lại nhanh mỗi bữa ăn.",
                            fontSize = 13.sp,
                            color = CustomerColors.SecondaryText
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onExploreRestaurants,
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Khám phá quán gần bạn")
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(enrichedFavorites, key = { "fav-${it.id}" }) { store ->
                            RestaurantItem(
                                restaurant = store,
                                isFavorite = true,
                                onToggleFavorite = {
                                    sessionViewModel.toggleFavorite(store.id) { msg ->
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.clickable { onOpenRestaurant(store.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}
