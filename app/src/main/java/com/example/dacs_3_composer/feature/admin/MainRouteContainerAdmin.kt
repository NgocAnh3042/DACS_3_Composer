package com.example.dacs_3_composer.feature.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.dacs_3_composer.core.ui.FoodHubAiFab
import com.example.dacs_3_composer.feature.admin.analytics.AdminAnalyticsScreen
import com.example.dacs_3_composer.feature.admin.complaint.AdminComplaintScreen
import com.example.dacs_3_composer.feature.admin.components.AdminBlue
import com.example.dacs_3_composer.feature.admin.components.AdminBlueSoft
import com.example.dacs_3_composer.feature.admin.components.AdminBorder
import com.example.dacs_3_composer.feature.admin.components.AdminMuted
import com.example.dacs_3_composer.feature.admin.components.AdminSecondary
import com.example.dacs_3_composer.feature.admin.components.AdminTheme
import com.example.dacs_3_composer.feature.admin.customer.AdminCustomerScreen
import com.example.dacs_3_composer.feature.admin.payments.AdminPaymentScreen
import com.example.dacs_3_composer.feature.admin.profile.AdminProfileScreen
import com.example.dacs_3_composer.feature.admin.settings.AdminPlatformCategoriesScreen
import com.example.dacs_3_composer.feature.admin.settings.AdminPromotionScreen
import com.example.dacs_3_composer.feature.admin.settings.AdminPromotionViewModel
import com.example.dacs_3_composer.feature.chat.ChatDetailScreen
import com.example.dacs_3_composer.feature.chat.MessageCenterScreen

@Composable
fun MainRouteContainerAdmin(
    onLogoutCallback: () -> Unit,
    modifier: Modifier = Modifier
) {
    AdminTheme { AdminRouteContent(onLogoutCallback, modifier) }
}

@Composable
private fun AdminRouteContent(
    onLogoutCallback: () -> Unit,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    val navEntry by navController.currentBackStackEntryAsState()
    val route = navEntry?.destination?.route
    fun openTab(destination: String) {
        if (route != destination) navController.navigate(destination) {
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val navigationItems = listOf(
        NavigationAdmin.Overview,
        NavigationAdmin.Orders,
        NavigationAdmin.Payments,
        NavigationAdmin.Customers,
        NavigationAdmin.Profile
    )

    Scaffold(
        floatingActionButton = {
            if (route == NavigationAdmin.Overview.route) {
                FoodHubAiFab(onClick = { navController.navigate("foodhub_support") { launchSingleTop = true } })
            }
        },
        contentWindowInsets = WindowInsets(0.dp),
        bottomBar = {
            val topRoutes = remember { navigationItems.mapTo(mutableSetOf()) { it.route } }
            if (route in topRoutes) {
                Surface(
                    color = Color.White,
                    shadowElevation = 6.dp,
                    border = BorderStroke(1.dp, AdminBorder)
                ) {
                    NavigationBar(
                        containerColor = Color.White,
                        tonalElevation = 0.dp
                    ) {
                        navigationItems.forEach { item ->
                            val isSelected = route == item.route
                            NavigationBarItem(
                                selected = isSelected,
                                onClick = { openTab(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = item.title,
                                        modifier = Modifier.size(22.dp)
                                    )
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
                                    selectedIconColor = AdminBlue,
                                    selectedTextColor = AdminBlue,
                                    indicatorColor = AdminBlueSoft,
                                    unselectedIconColor = AdminMuted,
                                    unselectedTextColor = AdminSecondary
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
            startDestination = NavigationAdmin.Overview.route,
            modifier = modifier.padding(paddingValues)
        ) {
            composable("foodhub_support") {
                com.example.dacs_3_composer.feature.customer.ai.MealAdvisorScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDish = {},
                    staff = true
                )
            }
            composable(NavigationAdmin.Overview.route) {
                AdminAnalyticsScreen(
                    onNavigateToChat = { navController.navigate("admin_messages") },
                    onNavigateToUsers = { openTab(NavigationAdmin.Customers.route) },
                    onNavigateToPromotions = { navController.navigate(NavigationAdmin.Promotions.route) },
                    onNavigateToPayments = { openTab(NavigationAdmin.Payments.route) },
                    onNavigateToProfile = { openTab(NavigationAdmin.Profile.route) }
                )
            }
            composable(NavigationAdmin.Orders.route) {
                AdminComplaintScreen(
                    onOpenChat = { convId -> navController.navigate("admin_chat/$convId") }
                )
            }
            composable(NavigationAdmin.Payments.route) {
                AdminPaymentScreen()
            }
            composable(NavigationAdmin.Customers.route) {
                AdminCustomerScreen()
            }
            composable(NavigationAdmin.Profile.route) {
                AdminProfileScreen(
                    onNavigateToOverview = { openTab(NavigationAdmin.Overview.route) },
                    onNavigateToUsers = { openTab(NavigationAdmin.Customers.route) },
                    onNavigateToPromotions = { navController.navigate(NavigationAdmin.Promotions.route) },
                    onNavigateToCategories = { navController.navigate("admin_categories") { launchSingleTop = true } },
                    onNavigateToSupport = { navController.navigate("admin_messages") },
                    onLogoutCallbackk = onLogoutCallback
                )
            }
            composable("admin_categories") {
                AdminPlatformCategoriesScreen(onBackClick = { navController.popBackStack() })
            }
            composable(NavigationAdmin.Promotions.route) {
                val promotionViewModel: AdminPromotionViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
                AdminPromotionScreen(
                    viewModel = promotionViewModel,
                    onBackClick = {
                        navController.navigate(NavigationAdmin.Overview.route) {
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            composable("admin_messages") {
                MessageCenterScreen(
                    onConversationClick = { navController.navigate("admin_chat/$it") },
                    onBackClick = { navController.popBackStack() }
                )
            }
            composable(
                "admin_chat/{conversationId}",
                arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
            ) { entry ->
                ChatDetailScreen(
                    conversationId = entry.arguments?.getString("conversationId").orEmpty(),
                    onBackClick = { navController.popBackStack() }
                )
            }
        }
    }
}
