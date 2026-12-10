package com.example.dacs_3_composer.feature.restaurant.profile.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.data.firebase.FirebasePushService
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.gson.JsonObject
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSettingsScreen(
    onBackClick: () -> Unit,
    viewModel: NotificationSettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val detail = viewModel.restaurantDetail
    var testingPush by remember { mutableStateOf(false) }
    var pushResultMsg by remember { mutableStateOf<String?>(null) }
    val osNotificationsBlocked = remember(context) {
        val permDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        permDenied || !NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        "Cài đặt thông báo",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF181C20)
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color(0xFF1A73E8)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { /* More options */ }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More", tint = Color(0xFF727785))
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = Color.White.copy(alpha = 0.7f)
                ),
                modifier = Modifier.clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))
            )
        },
        containerColor = Color(0xFFF7F9FF)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            if (osNotificationsBlocked) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFFEECEC),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Quyền thông báo Android đang bị tắt",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFDC2626)
                        )
                        Text(
                            text = "Ứng dụng sẽ không thể phát chuông khi có đơn mới. Hãy mở Cài đặt hệ thống để bật lại quyền thông báo cho FoodHub.",
                            fontSize = 12.sp,
                            color = Color(0xFF3A4759)
                        )
                        Button(
                            onClick = {
                                runCatching {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    context.startActivity(intent)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2159BC)),
                            shape = RoundedCornerShape(10.dp)
                        ) { Text("Mở cài đặt thông báo máy") }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFEFF6FF),
                    border = BorderStroke(1.dp, Color(0xFF2159BC).copy(alpha = 0.22f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Kiểm tra thông báo đẩy về điện thoại",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF163D85)
                        )
                        Text(
                            text = pushResultMsg ?: "Gửi 1 thông báo thử qua Firebase Cloud Messaging để xác nhận chuông báo đơn mới hoạt động trên máy này.",
                            fontSize = 12.sp,
                            color = Color(0xFF3A4759)
                        )
                        OutlinedButton(
                            enabled = !testingPush,
                            onClick = {
                                scope.launch {
                                    testingPush = true
                                    pushResultMsg = "Đang đồng bộ mã thiết bị và gửi thử..."
                                    FirebasePushService.ensureNotificationChannels(context)
                                    val synced = FirebasePushService.syncCurrentTokenBlocking()
                                    if (!synced) {
                                        pushResultMsg = "Chưa lấy được FCM token của máy. Kiểm tra mạng và thử lại."
                                        testingPush = false
                                        return@launch
                                    }
                                    val resp = runCatching {
                                        FoodHubClient.api.create("notifications/test", JsonObject())
                                    }.getOrNull()
                                    val msg = resp?.body()?.getAsJsonObject("data")?.get("message")?.asString
                                        ?: if (resp?.isSuccessful == true) "Đã gửi thông báo đẩy thử!" else "Gửi thông báo thử thất bại."
                                    pushResultMsg = msg
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    testingPush = false
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0xFF2159BC))
                        ) {
                            Text(
                                text = if (testingPush) "Đang gửi..." else "Gửi thông báo đẩy thử",
                                color = Color(0xFF2159BC),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Text(
                text = "Tùy chỉnh cách bạn nhận thông tin về đơn hàng mới và hoạt động của quán.",
                fontSize = 14.sp,
                color = Color(0xFF414754),
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Section 1: Hoạt động chính
            NotificationSectionHeader(title = "Hoạt động chính")
            
            NotificationItemCard(
                icon = Icons.AutoMirrored.Filled.ReceiptLong,
                title = "Thông báo đơn hàng mới",
                description = "Nhận tin ngay khi có khách đặt món",
                checked = detail?.orderNotify ?: true,
                onCheckedChange = { viewModel.updateNotificationSetting("orderNotify", it) }
            )
            
            Spacer(modifier = Modifier.height(12.dp))
            
            NotificationItemCard(
                icon = Icons.Default.NotificationsActive,
                title = "Âm thanh thông báo",
                description = "Phát âm thanh khi có tin nhắn mới",
                checked = detail?.soundNotify ?: true,
                onCheckedChange = { viewModel.updateNotificationSetting("soundNotify", it) }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Section 2: Kênh nhận tin
            NotificationSectionHeader(title = "Kênh nhận tin")
            
            NotificationItemCard(
                icon = Icons.Default.EdgesensorHigh,
                title = "Push notification",
                description = "Thông báo trên màn hình khóa",
                checked = detail?.pushNotify ?: true,
                onCheckedChange = { viewModel.updateNotificationSetting("pushNotify", it) }
            )
            
            Spacer(modifier = Modifier.height(12.dp))
            
            NotificationItemCard(
                icon = Icons.Default.AlternateEmail,
                title = "Email notification",
                description = "Báo cáo tổng kết qua email hàng ngày",
                checked = detail?.emailNotify ?: false,
                onCheckedChange = { viewModel.updateNotificationSetting("emailNotify", it) }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Section 3: Tiếp thị & Khuyến mãi
            NotificationSectionHeader(title = "Tiếp thị & Khuyến mãi")
            
            NotificationItemCard(
                icon = Icons.Default.Campaign,
                title = "Thông báo khuyến mãi",
                description = "Chương trình ưu đãi cho chủ nhà hàng",
                checked = detail?.promoNotify ?: false,
                onCheckedChange = { viewModel.updateNotificationSetting("promoNotify", it) }
            )

            // Verification Footer (Glass-card style)
            Spacer(modifier = Modifier.height(32.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFD8E2FF).copy(alpha = 0.3f)),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFD8E2FF))
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = Color(0xFF005BBF),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "Cài đặt của bạn được bảo mật",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF001A41)
                    )
                    Text(
                        "Chúng tôi chỉ gửi những thông báo quan trọng nhất để không làm phiền công việc của bạn.",
                        fontSize = 13.sp,
                        color = Color(0xFF004493),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(100.dp))
        }
    }
}

@Composable
fun NotificationSectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = Color(0xFF005BBF),
        modifier = Modifier.padding(start = 8.dp, bottom = 12.dp),
        letterSpacing = 1.2.sp
    )
}

@Composable
fun NotificationItemCard(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.8f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE8EAED))
    ) {
        Row(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(Color(0xFF1A73E8).copy(alpha = 0.1f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color(0xFF1A73E8),
                    modifier = Modifier.size(24.dp)
                )
            }
            
            Spacer(modifier = Modifier.width(16.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF181C20)
                )
                Text(
                    text = description,
                    fontSize = 13.sp,
                    color = Color(0xFF727785)
                )
            }

            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color(0xFF1A73E8),
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color(0xFFDFE3E8)
                )
            )
        }
    }
}
