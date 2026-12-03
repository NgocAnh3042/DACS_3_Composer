package com.example.dacs_3_composer.feature.customer

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.ReorderPreviewDto
import com.example.dacs_3_composer.core.ui.FoodHubAiFab
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.PaymentRepository
import com.example.dacs_3_composer.feature.chat.ChatDetailScreen
import com.example.dacs_3_composer.feature.chat.MessageCenterScreen
import com.example.dacs_3_composer.feature.customer.ai.MealAdvisorScreen
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartScreen
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerSessionViewModel
import com.example.dacs_3_composer.feature.customer.common.DeliveryAddressPickerSheet
import com.example.dacs_3_composer.feature.customer.common.ReorderPreviewDialog
import com.example.dacs_3_composer.feature.customer.common.applyReorderPreviewToCart
import com.example.dacs_3_composer.feature.customer.dish.DishDetailScreen
import com.example.dacs_3_composer.feature.customer.home.components.AllDishesScreen
import com.example.dacs_3_composer.feature.customer.home.presentation.AllRestaurantsScreen
import com.example.dacs_3_composer.feature.customer.home.presentation.HomeScreen
import com.example.dacs_3_composer.feature.customer.home.presentation.HomeViewModel
import com.example.dacs_3_composer.feature.customer.notification.NotificationScreen
import com.example.dacs_3_composer.feature.customer.order.presentation.OrderDetailScreen
import com.example.dacs_3_composer.feature.customer.order.presentation.OrderScreen
import com.example.dacs_3_composer.feature.customer.order.presentation.OrderViewModel
import com.example.dacs_3_composer.feature.customer.payment.PaymentHistoryScreen
import com.example.dacs_3_composer.feature.customer.payment.PaymentScreen
import com.example.dacs_3_composer.feature.customer.payment.PaymentViewModel
import com.example.dacs_3_composer.feature.customer.profile.AddressScreen
import com.example.dacs_3_composer.feature.customer.profile.CustomerPersonalizationScreen
import com.example.dacs_3_composer.feature.customer.profile.ProfileScreen
import com.example.dacs_3_composer.feature.customer.profileRestaurant.RestaurantDetailScreen
import com.example.dacs_3_composer.feature.customer.saved.CustomerSavedScreen
import com.example.dacs_3_composer.feature.customer.search.presentation.SearchScreen
import com.example.dacs_3_composer.feature.customer.support.CustomerSupportScreen
import com.example.dacs_3_composer.feature.customer.voucher.CustomerVouchersScreen
import kotlinx.coroutines.launch

@Composable
fun MainRouteContainerUser(
    onLogout: () -> Unit = {}
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val cartViewModel: CartViewModel = viewModel()
    val orderViewModel: OrderViewModel = viewModel()
    val sessionViewModel: CustomerSessionViewModel = viewModel()

    val sessionState by sessionViewModel.uiState.collectAsStateWithLifecycle()
    val cartState by cartViewModel.uiState.collectAsStateWithLifecycle()

    val paymentRepository = remember { PaymentRepository() }
    val paymentViewModel: PaymentViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PaymentViewModel(paymentRepository) as T
            }
        }
    )

    var selectedAiDish by remember { mutableStateOf<Dish?>(null) }
    var showAddressPickerSheet by remember { mutableStateOf(false) }
    var pendingReorderPreview by remember { mutableStateOf<ReorderPreviewDto?>(null) }

    fun startReorderFlow(order: Order) {
        if (order.id.isBlank()) return
        scope.launch {
            Toast.makeText(context, "Đang kiểm tra giá và tình trạng món...", Toast.LENGTH_SHORT).show()
            sessionViewModel.fetchReorderPreview(order.id)
                .onSuccess { preview -> pendingReorderPreview = preview }
                .onFailure { err ->
                    Toast.makeText(
                        context,
                        FoodHubClient.extractReadableError(err, "Chưa kiểm tra được đơn cũ để đặt lại."),
                        Toast.LENGTH_LONG
                    ).show()
                }
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    Scaffold(
        bottomBar = { BottomBarUser(navController) },
        floatingActionButton = {
            if (currentRoute == "home") {
                FoodHubAiFab(
                    onClick = { navController.navigate("meal_advisor") },
                    contentDescriptionText = "Chat với trợ lý AI FoodHub"
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            NavHost(
                navController = navController,
                startDestination = "home",
                modifier = Modifier.fillMaxSize()
            ) {
                composable("home") {
                    HomeScreen(
                        onSearch = { query ->
                            val encoded = Uri.encode(query)
                            if (query.isBlank()) navController.navigate("search_empty")
                            else navController.navigate("search/$encoded")
                        },
                        onRestaurantClick = { restaurantId -> navController.navigate("restaurant_detail/$restaurantId") },
                        onDishClick = { dishId -> if (dishId.isNotBlank()) navController.navigate("dish_detail/$dishId") },
                        onSeeAllRestaurantsClick = { navController.navigate("all_restaurants") },
                        onSeeAllDishesClick = { navController.navigate("all_dishes") },
                        onChatClick = { navController.navigate("message_center") },
                        onNotificationsClick = { navController.navigate("notification") },
                        onAiAdvisorClick = { navController.navigate("meal_advisor") },
                        onChangeAddressClick = { showAddressPickerSheet = true },
                        onOpenOrderDetail = { orderId -> navController.navigate("order_tracking/$orderId") },
                        onPayOrderClick = { orderId, amount -> navController.navigate("payment/$orderId/$amount") },
                        onReorderOrderClick = { order -> startReorderFlow(order) },
                        onOpenVouchersClick = { navController.navigate("vouchers") },
                        sessionViewModel = sessionViewModel,
                        orderViewModel = orderViewModel
                    )
                }

                composable("all_restaurants") { entry ->
                    val homeEntry = remember(entry) { runCatching { navController.getBackStackEntry("home") }.getOrNull() }
                    val homeModel: HomeViewModel = if (homeEntry != null) hiltViewModel(viewModelStoreOwner = homeEntry) else hiltViewModel()
                    AllRestaurantsScreen(
                        homeViewModel = homeModel,
                        sessionViewModel = sessionViewModel,
                        onBackClick = { navController.popBackStack() },
                        onRestaurantClick = { restaurantId -> navController.navigate("restaurant_detail/$restaurantId") },
                        onChangeAddressClick = { showAddressPickerSheet = true }
                    )
                }

                composable("all_dishes") { entry ->
                    val homeEntry = remember(entry) { runCatching { navController.getBackStackEntry("home") }.getOrNull() }
                    val homeModel: HomeViewModel = if (homeEntry != null) hiltViewModel(viewModelStoreOwner = homeEntry) else hiltViewModel()
                    val homeUiState by homeModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { homeModel.ensureDishes() }
                    AllDishesScreen(
                        dishes = homeUiState.deliciousDishes,
                        loading = homeUiState.dishesLoading,
                        failed = homeUiState.dishesFailed,
                        onRetry = { homeModel.refreshDeliciousDishes() },
                        onBack = { navController.popBackStack() },
                        categories = homeUiState.categories,
                        selectedCategory = homeUiState.selectedCategory,
                        onSelectCategory = { homeModel.toggleCategory(it) },
                        onDish = { dish -> navController.navigate("dish_detail/${dish.id}") }
                    )
                }

                composable("saved") {
                    CustomerSavedScreen(
                        sessionViewModel = sessionViewModel,
                        onOpenRestaurant = { restaurantId -> navController.navigate("restaurant_detail/$restaurantId") },
                        onExploreRestaurants = { navController.navigate("all_restaurants") }
                    )
                }

                composable("vouchers") {
                    CustomerVouchersScreen(
                        onBackClick = { navController.popBackStack() },
                        onOpenCart = { navController.navigate("cart") }
                    )
                }

                composable("support_center") {
                    CustomerSupportScreen(
                        onBackClick = { navController.popBackStack() },
                        onOpenOrderDetail = { orderId -> navController.navigate("order_tracking/$orderId") },
                        onNavigateToChat = { convId -> navController.navigate("chat_detail/$convId") }
                    )
                }

                composable("personalization_privacy") {
                    CustomerPersonalizationScreen(
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = "dish_detail/{dishId}",
                    arguments = listOf(navArgument("dishId") { type = NavType.StringType })
                ) { entry ->
                    val dishId = entry.arguments?.getString("dishId") ?: ""
                    val homeEntry = remember(entry) { runCatching { navController.getBackStackEntry("home") }.getOrNull() }
                    val homeModel: HomeViewModel? = homeEntry?.let { hiltViewModel(viewModelStoreOwner = it) }
                    val initialDish = remember(dishId, homeModel, selectedAiDish) {
                        homeModel?.findDishById(dishId) ?: selectedAiDish?.takeIf { it.id == dishId }
                    }
                    val initialRestaurant = remember(initialDish, homeModel) {
                        initialDish?.let { d -> homeModel?.uiState?.value?.restaurantsList?.firstOrNull { it.id == d.restaurantId } }
                    }
                    val relatedDishes = remember(initialDish, homeModel) {
                        initialDish?.let { d -> homeModel?.dishesOfRestaurant(d.restaurantId, d.id) }.orEmpty()
                    }
                    DishDetailScreen(
                        dishId = dishId,
                        initialDish = initialDish,
                        initialRestaurant = initialRestaurant,
                        relatedStoreDishes = relatedDishes,
                        cartViewModel = cartViewModel,
                        onBackClick = { navController.popBackStack() },
                        onOpenRestaurant = { restaurantId -> navController.navigate("restaurant_detail/$restaurantId") },
                        onOpenDish = { nextDishId -> navController.navigate("dish_detail/$nextDishId") },
                        onViewCartClick = { navController.navigate("cart") }
                    )
                }

                composable("notification") {
                    NotificationScreen(
                        onBackClick = { navController.popBackStack() },
                        onOpenOrder = { orderId -> navController.navigate("order_tracking/$orderId") },
                        onUnreadCountChanged = { count -> sessionViewModel.setUnreadNotificationCount(count) }
                    )
                }

                composable("meal_advisor") {
                    MealAdvisorScreen(
                        onBack = { navController.popBackStack() },
                        onOpenDish = { dishId ->
                            if (dishId.isNotBlank()) navController.navigate("dish_detail/$dishId")
                        },
                        onSelectDish = { dish -> selectedAiDish = dish },
                        onTrackOrder = { orderId ->
                            if (orderId.isNotBlank()) navController.navigate("order_tracking/$orderId")
                        },
                        onPayOrder = { orderId, amount ->
                            if (orderId.isNotBlank()) navController.navigate("payment/$orderId/$amount")
                        },
                        onManageAddresses = { navController.navigate("manage_address") }
                    )
                }

                composable("message_center") {
                    MessageCenterScreen(
                        onConversationClick = { convId -> navController.navigate("chat_detail/$convId") },
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = "chat_detail/{conversationId}",
                    arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val convId = backStackEntry.arguments?.getString("conversationId") ?: ""
                    ChatDetailScreen(conversationId = convId, onBackClick = { navController.popBackStack() })
                }

                composable("search_empty") {
                    SearchScreen(
                        searchQuery = "",
                        navController = navController,
                        onBackClick = { navController.popBackStack() },
                        sessionViewModel = sessionViewModel,
                        onChangeAddressClick = { showAddressPickerSheet = true }
                    )
                }

                composable("search/{query}") { backStackEntry ->
                    val raw = backStackEntry.arguments?.getString("query") ?: ""
                    val query = runCatching { Uri.decode(raw) }.getOrDefault(raw)
                    SearchScreen(
                        searchQuery = query,
                        navController = navController,
                        onBackClick = { navController.popBackStack() },
                        sessionViewModel = sessionViewModel,
                        onChangeAddressClick = { showAddressPickerSheet = true }
                    )
                }

                composable("order") {
                    OrderScreen(
                        orderViewModel = orderViewModel,
                        chuyenHienThiTrangChiTiet = { orderId -> navController.navigate("order_tracking/$orderId") },
                        onNavigateToPayment = { orderId, amount -> navController.navigate("payment/$orderId/$amount") },
                        onNavigateToChat = { navController.navigate("message_center") },
                        onReorderOrder = { order -> startReorderFlow(order) }
                    )
                }

                composable(
                    route = "order_tracking/{orderId}?status={status}",
                    arguments = listOf(
                        navArgument("orderId") { type = NavType.StringType },
                        navArgument("status") { type = NavType.StringType; nullable = true }
                    ),
                    deepLinks = listOf(navDeepLink { uriPattern = "dacs3://payment_callback?orderId={orderId}&status={status}" })
                ) { backStackEntry ->
                    val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
                    val status = backStackEntry.arguments?.getString("status")

                    // NEVER mark paid on client side; only trigger server-side order refresh!
                    LaunchedEffect(status, orderId) {
                        if (!status.isNullOrBlank()) {
                            orderViewModel.refreshOrders()
                        }
                    }

                    OrderDetailScreen(
                        orderId = orderId,
                        orderViewModel = orderViewModel,
                        onBackClick = { navController.popBackStack() },
                        onNavigateToPayment = { id, amount -> navController.navigate("payment/$id/$amount") },
                        onNavigateToChat = { convId -> navController.navigate("chat_detail/$convId") },
                        onReorderOrder = { order -> startReorderFlow(order) }
                    )
                }

                composable("profile") {
                    ProfileScreen(
                        unreadNotificationCount = sessionState.unreadNotificationCount,
                        savedStoreCount = sessionState.favoriteStoreIds.size,
                        onLogoutClick = {
                            sessionViewModel.onAccountChanged(null)
                            cartViewModel.onAccountChanged(null)
                            onLogout()
                        },
                        onNavigateToOrderHistory = { navController.navigate("order") { launchSingleTop = true } },
                        onNavigateToManageAddress = { navController.navigate("manage_address") },
                        onNavigateToPaymentHistory = { navController.navigate("payment_history") },
                        onNavigateToVouchers = { navController.navigate("vouchers") },
                        onNavigateToSaved = {
                            navController.navigate("saved") {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onNavigateToSupport = { navController.navigate("support_center") },
                        onNavigateToNotifications = { navController.navigate("notification") },
                        onNavigateToPersonalization = { navController.navigate("personalization_privacy") },
                        onNavigateToChatDetail = { convId -> navController.navigate("chat_detail/$convId") }
                    )
                }

                composable("manage_address") {
                    AddressScreen(
                        onBackClick = {
                            sessionViewModel.loadSavedAddresses()
                            navController.popBackStack()
                        }
                    )
                }

                composable("payment_history") {
                    PaymentHistoryScreen(onBackClick = { navController.popBackStack() })
                }

                composable("restaurant_detail/{restaurantId}") { backStackEntry ->
                    val restaurantId = backStackEntry.arguments?.getString("restaurantId") ?: ""
                    RestaurantDetailScreen(
                        restaurantId = restaurantId,
                        cartViewModel = cartViewModel,
                        sessionViewModel = sessionViewModel,
                        onBackClick = { navController.popBackStack() },
                        onOpenDish = { dishId -> if (dishId.isNotBlank()) navController.navigate("dish_detail/$dishId") },
                        onAddToCart = { dish ->
                            if (dish.hasRequiredOptions) {
                                navController.navigate("dish_detail/${dish.id}")
                            } else {
                                cartViewModel.addToCart(dish)
                            }
                        },
                        onViewCartClick = { navController.navigate("cart") },
                        onNavigateToChat = { convId -> navController.navigate("chat_detail/$convId") }
                    )
                }

                composable("cart") {
                    CartScreen(
                        cartViewModel = cartViewModel,
                        sessionViewModel = sessionViewModel,
                        onBackClick = { navController.popBackStack() },
                        onNavigateToPayment = { orderId, amount -> navController.navigate("payment/$orderId/$amount") }
                    )
                }

                composable(
                    route = "payment/{orderId}/{amount}",
                    arguments = listOf(
                        navArgument("orderId") { type = NavType.StringType },
                        navArgument("amount") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
                    val amountStr = backStackEntry.arguments?.getString("amount") ?: "0.0"
                    val amount = amountStr.toDoubleOrNull() ?: 0.0
                    PaymentScreen(
                        orderId = orderId,
                        amount = amount,
                        viewModel = paymentViewModel,
                        onPaymentFinished = {
                            orderViewModel.refreshOrders()
                            navController.navigate("order") { popUpTo("home") { inclusive = false } }
                        }
                    )
                }
            }
        }
    }

    // Shared delivery address picker sheet across Home / Search / All Restaurants
    if (showAddressPickerSheet) {
        DeliveryAddressPickerSheet(
            sessionState = sessionState,
            onDismiss = { showAddressPickerSheet = false },
            onSelectSavedAddress = { addr -> sessionViewModel.selectSavedAddressForSession(addr) },
            onUseCurrentGps = { lat, lng -> sessionViewModel.useDeviceGpsForSession(lat, lng) },
            onSaveNewAddress = { saved, _ ->
                sessionViewModel.loadSavedAddresses()
                if (saved.latitude != 0.0 && saved.longitude != 0.0) {
                    sessionViewModel.selectTemporaryMapAddress(
                        addressLine = saved.address,
                        addressDetail = saved.addressDetail,
                        latitude = saved.latitude,
                        longitude = saved.longitude,
                        receiverName = saved.name,
                        receiverPhone = saved.phone
                    )
                }
            },
            onManageAddressesClick = { navController.navigate("manage_address") }
        )
    }

    // Shared server-validated Reorder Preview dialog -> opens Cart for user confirmation
    pendingReorderPreview?.let { preview ->
        val hasOtherStore = cartState.cartItems.isNotEmpty() &&
            cartState.currentRestaurantId.isNotBlank() &&
            cartState.currentRestaurantId != preview.restaurantId
        ReorderPreviewDialog(
            preview = preview,
            hasOtherRestaurantInCart = hasOtherStore,
            existingCartRestaurantName = cartState.currentRestaurantName,
            onDismiss = { pendingReorderPreview = null },
            onConfirmAddToCart = { replaceCart ->
                val added = applyReorderPreviewToCart(preview, cartViewModel, replaceExistingCart = replaceCart)
                pendingReorderPreview = null
                if (added > 0) {
                    navController.navigate("cart")
                } else {
                    Toast.makeText(context, "Chưa có món hợp lệ để thêm vào giỏ.", Toast.LENGTH_SHORT).show()
                }
            },
            onOpenStore = { storeId ->
                if (storeId.isNotBlank()) navController.navigate("restaurant_detail/$storeId")
            }
        )
    }
}

@Composable
fun BottomBarUser(navController: NavController) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val mainDestinations = listOf("home", "order", "saved", "profile")
    if (currentRoute !in mainDestinations) return

    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = CustomerColors.Primary,
        selectedTextColor = CustomerColors.Primary,
        indicatorColor = CustomerColors.PrimarySoft,
        unselectedIconColor = Color(0xFF7A8494),
        unselectedTextColor = Color(0xFF7A8494)
    )

    NavigationBar(
        containerColor = Color.White,
        tonalElevation = 3.dp
    ) {
        NavigationBarItem(
            selected = currentRoute == "home",
            onClick = {
                navController.navigate("home") {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { Icon(Icons.Default.Home, contentDescription = "Trang chủ") },
            label = { Text("Trang chủ") },
            colors = itemColors
        )
        NavigationBarItem(
            selected = currentRoute == "order",
            onClick = {
                navController.navigate("order") {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { Icon(Icons.Default.ReceiptLong, contentDescription = "Đơn hàng") },
            label = { Text("Đơn hàng") },
            colors = itemColors
        )
        NavigationBarItem(
            selected = currentRoute == "saved",
            onClick = {
                navController.navigate("saved") {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = {
                Icon(
                    imageVector = if (currentRoute == "saved") Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = "Đã lưu"
                )
            },
            label = { Text("Đã lưu") },
            colors = itemColors
        )
        NavigationBarItem(
            selected = currentRoute == "profile",
            onClick = {
                navController.navigate("profile") {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { Icon(Icons.Default.Person, contentDescription = "Tài khoản") },
            label = { Text("Tài khoản") },
            colors = itemColors
        )
    }
}
