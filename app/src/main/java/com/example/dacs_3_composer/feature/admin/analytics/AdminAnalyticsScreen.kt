package com.example.dacs_3_composer.feature.admin.analytics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun AdminAnalyticsScreen(
    onNavigateToChat: () -> Unit = {},
    viewModel: AdminAnalyticsViewModel = viewModel(),
    onNavigateToUsers: () -> Unit = {},
    onNavigateToPromotions: () -> Unit = {},
    onNavigateToPayments: () -> Unit = {},
    onNavigateToProfile: () -> Unit = {}
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.observeWhileStarted()
        }
    }

    val data by viewModel.analyticsState.collectAsStateWithLifecycle()
    AdminDashboardContent(
        data = data,
        onRefresh = viewModel::refresh,
        onUpdateFilters = viewModel::updateFilters,
        onExportCsv = viewModel::exportCsv,
        onUsers = onNavigateToUsers,
        onPromotions = onNavigateToPromotions,
        onPayments = onNavigateToPayments,
        onChat = onNavigateToChat,
        onProfile = onNavigateToProfile
    )
}
