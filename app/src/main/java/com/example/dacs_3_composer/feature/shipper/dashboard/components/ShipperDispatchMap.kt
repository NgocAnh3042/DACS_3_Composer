package com.example.dacs_3_composer.feature.shipper.dashboard.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.feature.shipper.dashboard.ShipperViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.annotations.Icon
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val DispatchGreen = Color(0xFF15803D)
private val DispatchMuted = Color(0xFF64748B)

private fun formatCompactEarningBadge(earningVnd: Double): String {
    val k = (earningVnd / 1000.0).roundToInt()
    return if (k > 0) "+${k}k" else "+0đ"
}

/**
 * Tạo icon dạng thẻ tròn kiểu ShopeeFood Driver cho các đơn chờ chưa chọn trên bản đồ
 * (hiển thị ngắn gọn số tiền nhận, ví dụ "+17k", nền trắng viền xanh dương).
 */
private fun createAvailableOrderBadgeIcon(context: Context, label: String): Icon {
    val w = 136
    val h = 74
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    val pillRect = RectF(8f, 6f, w - 8f, 54f)
    val tail = Path().apply {
        moveTo(w / 2f - 10f, 52f)
        lineTo(w / 2f + 10f, 52f)
        lineTo(w / 2f, h - 4f)
        close()
    }

    // Blue border shadow / tail
    paint.color = android.graphics.Color.rgb(33, 89, 188)
    paint.style = Paint.Style.FILL
    canvas.drawPath(tail, paint)
    canvas.drawRoundRect(pillRect, 24f, 24f, paint)

    // Crisp white inner pill
    val innerRect = RectF(12f, 10f, w - 12f, 50f)
    paint.color = android.graphics.Color.WHITE
    canvas.drawRoundRect(innerRect, 20f, 20f, paint)

    // Earning label
    paint.color = android.graphics.Color.rgb(33, 89, 188)
    paint.textSize = 24f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    paint.textAlign = Paint.Align.CENTER
    val fm = paint.fontMetrics
    val textY = innerRect.centerY() - (fm.ascent + fm.descent) / 2f
    canvas.drawText(label, w / 2f, textY, paint)

    return IconFactory.getInstance(context).fromBitmap(bitmap)
}

/**
 * Nếu nhiều đơn chờ đến từ cùng 1 quán (trùng tọa độ), dịch nhẹ các pin chưa chọn
 * theo vòng tròn ~18m để tài xế vẫn nhìn thấy và chạm chọn từng đơn trên bản đồ.
 */
internal fun spreadDuplicatePickupPosition(base: LatLng, duplicateIndex: Int): LatLng {
    if (duplicateIndex <= 0) return base
    val radiusDeg = 0.00018
    val angle = (duplicateIndex - 1) * (Math.PI / 3.0)
    return LatLng(
        base.latitude + radiusDeg * sin(angle),
        base.longitude + radiusDeg * cos(angle)
    )
}

/**
 * Bản đồ điều phối lớn theo phong cách ShopeeFood Driver (dùng MapLibre Native + OpenFreeMap):
 * - Hiển thị tất cả đơn chờ dưới dạng các pin có thể chạm chọn trực tiếp.
 * - Khi tài xế chọn 1 đơn (qua pin trên bản đồ hoặc thẻ đơn bên dưới), bản đồ CHỈ vẽ:
 *     ① Quán (pin xanh số 1) -> ② Khách hàng (pin đỏ số 2) + tuyến đường OSRM của đơn ĐANG CHỌN.
 * - Khi đổi sang đơn khác, điểm ② Khách hàng và tuyến của đơn trước bị xóa hoàn toàn
 *   và thay thế ngay bằng vị trí quán + khách hàng của đơn mới.
 */
@Composable
fun ShipperDispatchMapView(
    isReadyToWork: Boolean,
    availableOrders: List<Order>,
    selectedOrder: Order?,
    shipperViewModel: ShipperViewModel,
    onSelectOrder: (String) -> Unit,
    onToggleReady: () -> Unit,
    onMapTouchChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier.fillMaxWidth().height(430.dp)
) {
    val context = LocalContext.current
    val latestMapTouchChange by rememberUpdatedState(onMapTouchChange)
    val latestOnSelectOrder by rememberUpdatedState(onSelectOrder)

    val deviceLocation by shipperViewModel.currentShipperLocation.collectAsState()
    val previewRoutePoints by shipperViewModel.previewRoutePoints.collectAsState()
    val currentDriver = deviceLocation.toLatLng()

    val selectedIndex = remember(availableOrders, selectedOrder?.id) {
        if (selectedOrder == null) -1 else availableOrders.indexOfFirst { it.id == selectedOrder.id }
    }
    val selectedRestaurantPt = remember(selectedOrder?.id, selectedOrder?.restaurantLat, selectedOrder?.restaurantLng) {
        validLatLng(selectedOrder?.restaurantLat, selectedOrder?.restaurantLng)
    }
    val selectedCustomerPt = remember(selectedOrder?.id, selectedOrder?.customerLat, selectedOrder?.customerLng) {
        validLatLng(selectedOrder?.customerLat, selectedOrder?.customerLng)
    }

    var frameMapTouch by remember { mutableStateOf(false) }
    var nativeMapTouch by remember { mutableStateOf(false) }
    var recenterDriverRequest by remember { mutableIntStateOf(0) }
    var fitSelectedRequest by remember { mutableIntStateOf(0) }
    var fitAllOrdersRequest by remember { mutableIntStateOf(0) }

    // Khi đổi đơn đang xem: tải tuyến OSRM mới và xóa ngay tuyến của đơn trước
    LaunchedEffect(isReadyToWork, selectedOrder?.id, selectedRestaurantPt, selectedCustomerPt) {
        if (!isReadyToWork || selectedOrder == null || selectedRestaurantPt == null || selectedCustomerPt == null) {
            shipperViewModel.clearPreviewRoute()
            return@LaunchedEffect
        }
        shipperViewModel.fetchPreviewOSRMRoute(
            selectedRestaurantPt.latitude,
            selectedRestaurantPt.longitude,
            selectedCustomerPt.latitude,
            selectedCustomerPt.longitude
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            shipperViewModel.clearPreviewRoute()
        }
    }

    val routeLatLngs = remember(previewRoutePoints, isReadyToWork, selectedOrder?.id) {
        if (!isReadyToWork || selectedOrder == null) emptyList()
        else previewRoutePoints.map { LatLng(it.latitude, it.longitude) }
    }

    val fallbackCenter = selectedRestaurantPt
        ?: selectedCustomerPt
        ?: availableOrders.firstNotNullOfOrNull { validLatLng(it.restaurantLat, it.restaurantLng) }
        ?: currentDriver
        ?: LatLng(16.0544, 108.2022)

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    frameMapTouch = true
                    latestMapTouchChange(true)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        frameMapTouch = false
                        latestMapTouchChange(nativeMapTouch)
                    }
                }
            }
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFFE8F0FA))
    ) {
        NativeDispatchMap(
            modifier = Modifier.fillMaxSize(),
            isReadyToWork = isReadyToWork,
            availableOrders = availableOrders,
            selectedOrder = selectedOrder,
            route = routeLatLngs,
            currentDriver = currentDriver,
            fallbackCenter = fallbackCenter,
            recenterDriverRequest = recenterDriverRequest,
            fitSelectedRequest = fitSelectedRequest,
            fitAllOrdersRequest = fitAllOrdersRequest,
            onSelectOrder = { latestOnSelectOrder(it) },
            onMapTouchChange = { touched ->
                nativeMapTouch = touched
                latestMapTouchChange(touched || frameMapTouch)
            }
        )

        // Thanh trạng thái nổi góc trên trái
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = 12.dp, end = 96.dp),
            shape = RoundedCornerShape(12.dp),
            color = Color.White,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Place,
                    contentDescription = null,
                    tint = if (isReadyToWork) MapBlue else DispatchMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(5.dp))
                val topLabel = when {
                    !isReadyToWork -> "Ngoại tuyến • Vị trí hiện tại"
                    selectedOrder != null -> {
                        val distTxt = selectedOrder.effectiveDistanceKm()?.let {
                            " • ${String.format(Locale.US, "%.1f", it)} km"
                        } ?: ""
                        "Đơn ${selectedIndex + 1}/${availableOrders.size} • ①→②$distTxt"
                    }
                    else -> "Đang quét đơn quanh bạn..."
                }
                Text(
                    text = topLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MapInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Badge tổng số đơn chờ góc trên phải
        if (isReadyToWork && availableOrders.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp),
                shape = RoundedCornerShape(12.dp),
                color = MapBlue,
                shadowElevation = 4.dp
            ) {
                Text(
                    text = "${availableOrders.size} đơn",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        // Các nút điều khiển camera bên phải
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (currentDriver != null) {
                DispatchMapAction(Icons.Default.MyLocation, "Về vị trí của bạn") {
                    recenterDriverRequest++
                }
            }
            if (isReadyToWork && selectedOrder != null && (selectedRestaurantPt != null || selectedCustomerPt != null)) {
                DispatchMapAction(Icons.Default.ZoomOutMap, "Phóng vừa tuyến ① → ②") {
                    fitSelectedRequest++
                }
            }
            if (isReadyToWork && availableOrders.size > 1) {
                DispatchMapAction(Icons.Default.Map, "Xem tất cả ${availableOrders.size} đơn chờ") {
                    fitAllOrdersRequest++
                }
            }
        }

        // Bản quyền OpenStreetMap / OpenFreeMap
        Text(
            text = "© OpenMapTiles · © OpenStreetMap",
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(
                    start = 12.dp,
                    bottom = if (!isReadyToWork || selectedOrder != null) 88.dp else 12.dp
                )
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.92f))
                .clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://openfreemap.org/"))) }
                .padding(horizontal = 6.dp, vertical = 2.dp),
            fontSize = 10.sp,
            color = MapInk
        )

        // Thẻ chú thích đáy bản đồ
        if (!isReadyToWork) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                shadowElevation = 5.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Bạn đang ngoại tuyến",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MapInk
                        )
                        Text(
                            "Bật sẵn sàng để thấy các đơn chờ trên bản đồ.",
                            fontSize = 11.sp,
                            color = DispatchMuted,
                            maxLines = 2
                        )
                    }
                    Button(
                        onClick = onToggleReady,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MapBlue),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text("Bật ngay", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else if (selectedOrder != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                shadowElevation = 5.dp,
                border = BorderStroke(1.dp, Color(0xFFE2E8F0))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    DispatchLegendRow(
                        num = "1",
                        color = MapBlue,
                        label = "Quán: ${selectedOrder.restaurantName.ifBlank { "Điểm lấy hàng" }}"
                    )
                    DispatchLegendRow(
                        num = "2",
                        color = MapRed,
                        label = "Khách: ${selectedOrder.customerAddress.ifBlank { "Điểm giao hàng" }}"
                    )
                }
            }
        }
    }
}

@Composable
private fun DispatchLegendRow(num: String, color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .size(19.dp)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center
        ) {
            Text(num, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
        }
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MapInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DispatchMapAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(shape = CircleShape, color = Color.White, shadowElevation = 4.dp) {
        IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
            Icon(icon, contentDescription = label, tint = MapBlue, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun NativeDispatchMap(
    isReadyToWork: Boolean,
    availableOrders: List<Order>,
    selectedOrder: Order?,
    route: List<LatLng>,
    currentDriver: LatLng?,
    fallbackCenter: LatLng,
    recenterDriverRequest: Int,
    fitSelectedRequest: Int,
    fitAllOrdersRequest: Int,
    onSelectOrder: (String) -> Unit,
    onMapTouchChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSelectOrder by rememberUpdatedState(onSelectOrder)
    val latestOnTouchChange by rememberUpdatedState(onMapTouchChange)

    var mapGeneration by remember { mutableIntStateOf(0) }
    val mapView = remember(context, mapGeneration) { ShipperGestureMapView(context).apply { onCreate(null) } }
    var map by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember(mapView) { mutableStateOf(false) }
    var usingLoadingStyle by remember(mapView) { mutableStateOf(true) }
    var mapError by remember(mapView) { mutableStateOf<String?>(null) }
    var probing by remember(mapView) { mutableStateOf(true) }
    var retryRequest by remember(mapView) { mutableIntStateOf(0) }

    // Ánh xạ markerId -> orderId để khi tài xế chạm vào pin đơn trên bản đồ thì chọn đúng đơn đó
    val markerOrderMap = remember(mapView) { mutableMapOf<Long, String>() }
    val unselectedIconCache = remember(mapView) { mutableMapOf<String, Icon>() }

    DisposableEffect(mapView) {
        mapView.onTouchChange = { touched ->
            if (touched) map?.cancelTransitions()
            latestOnTouchChange(touched)
        }
        onDispose {
            mapView.onTouchChange = {}
            latestOnTouchChange(false)
        }
    }

    val driverIcon = remember(mapView) {
        val size = 46
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = android.graphics.Color.WHITE
        canvas.drawCircle(23f, 23f, 20f, paint)
        paint.color = android.graphics.Color.rgb(16, 185, 129)
        canvas.drawCircle(23f, 23f, 15f, paint)
        paint.color = android.graphics.Color.WHITE
        canvas.drawCircle(23f, 23f, 5f, paint)
        IconFactory.getInstance(context).fromBitmap(bitmap)
    }

    val restaurantPinIcon = remember(mapView) {
        createNumberedPinIcon(context, "1", android.graphics.Color.rgb(33, 89, 188))
    }
    val customerPinIcon = remember(mapView) {
        createNumberedPinIcon(context, "2", android.graphics.Color.rgb(220, 38, 38))
    }

    DisposableEffect(mapView, lifecycleOwner) {
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) { mapView.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> if (!resumed) { mapView.onResume(); resumed = true }
                Lifecycle.Event.ON_PAUSE -> if (resumed) { mapView.onPause(); resumed = false }
                Lifecycle.Event.ON_STOP -> if (started) { mapView.onStop(); started = false }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            mapView.onStart(); started = true
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume(); resumed = true
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (resumed) mapView.onPause()
            if (started) mapView.onStop()
            mapView.onDestroy()
        }
    }

    DisposableEffect(mapView) {
        var active = true
        mapView.addOnDidFailLoadingMapListener { error ->
            mapView.post {
                if (active && !usingLoadingStyle && error.contains("Unable to resolve host", ignoreCase = true)) {
                    mapError = "Không kết nối được máy chủ bản đồ. Kiểm tra Internet hoặc DNS."
                    usingLoadingStyle = true
                    styleReady = false
                    map?.setStyle(SHIPPER_MAP_LOADING_STYLE) { if (active) styleReady = true }
                }
            }
        }
        mapView.getMapAsync { readyMap ->
            if (active) {
                readyMap.setPrefetchesTiles(false)
                readyMap.uiSettings.setCompassEnabled(false)
                readyMap.uiSettings.isRotateGesturesEnabled = false
                readyMap.uiSettings.isTiltGesturesEnabled = false
                readyMap.uiSettings.setAttributionEnabled(true)
                val bottomMargin = (context.resources.displayMetrics.density * 88).toInt()
                readyMap.uiSettings.setAttributionMargins(8, 8, 8, bottomMargin)
                readyMap.setOnMarkerClickListener { marker ->
                    val clickedOrderId = markerOrderMap[marker.id]
                    if (clickedOrderId != null) {
                        latestOnSelectOrder(clickedOrderId)
                        true
                    } else {
                        false
                    }
                }
                readyMap.setStyle(SHIPPER_MAP_LOADING_STYLE) {
                    if (active) {
                        styleReady = true
                        map = readyMap
                    }
                }
            }
        }
        onDispose {
            active = false
            map = null
            styleReady = false
            markerOrderMap.clear()
        }
    }

    LaunchedEffect(map, retryRequest) {
        val readyMap = map ?: return@LaunchedEffect
        mapError = null
        probing = true
        val reachable = withContext(Dispatchers.IO) {
            runCatching {
                val client = OkHttpClient.Builder().callTimeout(7, TimeUnit.SECONDS).build()
                client.newCall(
                    Request.Builder().url(SHIPPER_MAP_STYLE_URL)
                        .header("User-Agent", "FoodHub-Android/1.0 (com.example.dacs_3_composer)")
                        .build()
                ).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        probing = false
        if (reachable) {
            usingLoadingStyle = false
            styleReady = false
            readyMap.setStyle(SHIPPER_MAP_STYLE_URL) {
                if (!usingLoadingStyle) {
                    styleReady = true
                    mapError = null
                }
            }
        } else {
            mapError = "Không kết nối được máy chủ bản đồ. Kiểm tra Internet hoặc DNS."
        }
    }

    // Vẽ lại toàn bộ annotation mỗi khi danh sách đơn chờ, đơn ĐANG CHỌN, hoặc tuyến đường thay đổi.
    // Đảm bảo khi chuyển đơn: điểm ② Khách hàng và tuyến của đơn trước bị xóa sạch 100%.
    LaunchedEffect(map, styleReady, isReadyToWork, availableOrders, selectedOrder?.id, route, currentDriver) {
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect

        readyMap.removeAnnotations()
        markerOrderMap.clear()

        if (isReadyToWork) {
            // 1. Tuyến đường chỉ cho đơn ĐANG CHỌN
            if (selectedOrder != null && route.size > 1) {
                readyMap.addPolyline(
                    PolylineOptions().addAll(route).color(android.graphics.Color.WHITE).width(15f)
                )
                readyMap.addPolyline(
                    PolylineOptions().addAll(route).color(android.graphics.Color.rgb(33, 89, 188)).width(8.5f)
                )
            }

            // 2. Pin gọn (+17k) cho các đơn chờ CHƯA CHỌN (xử lý trùng tọa độ cùng 1 quán)
            val coordCounts = mutableMapOf<String, Int>()
            if (selectedOrder != null) {
                validLatLng(selectedOrder.restaurantLat, selectedOrder.restaurantLng)?.let { selPt ->
                    val key = String.format(Locale.US, "%.4f,%.4f", selPt.latitude, selPt.longitude)
                    coordCounts[key] = 1
                }
            }

            availableOrders.forEach { order ->
                if (order.id == selectedOrder?.id) return@forEach
                val basePt = validLatLng(order.restaurantLat, order.restaurantLng) ?: return@forEach
                val coordKey = String.format(Locale.US, "%.4f,%.4f", basePt.latitude, basePt.longitude)
                val dupIdx = coordCounts[coordKey] ?: 0
                coordCounts[coordKey] = dupIdx + 1
                val displayPt = spreadDuplicatePickupPosition(basePt, dupIdx)

                val badgeLabel = formatCompactEarningBadge(order.effectiveDriverEarning())
                val icon = unselectedIconCache.getOrPut(badgeLabel) {
                    createAvailableOrderBadgeIcon(context, badgeLabel)
                }
                val marker = readyMap.addMarker(
                    MarkerOptions()
                        .position(displayPt)
                        .title(order.restaurantName.ifBlank { "Đơn chờ" })
                        .icon(icon)
                )
                markerOrderMap[marker.id] = order.id
            }

            // 3. Pin nổi bật ① Quán và ② Khách CHỈ CHO ĐƠN ĐANG CHỌN
            if (selectedOrder != null) {
                validLatLng(selectedOrder.restaurantLat, selectedOrder.restaurantLng)?.let { restPt ->
                    val m = readyMap.addMarker(
                        MarkerOptions()
                            .position(restPt)
                            .title("1. Quán: ${selectedOrder.restaurantName}")
                            .icon(restaurantPinIcon)
                    )
                    markerOrderMap[m.id] = selectedOrder.id
                }
                validLatLng(selectedOrder.customerLat, selectedOrder.customerLng)?.let { custPt ->
                    val m = readyMap.addMarker(
                        MarkerOptions()
                            .position(custPt)
                            .title("2. Khách: ${selectedOrder.customerAddress}")
                            .icon(customerPinIcon)
                    )
                    markerOrderMap[m.id] = selectedOrder.id
                }
            }
        }

        // 4. Vị trí hiện tại của tài xế
        if (currentDriver != null) {
            readyMap.addMarker(
                MarkerOptions()
                    .position(currentDriver)
                    .title("Vị trí của bạn")
                    .icon(driverIcon)
            )
        }
    }

    // Tự động căn khung nhìn vào ① Quán & ② Khách mỗi khi chọn hoặc đổi sang đơn khác!
    LaunchedEffect(map, styleReady, isReadyToWork, selectedOrder?.id, fitSelectedRequest) {
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        if (!isReadyToWork || selectedOrder == null) {
            val target = currentDriver ?: fallbackCenter
            readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(target, 14.2), 500)
            return@LaunchedEffect
        }
        val pts = buildList {
            validLatLng(selectedOrder.restaurantLat, selectedOrder.restaurantLng)?.let(::add)
            validLatLng(selectedOrder.customerLat, selectedOrder.customerLng)?.let(::add)
        }
        if (pts.size >= 2) {
            val builder = LatLngBounds.Builder()
            pts.forEach { builder.include(it) }
            val bounds = runCatching { builder.build() }.getOrNull()
            if (bounds != null) {
                val d = context.resources.displayMetrics.density
                runCatching {
                    readyMap.animateCamera(
                        CameraUpdateFactory.newLatLngBounds(
                            bounds,
                            (d * 56).toInt(),
                            (d * 72).toInt(),
                            (d * 56).toInt(),
                            (d * 110).toInt()
                        ),
                        550
                    )
                }.onFailure {
                    readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(pts.first(), 14.5), 450)
                }
            }
        } else {
            readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(pts.firstOrNull() ?: fallbackCenter, 14.8), 450)
        }
    }

    // Nút về vị trí của tài xế
    LaunchedEffect(recenterDriverRequest) {
        if (recenterDriverRequest == 0) return@LaunchedEffect
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady || currentDriver == null) return@LaunchedEffect
        readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(currentDriver, 15.2), 500)
    }

    // Nút phóng rộng xem tất cả đơn chờ
    LaunchedEffect(fitAllOrdersRequest) {
        if (fitAllOrdersRequest == 0) return@LaunchedEffect
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        val allPts = buildList {
            availableOrders.forEach { o ->
                validLatLng(o.restaurantLat, o.restaurantLng)?.let(::add)
            }
            selectedOrder?.let { sel ->
                validLatLng(sel.customerLat, sel.customerLng)?.let(::add)
            }
            currentDriver?.let(::add)
        }
        if (allPts.size >= 2) {
            val builder = LatLngBounds.Builder()
            allPts.forEach { builder.include(it) }
            val bounds = runCatching { builder.build() }.getOrNull()
            if (bounds != null) {
                val d = context.resources.displayMetrics.density
                runCatching {
                    readyMap.animateCamera(
                        CameraUpdateFactory.newLatLngBounds(
                            bounds,
                            (d * 50).toInt(),
                            (d * 70).toInt(),
                            (d * 50).toInt(),
                            (d * 105).toInt()
                        ),
                        550
                    )
                }
            }
        }
    }

    Box(modifier = modifier.background(Color(0xFFE8F0FA))) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (mapError != null) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(20.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                shadowElevation = 4.dp
            ) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Chưa tải được bản đồ", color = MapInk, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(mapError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = DispatchMuted)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { if (map == null) mapGeneration++ else retryRequest++ }) {
                        Text("Thử lại")
                    }
                }
            }
        } else if (probing || !styleReady) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = MapBlue)
        }
    }
}
