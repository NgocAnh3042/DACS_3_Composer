package com.example.dacs_3_composer.feature.shipper.profile

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.dacs_3_composer.feature.shipper.common.ShipperColors
import com.example.dacs_3_composer.feature.shipper.common.ShipperPanel
import com.example.dacs_3_composer.feature.shipper.common.formatShipperVnd
import com.example.dacs_3_composer.feature.shipper.profile.components.ProfileMenuItem
import java.util.Locale

@Composable
fun ShipperProfileScreen(
    onLogoutClick: () -> Unit,
    onNavigateToSection: (String) -> Unit,
    viewModel: ShipperProfileViewModel = viewModel()
) {
    val user by viewModel.user.collectAsState()
    val totalOrders by viewModel.totalOrders.collectAsState()
    val totalEarnings by viewModel.totalEarnings.collectAsState()
    val driverRatingAvg by viewModel.driverRatingAvg.collectAsState()
    val driverRatingCount by viewModel.driverRatingCount.collectAsState()
    val driverReviews by viewModel.driverReviews.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val preview by viewModel.avatarPreview.collectAsState()
    val error by viewModel.errorMessage.collectAsState()
    val context = LocalContext.current
    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(viewModel::changeAvatar)
    }
    LaunchedEffect(error) {
        error?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(ShipperColors.Primary, ShipperColors.PrimaryDark)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    "Hồ sơ tài xế",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    "Thông tin cá nhân, hiệu suất và đánh giá chuyến giao",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.85f)
                )
            }
        },
        containerColor = ShipperColors.Background
    ) { padding ->
        if (isLoading && user.uid.isBlank()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ShipperColors.Primary)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "profile-identity-card") {
                    ShipperPanel(cornerRadius = 18.dp, contentPadding = 18.dp) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .clickable { if (!isLoading) pickAvatar.launch("image/*") }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(90.dp)
                                        .clip(CircleShape)
                                        .background(ShipperColors.PrimarySoft)
                                        .border(2.dp, ShipperColors.Primary.copy(alpha = 0.35f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val image = preview ?: user.avatarUrl.takeIf { it.isNotBlank() }
                                    if (image != null) {
                                        AsyncImage(
                                            model = image,
                                            contentDescription = "Ảnh đại diện tài xế",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.Person,
                                            contentDescription = null,
                                            tint = ShipperColors.Primary,
                                            modifier = Modifier.size(40.dp)
                                        )
                                    }
                                    if (isLoading && preview != null) {
                                        Box(
                                            Modifier.fillMaxSize().background(Color(0x77000000)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                color = Color.White,
                                                modifier = Modifier.size(26.dp),
                                                strokeWidth = 2.dp
                                            )
                                        }
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(ShipperColors.Primary)
                                        .border(2.dp, Color.White, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.CameraAlt,
                                        contentDescription = "Đổi ảnh đại diện",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                user.getDisplayName(),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShipperColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                user.vehicleName.ifBlank { "Chưa cập nhật phương tiện" },
                                fontSize = 13.sp,
                                color = ShipperColors.Secondary
                            )
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                color = ShipperColors.CodAmberBg,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ShipperColors.CodAmber.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Star,
                                        contentDescription = null,
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (driverRatingCount > 0 && driverRatingAvg > 0.0) {
                                            "${String.format(Locale.US, "%.1f", driverRatingAvg)} / 5.0 ($driverRatingCount đánh giá tài xế)"
                                        } else {
                                            "Chưa có đánh giá tài xế"
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ShipperColors.CodAmber
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            OutlinedButton(
                                onClick = { onNavigateToSection("EDIT_PROFILE") },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ShipperColors.Primary),
                                modifier = Modifier.height(48.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = ShipperColors.Primary)
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Chỉnh sửa thông tin", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                item(key = "profile-stats-row") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        ProfileStat(
                            label = "Đơn hoàn thành",
                            value = "$totalOrders",
                            icon = Icons.Default.CheckCircle,
                            iconTint = ShipperColors.OnlineGreen,
                            iconBg = ShipperColors.OnlineGreenBg,
                            modifier = Modifier.weight(1f)
                        )
                        ProfileStat(
                            label = "Thu nhập thực nhận",
                            value = formatShipperVnd(totalEarnings),
                            icon = Icons.Default.AccountBalanceWallet,
                            iconTint = ShipperColors.Primary,
                            iconBg = ShipperColors.PrimarySoft,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                item(key = "profile-reviews-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Đánh giá khách hàng (${driverReviews.size})",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = ShipperColors.Ink
                        )
                        Text(
                            "Số sao và nhận xét riêng cho dịch vụ giao hàng của bạn",
                            fontSize = 12.sp,
                            color = ShipperColors.Secondary
                        )
                    }
                }
                if (driverReviews.isEmpty()) {
                    item(key = "profile-reviews-empty") {
                        ShipperPanel {
                            Text(
                                text = "Chưa có đánh giá nào từ khách hàng. Hoàn thành chuyến giao để nhận đánh giá sao cho tài xế.",
                                fontSize = 13.sp,
                                color = ShipperColors.Secondary
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = driverReviews.take(15),
                        key = { idx, rev -> "drv-rev-${rev.id}-$idx" }
                    ) { _, rev ->
                        val stars = (rev.driverRating ?: rev.rating).coerceIn(1, 5)
                        val drvComment = rev.driverComment.ifBlank { rev.comment }
                        ShipperPanel(contentPadding = 14.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        rev.customerName.ifBlank { "Khách hàng" },
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = ShipperColors.Ink
                                    )
                                    if (rev.orderCode.isNotBlank() || rev.createdAt.isNotBlank()) {
                                        Text(
                                            listOfNotNull(
                                                rev.orderCode.takeIf { it.isNotBlank() }?.let { "Đơn #$it" },
                                                rev.createdAt.take(16).takeIf { it.isNotBlank() }
                                            ).joinToString(" • "),
                                            fontSize = 11.sp,
                                            color = ShipperColors.Secondary
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    repeat(5) { starIdx ->
                                        Icon(
                                            imageVector = Icons.Default.Star,
                                            contentDescription = null,
                                            tint = if (starIdx < stars) Color(0xFFF59E0B) else Color(0xFFCBD5E1),
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                            if (drvComment.isNotBlank()) {
                                Text(drvComment, fontSize = 13.sp, color = ShipperColors.Ink)
                            } else {
                                Text(
                                    "Khách hàng đã chấm $stars sao cho chuyến giao.",
                                    fontSize = 12.sp,
                                    color = ShipperColors.Secondary
                                )
                            }
                        }
                    }
                }
                item(key = "profile-account-menu") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Tài khoản & Hỗ trợ",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = ShipperColors.Ink
                        )
                        ProfileMenuItem(
                            Icons.Default.Badge,
                            ShipperColors.PrimarySoft,
                            ShipperColors.Primary,
                            "Thông tin tài xế",
                            "Tên, số điện thoại và phương tiện"
                        ) {
                            onNavigateToSection("EDIT_PROFILE")
                        }
                        ProfileMenuItem(
                            Icons.Default.SupportAgent,
                            ShipperColors.PrimarySoft,
                            ShipperColors.Primary,
                            "Trợ giúp và hỗ trợ",
                            "Liên hệ khi cần hỗ trợ giao hàng"
                        ) {
                            onNavigateToSection("SUPPORT")
                        }
                    }
                }
                item(key = "profile-logout") {
                    OutlinedButton(
                        onClick = onLogoutClick,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ShipperColors.DangerRed.copy(alpha = 0.35f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ShipperColors.DangerRed)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = ShipperColors.DangerRed)
                        Spacer(Modifier.width(8.dp))
                        Text("Đăng xuất", color = ShipperColors.DangerRed, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileStat(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    iconBg: Color,
    modifier: Modifier
) {
    ShipperPanel(modifier = modifier, contentPadding = 14.dp) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
        }
        Text(
            value,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            color = ShipperColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ShipperColors.Secondary)
    }
}
