package com.example.dacs_3_composer.feature.shipper.dashboard.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.feature.shipper.dashboard.ShipperViewModel
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.ValueEventListener
import com.google.firebase.database.ktx.database
import com.google.firebase.ktx.Firebase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.annotations.Icon
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.Locale
import java.util.concurrent.TimeUnit

internal val MapBlue = Color(0xFF2159BC)
internal val MapRed = Color(0xFFDC2626)
internal val MapInk = Color(0xFF172333)
internal const val SHIPPER_MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
internal const val SHIPPER_MAP_LOADING_STYLE = "asset://shipper_map_loading_style.json"

internal fun Map<String, Double>?.toLatLng(): LatLng? {
    val coordinates = this ?: return null
    val lat = coordinates["lat"] ?: return null
    val lng = coordinates["lng"] ?: return null
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
    return LatLng(lat, lng)
}

internal fun validLatLng(lat: Double?, lng: Double?): LatLng? {
    if (lat == null || lng == null) return null
    if (lat == 0.0 && lng == 0.0) return null
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
    return LatLng(lat, lng)
}

internal fun createNumberedPinIcon(context: Context, label: String, fillColorInt: Int): Icon {
    val w = 78
    val h = 92
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    val cx = w / 2f
    val cy = 34f
    val r = 28f

    // White outline tail + circle
    val tailWhite = Path().apply {
        moveTo(cx - 14f, cy + 20f)
        lineTo(cx + 14f, cy + 20f)
        lineTo(cx, h - 4f)
        close()
    }
    paint.color = android.graphics.Color.WHITE
    canvas.drawPath(tailWhite, paint)
    canvas.drawCircle(cx, cy, r + 4f, paint)

    // Colored pin tail + circle
    val tailFill = Path().apply {
        moveTo(cx - 10f, cy + 19f)
        lineTo(cx + 10f, cy + 19f)
        lineTo(cx, h - 10f)
        close()
    }
    paint.color = fillColorInt
    canvas.drawPath(tailFill, paint)
    canvas.drawCircle(cx, cy, r, paint)

    // Bold centered number ("1" or "2")
    paint.color = android.graphics.Color.WHITE
    paint.textSize = 34f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    paint.textAlign = Paint.Align.CENTER
    val fm = paint.fontMetrics
    val textY = cy - (fm.ascent + fm.descent) / 2f
    canvas.drawText(label, cx, textY, paint)

    return IconFactory.getInstance(context).fromBitmap(bitmap)
}

@OptIn(ExperimentalPermissionsApi::class)
@SuppressLint("MissingPermission")
@Composable
fun ShipperMapView(
    order: Order,
    modifier: Modifier = Modifier.fillMaxWidth().height(320.dp),
    enableTracking: Boolean = true,
    shipperViewModel: ShipperViewModel = viewModel(),
    onMapTouchChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val latestMapTouchChange by rememberUpdatedState(onMapTouchChange)
    val permission = rememberPermissionState(android.Manifest.permission.ACCESS_FINE_LOCATION)
    val isHeatPreview = order.id == "HEATING_MAP_PREVIEW"
    val isOrderRoutePreview = !isHeatPreview && (!enableTracking || order.shipperId.isBlank())
    val isGoingToRestaurant = order.status == "ACCEPTED"

    val restaurantPoint = remember(order.restaurantLat, order.restaurantLng) {
        validLatLng(order.restaurantLat, order.restaurantLng)
    }
    val customerPoint = remember(order.customerLat, order.customerLng) {
        validLatLng(order.customerLat, order.customerLng)
    }
    val restaurantLabel = order.restaurantName.ifBlank { "Điểm lấy hàng (Quán)" }
    val customerLabel = order.customerAddress.ifBlank { "Điểm giao hàng (Khách)" }
    val distanceKm = order.effectiveDistanceKm()

    val deviceLocation by shipperViewModel.currentShipperLocation.collectAsState()
    val routePoints by shipperViewModel.routePoints.collectAsState()
    var liveLocation by remember(order.id) { mutableStateOf<LatLng?>(null) }
    val current = deviceLocation.toLatLng() ?: liveLocation
    var followDriver by remember(order.id) { mutableStateOf(isHeatPreview) }
    var frameMapTouch by remember(order.id) { mutableStateOf(false) }
    var nativeMapTouch by remember(order.id) { mutableStateOf(false) }
    var recenterRequest by remember(order.id) { mutableIntStateOf(0) }
    var fitRouteRequest by remember(order.id) { mutableIntStateOf(if (!isHeatPreview) 1 else 0) }
    var lastRouteKey by remember(order.id, order.status, isOrderRoutePreview) { mutableStateOf<String?>(null) }

    val gpsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            if (enableTracking) shipperViewModel.startLocationUpdates(context, order.id)
            else shipperViewModel.fetchCurrentLocationOnce(context)
        }
    }

    fun requestGps() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000).build()
        val settings = LocationSettingsRequest.Builder().addLocationRequest(request).build()
        LocationServices.getSettingsClient(context).checkLocationSettings(settings)
            .addOnSuccessListener {
                if (enableTracking) shipperViewModel.startLocationUpdates(context, order.id)
                else shipperViewModel.fetchCurrentLocationOnce(context)
            }
            .addOnFailureListener { error ->
                if (error is ResolvableApiException) {
                    runCatching {
                        gpsLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(error.resolution.intentSender).build())
                    }
                }
            }
    }

    LaunchedEffect(permission.status.isGranted, order.id, enableTracking) {
        if (permission.status.isGranted) {
            shipperViewModel.fetchCurrentLocationOnce(context)
            if (enableTracking || isHeatPreview) requestGps()
        } else if (isHeatPreview || enableTracking) {
            permission.launchPermissionRequest()
        }
    }

    DisposableEffect(order.id, enableTracking) {
        if (!enableTracking || isHeatPreview) {
            onDispose {
                if (isHeatPreview) shipperViewModel.stopLocationUpdates()
                shipperViewModel.clearRoute()
            }
        } else {
            val ref = Firebase.database.getReference("tracking").child(order.id)
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val lat = (snapshot.child("lat").value as? Number)?.toDouble() ?: return
                    val lng = (snapshot.child("lng").value as? Number)?.toDouble() ?: return
                    if (lat in -90.0..90.0 && lng in -180.0..180.0) liveLocation = LatLng(lat, lng)
                }
                override fun onCancelled(error: DatabaseError) {}
            }
            ref.addValueEventListener(listener)
            onDispose {
                ref.removeEventListener(listener)
                shipperViewModel.stopLocationUpdates()
                shipperViewModel.clearRoute()
            }
        }
    }

    // Tự động lấy tuyến đường thực tế OSRM:
    // - Khi xem đơn chờ (hoặc chưa bật GPS): vẽ tuyến trực tiếp từ ① Quán -> ② Khách
    // - Khi đang giao hàng và có GPS: vẽ tuyến từ Tài xế -> ① Quán (ACCEPTED) hoặc Tài xế -> ② Khách (SHIPPING)
    LaunchedEffect(current, restaurantPoint, customerPoint, order.status, isOrderRoutePreview) {
        if (isHeatPreview) return@LaunchedEffect
        val startPt: LatLng?
        val endPt: LatLng?
        if (isOrderRoutePreview || current == null) {
            startPt = restaurantPoint
            endPt = customerPoint
        } else {
            startPt = current
            endPt = if (isGoingToRestaurant) restaurantPoint else customerPoint
        }
        if (startPt != null && endPt != null) {
            val key = String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", startPt.latitude, startPt.longitude, endPt.latitude, endPt.longitude)
            if (key != lastRouteKey || routePoints.isEmpty()) {
                lastRouteKey = key
                shipperViewModel.fetchOSRMRoute(startPt.latitude, startPt.longitude, endPt.latitude, endPt.longitude)
            }
        }
    }

    val canRenderOrderMap = !isHeatPreview && (restaurantPoint != null || customerPoint != null)

    when {
        isHeatPreview && !permission.status.isGranted -> MapMessage(modifier, "Cần quyền truy cập vị trí", "Cho phép vị trí để xem bản đồ hoạt động.") {
            permission.launchPermissionRequest()
        }
        isHeatPreview && current == null -> MapMessage(modifier, "Đang xác định vị trí của bạn", "Kiểm tra GPS trên điện thoại rồi thử lại.") {
            shipperViewModel.fetchCurrentLocationOnce(context)
            requestGps()
        }
        !isHeatPreview && !canRenderOrderMap && current == null -> MapMessage(modifier, "Chưa có tọa độ giao hàng", "Đơn hàng này chưa có tọa độ quán và khách hàng.") {
            shipperViewModel.fetchCurrentLocationOnce(context)
        }
        else -> {
            val route = if (isHeatPreview) emptyList() else routePoints.map { LatLng(it.latitude, it.longitude) }
            val fallbackCenter = restaurantPoint ?: customerPoint ?: current ?: LatLng(16.0544, 108.2022)

            Box(modifier = modifier.pointerInput(order.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    followDriver = false
                    frameMapTouch = true
                    latestMapTouchChange(true)
                    try {
                        do { val event = awaitPointerEvent(PointerEventPass.Initial) }
                        while (event.changes.any { it.pressed })
                    } finally { frameMapTouch = false; latestMapTouchChange(nativeMapTouch) }
                }
            }.clip(RoundedCornerShape(20.dp)).background(Color(0xFFE8F0FA))) {
                NativeShipperMap(
                    modifier = Modifier.fillMaxSize(),
                    current = current,
                    fallbackCenter = fallbackCenter,
                    restaurantPoint = if (isHeatPreview) null else restaurantPoint,
                    restaurantLabel = "1. Quán: $restaurantLabel",
                    customerPoint = if (isHeatPreview) null else customerPoint,
                    customerLabel = "2. Khách: $customerLabel",
                    route = route,
                    followDriver = followDriver,
                    recenterRequest = recenterRequest,
                    fitRouteRequest = fitRouteRequest,
                    onGesture = { followDriver = false },
                    onMapTouchChange = { touched ->
                        nativeMapTouch = touched
                        latestMapTouchChange(touched || frameMapTouch)
                    }
                )

                // Nhãn trạng thái tuyến ở góc trên trái
                Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                    shape = RoundedCornerShape(12.dp), color = Color.White, shadowElevation = 3.dp
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Place, contentDescription = null, tint = MapBlue, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        val badgeLabel = when {
                            isHeatPreview -> "Vị trí hiện tại"
                            isOrderRoutePreview -> {
                                val distTxt = distanceKm?.let { " • ${String.format(Locale.US, "%.1f", it)} km" } ?: ""
                                "Tuyến ① Quán → ② Khách$distTxt"
                            }
                            isGoingToRestaurant -> "Đang đến ① Quán lấy hàng"
                            else -> "Đang giao tới ② Khách"
                        }
                        Text(
                            badgeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MapInk
                        )
                    }
                }

                // Nút định vị & phóng toàn tuyến ① → ②
                Column(
                    modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (current != null) {
                        MapAction(Icons.Default.MyLocation, "Định vị của bạn") {
                            followDriver = true
                            recenterRequest++
                        }
                    }
                    if (!isHeatPreview && (restaurantPoint != null || customerPoint != null)) {
                        MapAction(Icons.Default.ZoomOutMap, "Xem toàn tuyến ① → ②") {
                            followDriver = false
                            fitRouteRequest++
                        }
                    }
                }

                Text(
                    text = "© OpenMapTiles · © OpenStreetMap contributors",
                    modifier = Modifier.align(Alignment.BottomStart)
                        .padding(start = 12.dp, bottom = if (isHeatPreview) 12.dp else 96.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.94f))
                        .clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://openfreemap.org/"))) }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MapInk
                )

                // Thẻ chú thích 2 điểm ① (Quán) và ② (Khách) ngay dưới bản đồ
                if (!isHeatPreview) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                        shape = RoundedCornerShape(16.dp), color = Color.White, shadowElevation = 4.dp
                    ) {
                        Column(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MapLegendRow("1", MapBlue, "Quán:", restaurantLabel)
                            MapLegendRow("2", MapRed, "Khách:", customerLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapLegendRow(num: String, color: Color, prefix: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier.size(20.dp).clip(CircleShape).background(color),
            contentAlignment = Alignment.Center
        ) {
            Text(num, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
        }
        Text(
            text = "$prefix $text",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MapInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun NativeShipperMap(
    current: LatLng?,
    fallbackCenter: LatLng,
    restaurantPoint: LatLng?,
    restaurantLabel: String,
    customerPoint: LatLng?,
    customerLabel: String,
    route: List<LatLng>,
    followDriver: Boolean,
    recenterRequest: Int,
    fitRouteRequest: Int,
    onGesture: () -> Unit,
    onMapTouchChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnGesture by rememberUpdatedState(onGesture)
    val latestOnTouchChange by rememberUpdatedState(onMapTouchChange)
    var mapGeneration by remember { mutableIntStateOf(0) }
    val mapView = remember(context, mapGeneration) { ShipperGestureMapView(context).apply { onCreate(null) } }
    var map by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember(mapView) { mutableStateOf(false) }
    var driverMarker by remember(mapView) { mutableStateOf<Marker?>(null) }
    var usingLoadingStyle by remember(mapView) { mutableStateOf(true) }
    var mapError by remember(mapView) { mutableStateOf<String?>(null) }
    var probing by remember(mapView) { mutableStateOf(true) }
    var retryRequest by remember(mapView) { mutableIntStateOf(0) }

    DisposableEffect(mapView) {
        mapView.onTouchChange = { touched ->
            if (touched) { latestOnGesture(); map?.cancelTransitions() }
            latestOnTouchChange(touched)
        }
        onDispose { mapView.onTouchChange = {}; latestOnTouchChange(false) }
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

    // Marker đánh số rõ ràng: Số 1 (Quán - xanh dương) và Số 2 (Khách - đỏ)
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
                    mapError = "Không kết nối được máy chủ bản đồ. Kiểm tra Internet hoặc DNS trên điện thoại."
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
                val bottomMargin = (context.resources.displayMetrics.density * 96).toInt()
                readyMap.uiSettings.setAttributionMargins(8, 8, 8, bottomMargin)
                readyMap.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) latestOnGesture()
                }
                readyMap.setStyle(SHIPPER_MAP_LOADING_STYLE) {
                    if (active) { styleReady = true; map = readyMap }
                }
            }
        }
        onDispose { active = false; map = null; styleReady = false }
    }

    LaunchedEffect(mapView) {
        delay(10_000)
        if (map == null && mapError == null) {
            mapError = "Không khởi tạo được bản đồ trên thiết bị này."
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
                )
                    .execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        probing = false
        if (reachable) {
            usingLoadingStyle = false
            styleReady = false
            readyMap.setStyle(SHIPPER_MAP_STYLE_URL) {
                if (!usingLoadingStyle) { styleReady = true; mapError = null }
            }
        } else {
            mapError = "Không kết nối được máy chủ bản đồ. Kiểm tra Internet hoặc DNS trên điện thoại."
        }
    }

    LaunchedEffect(map, usingLoadingStyle, probing, styleReady) {
        if (map != null && !usingLoadingStyle && !probing && !styleReady) {
            delay(10_000)
            if (!styleReady && !usingLoadingStyle) {
                mapError = "Bản đồ tải quá lâu. Kiểm tra Internet hoặc DNS trên điện thoại."
                usingLoadingStyle = true
                map?.setStyle(SHIPPER_MAP_LOADING_STYLE) { styleReady = true }
            }
        }
    }

    // Vẽ đường tuyến và đặt đầy đủ Marker số ① (Quán), số ② (Khách), và chấm xanh tài xế (nếu có)
    LaunchedEffect(map, styleReady, restaurantPoint, restaurantLabel, customerPoint, customerLabel, route) {
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        readyMap.removeAnnotations()
        if (route.size > 1) {
            readyMap.addPolyline(PolylineOptions().addAll(route).color(android.graphics.Color.WHITE).width(16f))
            readyMap.addPolyline(PolylineOptions().addAll(route).color(android.graphics.Color.rgb(33, 89, 188)).width(9f))
        }
        if (restaurantPoint != null) {
            readyMap.addMarker(
                MarkerOptions()
                    .position(restaurantPoint)
                    .title(restaurantLabel)
                    .icon(restaurantPinIcon)
            )
        }
        if (customerPoint != null) {
            readyMap.addMarker(
                MarkerOptions()
                    .position(customerPoint)
                    .title(customerLabel)
                    .icon(customerPinIcon)
            )
        }
        driverMarker = if (current != null) {
            readyMap.addMarker(MarkerOptions().position(current).title("Vị trí tài xế").icon(driverIcon))
        } else {
            null
        }
    }

    LaunchedEffect(map, styleReady, current, driverMarker) {
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady || current == null) return@LaunchedEffect
        val marker = driverMarker
        if (marker != null) {
            marker.position = current
            readyMap.updateMarker(marker)
        } else {
            driverMarker = readyMap.addMarker(MarkerOptions().position(current).title("Vị trí tài xế").icon(driverIcon))
        }
    }

    LaunchedEffect(map, styleReady, current, followDriver, recenterRequest) {
        val readyMap = map ?: return@LaunchedEffect
        if (styleReady && followDriver && current != null) {
            readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(current, 15.5), 500)
        }
    }

    // Tự động cân khung nhìn để hiển thị trọn vẹn cả điểm ① Quán và ② Khách ngay khi mở đơn!
    LaunchedEffect(map, styleReady, fitRouteRequest, restaurantPoint, customerPoint, route.size) {
        val readyMap = map ?: return@LaunchedEffect
        if (!styleReady || followDriver) return@LaunchedEffect
        val pts = buildList {
            restaurantPoint?.let(::add)
            customerPoint?.let(::add)
            route.forEach(::add)
        }
        if (pts.size >= 2) {
            val builder = LatLngBounds.Builder()
            pts.forEach { builder.include(it) }
            val bounds = runCatching { builder.build() }.getOrNull()
            if (bounds != null) {
                val padH = (context.resources.displayMetrics.density * 52).toInt()
                val padTop = (context.resources.displayMetrics.density * 70).toInt()
                val padBottom = (context.resources.displayMetrics.density * 118).toInt()
                runCatching {
                    readyMap.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, padH, padTop, padH, padBottom), 600)
                }.onFailure {
                    readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(fallbackCenter, 14.5), 500)
                }
            }
        } else {
            readyMap.animateCamera(CameraUpdateFactory.newLatLngZoom(pts.firstOrNull() ?: fallbackCenter, 15.0), 500)
        }
    }

    Box(modifier = modifier.background(Color(0xFFE8F0FA))) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (mapError != null) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(20.dp),
                shape = RoundedCornerShape(16.dp), color = Color.White, shadowElevation = 4.dp
            ) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Chưa tải được bản đồ", color = MapInk, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(mapError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Color(0xFF66758A))
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { if (map == null) mapGeneration++ else retryRequest++ }) { Text("Thử lại") }
                }
            }
        } else if (probing || !styleReady) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = MapBlue)
        }
    }
}

/** Give the native map exclusive ownership until the finger leaves the gesture. */
internal class ShipperGestureMapView(context: Context) : MapView(context) {
    var onTouchChange: (Boolean) -> Unit = {}
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouchChange(true)
        if (event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
            onTouchChange(false)
        }
        return handled
    }
}

@Composable
private fun MapAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = Color.White, shadowElevation = 4.dp) {
        IconButton(onClick = onClick, modifier = Modifier.size(46.dp)) {
            Icon(icon, contentDescription = label, tint = MapBlue)
        }
    }
}

@Composable
private fun MapMessage(modifier: Modifier, title: String, detail: String, onRetry: (() -> Unit)?) {
    Box(modifier = modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xFFE8F0FA)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(20.dp)) {
            Icon(Icons.Default.MyLocation, contentDescription = null, tint = MapBlue, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, color = MapInk, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Color(0xFF66758A))
            if (onRetry != null) {
                Spacer(Modifier.height(10.dp))
                Button(onClick = onRetry) { Text("Thử lại") }
            }
        }
    }
}
