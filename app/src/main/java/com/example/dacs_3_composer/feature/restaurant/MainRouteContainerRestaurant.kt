package com.example.dacs_3_composer.feature.restaurant

import android.widget.Toast
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.dacs_3_composer.data.firebase.FirebasePushService
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.chat.ChatDetailScreen
import com.example.dacs_3_composer.feature.chat.MessageCenterScreen
import com.example.dacs_3_composer.feature.customer.ai.MealAdvisorScreen
import com.example.dacs_3_composer.feature.restaurant.common.RestColors
import com.example.dacs_3_composer.feature.restaurant.common.RestaurantOrderGroup
import com.example.dacs_3_composer.feature.restaurant.common.RestaurantWorkspaceViewModel
import com.example.dacs_3_composer.feature.restaurant.common.classifyRestaurantOrderGroup
import com.example.dacs_3_composer.feature.restaurant.common.computeRestaurantOrderCounts
import com.example.dacs_3_composer.feature.restaurant.finance.RestaurantFinanceScreen
import com.example.dacs_3_composer.feature.restaurant.home.RestaurantHomeScreen
import com.example.dacs_3_composer.feature.restaurant.manage.RestaurantCopilotScreen
import com.example.dacs_3_composer.feature.restaurant.manage.RestaurantManageHubScreen
import com.example.dacs_3_composer.feature.restaurant.manage.RestaurantVouchersScreen
import com.example.dacs_3_composer.feature.restaurant.manage.StoreReviewsScreen
import com.example.dacs_3_composer.feature.restaurant.manage.StoreScheduleScreen
import com.example.dacs_3_composer.feature.restaurant.manage.StoreStaffScreen
import com.example.dacs_3_composer.feature.restaurant.menu.RestaurantMenuScreen
import com.example.dacs_3_composer.feature.restaurant.order.RestaurantOrderScreen
import com.example.dacs_3_composer.feature.restaurant.profile.settings.ActivityHistoryScreen
import com.example.dacs_3_composer.feature.restaurant.profile.settings.HelpSupportScreen
import com.example.dacs_3_composer.feature.restaurant.profile.settings.NotificationSettingsScreen
import com.example.dacs_3_composer.feature.restaurant.profile.settings.RestaurantInfoScreen
import com.example.dacs_3_composer.feature.restaurant.profile.settings.SecurityScreen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

@Composable
fun MainRouteContainerRestaurant(
    onLogout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val coroutineScope = rememberCoroutineScope()
    val chatRepository = remember { ChatRepository() }

    val workspaceViewModel: RestaurantWorkspaceViewModel = viewModel()
    val workspaceState by workspaceViewModel.uiState.collectAsState()
    val deepLinkOrder by FirebasePushService.pendingOrderDeepLink.collectAsState()

    val orderCounts = remember(workspaceState.orders) { computeRestaurantOrderCounts(workspaceState.orders) }

    // Một vòng đồng bộ duy nhất theo vòng đời (dừng khi app xuống nền)
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            workspaceViewModel.startActiveSync()
            try {
                awaitCancellation()
            } finally {
                workspaceViewModel.stopActiveSync()
            }
        }
    }

    LaunchedEffect(workspaceState.actionMessage) {
        workspaceState.actionMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            workspaceViewModel.clearActionMessage()
        }
    }

    val navigationItems = remember {
        listOf(
            NavigationRestaurant.Dashboard,
            NavigationRestaurant.Orders,
            NavigationRestaurant.Menu,
            NavigationRestaurant.Finance,
            NavigationRestaurant.Manage
        )
    }

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Chạm thông báo đơn hàng -> mở thẳng đúng đơn trong tab Đơn hàng
    LaunchedEffect(deepLinkOrder, workspaceState.orders) {
        val target = deepLinkOrder ?: return@LaunchedEffect
        val matched = workspaceState.orders.firstOrNull { it.id == target.orderId }
        val group = matched?.let { classifyRestaurantOrderGroup(it) } ?: RestaurantOrderGroup.NEW
        workspaceViewModel.requestOpenOrders(group = group, highlightOrderId = target.orderId)
        navigateToTab(NavigationRestaurant.Orders.route)
        FirebasePushService.consumeOrderDeepLink(target.orderId)
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val topLevelRoutes = remember { navigationItems.mapTo(mutableSetOf()) { it.route } }
    val showBottomBar = currentRoute in topLevelRoutes

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0.dp),
        bottomBar = {
            if (showBottomBar) {
                Surface(
                    color = RestColors.Surface,
                    shadowElevation = 6.dp,
                    border = androidx.compose.foundation.BorderStroke(1.dp, RestColors.Border)
                ) {
                    NavigationBar(
                        containerColor = RestColors.Surface,
                        tonalElevation = 0.dp
                    ) {
                        navigationItems.forEach { item ->
                            val isSelected = currentRoute == item.route
                            NavigationBarItem(
                                selected = isSelected,
                                onClick = {
                                    if (currentRoute != item.route) {
                                        navigateToTab(item.route)
                                    }
                                },
                                icon = {
                                    if (item == NavigationRestaurant.Orders && orderCounts.newCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge(containerColor = RestColors.Red, contentColor = Color.White) {
                                                    Text(
                                                        text = if (orderCounts.newCount > 99) "99+" else orderCounts.newCount.toString(),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        ) {
                                            Icon(item.icon, contentDescription = item.title, modifier = Modifier.size(22.dp))
                                        }
                                    } else {
                                        Icon(item.icon, contentDescription = item.title, modifier = Modifier.size(22.dp))
                                    }
                                },
                                label = {
                                    Text(
                                        text = item.title,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = RestColors.Blue,
                                    selectedTextColor = RestColors.Blue,
                                    indicatorColor = RestColors.BlueSoft,
                                    unselectedIconColor = RestColors.Muted,
                                    unselectedTextColor = RestColors.InkSecondary
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        NavHost(
            navController = navController,
            startDestination = NavigationRestaurant.Dashboard.route,
            modifier = Modifier.padding(paddingValues)
        ) {
            // 1. TỔNG QUAN
            composable(NavigationRestaurant.Dashboard.route) {
                RestaurantHomeScreen(
                    workspaceViewModel = workspaceViewModel,
                    onOpenOrders = { group, orderId ->
                        workspaceViewModel.requestOpenOrders(group = group, highlightOrderId = orderId)
                        navigateToTab(NavigationRestaurant.Orders.route)
                    },
                    onOpenMenu = { navigateToTab(NavigationRestaurant.Menu.route) },
                    onOpenFinance = { navigateToTab(NavigationRestaurant.Finance.route) },
                    onOpenMessages = { navController.navigate("message_center") { launchSingleTop = true } },
                    onOpenHelpAssistant = { navController.navigate("foodhub_support") { launchSingleTop = true } },
                    onOpenNotificationSettings = { navController.navigate("notification_settings") { launchSingleTop = true } }
                )
            }

            // 2. ĐƠN HÀNG
            composable(NavigationRestaurant.Orders.route) {
                RestaurantOrderScreen(
                    workspaceViewModel = workspaceViewModel,
                    onOpenMessages = { navController.navigate("message_center") { launchSingleTop = true } },
                    onChatWithDriver = { driverUid, orderId ->
                        coroutineScope.launch {
                            runCatching {
                                chatRepository.createConversation(driverUid, "shipper", orderId)
                            }.onSuccess { convId ->
                                navController.navigate("chat_detail/$convId")
                            }.onFailure {
                                Toast.makeText(context, "Chưa mở được hội thoại với tài xế.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
            }

            // 3. THỰC ĐƠN
            composable(NavigationRestaurant.Menu.route) {
                val canManageMenu = workspaceState.store?.capabilities?.canManageMenu ?: true
                RestaurantMenuScreen(canManageMenu = canManageMenu)
            }

            // 4. TÀI CHÍNH
            composable(NavigationRestaurant.Finance.route) {
                RestaurantFinanceScreen(workspaceViewModel = workspaceViewModel)
            }

            // 5. QUẢN LÝ (hợp nhất Cửa hàng + Tài khoản)
            composable(NavigationRestaurant.Manage.route) {
                RestaurantManageHubScreen(
                    workspaceViewModel = workspaceViewModel,
                    onStoreProfileClick = { navController.navigate("restaurant_info_settings") },
                    onScheduleClick = { navController.navigate("restaurant_schedule") },
                    onVouchersClick = { navController.navigate("restaurant_vouchers") { launchSingleTop = true } },
                    onCopilotClick = { navController.navigate("restaurant_copilot") { launchSingleTop = true } },
                    onStaffClick = { navController.navigate("restaurant_staff") },
                    onReviewsClick = { navController.navigate("restaurant_reviews") },
                    onNotificationsClick = { navController.navigate("notification_settings") },
                    onActivityHistoryClick = { navController.navigate("activity_history") },
                    onMessagesClick = { navController.navigate("message_center") },
                    onHelpAssistantClick = { navController.navigate("foodhub_support") { launchSingleTop = true } },
                    onHelpSupportClick = { navController.navigate("help_support") },
                    onSecurityClick = { navController.navigate("security_settings") },
                    onLogoutClick = onLogout
                )
            }

            // Các màn hình chi tiết / cài đặt có điều hướng quay lại rõ ràng
            composable("foodhub_support") {
                MealAdvisorScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDish = {},
                    staff = true
                )
            }

            composable("restaurant_copilot") {
                RestaurantCopilotScreen(
                    onBackClick = { navController.popBackStack() },
                    onActionNavigate = { action ->
                        when (action) {
                            "menu" -> navigateToTab(NavigationRestaurant.Menu.route)
                            "orders" -> navigateToTab(NavigationRestaurant.Orders.route)
                            "vouchers" -> navController.navigate("restaurant_vouchers") { launchSingleTop = true }
                            "schedule" -> navController.navigate("restaurant_schedule") { launchSingleTop = true }
                            "reviews" -> navController.navigate("restaurant_reviews") { launchSingleTop = true }
                        }
                    }
                )
            }

            composable("restaurant_vouchers") {
                val canManage = (workspaceState.store?.capabilities?.canManageStore != false) ||
                    (workspaceState.store?.capabilities?.canManageMenu == true)
                RestaurantVouchersScreen(
                    canManageVouchers = canManage,
                    onBackClick = { navController.popBackStack() }
                )
            }

            composable("restaurant_info_settings") {
                RestaurantInfoScreen(
                    onBackClick = {
                        workspaceViewModel.refreshNow()
                        navController.popBackStack()
                    }
                )
            }

            composable("restaurant_schedule") {
                StoreScheduleScreen(
                    initialPrepMinutes = workspaceState.store?.avgPrepMinutes ?: 20,
                    onBackClick = { navController.popBackStack() },
                    onSaved = {
                        workspaceViewModel.refreshNow()
                        navController.popBackStack()
                    }
                )
            }

            composable("restaurant_staff") {
                val caps = workspaceState.store?.capabilities
                    ?: com.example.dacs_3_composer.core.model.StoreCapabilitiesDto()
                StoreStaffScreen(
                    capabilities = caps,
                    onBackClick = { navController.popBackStack() }
                )
            }

            composable("restaurant_reviews") {
                val canReply = workspaceState.store?.capabilities?.canManageStore ?: true
                StoreReviewsScreen(
                    canReply = canReply,
                    onBackClick = { navController.popBackStack() },
                    onReplied = { workspaceViewModel.refreshNow(forceInvalidate = false) }
                )
            }

            composable("notification_settings") {
                NotificationSettingsScreen(onBackClick = { navController.popBackStack() })
            }

            composable("activity_history") {
                ActivityHistoryScreen(onBackClick = { navController.popBackStack() })
            }

            composable("security_settings") {
                SecurityScreen(onBackClick = { navController.popBackStack() })
            }

            composable("help_support") {
                HelpSupportScreen(
                    onBackClick = { navController.popBackStack() },
                    onChatSupportClick = {
                        coroutineScope.launch {
                            runCatching {
                                chatRepository.contactSupport(myRole = "RESTAURANT")
                            }.onSuccess { convId ->
                                navController.navigate("chat_detail/$convId")
                            }.onFailure {
                                Toast.makeText(context, "Chưa kết nối được tới hỗ trợ FoodHub.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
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
        }
    }
}
