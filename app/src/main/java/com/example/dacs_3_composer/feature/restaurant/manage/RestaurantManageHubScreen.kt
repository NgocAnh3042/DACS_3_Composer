package com.example.dacs_3_composer.feature.restaurant.manage

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.dacs_3_composer.feature.restaurant.common.RestCard
import com.example.dacs_3_composer.feature.restaurant.common.RestColors
import com.example.dacs_3_composer.feature.restaurant.common.RestHeaderIconButton
import com.example.dacs_3_composer.feature.restaurant.common.RestTopHeader
import com.example.dacs_3_composer.feature.restaurant.common.RestaurantWorkspaceViewModel
import java.util.Locale

@Composable
fun RestaurantManageHubScreen(
    workspaceViewModel: RestaurantWorkspaceViewModel,
    onStoreProfileClick: () -> Unit,
    onScheduleClick: () -> Unit,
    onVouchersClick: () -> Unit = {},
    onCopilotClick: () -> Unit = {},
    onStaffClick: () -> Unit,
    onReviewsClick: () -> Unit,
    onNotificationsClick: () -> Unit,
    onActivityHistoryClick: () -> Unit,
    onMessagesClick: () -> Unit,
    onHelpAssistantClick: () -> Unit,
    onHelpSupportClick: () -> Unit,
    onSecurityClick: () -> Unit,
    onLogoutClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by workspaceViewModel.uiState.collectAsState()
    val store = state.store
    val caps = store?.capabilities

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
    ) {
        RestTopHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Quản lý cửa hàng", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "Thiết lập vận hành, nhân sự, thông báo và tài khoản",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                }
                RestHeaderIconButton(onClick = onMessagesClick, contentDescription = "Tin nhắn") {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Tin nhắn", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Thẻ hồ sơ quán gọn chuẩn UI/UX Pro Max
            item(key = "manage-store-profile") {
                RestCard(contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(RestColors.BlueSoft)
                                .border(1.5.dp, RestColors.Blue.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            val img = store?.avatarUrl?.takeIf { it.isNotBlank() } ?: store?.coverImage.orEmpty()
                            if (img.isNotBlank()) {
                                AsyncImage(
                                    model = img,
                                    contentDescription = "Ảnh quán",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.Storefront, contentDescription = null, tint = RestColors.Blue, modifier = Modifier.size(28.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = store?.name?.ifBlank { "Cửa hàng của tôi" } ?: "Cửa hàng của tôi",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = RestColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = store?.address?.ifBlank { "Chưa cập nhật địa chỉ lấy hàng" } ?: "",
                                fontSize = 12.sp,
                                color = RestColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = RestColors.AmberSoft,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, RestColors.Amber.copy(alpha = 0.25f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Star,
                                            contentDescription = null,
                                            tint = Color(0xFFD97706),
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = if ((store?.ratingCount ?: 0) > 0) {
                                                "${String.format(Locale.US, "%.1f", store?.rating ?: 0.0)} (${store?.ratingCount})"
                                            } else {
                                                "Chưa có đánh giá"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = RestColors.Amber
                                        )
                                    }
                                }
                                Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        text = staffRoleLabel(caps?.staffRole ?: "owner"),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = RestColors.Blue,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Nhóm 1: Vận hành cửa hàng (đã hợp nhất đường sửa hồ sơ quán — không còn trùng lặp!)
            item {
                ManageSectionLabel("Vận hành cửa hàng")
                RestCard(contentPadding = PaddingValues(0.dp)) {
                    if (caps?.canManageStore != false) {
                        ManageRowItem(
                            icon = Icons.Default.Storefront,
                            title = "Hồ sơ, ảnh & địa chỉ quán",
                            subtitle = "Tên quán, ảnh đại diện, ảnh bìa, vị trí lấy hàng",
                            onClick = onStoreProfileClick
                        )
                        HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                        ManageRowItem(
                            icon = Icons.Default.Schedule,
                            title = "Giờ mở cửa, giờ nghỉ & ngày nghỉ",
                            subtitle = "Lịch bán theo thứ và thời gian chuẩn bị mặc định",
                            onClick = onScheduleClick
                        )
                        HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    }
                    if (caps?.canManageStore != false || caps?.canManageMenu == true) {
                        ManageRowItem(
                            icon = Icons.Default.LocalOffer,
                            title = "Khuyến mãi & Voucher của quán",
                            subtitle = "Tạo, bật/tắt mã giảm giá do quán tài trợ",
                            onClick = onVouchersClick
                        )
                        HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    }
                    ManageRowItem(
                        icon = Icons.Default.AutoAwesome,
                        title = "Trợ lý Vận hành AI (Copilot)",
                        subtitle = "Phân tích giờ cao điểm, tỷ lệ hủy & mẫu trả lời đánh giá",
                        onClick = onCopilotClick
                    )
                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    if (caps?.canManageStaff == true || caps?.canManageStore == true) {
                        ManageRowItem(
                            icon = Icons.Default.Groups,
                            title = "Nhân viên & phân quyền",
                            subtitle = "Phân quyền xử lý đơn, thực đơn, tài chính",
                            onClick = onStaffClick
                        )
                        HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    }
                    val unans = store?.unansweredReviewsCount ?: 0
                    ManageRowItem(
                        icon = Icons.Default.StarRate,
                        title = "Đánh giá khách hàng",
                        subtitle = if (unans > 0) "$unans đánh giá chưa phản hồi" else "Xem và phản hồi đánh giá món & quán",
                        badgeText = if (unans > 0) unans.toString() else null,
                        onClick = onReviewsClick
                    )
                }
            }

            // Nhóm 2: Thông báo & Hoạt động
            item {
                ManageSectionLabel("Hệ thống & Nhật ký")
                RestCard(contentPadding = PaddingValues(0.dp)) {
                    ManageRowItem(
                        icon = Icons.Default.Notifications,
                        title = "Cài đặt thông báo đơn mới",
                        subtitle = "Âm thanh, thông báo đẩy và kiểm tra quyền máy",
                        onClick = onNotificationsClick
                    )
                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    ManageRowItem(
                        icon = Icons.Default.History,
                        title = "Lịch sử hoạt động",
                        subtitle = "Theo dõi thao tác đơn hàng, thực đơn và cài đặt",
                        onClick = onActivityHistoryClick
                    )
                }
            }

            // Nhóm 3: Trợ giúp & Tài khoản
            item {
                ManageSectionLabel("Trợ giúp & Tài khoản")
                RestCard(contentPadding = PaddingValues(0.dp)) {
                    ManageRowItem(
                        icon = Icons.AutoMirrored.Filled.HelpOutline,
                        title = "Trợ lý hướng dẫn vận hành",
                        subtitle = "Tra cứu nhanh quy trình xử lý đơn và đối soát",
                        onClick = onHelpAssistantClick
                    )
                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    ManageRowItem(
                        icon = Icons.Default.SupportAgent,
                        title = "Liên hệ hỗ trợ FoodHub",
                        subtitle = "Nhắn tin trực tiếp với bộ phận hỗ trợ",
                        onClick = onHelpSupportClick
                    )
                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    ManageRowItem(
                        icon = Icons.Default.Security,
                        title = "Bảo mật tài khoản",
                        subtitle = "Đổi mật khẩu và phiên đăng nhập",
                        onClick = onSecurityClick
                    )
                    HorizontalDivider(color = RestColors.Divider, modifier = Modifier.padding(horizontal = 14.dp))
                    ManageRowItem(
                        icon = Icons.AutoMirrored.Filled.Logout,
                        title = "Đăng xuất",
                        subtitle = "Thoát tài khoản nhà hàng trên thiết bị này",
                        tint = RestColors.Red,
                        onClick = onLogoutClick
                    )
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ManageSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = RestColors.Muted,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
    )
}

@Composable
private fun ManageRowItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    tint: Color = RestColors.Blue,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (tint == RestColors.Red) RestColors.RedSoft else RestColors.BlueSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (tint == RestColors.Red) RestColors.Red else RestColors.Ink)
            Text(subtitle, fontSize = 12.sp, color = RestColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!badgeText.isNullOrBlank()) {
            Surface(color = RestColors.AmberSoft, shape = RoundedCornerShape(8.dp)) {
                Text(badgeText, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = RestColors.Amber, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
            }
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = RestColors.Muted, modifier = Modifier.size(20.dp))
    }
}

private fun staffRoleLabel(role: String): String = when (role.lowercase()) {
    "owner" -> "Chủ quán"
    "manager" -> "Quản lý"
    "staff" -> "Nhân viên"
    "admin" -> "Quản trị"
    else -> "Nhân sự"
}
