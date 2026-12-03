package com.example.dacs_3_composer.feature.customer.profile

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ChatRepository
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.profile.components.ProfileHeader
import com.example.dacs_3_composer.feature.customer.profile.components.ProfileMenuRow
import kotlinx.coroutines.launch

@Composable
fun ProfileScreen(
    modifier: Modifier = Modifier,
    profileViewModel: ProfileViewModel = viewModel(),
    unreadNotificationCount: Int = 0,
    savedStoreCount: Int = 0,
    onLogoutClick: () -> Unit = {},
    onNavigateToOrderHistory: () -> Unit = {},
    onNavigateToManageAddress: () -> Unit = {},
    onNavigateToPaymentHistory: () -> Unit = {},
    onNavigateToVouchers: () -> Unit = {},
    onNavigateToSaved: () -> Unit = {},
    onNavigateToSupport: () -> Unit = {},
    onNavigateToNotifications: () -> Unit = {},
    onNavigateToPersonalization: () -> Unit = {},
    onNavigateToChatDetail: (String) -> Unit = {}
) {
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val chatRepository = ChatRepository()

    LaunchedEffect(Unit) {
        profileViewModel.loadUserData()
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { profileViewModel.uploadAvatar(it) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(CustomerColors.Background)
                .padding(horizontal = 16.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Tài khoản",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CustomerColors.Ink,
                modifier = Modifier.padding(top = 12.dp)
            )

            ProfileHeader(
                name = profileViewModel.userName,
                email = profileViewModel.userEmail,
                avatarState = profileViewModel.avatarState,
                onEditAvatarClick = { imagePickerLauncher.launch("image/*") }
            )

            // Real functional shortcuts (replaces fake Gold Member & fake 1.250.000đ wallet completely)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ProfileQuickShortcut(
                    icon = Icons.Default.LocationOn,
                    label = "Địa chỉ",
                    onClick = onNavigateToManageAddress,
                    modifier = Modifier.weight(1f)
                )
                ProfileQuickShortcut(
                    icon = Icons.Default.LocalOffer,
                    label = "Ưu đãi",
                    onClick = onNavigateToVouchers,
                    modifier = Modifier.weight(1f)
                )
                ProfileQuickShortcut(
                    icon = Icons.Default.FavoriteBorder,
                    label = if (savedStoreCount > 0) "Đã lưu ($savedStoreCount)" else "Đã lưu",
                    onClick = onNavigateToSaved,
                    modifier = Modifier.weight(1f)
                )
                ProfileQuickShortcut(
                    icon = Icons.Default.SupportAgent,
                    label = "Hỗ trợ",
                    onClick = onNavigateToSupport,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Tiện ích của bạn",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = CustomerColors.SecondaryText,
                modifier = Modifier.padding(start = 2.dp)
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                border = BorderStroke(1.dp, CustomerColors.Border)
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    ProfileMenuRow(
                        icon = Icons.Default.ReceiptLong,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Đơn hàng của tôi",
                        subtitle = "Theo dõi đơn đang xử lý và đặt lại đơn cũ",
                        onClick = onNavigateToOrderHistory
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.LocationOn,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Địa chỉ giao hàng",
                        subtitle = "Thêm, sửa và chọn địa chỉ mặc định",
                        onClick = onNavigateToManageAddress
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.LocalOffer,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Ưu đãi & Mã giảm giá",
                        subtitle = "Xem điều kiện áp dụng và mã còn hiệu lực",
                        onClick = onNavigateToVouchers
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.History,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Lịch sử thanh toán",
                        subtitle = "Xem giao dịch COD và PayOS",
                        onClick = onNavigateToPaymentHistory
                    )
                }
            }

            Text(
                text = "Hỗ trợ & Quyền riêng tư",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = CustomerColors.SecondaryText,
                modifier = Modifier.padding(start = 2.dp)
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                border = BorderStroke(1.dp, CustomerColors.Border)
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    ProfileMenuRow(
                        icon = Icons.Default.ReportProblem,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Khiếu nại & Hoàn tiền",
                        subtitle = "Theo dõi trạng thái xử lý và yêu cầu hoàn tiền",
                        onClick = onNavigateToSupport
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.Notifications,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = if (unreadNotificationCount > 0) "Thông báo ($unreadNotificationCount mới)" else "Thông báo",
                        subtitle = "Cập nhật trạng thái đơn hàng và hệ thống",
                        onClick = onNavigateToNotifications
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.Tune,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Sở thích ăn uống & Quyền riêng tư",
                        subtitle = "Quản lý cá nhân hóa gợi ý và lịch sử tìm kiếm",
                        onClick = onNavigateToPersonalization
                    )
                    ProfileMenuDivider()
                    ProfileMenuRow(
                        icon = Icons.Default.SupportAgent,
                        iconTint = CustomerColors.Primary,
                        iconBgColor = CustomerColors.PrimarySoft,
                        title = "Nhắn tin với bộ phận hỗ trợ",
                        subtitle = "Trao đổi trực tiếp với quản trị viên FoodHub",
                        onClick = {
                            coroutineScope.launch {
                                runCatching { chatRepository.contactSupport("user") }
                                    .onSuccess { onNavigateToChatDetail(it) }
                                    .onFailure { err ->
                                        Toast.makeText(
                                            context,
                                            FoodHubClient.extractReadableError(err, "Chưa thể mở hội thoại hỗ trợ."),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                            }
                        }
                    )
                }
            }

            Button(
                onClick = onLogoutClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CustomerColors.PrimarySoft,
                    contentColor = CustomerColors.Primary
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = null,
                        tint = CustomerColors.Primary
                    )
                    Text(
                        text = "Đăng xuất tài khoản",
                        color = CustomerColors.Primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (profileViewModel.isUploading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

@Composable
private fun ProfileQuickShortcut(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .heightIn(min = 76.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = CustomerColors.Primary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = CustomerColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ProfileMenuDivider() {
    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 68.dp)
            .height(1.dp)
            .background(CustomerColors.Divider)
    )
}
