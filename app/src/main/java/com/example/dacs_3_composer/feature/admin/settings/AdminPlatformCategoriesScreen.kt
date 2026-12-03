package com.example.dacs_3_composer.feature.admin.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.PlatformCategoryDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.remote.ImageUploadService
import com.example.dacs_3_composer.feature.admin.components.*
import kotlinx.coroutines.launch

@Composable
fun AdminPlatformCategoriesScreen(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var categories by remember { mutableStateOf<List<PlatformCategoryDto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var editingTarget by remember { mutableStateOf<PlatformCategoryDto?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deletingTarget by remember { mutableStateOf<PlatformCategoryDto?>(null) }

    fun loadCategories() {
        scope.launch {
            isLoading = true
            runCatching { FoodHubClient.list<PlatformCategoryDto>("platform-categories") }
                .onSuccess { categories = it }
                .onFailure {
                    Toast.makeText(context, FoodHubClient.extractReadableError(it, "Không tải được danh mục nền tảng."), Toast.LENGTH_LONG).show()
                }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { loadCategories() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AdminBackground)
    ) {
        AdminTopHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AdminHeaderIconButton(onClick = onBackClick) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Danh mục nền tảng", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "${categories.count { it.isActive }} đang bật · ${categories.size} tổng danh mục",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.86f)
                    )
                }
                Button(
                    onClick = { showCreateDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = AdminBlue),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Thêm mới", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (isLoading && categories.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AdminBlue)
            }
        } else if (categories.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopCenter) {
                AdminEmptyStateCard(
                    icon = Icons.Default.Category,
                    title = "Chưa có danh mục nền tảng",
                    subtitle = "Tạo danh mục chuẩn hóa (Cơm, Phở, Trà sữa, Bánh mì...) để đồng bộ phân loại món toàn sàn.",
                    actionLabel = "Tạo danh mục đầu tiên",
                    onActionClick = { showCreateDialog = true }
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(categories, key = { idx, c -> "pcat-${c.id}-$idx" }) { _, cat ->
                    AdminPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AdminBlueSoft)
                                    .border(1.dp, AdminBorder, RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (cat.iconUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = cat.iconUrl,
                                        contentDescription = cat.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Default.Category, contentDescription = null, tint = AdminBlue, modifier = Modifier.size(22.dp))
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        cat.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AdminInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Surface(
                                        color = if (cat.isActive) AdminGreenSoft else AdminAmberSoft,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = if (cat.isActive) "Hiển thị" else "Đang ẩn",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (cat.isActive) AdminGreen else AdminAmber,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    "/${cat.slug} · Thứ tự ${cat.sortOrder} · ${cat.dishCount} món gắn",
                                    fontSize = 12.sp,
                                    color = AdminMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = cat.isActive,
                                enabled = !isSaving,
                                onCheckedChange = { checked ->
                                    scope.launch {
                                        isSaving = true
                                        runCatching {
                                            FoodHubClient.update("platform-categories", cat.id, mapOf("isActive" to checked))
                                        }.onSuccess { loadCategories() }
                                            .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
                                        isSaving = false
                                    }
                                },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AdminBlue)
                            )
                        }

                        HorizontalDivider(color = AdminBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { editingTarget = cat }, enabled = !isSaving) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Chỉnh sửa", fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(
                                onClick = { deletingTarget = cat },
                                enabled = !isSaving,
                                colors = ButtonDefaults.textButtonColors(contentColor = AdminRed)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Xóa", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog || editingTarget != null) {
        val current = editingTarget
        PlatformCategoryFormDialog(
            initial = current,
            isSaving = isSaving,
            onDismiss = {
                if (!isSaving) {
                    showCreateDialog = false
                    editingTarget = null
                }
            },
            onSave = { name, sortOrder, iconUrl, isActive ->
                scope.launch {
                    isSaving = true
                    val payload = mapOf(
                        "name" to name,
                        "sortOrder" to sortOrder,
                        "iconUrl" to iconUrl,
                        "isActive" to isActive
                    )
                    val res = runCatching {
                        if (current == null) {
                            FoodHubClient.create("platform-categories", payload)
                        } else {
                            FoodHubClient.update("platform-categories", current.id, payload)
                        }
                    }
                    res.onSuccess {
                        showCreateDialog = false
                        editingTarget = null
                        loadCategories()
                        Toast.makeText(context, if (current == null) "Đã tạo danh mục mới" else "Đã cập nhật danh mục", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                    }
                    isSaving = false
                }
            }
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isSaving) deletingTarget = null },
            title = { Text("Xóa danh mục \"${target.name}\"?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Các món đang gắn danh mục này (${target.dishCount} món) sẽ được gỡ liên kết danh mục nền tảng nhưng vẫn giữ nguyên món bán.",
                    fontSize = 13.sp,
                    color = AdminSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            isSaving = true
                            runCatching { FoodHubClient.delete("platform-categories", target.id) }
                                .onSuccess {
                                    deletingTarget = null
                                    loadCategories()
                                    Toast.makeText(context, "Đã xóa danh mục", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show() }
                            isSaving = false
                        }
                    },
                    enabled = !isSaving,
                    colors = ButtonDefaults.buttonColors(containerColor = AdminRed)
                ) { Text("Xóa danh mục") }
            },
            dismissButton = {
                TextButton(onClick = { deletingTarget = null }, enabled = !isSaving) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun PlatformCategoryFormDialog(
    initial: PlatformCategoryDto?,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, sortOrder: Int, iconUrl: String, isActive: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var sortOrderText by remember(initial?.id) { mutableStateOf((initial?.sortOrder ?: 0).toString()) }
    var iconUrl by remember(initial?.id) { mutableStateOf(initial?.iconUrl.orEmpty()) }
    var isActive by remember(initial?.id) { mutableStateOf(initial?.isActive ?: true) }
    var uploadingIcon by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                uploadingIcon = true
                runCatching { ImageUploadService.uploadImage(context, uri) }
                    .onSuccess { iconUrl = it }
                    .onFailure { Toast.makeText(context, "Lỗi tải ảnh: ${it.message}", Toast.LENGTH_LONG).show() }
                uploadingIcon = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial == null) "Tạo danh mục nền tảng" else "Chỉnh sửa danh mục",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(100) },
                    label = { Text("Tên danh mục *") },
                    placeholder = { Text("VD: Cơm tấm, Phở & Bún, Trà sữa...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sortOrderText,
                    onValueChange = { sortOrderText = it.filter { ch -> ch.isDigit() || ch == '-' }.take(5) },
                    label = { Text("Thứ tự hiển thị (nhỏ xếp trước)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (iconUrl.isNotBlank()) {
                        AsyncImage(
                            model = iconUrl,
                            contentDescription = "Ảnh danh mục",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                        )
                    }
                    OutlinedButton(
                        onClick = { picker.launch("image/*") },
                        enabled = !uploadingIcon && !isSaving,
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, AdminBorder)
                    ) {
                        if (uploadingIcon) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Đang tải ảnh...", fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (iconUrl.isBlank()) "Chọn ảnh biểu tượng" else "Đổi ảnh biểu tượng", fontSize = 12.sp)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Hiển thị trên toàn sàn", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = AdminInk)
                    Switch(checked = isActive, onCheckedChange = { isActive = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.trim().isEmpty()) {
                        Toast.makeText(context, "Vui lòng nhập tên danh mục.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    onSave(name.trim(), sortOrderText.toIntOrNull() ?: 0, iconUrl.trim(), isActive)
                },
                enabled = !isSaving && !uploadingIcon,
                colors = ButtonDefaults.buttonColors(containerColor = AdminBlue)
            ) {
                Text(if (isSaving) "Đang lưu..." else "Lưu")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving && !uploadingIcon) { Text("Hủy") }
        }
    )
}
