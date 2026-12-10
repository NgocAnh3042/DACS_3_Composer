package com.example.dacs_3_composer.feature.customer.home.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.core.image.cloudinaryThumbnail
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.Promotion
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.feature.customer.common.CustomerColors
import com.example.dacs_3_composer.feature.customer.common.CustomerStatusBadge
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.common.resolveStoreOperationalPresentation
import com.example.dacs_3_composer.feature.customer.home.presentation.HomeViewModel
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import java.util.Locale

private val HeaderBlueTop = Color(0xFF2159BC)
private val HeaderBlueBottom = Color(0xFF194699)
private val TextBodyDark = Color(0xFF191C1D)
private val TextSecondaryAccessible = Color(0xFF4B5563) // >= 7:1 contrast on white

enum class HomeStoreQuickTab(val label: String) {
    NEAR_ME("Gần tôi"),
    OPEN_NOW("Đang mở"),
    TOP_RATED("Đánh giá cao"),
    LOW_SHIP_FEE("Phí giao thấp")
}

/**
 * ShopeeFood-style curved blue hero header with clickable delivery address,
 * messaging + notification bell icons, and elevated pill search bar + calm "Nhờ chọn món" entry.
 */
@Composable
fun ShopeeStyleHomeHeader(
    addressLabel: String,
    unreadNotificationCount: Int,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onAddressClick: () -> Unit,
    onChatClick: () -> Unit,
    onNotificationsClick: () -> Unit,
    onAiAdvisorClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxWidth()) {
        // Curved FoodHub Royal Blue backdrop
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))
                .background(Brush.verticalGradient(listOf(HeaderBlueTop, HeaderBlueBottom)))
                .statusBarsPadding()
                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 38.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Clickable delivery address selector (min 48dp height)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onAddressClick)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(Color.White.copy(alpha = 0.16f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Giao đến",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.86f),
                            fontWeight = FontWeight.Medium
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = addressLabel,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Đổi địa chỉ nhận hàng",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Messages button (48dp touch target)
                IconButton(
                    onClick = onChatClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = "Tin nhắn",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Notification bell with crisp unread badge (48dp touch target)
                Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    IconButton(
                        onClick = onNotificationsClick,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = "Thông báo",
                            tint = Color.White,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                    if (unreadNotificationCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 6.dp, end = 6.dp)
                                .sizeIn(minWidth = 17.dp, minHeight = 17.dp)
                                .background(Color(0xFFDC2626), CircleShape)
                                .border(1.5.dp, HeaderBlueTop, CircleShape)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (unreadNotificationCount > 99) "99+" else "$unreadNotificationCount",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Elevated ShopeeFood-style floating search bar overlapping header curve
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .offset(y = 14.dp),
            shape = RoundedCornerShape(14.dp),
            color = Color.White,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, CustomerColors.Border)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Tìm kiếm",
                    tint = CustomerColors.Primary,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { onSearchSubmit(searchQuery.trim()) }
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Tìm món ngon, tên quán gần bạn...",
                            fontSize = 14.sp,
                            color = TextSecondaryAccessible,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = TextBodyDark,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(CustomerColors.Primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { onSearchSubmit(searchQuery.trim()) }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (searchQuery.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSearchSubmit(searchQuery.trim()) },
                        color = CustomerColors.Primary,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = "Tìm",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Vibrant ShopeeFood-style promo carousel built 100% from real active vouchers,
 * enriched with colorful gradients and appetizing food imagery (real voucher/dish image or bundled food art).
 */
@Composable
fun ShopeeStyleVoucherBanner(
    vouchers: List<Promotion>,
    dishes: List<Dish> = emptyList(),
    onVoucherClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (vouchers.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { vouchers.size })
    val palettes = listOf(
        listOf(Color(0xFFEA4C2B), Color(0xFFC02A14)), // Warm Shopee Coral-Orange
        listOf(Color(0xFF2159BC), Color(0xFF133A82)), // FoodHub Royal Blue
        listOf(Color(0xFF15803D), Color(0xFF0E5A2B)), // Fresh Emerald
        listOf(Color(0xFF7C3AED), Color(0xFF4C1D95)), // Vibrant Berry Plum
        listOf(Color(0xFFD97706), Color(0xFF9A3412))  // Golden Amber
    )
    val fallbackFoods = remember {
        listOf(
            R.drawable.food_pho_v2,
            R.drawable.food_banh_mi_v2,
            R.drawable.food_com_v2,
            R.drawable.food_tra_sua_v2,
            R.drawable.food_bun_v2,
            R.drawable.pizza_banner
        )
    }

    // Precompute matching food artwork once per (vouchers, dishes) change so pager swipes stay 60fps
    val resolvedBannerModels = remember(vouchers, dishes) {
        val dishesWithImg = dishes.filter { it.imageUrl.isNotBlank() }
        vouchers.mapIndexed { idx, v ->
            val lowerMeta = "${v.code} ${v.title} ${v.description}".lowercase(Locale.ROOT)
            val fallbackRes = when {
                "banh" in lowerMeta -> R.drawable.food_banh_mi_v2
                "com" in lowerMeta -> R.drawable.food_com_v2
                "tra" in lowerMeta || "sua" in lowerMeta -> R.drawable.food_tra_sua_v2
                "bun" in lowerMeta -> R.drawable.food_bun_v2
                "pho" in lowerMeta -> R.drawable.food_pho_v2
                "pizza" in lowerMeta -> R.drawable.pizza_banner
                else -> fallbackFoods[idx % fallbackFoods.size]
            }
            if (v.imageUrl.isNotBlank()) return@mapIndexed (v.imageUrl as Any) to fallbackRes
            val matchingDishImg = dishesWithImg.firstOrNull { d ->
                (!v.storeId.isNullOrBlank() && d.restaurantId == v.storeId) ||
                    ("banh" in lowerMeta && d.name.contains("bánh", ignoreCase = true)) ||
                    ("com" in lowerMeta && d.name.contains("cơm", ignoreCase = true)) ||
                    ("pho" in lowerMeta && d.name.contains("phở", ignoreCase = true)) ||
                    ("bun" in lowerMeta && d.name.contains("bún", ignoreCase = true)) ||
                    ("tra" in lowerMeta && d.name.contains("trà", ignoreCase = true))
            }?.imageUrl
            (matchingDishImg ?: fallbackRes) to fallbackRes
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 10.dp,
            key = { vouchers[it].id }
        ) { idx ->
            val v = vouchers[idx]
            val lowerMeta = "${v.code} ${v.title} ${v.description}".lowercase(Locale.ROOT)
            val grad = when {
                "banh" in lowerMeta || "pizza" in lowerMeta -> palettes[0]
                "com" in lowerMeta || "chay" in lowerMeta -> palettes[2]
                "tra" in lowerMeta || "sua" in lowerMeta || "cafe" in lowerMeta -> palettes[3]
                "bun" in lowerMeta || "pho" in lowerMeta -> palettes[4]
                else -> palettes[idx % palettes.size]
            }
            val (bannerFoodModel, fallbackRes) = resolvedBannerModels.getOrElse(idx) {
                val res = fallbackFoods[idx % fallbackFoods.size]
                res to res
            }

            val headline = when (v.type) {
                "free_shipping" -> "Miễn phí giao hàng"
                "percentage" -> "Giảm ${v.value.toInt()}% đơn món"
                else -> "Giảm ${formatCustomerVnd(v.value)}"
            }
            val condition = buildString {
                if (v.minOrderValue > 0) append("Đơn từ ${formatCustomerVnd(v.minOrderValue)}")
                else append("Áp dụng mọi đơn")
                if (v.maxDiscount > 0) append(" · Tối đa ${formatCustomerVnd(v.maxDiscount)}")
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(138.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Brush.horizontalGradient(grad))
                    .clickable(onClick = onVoucherClick)
            ) {
                // Soft decorative translucent circles behind the food plate for visual richness
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 24.dp, y = (-26).dp)
                        .size(130.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-18).dp, y = 30.dp)
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Surface(
                            color = Color.White.copy(alpha = 0.20f),
                            shape = RoundedCornerShape(20.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LocalOffer,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = v.title.ifBlank { "Ưu đãi FoodHub" },
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = headline,
                                color = Color.White,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = condition,
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = v.code,
                                    color = grad.first(),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1
                                )
                                Text(
                                    text = "• Dùng ngay",
                                    color = TextSecondaryAccessible,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(10.dp))

                    // Framed appetizing circular food dish photo on the right
                    Box(
                        modifier = Modifier
                            .size(102.dp)
                            .clip(CircleShape)
                            .border(3.dp, Color.White.copy(alpha = 0.92f), CircleShape)
                            .background(Color.White.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = bannerFoodModel,
                            contentDescription = v.title.ifBlank { "Ảnh món ưu đãi" },
                            placeholder = painterResource(id = fallbackRes),
                            error = painterResource(id = fallbackRes),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                }
            }
        }

        if (vouchers.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(vouchers.size.coerceAtMost(6)) { i ->
                    val selected = pagerState.currentPage == i
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .height(5.dp)
                            .width(if (selected) 16.dp else 5.dp)
                            .clip(CircleShape)
                            .background(if (selected) CustomerColors.Primary else Color(0xFFCBD5E1))
                    )
                }
            }
        }
    }
}

/**
 * ShopeeFood signature 2-row horizontal icon category grid inside a crisp white card.
 * Uses real food/category thumbnails & Material vector icons (zero emojis).
 */
@Composable
fun ShopeeStyleCategoryGrid(
    categories: List<HomeViewModel.HomeCategory>,
    selectedCategory: String?,
    onCategoryClick: (String?) -> Unit,
    onSeeAllClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (categories.isEmpty()) return

    // Build items: first slot is "Tất cả", followed by real categories (chunked into 2-row columns)
    val allEntries: List<HomeViewModel.HomeCategory?> = listOf(null) + categories.take(11)
    val columns = allEntries.chunked(2)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column(modifier = Modifier.padding(vertical = 12.dp)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(columns.size, key = { colIdx -> "cat-col-$colIdx" }) { colIdx ->
                    val pair = columns[colIdx]
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(74.dp)
                    ) {
                        pair.forEach { cat ->
                            if (cat == null) {
                                CategoryGridTile(
                                    label = "Tất cả",
                                    imageUrl = "",
                                    fallbackRes = null,
                                    isSelected = selectedCategory == null,
                                    onClick = { onCategoryClick(null) }
                                )
                            } else {
                                val isSel = selectedCategory != null && selectedCategory.equals(cat.name, ignoreCase = true)
                                CategoryGridTile(
                                    label = cat.name,
                                    imageUrl = cat.imageUrl,
                                    fallbackRes = fallbackDrawableForCategory(cat.name),
                                    isSelected = isSel,
                                    onClick = { onCategoryClick(cat.name) }
                                )
                            }
                        }
                    }
                }

                // Trailing "Xem thực đơn" tile
                item(key = "cat-col-all") {
                    Column(
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(74.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onSeeAllClick)
                            .padding(vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(CustomerColors.PrimarySoft, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Xem tất cả món",
                                tint = CustomerColors.Primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = "Xem tất cả",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CustomerColors.Primary,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryGridTile(
    label: String,
    imageUrl: String,
    fallbackRes: Int?,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(74.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) CustomerColors.PrimarySoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .border(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) CustomerColors.Primary else CustomerColors.Border,
                    shape = CircleShape
                )
                .background(if (fallbackRes == null) CustomerColors.PrimarySoft else Color(0xFFF3F6FA)),
            contentAlignment = Alignment.Center
        ) {
            when {
                fallbackRes == null -> {
                    Icon(
                        imageVector = Icons.Default.GridView,
                        contentDescription = null,
                        tint = CustomerColors.Primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                imageUrl.isNotBlank() -> {
                    AsyncImage(
                        model = imageUrl,
                        contentDescription = label,
                        placeholder = painterResource(id = fallbackRes),
                        error = painterResource(id = fallbackRes),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
                else -> {
                    Image(
                        painter = painterResource(id = fallbackRes),
                        contentDescription = label,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) CustomerColors.Primary else TextBodyDark,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Compact ShopeeFood-style square-thumbnail dish card for horizontal "Gợi ý hôm nay" rail.
 */
@Composable
fun ShopeeStyleDishCard(
    dish: Dish,
    isPersonalized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val imgPx = with(LocalDensity.current) { 160.dp.roundToPx() }
    Surface(
        modifier = modifier
            .width(152.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(114.dp)
            ) {
                AsyncImage(
                    model = if (dish.imageUrl.isBlank()) R.drawable.food_pho_v2 else cloudinaryThumbnail(dish.imageUrl, imgPx),
                    contentDescription = dish.name,
                    placeholder = painterResource(id = R.drawable.food_pho_v2),
                    error = painterResource(id = R.drawable.food_pho_v2),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                if (isPersonalized) {
                    Surface(
                        color = CustomerColors.Primary,
                        shape = RoundedCornerShape(bottomEnd = 10.dp),
                        modifier = Modifier.align(Alignment.TopStart)
                    ) {
                        Text(
                            text = "Gợi ý",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = dish.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextBodyDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = dish.restaurantName.ifBlank { dish.category },
                    fontSize = 11.sp,
                    color = TextSecondaryAccessible,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatCustomerVnd(dish.price),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = CustomerColors.Primary
                    )
                    if (dish.ratingCount > 0 && dish.ratingAvg > 0.0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f", dish.ratingAvg),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextSecondaryAccessible
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * ShopeeFood-style quick filter tab strip for the restaurant feed.
 */
@Composable
fun ShopeeStyleStoreQuickTabs(
    selectedTab: HomeStoreQuickTab,
    onSelectTab: (HomeStoreQuickTab) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(HomeStoreQuickTab.entries, key = { it.name }) { tab ->
            val selected = tab == selectedTab
            Surface(
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onSelectTab(tab) },
                color = if (selected) CustomerColors.Primary else Color.White,
                border = BorderStroke(1.dp, if (selected) CustomerColors.Primary else CustomerColors.Border),
                shape = RoundedCornerShape(20.dp)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else TextBodyDark,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * ShopeeFood-signature horizontal store row card:
 * Left 96dp crisp square thumbnail + Right structured scannable details
 * (Title + Favorite heart, ★ Rating · Distance · ETA, Address/desc, Real fee + Operational status + Real store promo).
 */
@Composable
fun ShopeeStyleRestaurantRowCard(
    restaurant: RestaurantDetail,
    isFavorite: Boolean,
    storeVoucherLabel: String?,
    onToggleFavorite: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val imgPx = with(LocalDensity.current) { 120.dp.roundToPx() }
    val op = resolveStoreOperationalPresentation(restaurant)
    val isAccepting = restaurant.isOpen && restaurant.isAcceptingImmediate

    val ratingText = when {
        restaurant.ratingCount > 0 && restaurant.rating > 0.0 ->
            "${String.format(Locale.US, "%.1f", restaurant.rating)} (${restaurant.ratingCount})"
        restaurant.rating > 0.0 -> String.format(Locale.US, "%.1f", restaurant.rating)
        else -> "Mới"
    }
    val timeText = restaurant.deliveryTime.trim().let { raw ->
        when {
            raw.isBlank() -> "${restaurant.avgPrepMinutes.coerceAtLeast(15)}p"
            raw.contains("phút") -> raw.replace(" phút", "p")
            raw.contains("min") -> raw.replace(" min", "p")
            else -> "${raw}p"
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, CustomerColors.Border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Left square food/store thumbnail (ShopeeFood hallmark)
            Box(
                modifier = Modifier
                    .size(94.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFF1F5F9))
            ) {
                AsyncImage(
                    model = cloudinaryThumbnail(restaurant.coverImage, imgPx),
                    contentDescription = restaurant.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                if (!isAccepting) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = op.label,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            // Right structured content
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = restaurant.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextBodyDark,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = if (isFavorite) "Bỏ lưu quán" else "Lưu quán",
                            tint = if (isFavorite) Color(0xFFE53935) else TextSecondaryAccessible,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                // Meta line: ★ Rating · Distance · ETA (all vector icons, zero emojis)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = ratingText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextBodyDark
                        )
                    }
                    if (restaurant.distance.isNotBlank()) {
                        Text("•", fontSize = 12.sp, color = Color(0xFF94A3B8))
                        Text(
                            text = restaurant.distance,
                            fontSize = 12.sp,
                            color = TextSecondaryAccessible,
                            maxLines = 1
                        )
                    }
                    Text("•", fontSize = 12.sp, color = Color(0xFF94A3B8))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = TextSecondaryAccessible,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = timeText,
                            fontSize = 12.sp,
                            color = TextSecondaryAccessible,
                            maxLines = 1
                        )
                    }
                }

                val subLine = restaurant.description.ifBlank { restaurant.address }
                if (subLine.isNotBlank()) {
                    Text(
                        text = subLine,
                        fontSize = 12.sp,
                        color = TextSecondaryAccessible,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Bottom tags row: real shipping estimate + real operational status + real store promo
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    CustomerStatusBadge(
                        label = op.label,
                        textColor = op.textColor,
                        bgColor = op.bgColor,
                        icon = op.icon
                    )
                    if (restaurant.distanceKm != null) {
                        Surface(
                            color = CustomerColors.PrimarySoft,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "Giao ~${DeliveryEstimate.formatFee(restaurant.shippingFee)}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CustomerColors.Primary,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                if (!storeVoucherLabel.isNullOrBlank()) {
                    Surface(
                        color = Color(0xFFFEF3C7),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.LocalOffer,
                                contentDescription = null,
                                tint = Color(0xFFB45309),
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = storeVoucherLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFB45309),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
