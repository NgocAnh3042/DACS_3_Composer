package com.example.dacs_3_composer.feature.customer.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.ReorderPreviewDto
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel

/**
 * Applies validated available items from `ReorderPreviewDto` into `CartViewModel`
 * (always for review in Cart — never places an order automatically).
 */
fun applyReorderPreviewToCart(
    preview: ReorderPreviewDto,
    cartViewModel: CartViewModel,
    replaceExistingCart: Boolean
): Int {
    val validItems = preview.items.filter { it.available && it.dishId.isNotBlank() }
    if (validItems.isEmpty()) return 0
    if (replaceExistingCart) {
        cartViewModel.clearCart()
    }
    var addedCount = 0
    validItems.forEachIndexed { idx, item ->
        val dishItem = DishItem(
            id = item.dishId,
            name = item.name,
            price = item.liveBasePrice,
            description = "",
            imageUrl = item.imageUrl,
            category = item.category,
            isAvailable = true,
            restaurantId = preview.restaurantId,
            restaurantName = preview.restaurantName
        )
        val ok = cartViewModel.addToCart(
            dish = dishItem,
            quantity = item.quantity,
            selectedOptions = item.selectedOptions,
            note = item.note,
            forceReplaceRestaurant = replaceExistingCart && idx == 0
        )
        if (ok) addedCount += item.quantity
    }
    return addedCount
}

@Composable
fun ReorderPreviewDialog(
    preview: ReorderPreviewDto,
    hasOtherRestaurantInCart: Boolean,
    existingCartRestaurantName: String,
    onDismiss: () -> Unit,
    onConfirmAddToCart: (replaceCart: Boolean) -> Unit,
    onOpenStore: (String) -> Unit
) {
    val validItems = preview.items.filter { it.available }
    val scroll = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Đặt lại từ ${preview.restaurantName}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = CustomerColors.Ink
                )
                Text(
                    text = "Trạng thái quán: ${preview.operationalStatusLabel}",
                    fontSize = 13.sp,
                    color = if (preview.restaurantOpen) CustomerColors.Success else CustomerColors.Warning,
                    fontWeight = FontWeight.Medium
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!preview.restaurantOpen) {
                    Surface(color = CustomerColors.WarningBg, shape = RoundedCornerShape(10.dp)) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = CustomerColors.Warning)
                            Text(
                                text = "Quán hiện ${preview.operationalStatusLabel.lowercase()}. Bạn vẫn có thể thêm vào giỏ để đặt hẹn giờ hoặc kiểm tra thực đơn.",
                                fontSize = 12.sp,
                                color = CustomerColors.Warning
                            )
                        }
                    }
                }

                if (hasOtherRestaurantInCart) {
                    Surface(color = CustomerColors.PrimarySoft, shape = RoundedCornerShape(10.dp)) {
                        Text(
                            text = "Giỏ hàng hiện đang có món của \"${existingCartRestaurantName.ifBlank { "quán khác" }}\". Nếu tiếp tục, giỏ hàng cũ sẽ được thay bằng các món bên dưới.",
                            fontSize = 12.sp,
                            color = CustomerColors.Primary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (preview.priceChanges.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Cập nhật giá & tùy chọn:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = CustomerColors.Ink)
                        preview.priceChanges.forEach { notice ->
                            Text("• $notice", fontSize = 12.sp, color = CustomerColors.Warning)
                        }
                    }
                }

                if (preview.unavailableItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Món chưa thể thêm tự động:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = CustomerColors.Danger)
                        preview.unavailableItems.forEach { notice ->
                            Text("• $notice", fontSize = 12.sp, color = CustomerColors.Danger)
                        }
                    }
                }

                HorizontalDivider(color = CustomerColors.Divider)

                if (validItems.isEmpty()) {
                    Text(
                        text = "Không có món nào sẵn sàng thêm trực tiếp từ đơn cũ này. Bạn có thể mở trang quán để chọn lại.",
                        fontSize = 13.sp,
                        color = CustomerColors.SecondaryText
                    )
                } else {
                    Text("Món sẽ thêm vào giỏ (${validItems.size}):", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = CustomerColors.Ink)
                    validItems.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${item.quantity}x ${item.name}", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = CustomerColors.Ink)
                                if (item.selectedOptions.isNotEmpty()) {
                                    Text(
                                        text = item.selectedOptions.joinToString(", ") { it.name },
                                        fontSize = 11.sp,
                                        color = CustomerColors.MutedText
                                    )
                                }
                            }
                            Text(
                                text = formatCustomerVnd(item.liveUnitPrice * item.quantity),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CustomerColors.Primary
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Đơn chỉ được đặt sau khi bạn xem lại và xác nhận ở bước Giỏ hàng.",
                        fontSize = 11.sp,
                        color = CustomerColors.MutedText
                    )
                }
            }
        },
        confirmButton = {
            if (validItems.isNotEmpty()) {
                Button(
                    onClick = { onConfirmAddToCart(hasOtherRestaurantInCart) },
                    colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(if (hasOtherRestaurantInCart) "Thay giỏ & xem giỏ" else "Thêm & xem giỏ")
                }
            } else {
                Button(
                    onClick = {
                        onDismiss()
                        onOpenStore(preview.restaurantId)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CustomerColors.Primary),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Xem thực đơn quán")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng")
            }
        }
    )
}
