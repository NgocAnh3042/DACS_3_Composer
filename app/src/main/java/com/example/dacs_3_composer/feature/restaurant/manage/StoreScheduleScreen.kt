package com.example.dacs_3_composer.feature.restaurant.manage

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.StoreWeeklyHourDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.restaurant.common.RestCard
import com.example.dacs_3_composer.feature.restaurant.common.RestColors
import kotlinx.coroutines.launch

private fun weekdayVietnameseName(weekday: Int): String = when (weekday) {
    0 -> "Chủ nhật"
    1 -> "Thứ 2"
    2 -> "Thứ 3"
    3 -> "Thứ 4"
    4 -> "Thứ 5"
    5 -> "Thứ 6"
    6 -> "Thứ 7"
    else -> "Ngày $weekday"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScheduleScreen(
    initialPrepMinutes: Int = 20,
    onBackClick: () -> Unit,
    onSaved: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hours by remember { mutableStateOf<List<StoreWeeklyHourDto>>(emptyList()) }
    var avgPrepInput by remember { mutableStateOf(initialPrepMinutes.toString()) }
    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        isLoading = true
        runCatching { FoodHubClient.list<StoreWeeklyHourDto>("stores/mine/hours") }
            .onSuccess { list ->
                // Sắp xếp T2 -> T7 -> CN cho dễ đọc ở Việt Nam
                hours = list.sortedBy { if (it.weekday == 0) 7 else it.weekday }
                errorMsg = null
            }
            .onFailure { errorMsg = FoodHubClient.extractReadableError(it, "Không tải được lịch hoạt động.") }
        isLoading = false
    }

    Scaffold(
        containerColor = RestColors.Bg,
        topBar = {
            TopAppBar(
                title = { Text("Giờ mở cửa & Ngày nghỉ", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = RestColors.Ink) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = RestColors.Ink)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RestColors.Surface)
            )
        },
        bottomBar = {
            Surface(color = RestColors.Surface, shadowElevation = 6.dp) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        enabled = !isSaving && hours.isNotEmpty(),
                        onClick = {
                            val prep = avgPrepInput.toIntOrNull()?.coerceIn(5, 180) ?: 20
                            isSaving = true
                            scope.launch {
                                runCatching {
                                    FoodHubClient.putObject(
                                        "stores/mine",
                                        "hours",
                                        mapOf(
                                            "avgPrepMinutes" to prep,
                                            "weeklyHours" to hours.map { h ->
                                                mapOf(
                                                    "weekday" to h.weekday,
                                                    "isClosed" to h.isClosed,
                                                    "openTime" to h.openTime.trim(),
                                                    "closeTime" to h.closeTime.trim(),
                                                    "breakStart" to h.breakStart?.trim()?.takeIf { it.isNotBlank() },
                                                    "breakEnd" to h.breakEnd?.trim()?.takeIf { it.isNotBlank() }
                                                )
                                            }
                                        )
                                    )
                                }.onSuccess {
                                    FoodHubClient.invalidateCache("stores")
                                    Toast.makeText(context, "Đã lưu lịch hoạt động của quán.", Toast.LENGTH_SHORT).show()
                                    onSaved()
                                }.onFailure {
                                    Toast.makeText(context, FoodHubClient.extractReadableError(it), Toast.LENGTH_LONG).show()
                                }
                                isSaving = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RestColors.Blue)
                    ) {
                        Text(if (isSaving) "Đang lưu..." else "Lưu lịch mở cửa", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { padding ->
        if (isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RestColors.Blue)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!errorMsg.isNullOrBlank()) {
                    item { Text(errorMsg!!, color = RestColors.Red, fontSize = 13.sp) }
                }

                item {
                    RestCard {
                        Text("Thời gian chuẩn bị mặc định (phút)", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                        Text("Dùng để ước tính giờ hẹn giao và gợi ý nhanh khi nhận đơn.", fontSize = 12.sp, color = RestColors.Muted)
                        OutlinedTextField(
                            value = avgPrepInput,
                            onValueChange = { avgPrepInput = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("Số phút (5–180)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                itemsIndexed(hours, key = { _, h -> h.weekday }) { idx, day ->
                    RestCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(weekdayVietnameseName(day.weekday), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RestColors.Ink)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(if (day.isClosed) "Nghỉ bán" else "Mở bán", fontSize = 12.sp, color = if (day.isClosed) RestColors.Red else RestColors.Green, fontWeight = FontWeight.SemiBold)
                                Switch(
                                    checked = !day.isClosed,
                                    onCheckedChange = { open ->
                                        hours = hours.toMutableList().also { it[idx] = day.copy(isClosed = !open) }
                                    }
                                )
                            }
                        }

                        if (!day.isClosed) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = day.openTime,
                                    onValueChange = { v -> hours = hours.toMutableList().also { it[idx] = day.copy(openTime = v.take(5)) } },
                                    label = { Text("Mở (HH:mm)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = day.closeTime,
                                    onValueChange = { v -> hours = hours.toMutableList().also { it[idx] = day.copy(closeTime = v.take(5)) } },
                                    label = { Text("Đóng (HH:mm)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = day.breakStart.orEmpty(),
                                    onValueChange = { v -> hours = hours.toMutableList().also { it[idx] = day.copy(breakStart = v.take(5).ifBlank { null }) } },
                                    label = { Text("Nghỉ từ (tùy chọn)") },
                                    placeholder = { Text("13:30") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = day.breakEnd.orEmpty(),
                                    onValueChange = { v -> hours = hours.toMutableList().also { it[idx] = day.copy(breakEnd = v.take(5).ifBlank { null }) } },
                                    label = { Text("Nghỉ đến") },
                                    placeholder = { Text("15:00") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
