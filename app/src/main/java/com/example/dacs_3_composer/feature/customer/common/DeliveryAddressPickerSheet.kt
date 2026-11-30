package com.example.dacs_3_composer.feature.customer.common

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.UserAddress
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.customer.profile.AddressFormDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeliveryAddressPickerSheet(
    sessionState: CustomerSessionUiState,
    onDismiss: () -> Unit,
    onSelectSavedAddress: (UserAddress) -> Unit,
    onUseCurrentGps: (Double, Double) -> Unit,
    onSaveNewAddress: (UserAddress, Boolean) -> Unit,
    onManageAddressesClick: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAddDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Chọn nơi nhận hàng",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = CustomerColors.Ink
                    )
                    Text(
                        text = "Áp dụng cho quán gợi ý, tìm kiếm và giỏ hàng phiên này",
                        style = MaterialTheme.typography.bodySmall,
                        color = CustomerColors.MutedText
                    )
                }
                TextButton(onClick = {
                    onDismiss()
                    onManageAddressesClick()
                }) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Quản lý")
                }
            }

            // GPS option — strictly user-initiated, never silently overrides chosen address
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val gps = sessionState.deviceGps
                        if (gps != null) {
                            onUseCurrentGps(gps.first, gps.second)
                            onDismiss()
                        } else {
                            Toast.makeText(
                                context,
                                "Chưa có tọa độ GPS hiện tại. Hãy bật vị trí hoặc chọn địa chỉ đã lưu.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                shape = RoundedCornerShape(12.dp),
                color = if (sessionState.sessionAddress?.source == DeliveryAddressSource.GPS_ONCE)
                    CustomerColors.PrimarySoft else CustomerColors.Background,
                border = BorderStroke(
                    1.dp,
                    if (sessionState.sessionAddress?.source == DeliveryAddressSource.GPS_ONCE)
                        CustomerColors.Primary else CustomerColors.Border
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = null,
                        tint = CustomerColors.Primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Dùng vị trí GPS hiện tại (chỉ phiên này)",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = CustomerColors.Ink
                        )
                        Text(
                            text = if (sessionState.deviceGps != null)
                                "Không làm thay đổi địa chỉ mặc định của tài khoản"
                            else
                                "Chưa nhận được tín hiệu GPS từ thiết bị",
                            fontSize = 12.sp,
                            color = CustomerColors.MutedText
                        )
                    }
                    if (sessionState.sessionAddress?.source == DeliveryAddressSource.GPS_ONCE) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(20.dp))
                    }
                }
            }

            HorizontalDivider(color = CustomerColors.Divider)

            if (sessionState.savedAddresses.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Bạn chưa có địa chỉ đã lưu. Thêm địa chỉ để tính phí giao chính xác.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CustomerColors.MutedText
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(sessionState.savedAddresses, key = { it.id.ifBlank { it.address } }) { addr ->
                        val isSelected = sessionState.sessionAddress?.id == addr.id &&
                            sessionState.sessionAddress.source != DeliveryAddressSource.GPS_ONCE
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectSavedAddress(addr)
                                    onDismiss()
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) CustomerColors.PrimarySoft else Color.White,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) CustomerColors.Primary else CustomerColors.Border
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LocationOn,
                                    contentDescription = null,
                                    tint = if (isSelected) CustomerColors.Primary else CustomerColors.SecondaryText,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = addr.name.ifBlank { "Địa chỉ đã lưu" },
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = CustomerColors.Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (addr.isDefault) {
                                            CustomerStatusBadge(
                                                label = "Mặc định",
                                                textColor = CustomerColors.Primary,
                                                bgColor = CustomerColors.PrimarySoft
                                            )
                                        }
                                    }
                                    if (addr.phone.isNotBlank()) {
                                        Text(addr.phone, fontSize = 12.sp, color = CustomerColors.SecondaryText)
                                    }
                                    Text(
                                        text = addr.address.ifBlank { addr.addressDetail },
                                        fontSize = 13.sp,
                                        color = CustomerColors.SecondaryText,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Đang chọn",
                                        tint = CustomerColors.Primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { showAddDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CustomerColors.Primary)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = CustomerColors.Primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Thêm địa chỉ mới / Ghim bản đồ", color = CustomerColors.Primary, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showAddDialog) {
        AddressFormDialog(
            addressToEdit = null,
            onDismiss = { showAddDialog = false },
            onSave = { created ->
                scope.launch {
                    runCatching {
                        val isFirst = sessionState.savedAddresses.isEmpty()
                        val payload = created.copy(isDefault = created.isDefault || isFirst)
                        FoodHubClient.create("addresses", payload)
                        payload
                    }.onSuccess { saved ->
                        onSaveNewAddress(saved, saved.isDefault)
                        showAddDialog = false
                        onDismiss()
                    }.onFailure { err ->
                        Toast.makeText(context, FoodHubClient.extractReadableError(err), Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}
