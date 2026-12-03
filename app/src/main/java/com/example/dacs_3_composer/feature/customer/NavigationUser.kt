package com.example.dacs_3_composer.feature.customer

import androidx.compose.runtime.Composable
import androidx.navigation.NavController

/**
 * Compatibility delegate preserving legacy callers of `BottomBar(navController)`
 * while keeping a single 4-tab implementation (`Trang chủ · Đơn hàng · Đã lưu · Tài khoản`).
 */
@Composable
fun BottomBar(navController: NavController) {
    BottomBarUser(navController = navController)
}
