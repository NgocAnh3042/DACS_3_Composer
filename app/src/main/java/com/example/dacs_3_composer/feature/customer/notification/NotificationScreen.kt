package com.example.dacs_3_composer.feature.customer.notification

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.NotificationItem
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationScreen(
    onBackClick: () -> Unit = {},
    onOpenOrder: (String) -> Unit = {},
    onUnreadCountChanged: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var notifications by remember { mutableStateOf<List<NotificationItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        while (true) {
            runCatching { FoodHubClient.list<NotificationItem>("notifications") }
                .onSuccess { list ->
                    notifications = list
                    onUnreadCountChanged(list.count { !it.isRead })
                }
            isLoading = false
            delay(10_000)
        }
    }

    var selectedTab by remember { mutableStateOf("all") }

    val filteredNotifications = remember(notifications, selectedTab) {
        when (selectedTab) {
            "order" -> notifications.filter { it.type == "order" }
            "system" -> notifications.filter { it.type == "system" }
            else -> notifications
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
                    Text(
                        text = "Thông báo",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = CustomerColors.Ink
                    )
                },
                actions = {
                    if (notifications.any { !it.isRead }) {
                        TextButton(onClick = {
                            scope.launch {
                                runCatching { FoodHubClient.update("notifications", "read-all", emptyMap<String, String>()) }
                                notifications = notifications.map { it.copy(isRead = true) }
                                onUnreadCountChanged(0)
                            }
                        }) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Đọc tất cả", color = CustomerColors.Primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(CustomerColors.Background)
                .padding(paddingValues)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val tabs = listOf("all" to "Tất cả", "order" to "Đơn hàng", "system" to "Hệ thống")
                tabs.forEach { (type, label) ->
                    FilterChip(
                        selected = selectedTab == type,
                        onClick = { selectedTab = type },
                        label = { Text(label, fontSize = 13.sp) }
                    )
                }
            }

            when {
                isLoading && notifications.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CustomerColors.Primary)
                    }
                }
                filteredNotifications.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.NotificationsNone, contentDescription = null, tint = CustomerColors.MutedText, modifier = Modifier.size(44.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("Chưa có thông báo nào", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = CustomerColors.Ink)
                        Text("Trạng thái đơn hàng và cập nhật quan trọng sẽ hiển thị tại đây.", fontSize = 13.sp, color = CustomerColors.SecondaryText)
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filteredNotifications, key = { it.id }) { item ->
                            NotificationCard(
                                item = item,
                                onClick = {
                                    if (!item.isRead) {
                                        val nextList = notifications.map { if (it.id == item.id) it.copy(isRead = true) else it }
                                        notifications = nextList
                                        onUnreadCountChanged(nextList.count { !it.isRead })
                                        scope.launch {
                                            runCatching { FoodHubClient.update("notifications", item.id, emptyMap<String, String>()) }
                                        }
                                    }
                                    item.orderId?.takeIf { it.isNotBlank() }?.let(onOpenOrder)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NotificationCard(
    item: NotificationItem,
    onClick: () -> Unit = {}
) {
    val icon = when {
        item.type == "order" || item.title.contains("Đơn hàng", ignoreCase = true) -> Icons.Default.ReceiptLong
        item.title.contains("Chiến dịch", ignoreCase = true) || item.title.contains("Ưu đãi", ignoreCase = true) -> Icons.Default.CardGiftcard
        else -> Icons.Default.Settings
    }
    val iconBgColor = when {
        item.type == "order" || item.title.contains("Đơn hàng", ignoreCase = true) -> CustomerColors.PrimarySoft
        else -> CustomerColors.Background
    }
    val iconTint = when {
        item.type == "order" || item.title.contains("Đơn hàng", ignoreCase = true) -> CustomerColors.Primary
        else -> CustomerColors.SecondaryText
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, if (!item.isRead) CustomerColors.Primary.copy(alpha = 0.35f) else CustomerColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(iconBgColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.title,
                        fontWeight = if (!item.isRead) FontWeight.Bold else FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = CustomerColors.Ink,
                        modifier = Modifier.weight(1f)
                    )
                    if (!item.isRead) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(CustomerColors.Primary, CircleShape)
                        )
                    }
                }
                Text(
                    text = item.content,
                    fontSize = 13.sp,
                    color = CustomerColors.SecondaryText,
                    lineHeight = 18.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.time,
                        fontSize = 11.sp,
                        color = CustomerColors.MutedText
                    )
                    if (!item.orderId.isNullOrBlank()) {
                        Text(
                            text = "Xem đơn hàng ›",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CustomerColors.Primary
                        )
                    }
                }
            }
        }
    }
}
