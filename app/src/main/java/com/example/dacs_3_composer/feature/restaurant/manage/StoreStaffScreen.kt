package com.example.dacs_3_composer.feature.restaurant.manage

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.StoreCapabilitiesDto
import com.example.dacs_3_composer.core.model.StoreStaffMemberDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.RestCard
import com.example.dacs_3_composer.feature.restaurant.common.RestColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreStaffScreen(
    capabilities: StoreCapabilitiesDto,
    onBackClick: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var staffList by remember { mutableStateOf<List<StoreStaffMemberDto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingStaff by remember { mutableStateOf<StoreStaffMemberDto?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadNonce) {
        isLoading = true
        runCatching { FoodHubClient.list<StoreStaffMemberDto>("stores/mine/staff") }
            .onSuccess { staffList = it; errorMsg = null }
            .onFailure { errorMsg = FoodHubClient.extractReadableError(it, "Không tải được danh sách nhân viên.") }
        isLoading = false
    }

    Scaffold(
        containerColor = RestColors.Bg,
        topBar = {
            TopAppBar(
                title = { Text("Nhân viên & Phân quyền", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = RestColors.Ink) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = RestColors.Ink)
                    }
                },
                actions = {
                    if (capabilities.canManageStaff) {
                        IconButton(onClick = { editingStaff = null; showAddDialog = true }) {
                            Icon(Icons.Default.PersonAdd, contentDescription = "Thêm nhân viên", tint = RestColors.Blue)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RestColors.Surface)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!capabilities.canManageStaff) {
                item {
                    Surface(color = RestColors.AmberSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Chỉ chủ quán hoặc người có quyền Quản lý nhân sự mới được thêm, sửa quyền hoặc gỡ nhân viên.",
                            fontSize = 12.sp,
                            color = RestColors.Amber,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
            if (!errorMsg.isNullOrBlank()) {
                item { Text(errorMsg!!, color = RestColors.Red, fontSize = 13.sp) }
            }
            if (isLoading && staffList.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = RestColors.Blue)
                    }
                }
            } else if (staffList.isEmpty()) {
                item {
                    RestCard {
                        Text("Chưa có nhân viên phụ trách nào được thêm vào cửa hàng.", fontSize = 13.sp, color = RestColors.Muted)
                    }
                }
            } else {
                items(staffList, key = { it.id }) { member ->
                    RestCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(member.name.ifBlank { member.email }, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                                Text(member.email, fontSize = 12.sp, color = RestColors.Muted)
                            }
                            Surface(color = RestColors.BlueSoft, shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    text = when (member.staffRole.lowercase()) {
                                        "owner" -> "Chủ quán"
                                        "manager" -> "Quản lý"
                                        else -> "Nhân viên"
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = RestColors.Blue,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        val permLabels = buildList {
                            if (member.canManageOrders) add("Xử lý đơn")
                            if (member.canManageMenu) add("Sửa thực đơn")
                            if (member.canViewFinance) add("Xem tài chính")
                            if (member.canManageStaff) add("Quản lý nhân viên")
                        }
                        Text(
                            text = "Quyền: ${permLabels.joinToString(" · ").ifBlank { "Không có quyền thao tác" }}",
                            fontSize = 12.sp,
                            color = RestColors.InkSecondary
                        )

                        if (capabilities.canManageStaff && member.staffRole.lowercase() != "owner" && member.isActive) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { editingStaff = member; showAddDialog = true },
                                    shape = RoundedCornerShape(8.dp)
                                ) { Text("Sửa quyền", fontSize = 12.sp) }
                                TextButton(onClick = {
                                    scope.launch {
                                        runCatching { FoodHubClient.delete("stores/mine/staff", member.id) }
                                            .onSuccess {
                                                Toast.makeText(context, "Đã gỡ nhân viên khỏi cửa hàng.", Toast.LENGTH_SHORT).show()
                                                reloadNonce++
                                            }
                                            .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = RestColors.Red, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Gỡ", color = RestColors.Red, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        val target = editingStaff
        var email by remember(target?.id) { mutableStateOf(target?.email ?: "") }
        var role by remember(target?.id) { mutableStateOf(target?.staffRole?.takeIf { it in setOf("manager", "staff") } ?: "staff") }
        var canOrders by remember(target?.id) { mutableStateOf(target?.canManageOrders ?: true) }
        var canMenu by remember(target?.id) { mutableStateOf(target?.canManageMenu ?: false) }
        var canFinance by remember(target?.id) { mutableStateOf(target?.canViewFinance ?: false) }
        var canStaff by remember(target?.id) { mutableStateOf(target?.canManageStaff ?: false) }
        var saving by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!saving) showAddDialog = false },
            title = { Text(if (target == null) "Thêm nhân viên" else "Phân quyền nhân viên", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it.trim() },
                        enabled = target == null,
                        label = { Text("Email tài khoản FoodHub *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = role == "staff",
                            onClick = { role = "staff" },
                            label = { Text("Nhân viên") }
                        )
                        FilterChip(
                            selected = role == "manager",
                            onClick = { role = "manager"; canOrders = true; canMenu = true; canFinance = true },
                            label = { Text("Quản lý") }
                        )
                    }
                    PermissionCheckRow("Xử lý đơn hàng", canOrders) { canOrders = it }
                    PermissionCheckRow("Chỉnh sửa thực đơn", canMenu) { canMenu = it }
                    PermissionCheckRow("Xem báo cáo tài chính", canFinance) { canFinance = it }
                    if (capabilities.isOwner) {
                        PermissionCheckRow("Quản lý nhân sự", canStaff) { canStaff = it }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving,
                    onClick = {
                        if (email.isBlank()) {
                            Toast.makeText(context, "Vui lòng nhập email nhân viên.", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        saving = true
                        scope.launch {
                            runCatching {
                                FoodHubClient.post<Any>(
                                    "stores/mine/staff",
                                    mapOf(
                                        "email" to email,
                                        "staffRole" to role,
                                        "canManageOrders" to canOrders,
                                        "canManageMenu" to canMenu,
                                        "canViewFinance" to canFinance,
                                        "canManageStaff" to (capabilities.isOwner && canStaff)
                                    )
                                )
                            }.onSuccess {
                                Toast.makeText(context, "Đã lưu phân quyền nhân viên.", Toast.LENGTH_SHORT).show()
                                showAddDialog = false
                                reloadNonce++
                            }.onFailure {
                                Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                            }
                            saving = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text(if (saving) "Đang lưu..." else "Lưu quyền") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }, enabled = !saving) { Text("Hủy") } }
        )
    }
}

@Composable
private fun PermissionCheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, fontSize = 13.sp, color = RestColors.Ink)
    }
}
