package com.example.dacs_3_composer.feature.restaurant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.RestaurantMenu
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.ui.graphics.vector.ImageVector

sealed class NavigationRestaurant(
    val route: String,
    val title: String,
    val icon: ImageVector
) {
    object Dashboard : NavigationRestaurant("restaurant_overview", "Tổng quan", Icons.Default.Dashboard)
    object Orders : NavigationRestaurant("restaurant_orders", "Đơn hàng", Icons.AutoMirrored.Filled.ReceiptLong)
    object Menu : NavigationRestaurant("restaurant_menu", "Thực đơn", Icons.Default.RestaurantMenu)
    object Finance : NavigationRestaurant("restaurant_finance", "Tài chính", Icons.Default.AccountBalanceWallet)
    object Manage : NavigationRestaurant("restaurant_manage", "Quản lý", Icons.Default.Storefront)
}
