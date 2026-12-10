package com.example.dacs_3_composer.feature.restaurant.menu

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.DishOption
import com.example.dacs_3_composer.core.model.DishOptionGroup
import com.example.dacs_3_composer.feature.restaurant.common.*
import java.util.UUID

private enum class MenuStatusFilter(val label: String) {
    ALL("Tất cả"),
    AVAILABLE("Đang bán"),
    OUT_OF_STOCK("Hết món"),
    HIDDEN("Đã ẩn")
}

private val DEFAULT_DISH_CATEGORIES = listOf(
    "Món chính", "Khai vị", "Ăn vặt", "Nước giải khát",
    "Tráng miệng", "Trà sữa", "Cà phê", "Đồ uống", "Món phụ", "Combo"
)

@Composable
fun RestaurantMenuScreen(
    canManageMenu: Boolean = true,
    modifier: Modifier = Modifier,
    viewModel: RestaurantViewModel = viewModel()
) {
    val dishes by viewModel.dishes.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isSaving by viewModel.isSaving.collectAsState()
    val error by viewModel.error.collectAsState()
    val notice by viewModel.notice.collectAsState()
    val context = LocalContext.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var statusFilterName by rememberSaveable { mutableStateOf(MenuStatusFilter.ALL.name) }
    var selectedCategory by rememberSaveable { mutableStateOf("Tất cả") }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var showEditor by remember { mutableStateOf(false) }
    var editingDish by remember { mutableStateOf<Dish?>(null) }
    var deletingDish by remember { mutableStateOf<Dish?>(null) }
    var showBulkCategoryDialog by remember { mutableStateOf(false) }

    val statusFilter = remember(statusFilterName) { MenuStatusFilter.valueOf(statusFilterName) }

    LaunchedEffect(error) {
        error?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            viewModel.clearError()
        }
    }
    LaunchedEffect(notice) {
        notice?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearNotice()
        }
    }

    val storeCategories = remember(dishes) {
        dishes.map { it.category.trim() }
            .filter { it.isNotBlank() && !it.equals("Tất cả", ignoreCase = true) }
            .distinctBy { it.lowercase() }
    }
    val categoryTabs = remember(storeCategories) { listOf("Tất cả") + storeCategories }

    val filteredDishes = remember(dishes, searchQuery, statusFilter, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        dishes.filter { dish ->
            val isPaused = !dish.pausedUntil.isNullOrBlank()
            val matchesStatus = when (statusFilter) {
                MenuStatusFilter.ALL -> true
                MenuStatusFilter.AVAILABLE -> dish.available && !dish.isHidden && !isPaused
                MenuStatusFilter.OUT_OF_STOCK -> (!dish.available || isPaused) && !dish.isHidden
                MenuStatusFilter.HIDDEN -> dish.isHidden
            }
            val matchesCat = selectedCategory == "Tất cả" || dish.category.trim().equals(selectedCategory, ignoreCase = true)
            val matchesQ = q.isBlank() || dish.name.lowercase().contains(q) || dish.category.lowercase().contains(q)
            matchesStatus && matchesCat && matchesQ
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RestColors.Bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header FoodHub Blue thống nhất
            RestTopHeader {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Thực đơn", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            text = "${dishes.count { it.available && !it.isHidden && it.pausedUntil.isNullOrBlank() }} đang bán · ${dishes.size} tổng món",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.86f)
                        )
                    }
                    if (canManageMenu) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                onClick = {
                                    multiSelectMode = !multiSelectMode
                                    if (!multiSelectMode) selectedIds = emptySet()
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.30f)),
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (multiSelectMode) "Xong" else "Chọn nhiều",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                            Button(
                                onClick = { editingDish = null; showEditor = true },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.White,
                                    contentColor = RestColors.Blue
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.heightIn(min = 44.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Thêm món", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Thanh tìm kiếm + lọc trạng thái & danh mục
            Surface(color = RestColors.Surface, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it.take(50) },
                        placeholder = { Text("Tìm tên món hoặc danh mục...", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RestColors.Muted, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotBlank()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Xóa tìm", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedBorderColor = RestColors.Border,
                            focusedBorderColor = RestColors.Blue,
                            unfocusedContainerColor = RestColors.Bg,
                            focusedContainerColor = RestColors.Surface
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Lọc trạng thái Đang bán / Hết món / Đã ẩn
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(MenuStatusFilter.entries, key = { it.name }) { f ->
                            val selected = statusFilter == f
                            FilterChip(
                                selected = selected,
                                onClick = { statusFilterName = f.name },
                                label = { Text(f.label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = RestColors.Surface,
                                    labelColor = RestColors.InkSecondary,
                                    selectedContainerColor = RestColors.Blue,
                                    selectedLabelColor = Color.White
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = RestColors.Border,
                                    selectedBorderColor = RestColors.Blue
                                )
                            )
                        }
                    }

                    // Lọc danh mục
                    if (categoryTabs.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(categoryTabs, key = { it.lowercase() }) { cat ->
                                val picked = selectedCategory.equals(cat, ignoreCase = true)
                                FilterChip(
                                    selected = picked,
                                    onClick = { selectedCategory = cat },
                                    label = { Text(cat, fontSize = 12.sp, fontWeight = if (picked) FontWeight.Bold else FontWeight.Medium) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = RestColors.Bg,
                                        labelColor = RestColors.InkSecondary,
                                        selectedContainerColor = RestColors.BlueSoft,
                                        selectedLabelColor = RestColors.Blue
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = picked,
                                        borderColor = RestColors.Border,
                                        selectedBorderColor = RestColors.Blue.copy(alpha = 0.45f)
                                    )
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = RestColors.Divider)

            if (!canManageMenu) {
                Surface(color = RestColors.AmberSoft, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Chế độ chỉ xem: Tài khoản của bạn chưa được cấp quyền chỉnh sửa thực đơn.",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = RestColors.Amber,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            if (isLoading && dishes.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = RestColors.Blue)
                }
            } else if (filteredDishes.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopCenter) {
                    RestEmptyStateCard(
                        icon = Icons.Default.RestaurantMenu,
                        title = if (dishes.isEmpty()) "Thực đơn chưa có món nào" else "Không có món khớp bộ lọc",
                        subtitle = if (dishes.isEmpty()) {
                            "Thêm món ăn kèm ảnh, giá và tùy chọn Size/Topping để khách bắt đầu đặt."
                        } else {
                            "Thử đổi trạng thái hoặc danh mục để xem các món khác trong thực đơn."
                        },
                        actionLabel = if (dishes.isEmpty() && canManageMenu) "Thêm món đầu tiên" else if (dishes.isNotEmpty()) "Hiện tất cả món" else null,
                        onActionClick = if (dishes.isEmpty() && canManageMenu) {
                            { editingDish = null; showEditor = true }
                        } else if (dishes.isNotEmpty()) {
                            { searchQuery = ""; statusFilterName = MenuStatusFilter.ALL.name; selectedCategory = "Tất cả" }
                        } else null
                    )
                }
            } else {
                // Virtualized LazyColumn items (1 card per dish) — smooth 60fps scrolling on large menus
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = if (multiSelectMode && selectedIds.isNotEmpty()) 96.dp else 24.dp
                    )
                ) {
                    itemsIndexed(filteredDishes, key = { idx, d -> "dish-${d.id}-$idx" }) { _, dish ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = RestColors.Surface,
                            border = BorderStroke(
                                width = if (dish.id in selectedIds) 1.5.dp else 1.dp,
                                color = if (dish.id in selectedIds) RestColors.Blue else RestColors.Border
                            )
                        ) {
                            CompactMenuDishRow(
                                dish = dish,
                                canManageMenu = canManageMenu,
                                multiSelectMode = multiSelectMode,
                                isSelected = dish.id in selectedIds,
                                onSelectToggle = {
                                    selectedIds = if (dish.id in selectedIds) selectedIds - dish.id else selectedIds + dish.id
                                },
                                onRowClick = {
                                    if (multiSelectMode) {
                                        selectedIds = if (dish.id in selectedIds) selectedIds - dish.id else selectedIds + dish.id
                                    } else if (canManageMenu) {
                                        editingDish = dish
                                        showEditor = true
                                    }
                                },
                                onQuickToggle = { viewModel.toggleDishAvailability(dish) },
                                onEdit = { editingDish = dish; showEditor = true },
                                onPause30m = { viewModel.pauseDish(dish, "30m") },
                                onOutToday = { viewModel.pauseDish(dish, "end_of_day") },
                                onDuplicate = { viewModel.duplicateDish(dish) },
                                onToggleHide = { viewModel.setDishHidden(dish, !dish.isHidden) },
                                onMoveTop = { viewModel.moveDishToTop(dish) },
                                onDelete = { deletingDish = dish }
                            )
                        }
                    }
                }
            }
        }

        // Thanh thao tác hàng loạt khi chọn nhiều món
        if (multiSelectMode && selectedIds.isNotEmpty() && canManageMenu) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                shape = RoundedCornerShape(14.dp),
                color = RestColors.Ink,
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${selectedIds.size} món", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            viewModel.bulkUpdateDishes(selectedIds.toList(), available = true, isHidden = false, pausePreset = "clear") {
                                multiSelectMode = false; selectedIds = emptySet()
                            }
                        }) { Text("Bật bán", color = Color(0xFF86EFAC), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        TextButton(onClick = {
                            viewModel.bulkUpdateDishes(selectedIds.toList(), pausePreset = "end_of_day") {
                                multiSelectMode = false; selectedIds = emptySet()
                            }
                        }) { Text("Hết hôm nay", color = Color(0xFFFCD34D), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        TextButton(onClick = { showBulkCategoryDialog = true }) {
                            Text("Danh mục", color = Color(0xFF93C5FD), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    // Form thêm / sửa món thống nhất (gồm cả Size/Topping, validation cạnh trường, cảnh báo đổi giá & chưa lưu)
    if (showEditor) {
        UnifiedDishEditorDialog(
            dish = editingDish,
            existingCategories = storeCategories,
            isSaving = isSaving,
            onDismiss = { showEditor = false },
            onSave = { name, price, cat, desc, uri, groups, idemKey ->
                viewModel.saveDishWithOptions(
                    existingDish = editingDish,
                    name = name,
                    price = price,
                    category = cat,
                    description = desc,
                    imageUri = uri,
                    optionGroups = groups,
                    idempotencyKey = idemKey,
                    onSuccess = { showEditor = false }
                )
            }
        )
    }

    // Xác nhận xóa ưu tiên Ẩn mềm
    deletingDish?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingDish = null },
            title = { Text("Ẩn hoặc xóa \"${target.name}\"?", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Text(
                    "Khuyến nghị dùng \"Ẩn khỏi thực đơn\" để giữ nguyên thông tin và mở lại bất cứ lúc nào. Xóa vĩnh viễn sẽ gỡ món khỏi danh sách bán.",
                    fontSize = 13.sp,
                    color = RestColors.InkSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setDishHidden(target, true)
                        deletingDish = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text("Ẩn món") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        viewModel.deleteDish(target.id)
                        deletingDish = null
                    }) { Text("Xóa hẳn", color = RestColors.Red, fontWeight = FontWeight.Bold) }
                    TextButton(onClick = { deletingDish = null }) { Text("Hủy") }
                }
            }
        )
    }

    if (showBulkCategoryDialog) {
        var newCat by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBulkCategoryDialog = false },
            title = { Text("Đổi danh mục cho ${selectedIds.size} món", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newCat,
                    onValueChange = { newCat = it.take(80) },
                    label = { Text("Tên danh mục mới") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newCat.trim().isNotBlank()) {
                            viewModel.bulkUpdateDishes(selectedIds.toList(), category = newCat.trim()) {
                                multiSelectMode = false; selectedIds = emptySet()
                                showBulkCategoryDialog = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                ) { Text("Áp dụng") }
            },
            dismissButton = {
                TextButton(onClick = { showBulkCategoryDialog = false }) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun CompactMenuDishRow(
    dish: Dish,
    canManageMenu: Boolean,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onSelectToggle: () -> Unit,
    onRowClick: () -> Unit,
    onQuickToggle: () -> Unit,
    onEdit: () -> Unit,
    onPause30m: () -> Unit,
    onOutToday: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleHide: () -> Unit,
    onMoveTop: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isPaused = !dish.pausedUntil.isNullOrBlank()
    val (statusLabel, statusBg, statusFg) = when {
        dish.isHidden -> Triple("Đã ẩn", RestColors.SurfaceSubtle, RestColors.Muted)
        isPaused -> Triple("Tạm ngừng đến ${formatTimeShortVn(dish.pausedUntil)}", RestColors.AmberSoft, RestColors.Amber)
        !dish.available -> Triple("Hết món", RestColors.RedSoft, RestColors.Red)
        else -> Triple("Đang bán", RestColors.GreenSoft, RestColors.Green)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRowClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (multiSelectMode) {
            Checkbox(checked = isSelected, onCheckedChange = { onSelectToggle() })
        }

        if (dish.imageUrl.isNotBlank()) {
            AsyncImage(
                model = dish.imageUrl,
                contentDescription = dish.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(54.dp).clip(RoundedCornerShape(10.dp))
            )
        } else {
            Box(
                modifier = Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(RestColors.SurfaceSubtle),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Fastfood, contentDescription = null, tint = RestColors.Muted, modifier = Modifier.size(22.dp))
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = dish.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = RestColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = formatVnd(dish.price),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = RestColors.Blue
                )
                Surface(color = statusBg, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = statusLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        maxLines = 1
                    )
                }
            }
            if (dish.optionGroups.isNotEmpty()) {
                Text(
                    text = "${dish.category.ifBlank { "Món chính" }} · ${dish.optionGroups.size} nhóm tùy chọn",
                    fontSize = 11.sp,
                    color = RestColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = dish.category.ifBlank { "Món chính" },
                    fontSize = 11.sp,
                    color = RestColors.Muted,
                    maxLines = 1
                )
            }
        }

        if (canManageMenu && !multiSelectMode) {
            Switch(
                checked = dish.available && !dish.isHidden && !isPaused,
                onCheckedChange = { onQuickToggle() }
            )
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Thao tác món", tint = RestColors.InkSecondary)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Sửa món & Size/Topping") },
                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                        onClick = { menuExpanded = false; onEdit() }
                    )
                    DropdownMenuItem(
                        text = { Text("Tạm ngừng 30 phút") },
                        leadingIcon = { Icon(Icons.Default.Timer, null) },
                        onClick = { menuExpanded = false; onPause30m() }
                    )
                    DropdownMenuItem(
                        text = { Text("Hết hôm nay") },
                        leadingIcon = { Icon(Icons.Default.EventBusy, null) },
                        onClick = { menuExpanded = false; onOutToday() }
                    )
                    DropdownMenuItem(
                        text = { Text("Nhân bản món") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                        onClick = { menuExpanded = false; onDuplicate() }
                    )
                    DropdownMenuItem(
                        text = { Text("Đưa lên đầu danh sách") },
                        leadingIcon = { Icon(Icons.Default.VerticalAlignTop, null) },
                        onClick = { menuExpanded = false; onMoveTop() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (dish.isHidden) "Hiện lại món" else "Ẩn khỏi thực đơn") },
                        leadingIcon = { Icon(if (dish.isHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff, null) },
                        onClick = { menuExpanded = false; onToggleHide() }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Xóa món", color = RestColors.Red) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = RestColors.Red) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }
    }
}

@Composable
private fun UnifiedDishEditorDialog(
    dish: Dish?,
    existingCategories: List<String>,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, Double, String, String, Uri?, List<DishOptionGroup>, String) -> Unit
) {
    val initialPriceStr = remember(dish?.id) {
        dish?.price?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: ""
    }
    var name by remember(dish?.id) { mutableStateOf(dish?.name ?: "") }
    var priceStr by remember(dish?.id) { mutableStateOf(initialPriceStr) }
    var category by remember(dish?.id) { mutableStateOf(dish?.category?.takeIf { it.isNotBlank() } ?: "") }
    var description by remember(dish?.id) { mutableStateOf(dish?.description ?: "") }
    var imageUri by remember(dish?.id) { mutableStateOf<Uri?>(null) }
    var groups by remember(dish?.id) { mutableStateOf(dish?.optionGroups ?: emptyList()) }
    val idempotencyKey = remember(dish?.id) { "dish-${UUID.randomUUID()}" }

    var nameError by remember { mutableStateOf<String?>(null) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    var priceError by remember { mutableStateOf<String?>(null) }
    var optionError by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val hasUnsavedChanges = name != (dish?.name ?: "") ||
        priceStr != initialPriceStr ||
        category != (dish?.category?.takeIf { it.isNotBlank() } ?: "") ||
        description != (dish?.description ?: "") ||
        imageUri != null ||
        groups != (dish?.optionGroups ?: emptyList<DishOptionGroup>())

    val priceChanged = dish != null && priceStr != initialPriceStr

    val suggestedCategories = remember(existingCategories) {
        (existingCategories + DEFAULT_DISH_CATEGORIES)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) imageUri = uri
    }

    fun requestClose() {
        if (isSaving) return
        if (hasUnsavedChanges) showDiscardConfirm = true else onDismiss()
    }

    AlertDialog(
        onDismissRequest = { requestClose() },
        title = {
            Text(
                text = if (dish == null) "Thêm món mới" else "Chi tiết & Chỉnh sửa món",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Nhóm 1: Thông tin cơ bản
                Text("1. Thông tin cơ bản", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(150); nameError = null },
                    label = { Text("Tên món *") },
                    isError = nameError != null,
                    supportingText = nameError?.let { msg -> { Text(msg, color = RestColors.Red) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(500) },
                    label = { Text("Mô tả ngắn") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )

                // Nhóm 2: Hình ảnh
                Text("2. Hình ảnh món", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val previewModel: Any? = imageUri ?: dish?.imageUrl?.takeIf { it.isNotBlank() }
                    if (previewModel != null) {
                        AsyncImage(
                            model = previewModel,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp))
                        )
                    }
                    OutlinedButton(
                        onClick = { imagePicker.launch("image/*") },
                        enabled = !isSaving,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (imageUri != null) "Đã chọn ảnh mới" else "Chọn ảnh từ máy")
                    }
                }

                // Nhóm 3: Giá & Danh mục
                Text("3. Giá bán & Danh mục", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                OutlinedTextField(
                    value = priceStr,
                    onValueChange = { priceStr = it.filter { ch -> ch.isDigit() }.take(9); priceError = null },
                    label = { Text("Giá bán (VNĐ) *") },
                    isError = priceError != null,
                    supportingText = priceError?.let { msg -> { Text(msg, color = RestColors.Red) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (priceChanged) {
                    Surface(color = RestColors.AmberSoft, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Lưu ý: Thay đổi giá chỉ áp dụng cho báo giá và đơn hàng mới, không đổi giá các đơn đã đặt.",
                            fontSize = 11.sp,
                            color = RestColors.Amber,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it.take(100); categoryError = null },
                    label = { Text("Danh mục *") },
                    isError = categoryError != null,
                    supportingText = categoryError?.let { msg -> { Text(msg, color = RestColors.Red) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestedCategories, key = { it.lowercase() }) { suggestion ->
                        FilterChip(
                            selected = category.trim().equals(suggestion, ignoreCase = true),
                            onClick = { category = suggestion; categoryError = null },
                            label = { Text(suggestion, fontSize = 12.sp) }
                        )
                    }
                }

                // Nhóm 4: Tùy chọn Size / Topping
                Text("4. Tùy chọn (Size / Topping)", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = RestColors.Blue)
                if (optionError != null) {
                    Text(optionError!!, fontSize = 12.sp, color = RestColors.Red)
                }
                groups.forEachIndexed { gIdx, group ->
                    Surface(
                        color = RestColors.SurfaceSubtle,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, RestColors.Border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = group.name,
                                    onValueChange = { v ->
                                        groups = groups.toMutableList().also { it[gIdx] = group.copy(name = v) }
                                        optionError = null
                                    },
                                    label = { Text("Tên nhóm") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { groups = groups.filterIndexed { idx, _ -> idx != gIdx } }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Xóa nhóm", tint = RestColors.Red)
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Checkbox(
                                    checked = group.minSelect > 0,
                                    onCheckedChange = { req ->
                                        groups = groups.toMutableList().also {
                                            it[gIdx] = group.copy(minSelect = if (req) 1 else 0, maxSelect = group.maxSelect.coerceAtLeast(1), required = req)
                                        }
                                    }
                                )
                                Text("Bắt buộc", fontSize = 12.sp)
                                OutlinedTextField(
                                    value = group.maxSelect.toString(),
                                    onValueChange = { v ->
                                        val m = v.toIntOrNull()?.coerceIn(1, 20) ?: 1
                                        groups = groups.toMutableList().also {
                                            it[gIdx] = group.copy(maxSelect = m, minSelect = group.minSelect.coerceAtMost(m))
                                        }
                                    },
                                    label = { Text("Tối đa") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.width(96.dp)
                                )
                            }
                            group.options.forEachIndexed { oIdx, opt ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(
                                        value = opt.name,
                                        onValueChange = { v ->
                                            val newOpts = group.options.toMutableList().also { it[oIdx] = opt.copy(name = v) }
                                            groups = groups.toMutableList().also { it[gIdx] = group.copy(options = newOpts) }
                                            optionError = null
                                        },
                                        label = { Text("Tên lựa chọn") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = opt.extraPrice.toLong().toString(),
                                        onValueChange = { v ->
                                            val ep = v.filter { it.isDigit() }.toDoubleOrNull() ?: 0.0
                                            val newOpts = group.options.toMutableList().also { it[oIdx] = opt.copy(extraPrice = ep) }
                                            groups = groups.toMutableList().also { it[gIdx] = group.copy(options = newOpts) }
                                        },
                                        label = { Text("+đ") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.width(82.dp)
                                    )
                                    IconButton(
                                        onClick = {
                                            val newOpts = group.options.filterIndexed { i, _ -> i != oIdx }
                                            groups = groups.toMutableList().also { it[gIdx] = group.copy(options = newOpts) }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = null, tint = RestColors.Red, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            TextButton(onClick = {
                                val newOpt = DishOption(id = "tmp-${UUID.randomUUID()}", groupId = group.id, name = "", extraPrice = 0.0, available = true)
                                groups = groups.toMutableList().also { it[gIdx] = group.copy(options = group.options + newOpt) }
                            }) {
                                Text("+ Thêm lựa chọn", fontSize = 12.sp)
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        val gid = "tmp-${UUID.randomUUID()}"
                        groups = groups + DishOptionGroup(
                            id = gid,
                            name = if (groups.isEmpty()) "Chọn Size" else "Topping thêm",
                            minSelect = if (groups.isEmpty()) 1 else 0,
                            maxSelect = if (groups.isEmpty()) 1 else 3,
                            required = groups.isEmpty(),
                            options = listOf(DishOption(id = "tmp-${UUID.randomUUID()}", groupId = gid, name = "", extraPrice = 0.0, available = true))
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Thêm nhóm Size/Topping")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSaving,
                onClick = {
                    val cleanName = name.trim()
                    val cleanCat = category.trim().replace(Regex("\\s+"), " ")
                    val priceVal = priceStr.toDoubleOrNull()
                    var valid = true
                    if (cleanName.isBlank()) { nameError = "Vui lòng nhập tên món"; valid = false }
                    if (cleanCat.isBlank()) { categoryError = "Vui lòng chọn hoặc nhập danh mục"; valid = false }
                    if (priceVal == null || priceVal <= 0.0) { priceError = "Giá bán phải lớn hơn 0đ"; valid = false }
                    val badOpt = groups.any { g -> g.name.isBlank() || g.options.isEmpty() || g.options.any { it.name.isBlank() } }
                    if (badOpt) { optionError = "Mỗi nhóm tùy chọn cần tên nhóm và ít nhất 1 lựa chọn có tên."; valid = false }
                    if (valid && priceVal != null) {
                        onSave(cleanName, priceVal, cleanCat, description.trim(), imageUri, groups, idempotencyKey)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
            ) {
                if (isSaving) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Đang lưu...")
                } else {
                    Text("Lưu món")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { requestClose() }, enabled = !isSaving) { Text("Đóng") }
        }
    )

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("Bỏ thay đổi chưa lưu?", fontWeight = FontWeight.Bold) },
            text = { Text("Bạn đang có thay đổi chưa lưu cho món ăn này. Nếu thoát, dữ liệu vừa nhập sẽ mất.") },
            confirmButton = {
                Button(
                    onClick = { showDiscardConfirm = false; onDismiss() },
                    colors = ButtonDefaults.buttonColors(containerColor = RestColors.Red)
                ) { Text("Bỏ thay đổi") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) { Text("Tiếp tục sửa") }
            }
        )
    }
}
