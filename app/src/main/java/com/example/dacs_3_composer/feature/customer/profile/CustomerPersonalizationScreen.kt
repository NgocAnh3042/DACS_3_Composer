package com.example.dacs_3_composer.feature.customer.profile

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.AiPersonalizationPrefsDto
import com.example.dacs_3_composer.core.model.RecommendationPrefsDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.RecommendationRefreshBus
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import kotlinx.coroutines.launch

/**
 * P2: Sở thích ăn uống & Quyền riêng tư
 * Reuses `GET/PUT/DELETE /ai/preferences`, `GET/PATCH /recommendations/preferences`, and `DELETE /search/history`.
 * Never infers allergies or guarantees allergen safety.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CustomerPersonalizationScreen(
    onBackClick: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }

    var searchPersonalizationEnabled by remember { mutableStateOf(true) }
    var aiPersonalizationEnabled by remember { mutableStateOf(true) }
    var selectedDietaryTags by remember { mutableStateOf<Set<String>>(emptySet()) }
    var spicyLevel by remember { mutableStateOf("medium") }
    var dislikedText by remember { mutableStateOf("") }
    var budgetText by remember { mutableStateOf("") }

    val availableDietaryTags = listOf("Ít dầu mỡ", "Ăn chay", "Ít đường", "Giàu đạm", "Thanh đạm")
    val spicyOptions = listOf(
        "none" to "Không cay",
        "mild" to "Cay nhẹ",
        "medium" to "Cay vừa",
        "hot" to "Cay nhiều"
    )

    fun loadAll() {
        isLoading = true
        scope.launch {
            runCatching { FoodHubClient.getSingle<RecommendationPrefsDto>("recommendations/preferences") }
                .onSuccess { searchPersonalizationEnabled = it.searchPersonalizationEnabled }
            runCatching { FoodHubClient.getSingle<AiPersonalizationPrefsDto>("ai/preferences") }
                .onSuccess { p ->
                    aiPersonalizationEnabled = p.personalizationEnabled
                    selectedDietaryTags = p.dietaryTags.toSet()
                    spicyLevel = p.spicyLevel ?: "medium"
                    dislikedText = p.dislikedIngredients.joinToString(", ")
                    budgetText = p.typicalBudgetVnd?.toString().orEmpty()
                }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { loadAll() }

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
                title = { Text("Sở thích & Quyền riêng tư", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CustomerColors.Ink) }
            )
        }
    ) { paddingValues ->
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CustomerColors.Primary)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(scroll)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Transparent allergy & privacy safety note
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = CustomerColors.PrimarySoft,
                    border = BorderStroke(1.dp, CustomerColors.Primary.copy(alpha = 0.25f))
                ) {
                    Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Bạn hoàn toàn kiểm soát dữ liệu gợi ý món ăn. FoodHub không tự suy đoán dị ứng và không cam kết an toàn dị ứng; vui lòng ghi chú trực tiếp cho quán nếu bạn bị dị ứng thực phẩm.",
                            fontSize = 12.sp,
                            color = CustomerColors.Ink,
                            lineHeight = 17.sp
                        )
                    }
                }

                // Toggles card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, CustomerColors.Border)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cá nhân hóa theo lịch sử tìm kiếm", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CustomerColors.Ink)
                                Text("Tắt để không lưu từ khóa tìm kiếm mới và không cá nhân hóa trang chủ", fontSize = 12.sp, color = CustomerColors.MutedText)
                            }
                            Switch(checked = searchPersonalizationEnabled, onCheckedChange = { searchPersonalizationEnabled = it })
                        }
                        HorizontalDivider(color = CustomerColors.Divider)
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Dùng sở thích ăn uống khi nhờ chọn món", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = CustomerColors.Ink)
                                Text("Cho phép trợ lý chọn món tham khảo khẩu vị bên dưới", fontSize = 12.sp, color = CustomerColors.MutedText)
                            }
                            Switch(checked = aiPersonalizationEnabled, onCheckedChange = { aiPersonalizationEnabled = it })
                        }
                    }
                }

                // Editable taste preferences card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, CustomerColors.Border)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Khẩu vị ưu tiên (không bắt buộc)", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CustomerColors.Ink)

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            availableDietaryTags.forEach { tag ->
                                val selected = tag in selectedDietaryTags
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        selectedDietaryTags = if (selected) selectedDietaryTags - tag else selectedDietaryTags + tag
                                    },
                                    label = { Text(tag, fontSize = 12.sp) }
                                )
                            }
                        }

                        Text("Mức độ cay ưa thích", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = CustomerColors.SecondaryText)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            spicyOptions.forEach { (key, label) ->
                                FilterChip(
                                    selected = spicyLevel == key,
                                    onClick = { spicyLevel = key },
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = dislikedText,
                            onValueChange = { dislikedText = it.take(180) },
                            label = { Text("Nguyên liệu không thích (ngăn cách bằng dấu phẩy)") },
                            placeholder = { Text("VD: hành lá, rau mùi, đậu phộng") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        )

                        OutlinedTextField(
                            value = budgetText,
                            onValueChange = { budgetText = it.filter(Char::isDigit).take(7) },
                            label = { Text("Ngân sách bữa ăn thường chọn (VNĐ)") },
                            placeholder = { Text("VD: 60000") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        )

                        Button(
                            enabled = !isSaving,
                            onClick = {
                                isSaving = true
                                scope.launch {
                                    runCatching {
                                        FoodHubClient.update(
                                            "recommendations",
                                            "preferences",
                                            mapOf("searchPersonalizationEnabled" to searchPersonalizationEnabled)
                                        )
                                        val dislikedList = dislikedText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                        val payload = mutableMapOf<String, Any?>(
                                            "personalizationEnabled" to aiPersonalizationEnabled,
                                            "dietaryTags" to selectedDietaryTags.toList(),
                                            "spicyLevel" to spicyLevel,
                                            "dislikedIngredients" to dislikedList,
                                            "typicalBudgetVnd" to budgetText.toLongOrNull()
                                        )
                                        FoodHubClient.putObject("ai", "preferences", payload)
                                        RecommendationRefreshBus.markDirty()
                                    }.onSuccess {
                                        Toast.makeText(context, "Đã lưu tùy chọn sở thích & quyền riêng tư.", Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        Toast.makeText(context, FoodHubClient.extractReadableError(err), Toast.LENGTH_LONG).show()
                                    }
                                    isSaving = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(if (isSaving) "Đang lưu..." else "Lưu thay đổi", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Data deletion controls
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, CustomerColors.Border)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Xóa dữ liệu đã lưu", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CustomerColors.Ink)
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching { FoodHubClient.api.delete("search", "history") }
                                        .onSuccess {
                                            RecommendationRefreshBus.markDirty()
                                            Toast.makeText(context, "Đã xóa toàn bộ lịch sử tìm kiếm.", Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CustomerColors.Danger)
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = CustomerColors.Danger, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Xóa toàn bộ lịch sử tìm kiếm", color = CustomerColors.Danger)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching { FoodHubClient.api.delete("ai", "preferences") }
                                        .onSuccess {
                                            selectedDietaryTags = emptySet()
                                            spicyLevel = "medium"
                                            dislikedText = ""
                                            budgetText = ""
                                            Toast.makeText(context, "Đã xóa sở thích ăn uống đã lưu.", Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_SHORT).show() }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CustomerColors.Danger)
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = CustomerColors.Danger, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Xóa toàn bộ sở thích ăn uống", color = CustomerColors.Danger)
                        }
                    }
                }
            }
        }
    }
}
