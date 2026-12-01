package com.example.dacs_3_composer.feature.shipper.dashboard

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.ValueEventListener
import com.google.firebase.database.ktx.database
import com.google.firebase.ktx.Firebase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.dacs_3_composer.feature.shipper.earnings.completionDate
import java.time.LocalDate
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.text.SimpleDateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

private data class DriverStatus(val isAvailable: Boolean = false)

/**
 * Pure filtering helpers so Shipper NEVER treats unassigned orders (`shipperId == ""`)
 * or orders owned by another driver as their own active delivery.
 * Supports Batch Delivery up to 2 concurrent active orders (`MAX_BATCH_ACTIVE_ORDERS`).
 */
internal const val MAX_BATCH_ACTIVE_ORDERS = 2

internal fun resolveActiveDeliveryOrders(orders: List<Order>, currentShipperId: String): List<Order> {
    if (currentShipperId.isBlank()) return emptyList()
    return orders.filter { o ->
        o.shipperId == currentShipperId && o.status in setOf(OrderStatus.ACCEPTED.name, OrderStatus.SHIPPING.name)
    }.take(MAX_BATCH_ACTIVE_ORDERS)
}

internal fun resolveActiveDeliveryOrder(orders: List<Order>, currentShipperId: String): Order? {
    return resolveActiveDeliveryOrders(orders, currentShipperId).firstOrNull()
}

internal fun resolveHistoryOrders(orders: List<Order>, currentShipperId: String): List<Order> {
    if (currentShipperId.isBlank()) return emptyList()
    return orders.filter { o ->
        o.shipperId == currentShipperId && o.status in setOf(OrderStatus.COMPLETED.name, OrderStatus.CANCELLED.name)
    }
}

internal fun resolveSelectedPreviewOrder(availableOrders: List<Order>, selectedOrderId: String?): Order? {
    if (availableOrders.isEmpty()) return null
    if (!selectedOrderId.isNullOrBlank()) {
        availableOrders.firstOrNull { it.id == selectedOrderId }?.let { return it }
    }
    return availableOrders.first()
}

class ShipperViewModel : ViewModel() {

    private val auth = FirebaseAuth.getInstance()
    private val realtimeDb = Firebase.database.getReference("tracking")
    private val dispatchEventsRef = Firebase.database.getReference("dispatch_events").child("available_orders")
    private var dispatchEventListener: ValueEventListener? = null

    private val _isReadyToWork = MutableStateFlow(false)
    val isReadyToWork: StateFlow<Boolean> = _isReadyToWork.asStateFlow()

    private val _availableOrders = MutableStateFlow<List<Order>>(emptyList())
    val availableOrders: StateFlow<List<Order>> = _availableOrders.asStateFlow()

    private val _acceptingOrderId = MutableStateFlow<String?>(null)
    val acceptingOrderId: StateFlow<String?> = _acceptingOrderId.asStateFlow()

    private val _dispatchNotice = MutableStateFlow<String?>(null)
    val dispatchNotice: StateFlow<String?> = _dispatchNotice.asStateFlow()

    fun clearDispatchNotice() {
        _dispatchNotice.value = null
    }

    private val _activeDeliveryOrders = MutableStateFlow<List<Order>>(emptyList())
    val activeDeliveryOrders: StateFlow<List<Order>> = _activeDeliveryOrders.asStateFlow()

    private val _activeDeliveryOrder = MutableStateFlow<Order?>(null)
    val activeDeliveryOrder: StateFlow<Order?> = _activeDeliveryOrder.asStateFlow()

    private val _historyOrders = MutableStateFlow<List<Order>>(emptyList())
    val historyOrders: StateFlow<List<Order>> = _historyOrders.asStateFlow()
    private val _historyLoading = MutableStateFlow(true)
    val historyLoading = _historyLoading.asStateFlow()
    private val _historyError = MutableStateFlow<String?>(null)
    val historyError = _historyError.asStateFlow()
    private val historyMutex = Mutex()
    private var historyLoaded = false

    private val _currentShipperLocation = MutableStateFlow<Map<String, Double>?>(null)
    val currentShipperLocation: StateFlow<Map<String, Double>?> = _currentShipperLocation.asStateFlow()

    private val _routePoints = MutableStateFlow<List<GeoPoint>>(emptyList())
    val routePoints: StateFlow<List<GeoPoint>> = _routePoints.asStateFlow()

    private val _previewRoutePoints = MutableStateFlow<List<GeoPoint>>(emptyList())
    val previewRoutePoints: StateFlow<List<GeoPoint>> = _previewRoutePoints.asStateFlow()

    private val _isUpdatingOrderStatus = MutableStateFlow(false)
    val isUpdatingOrderStatus: StateFlow<Boolean> = _isUpdatingOrderStatus.asStateFlow()

    private val _lastLocationUpdatedAtMs = MutableStateFlow(0L)
    val lastLocationUpdatedAtMs: StateFlow<Long> = _lastLocationUpdatedAtMs.asStateFlow()

    private var routeFetchJob: Job? = null
    private var previewRouteFetchJob: Job? = null

    // Cache tuyến đường theo tọa độ làm tròn (~11m) để tránh gọi lặp lại OSRM demo công cộng
    private val routeMemoryCache = LinkedHashMap<String, List<GeoPoint>>(32, 0.75f, true)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .writeTimeout(3500, TimeUnit.MILLISECONDS)
        .build()

    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null
    private var currentTrackingOrderId: String? = null

    val todayIncomeStr: StateFlow<String> = _historyOrders.map { list ->
        try {
            val today = LocalDate.now()
            val totalToday = list.filter { order ->
                order.status == OrderStatus.COMPLETED.name && completionDate(order) == today
            }.sumOf { order -> order.effectiveDriverEarning() }
            "${NumberFormat.getNumberInstance(Locale("vi", "VN")).format(totalToday.toLong())}đ"
        } catch (e: Exception) { "0đ" }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = "0đ"
    )

    val completedOrdersCountStr: StateFlow<String> = _historyOrders.map { list ->
        list.count { it.status == OrderStatus.COMPLETED.name }.toString()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = "0"
    )

    private var availableOrdersJob: Job? = null
    private var activeOrderJob: Job? = null
    private var historyOrdersJob: Job? = null

    var isLoading by mutableStateOf(false)
        private set

    val currentShipperId: String
        get() = auth.currentUser?.uid ?: ""

    init {
        observeShipperStatus()
        // 🌟 FIX 1: Tự động kích hoạt lắng nghe Đơn hàng đang giao và Lịch sử ngay khi khởi tạo ViewModel
        startAllListeners()
    }

    fun startAllListeners() {
        val uid = currentShipperId
        if (uid.isNotBlank()) {
            listenToMyOrdersUnified()
        }
    }

    fun fetchOSRMRoute(startLat: Double, startLng: Double, endLat: Double, endLng: Double) {
        routeFetchJob?.cancel()
        val cacheKey = String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", startLat, startLng, endLat, endLng)
        synchronized(routeMemoryCache) {
            routeMemoryCache[cacheKey]?.let { cached ->
                _routePoints.value = cached
                return
            }
        }
        routeFetchJob = viewModelScope.launch(Dispatchers.IO) {
            _routePoints.value = requestRoutePoints(cacheKey, startLat, startLng, endLat, endLng)
        }
    }

    /**
     * Tải tuyến đường xem trước ① Quán -> ② Khách trên bản đồ tổng quan.
     * Hủy ngay request cũ và xóa tuyến cũ tức thì khi tài xế chuyển sang đơn khác
     * để không bao giờ còn lưu tuyến hoặc điểm khách của đơn trước đó.
     */
    fun fetchPreviewOSRMRoute(startLat: Double, startLng: Double, endLat: Double, endLng: Double) {
        previewRouteFetchJob?.cancel()
        val cacheKey = String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", startLat, startLng, endLat, endLng)
        synchronized(routeMemoryCache) {
            routeMemoryCache[cacheKey]?.let { cached ->
                _previewRoutePoints.value = cached
                return
            }
        }
        // Xóa tuyến cũ ngay để tránh hiển thị tuyến của đơn trước trong lúc chờ OSRM
        _previewRoutePoints.value = emptyList()
        previewRouteFetchJob = viewModelScope.launch(Dispatchers.IO) {
            val pts = requestRoutePoints(cacheKey, startLat, startLng, endLat, endLng)
            _previewRoutePoints.value = pts
        }
    }

    private fun requestRoutePoints(
        cacheKey: String,
        startLat: Double,
        startLng: Double,
        endLat: Double,
        endLng: Double
    ): List<GeoPoint> {
        val serverUrls = listOf(
            "https://router.project-osrm.org/route/v1/driving/${startLng},${startLat};${endLng},${endLat}?overview=full&geometries=polyline",
            "https://routing.openstreetmap.de/routed-car/route/v1/driving/${startLng},${startLat};${endLng},${endLat}?overview=full&geometries=polyline"
        )

        for ((index, url) in serverUrls.withIndex()) {
            try {
                val request = Request.Builder().url(url).build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val responseData = response.body?.string() ?: return@use
                    val jsonObject = JSONObject(responseData)
                    if (jsonObject.optString("code", "") != "Ok") return@use

                    val routes = jsonObject.getJSONArray("routes")
                    if (routes.length() == 0) return@use

                    val geometry = routes.getJSONObject(0).getString("geometry")
                    val decodedPoints = decodePolylineToGeoPoints(geometry)

                    if (decodedPoints.isNotEmpty()) {
                        synchronized(routeMemoryCache) {
                            if (routeMemoryCache.size > 50) {
                                routeMemoryCache.keys.firstOrNull()?.let { routeMemoryCache.remove(it) }
                            }
                            routeMemoryCache[cacheKey] = decodedPoints
                        }
                        return decodedPoints
                    }
                }
            } catch (e: Exception) {
                Log.w("OSRM", "Routing fallback notice (server ${index + 1}): ${e.message}")
            }
        }

        // Fallback an toàn: vẽ đường nối trực tiếp nếu dịch vụ định tuyến công cộng quá hạn / gián đoạn
        // Lưu ý: phí giao hàng đã chốt trên đơn tuyệt đối KHÔNG thay đổi theo tuyến hiển thị!
        return listOf(GeoPoint(startLat, startLng), GeoPoint(endLat, endLng))
    }

    fun clearPreviewRoute() {
        previewRouteFetchJob?.cancel()
        _previewRoutePoints.value = emptyList()
    }

    private fun decodePolylineToGeoPoints(encoded: String): List<GeoPoint> {
        val poly = ArrayList<GeoPoint>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lng = 0

        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or (b and 0x1f shl shift)
                shift += 5
            } while (b >= 0x20)
            val dlat = if (result and 1 != 0) (result ushr 1).inv() else result ushr 1
            lat += dlat

            shift = 0
            result = 0
            do {
                b = encoded[index++].code - 63
                result = result or (b and 0x1f shl shift)
                shift += 5
            } while (b >= 0x20)
            val dlng = if (result and 1 != 0) (result ushr 1).inv() else result ushr 1
            lng += dlng

            val pLat = lat.toDouble() / 1E5
            val pLng = lng.toDouble() / 1E5
            poly.add(GeoPoint(pLat, pLng))
        }
        return poly
    }

    fun clearRoute() {
        _routePoints.value = emptyList()
    }

    @SuppressLint("MissingPermission")
    fun fetchCurrentLocationOnce(context: Context) {
        try {
            val client = LocationServices.getFusedLocationProviderClient(context)
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { location ->
                    if (location != null) {
                        _currentShipperLocation.value = mapOf(
                            "lat" to location.latitude,
                            "lng" to location.longitude
                        )
                    }
                }
                .addOnFailureListener { e -> e.printStackTrace() }
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun observeShipperStatus() {
        val uid = currentShipperId
        if (uid.isBlank()) return
        viewModelScope.launch {
            // Tải trạng thái 1 lần lúc mở app (không gọi lặp /drivers/me mỗi 5s gây tắc mạng)
            runCatching { FoodHubClient.get<DriverStatus>("drivers", "me") }
                .onSuccess {
                    _isReadyToWork.value = it.isAvailable
                    val activeCount = _activeDeliveryOrders.value.size
                    if (it.isAvailable || activeCount == 1) {
                        startListeningAvailableOrders()
                    } else {
                        stopListeningAvailableOrders()
                    }
                }
                .onFailure { Log.e("ShipperVM", "Không tải được trạng thái MySQL: ${it.message}") }
        }
    }

    fun toggleWorkStatus(isReady: Boolean) {
        val uid = currentShipperId.ifBlank { return }
        viewModelScope.launch {
            try {
                FoodHubClient.update("drivers", "me", mapOf("isAvailable" to isReady))
                _isReadyToWork.value = isReady
                if (isReady) {
                    startListeningAvailableOrders()
                } else {
                    stopListeningAvailableOrders()
                }
            } catch (e: Exception) {
                _dispatchNotice.value = FoodHubClient.extractReadableError(e, "Không thể đổi trạng thái làm việc.")
            }
        }
    }

    fun refreshAvailableOrdersNow() {
        viewModelScope.launch {
            runCatching { FoodHubClient.list<Order>("orders/available") }
                .onSuccess { _availableOrders.value = it }
                .onFailure { Log.e("ShipperVM", "Lỗi làm mới đơn trống: ${it.message}") }
        }
    }

    private fun startListeningAvailableOrders() {
        // Lắng nghe tín hiệu thời gian thực qua Firebase RTDB: hễ 1 tài xế khác vừa nhận đơn là loại ngay đơn đó khỏi danh sách!
        if (dispatchEventListener == null) {
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val claimedId = snapshot.child("lastClaimedOrderId").getValue(String::class.java).orEmpty()
                    if (claimedId.isNotBlank()) {
                        _availableOrders.value = _availableOrders.value.filterNot { it.id == claimedId }
                    }
                    refreshAvailableOrdersNow()
                }
                override fun onCancelled(error: DatabaseError) {}
            }
            dispatchEventListener = listener
            runCatching { dispatchEventsRef.addValueEventListener(listener) }
        }

        if (availableOrdersJob?.isActive == true) return
        // Đồng bộ dự phòng mỗi 8 giây (nhận đơn/loại đơn đã được đồng bộ tức thì qua Firebase RTDB ở trên)
        availableOrdersJob = viewModelScope.launch {
            while (true) {
                runCatching { FoodHubClient.list<Order>("orders/available") }
                    .onSuccess { _availableOrders.value = it }
                    .onFailure { Log.e("ShipperVM", "Lỗi tải đơn trống: ${it.message}") }
                delay(8_000)
            }
        }
    }

    private fun stopListeningAvailableOrders() {
        dispatchEventListener?.let { listener ->
            runCatching { dispatchEventsRef.removeEventListener(listener) }
        }
        dispatchEventListener = null
        availableOrdersJob?.cancel()
        availableOrdersJob = null
        _availableOrders.value = emptyList()
    }

    /**
     * Gộp chung tải đơn đang giao + lịch sử vào 1 vòng lặp duy nhất (giảm 66% số request GET /orders!).
     * Tần suất thích ứng: 5 giây khi đang giao đơn, 15 giây khi rảnh.
     */
    private fun listenToMyOrdersUnified() {
        val uid = currentShipperId.ifBlank { return }
        if (activeOrderJob?.isActive == true) return
        activeOrderJob = viewModelScope.launch {
            while (true) {
                loadMyOrders(showLoading = !historyLoaded)
                val intervalMs = if (_activeDeliveryOrder.value != null) 5_000L else 15_000L
                delay(intervalMs)
            }
        }
    }

    fun refreshEarnings() { viewModelScope.launch { loadMyOrders(showLoading = true) } }

    private suspend fun loadMyOrders(showLoading: Boolean = false) = historyMutex.withLock {
        _historyLoading.value = showLoading || !historyLoaded
        try {
            val allOrders = FoodHubClient.list<Order>("orders")
            val activeList = resolveActiveDeliveryOrders(allOrders, currentShipperId)
            _activeDeliveryOrders.value = activeList
            _activeDeliveryOrder.value = activeList.firstOrNull()
            if (activeList.isEmpty() && currentTrackingOrderId != null && currentTrackingOrderId != "HEATING_MAP_PREVIEW") {
                stopLocationUpdates()
            }
            // Ghép đơn (Batch Delivery): khi đang giữ 1/2 đơn vẫn bật quét đơn chờ gần tuyến; đủ 2/2 thì tạm dừng quét
            if (activeList.size == 1) {
                startListeningAvailableOrders()
            } else if (activeList.size >= MAX_BATCH_ACTIVE_ORDERS) {
                stopListeningAvailableOrders()
            }
            _historyOrders.value = resolveHistoryOrders(allOrders, currentShipperId)
            _historyError.value = null
            historyLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            _historyError.value = "Không tải được thu nhập. Hãy kiểm tra kết nối và thử lại."
            Log.e("ShipperVM", "Lỗi tải đơn của tài xế", e)
        } finally {
            _historyLoading.value = false
        }
    }

    /**
     * Cập nhật trạng thái chuyến giao mà shipper ĐÃ nhận (ACCEPTED -> SHIPPING -> COMPLETED).
     * Hỗ trợ ghép tối đa 2 đơn: khi hoàn tất 1 đơn, giữ nguyên đơn ghép còn lại (nếu có) và
     * KHÔNG bao giờ tự động nhận đơn chờ tiếp theo.
     */
    fun updateActiveOrderStatus(
        orderId: String,
        targetStatus: String,
        proofImageUrl: String? = null,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (_isUpdatingOrderStatus.value) return
        viewModelScope.launch {
            _isUpdatingOrderStatus.value = true
            try {
                val payload = mutableMapOf<String, Any>("status" to targetStatus)
                if (!proofImageUrl.isNullOrBlank()) {
                    payload["proofImageUrl"] = proofImageUrl
                }
                FoodHubClient.update("orders", orderId, payload)
                FoodHubClient.invalidateCache("orders", "drivers")

                if (targetStatus == OrderStatus.COMPLETED.name || targetStatus == OrderStatus.CANCELLED.name) {
                    val remaining = _activeDeliveryOrders.value.filterNot { it.id == orderId }
                    _activeDeliveryOrders.value = remaining
                    _activeDeliveryOrder.value = remaining.firstOrNull()
                    if (remaining.isEmpty()) {
                        stopLocationUpdates()
                        clearRoute()
                    }
                }

                loadMyOrders(showLoading = false)

                // Đồng bộ lại trạng thái sẵn sàng của tài xế (backend tự chuyển về available khi hoàn tất hết đơn)
                runCatching { FoodHubClient.get<DriverStatus>("drivers", "me") }
                    .onSuccess { status ->
                        _isReadyToWork.value = status.isAvailable
                        if (status.isAvailable || _activeDeliveryOrders.value.size == 1) {
                            startListeningAvailableOrders()
                            refreshAvailableOrdersNow()
                        } else {
                            stopListeningAvailableOrders()
                        }
                    }

                onSuccess()
            } catch (e: Exception) {
                val readable = FoodHubClient.extractReadableError(e, "Không thể cập nhật trạng thái đơn hàng.")
                _dispatchNotice.value = readable
                onError(readable)
            } finally {
                _isUpdatingOrderStatus.value = false
            }
        }
    }

    fun acceptOrder(orderId: String, onAccepted: (String) -> Unit = {}) {
        val uid = currentShipperId.ifBlank { return }
        if (_acceptingOrderId.value != null) return
        viewModelScope.launch {
            _acceptingOrderId.value = orderId
            isLoading = true
            try {
                val response = FoodHubClient.api.create("deliveries/$orderId/accept", JsonObject())
                if (!response.isSuccessful) {
                    val apiErr = FoodHubClient.parseApiException(response.code(), response.errorBody()?.string())
                    if (response.code() == 409 && apiErr.errorCode == "ORDER_ALREADY_TAKEN_OR_UNAVAILABLE") {
                        _availableOrders.value = _availableOrders.value.filterNot { it.id == orderId }
                        refreshAvailableOrdersNow()
                    }
                    _dispatchNotice.value = apiErr.message
                    return@launch
                }

                // Nhận đơn thành công -> xóa cache đơn cũ, loại ngay khỏi danh sách đơn chờ và phát tín hiệu thời gian thực tới các shipper khác
                FoodHubClient.invalidateCache("orders", "drivers")
                _availableOrders.value = _availableOrders.value.filterNot { it.id == orderId }
                runCatching {
                    dispatchEventsRef.setValue(
                        mapOf(
                            "lastClaimedOrderId" to orderId,
                            "claimedBy" to uid,
                            "updatedAt" to System.currentTimeMillis()
                        )
                    )
                }
                // Tải ngay danh sách đơn đang giao (hỗ trợ ghép tối đa 2 đơn gần tuyến)
                var activeCount = 1
                runCatching { FoodHubClient.list<Order>("orders") }
                    .onSuccess { list ->
                        val activeList = resolveActiveDeliveryOrders(list, uid)
                        _activeDeliveryOrders.value = activeList
                        _activeDeliveryOrder.value = activeList.firstOrNull()
                        activeCount = activeList.size
                    }
                if (activeCount >= MAX_BATCH_ACTIVE_ORDERS) {
                    stopListeningAvailableOrders()
                    _dispatchNotice.value = "Ghép đơn 2/2 thành công! Cả hai chuyến giao đã sẵn sàng."
                } else {
                    startListeningAvailableOrders()
                    _dispatchNotice.value = "Nhận đơn thành công! Bạn có thể ghép thêm tối đa 1 đơn gần tuyến."
                }
                onAccepted(orderId)
            } catch (e: Exception) {
                Log.e("ShipperVM", "Nhận đơn thất bại: ${e.message}")
                _dispatchNotice.value = FoodHubClient.extractReadableError(e, "Không thể nhận đơn lúc này. Vui lòng thử lại.")
                refreshAvailableOrdersNow()
            } finally {
                _acceptingOrderId.value = null
                isLoading = false
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startLocationUpdates(context: Context, orderId: String) {
        if (currentTrackingOrderId == orderId) return
        stopLocationUpdates()

        currentTrackingOrderId = orderId
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)

        // Giới hạn tần suất cập nhật GPS hợp lý (8 giây / tối thiểu 10m) để giảm tiêu hao pin (Stage 6.1)
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 8_000L)
            .setMinUpdateIntervalMillis(5_000L)
            .setMinUpdateDistanceMeters(10f)
            .build()

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                val lastLocation = locationResult.lastLocation ?: return
                val nowMs = System.currentTimeMillis()
                val coordinates = mapOf(
                    "lat" to lastLocation.latitude,
                    "lng" to lastLocation.longitude
                )
                _currentShipperLocation.value = coordinates
                _lastLocationUpdatedAtMs.value = nowMs

                if (currentTrackingOrderId == orderId && orderId != "HEATING_MAP_PREVIEW") {
                    val targetIds = (_activeDeliveryOrders.value.map { it.id } + orderId)
                        .filter { it.isNotBlank() && it != "HEATING_MAP_PREVIEW" }
                        .distinct()
                    val payload = mapOf(
                        "lat" to lastLocation.latitude,
                        "lng" to lastLocation.longitude,
                        "updatedAt" to nowMs
                    )
                    targetIds.forEach { targetId ->
                        try {
                            realtimeDb.child(targetId).setValue(payload)
                        } catch (e: Exception) { e.printStackTrace() }
                    }
                }
            }
        }

        try {
            fusedLocationClient?.requestLocationUpdates(
                locationRequest,
                locationCallback!!,
                Looper.getMainLooper()
            )
        } catch (e: Exception) { e.printStackTrace() }
    }

    fun stopLocationUpdates() {
        try {
            if (fusedLocationClient != null && locationCallback != null) {
                fusedLocationClient?.removeLocationUpdates(locationCallback!!)
            }
        } catch (e: Exception) { e.printStackTrace() }
        currentTrackingOrderId = null
    }

    override fun onCleared() {
        super.onCleared()
        stopLocationUpdates()
        stopListeningAvailableOrders()
        activeOrderJob?.cancel()
        historyOrdersJob?.cancel()
        routeFetchJob?.cancel()
        previewRouteFetchJob?.cancel()
    }
}
