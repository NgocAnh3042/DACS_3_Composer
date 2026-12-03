package com.example.dacs_3_composer.feature.customer.common

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.NotificationItem
import com.example.dacs_3_composer.core.model.ReorderPreviewDto
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.UserAddress
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import com.example.dacs_3_composer.feature.shared.location.UserLocationCache
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SessionDeliveryAddress(
    val id: String? = null,
    val label: String = "",
    val receiverName: String = "",
    val receiverPhone: String = "",
    val addressLine: String = "",
    val addressDetail: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val source: DeliveryAddressSource = DeliveryAddressSource.ACCOUNT_DEFAULT
) {
    val displayTitle: String
        get() = label.ifBlank {
            when (source) {
                DeliveryAddressSource.GPS_ONCE -> "Vị trí hiện tại"
                DeliveryAddressSource.TEMPORARY_MAP -> "Địa chỉ chọn trên bản đồ"
                else -> "Địa chỉ nhận hàng"
            }
        }

    val displayFullAddress: String
        get() = when {
            addressDetail.isNotBlank() && addressDetail != addressLine && addressLine.isNotBlank() ->
                "$addressDetail, $addressLine"
            addressLine.isNotBlank() -> addressLine
            addressDetail.isNotBlank() -> addressDetail
            else -> ""
        }

    val hasValidCoordinates: Boolean
        get() = DeliveryEstimate.isValidCoordinate(latitude, longitude)
}

data class CustomerSessionUiState(
    val activeUid: String = "",
    val savedAddresses: List<UserAddress> = emptyList(),
    val defaultAddress: UserAddress? = null,
    val sessionAddress: SessionDeliveryAddress? = null,
    val deviceGps: Pair<Double, Double>? = null,
    val addressVersion: Long = 0L,
    val addressesLoading: Boolean = false,
    val favoriteStores: List<RestaurantDetail> = emptyList(),
    val favoriteStoreIds: Set<String> = emptySet(),
    val favoritesLoading: Boolean = false,
    val favoritesError: String? = null,
    val unreadNotificationCount: Int = 0
) {
    val activeCoordinates: Pair<Double, Double>?
        get() = when {
            sessionAddress?.hasValidCoordinates == true -> sessionAddress.latitude!! to sessionAddress.longitude!!
            defaultAddress != null && DeliveryEstimate.isValidCoordinate(defaultAddress.latitude, defaultAddress.longitude) ->
                defaultAddress.latitude to defaultAddress.longitude
            else -> deviceGps
        }

    val activeAddressLabel: String
        get() = sessionAddress?.displayFullAddress?.ifBlank { sessionAddress.displayTitle }
            ?: defaultAddress?.address?.ifBlank { defaultAddress.addressDetail }
            ?: if (deviceGps != null) "Vị trí hiện tại" else "Chọn địa chỉ giao hàng"
}

/**
 * Shared customer session context scoped to `MainRouteContainerUser`.
 * - Strictly isolates delivery address, favorites, and notification badge per Firebase UID.
 * - Clearly separates session selected delivery address, account default address, and device GPS.
 * - Never silently overwrites a chosen session address with GPS or mutates default address on one-time choice.
 */
class CustomerSessionViewModel(
    private val uidProvider: () -> String? = {
        runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
    },
    private val attachAuthListener: Boolean = true
) : ViewModel() {

    private val _uiState = MutableStateFlow(CustomerSessionUiState())
    val uiState: StateFlow<CustomerSessionUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null

    private val authListener: FirebaseAuth.AuthStateListener? = if (attachAuthListener) {
        FirebaseAuth.AuthStateListener { auth -> onAccountChanged(auth.currentUser?.uid) }
    } else null

    init {
        if (attachAuthListener) {
            authListener?.let { runCatching { FirebaseAuth.getInstance().addAuthStateListener(it) } }
        }
        onAccountChanged(uidProvider())
    }

    override fun onCleared() {
        if (attachAuthListener) {
            authListener?.let { runCatching { FirebaseAuth.getInstance().removeAuthStateListener(it) } }
        }
        super.onCleared()
    }

    fun onAccountChanged(newUid: String?) {
        val cleanUid = newUid?.trim().orEmpty()
        if (cleanUid == _uiState.value.activeUid && (cleanUid.isNotEmpty() || _uiState.value.sessionAddress == null)) {
            return
        }
        refreshJob?.cancel()
        UserLocationCache.cachedCoordinates = null
        if (cleanUid.isEmpty()) {
            _uiState.value = CustomerSessionUiState()
            return
        }
        _uiState.value = CustomerSessionUiState(activeUid = cleanUid)
        refreshSessionData()
    }

    fun refreshSessionData() {
        val uid = _uiState.value.activeUid.ifBlank { uidProvider()?.trim().orEmpty() }
        if (uid.isBlank()) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            launch { loadSavedAddresses() }
            launch { loadFavorites() }
            launch { refreshUnreadNotifications() }
        }
    }

    fun loadSavedAddresses() {
        val expectedUid = _uiState.value.activeUid
        if (expectedUid.isBlank()) return
        _uiState.update { it.copy(addressesLoading = true) }
        viewModelScope.launch {
            runCatching { FoodHubClient.list<UserAddress>("addresses") }
                .onSuccess { list ->
                    if (_uiState.value.activeUid != expectedUid) return@onSuccess
                    val def = list.firstOrNull { it.isDefault } ?: list.firstOrNull()
                    _uiState.update { cur ->
                        // Keep explicit user session choice if still valid; otherwise initialize from account default
                        val nextSession = when {
                            cur.sessionAddress == null && def != null -> def.toSessionAddress(DeliveryAddressSource.ACCOUNT_DEFAULT)
                            cur.sessionAddress?.source == DeliveryAddressSource.ACCOUNT_DEFAULT && def != null ->
                                def.toSessionAddress(DeliveryAddressSource.ACCOUNT_DEFAULT)
                            cur.sessionAddress?.source == DeliveryAddressSource.SAVED_ADDRESS -> {
                                val refreshedMatch = list.firstOrNull { it.id == cur.sessionAddress.id }
                                refreshedMatch?.toSessionAddress(DeliveryAddressSource.SAVED_ADDRESS)
                                    ?: def?.toSessionAddress(DeliveryAddressSource.ACCOUNT_DEFAULT)
                            }
                            else -> cur.sessionAddress
                        }
                        syncLocationCache(nextSession, def, cur.deviceGps)
                        cur.copy(
                            savedAddresses = list,
                            defaultAddress = def,
                            sessionAddress = nextSession,
                            addressVersion = cur.addressVersion + 1,
                            addressesLoading = false
                        )
                    }
                }
                .onFailure {
                    Log.w("CustomerSessionVM", "Không tải được danh sách địa chỉ: ${it.message}")
                    _uiState.update { cur -> cur.copy(addressesLoading = false) }
                }
        }
    }

    /**
     * Select a saved address for the current session ONLY (does not silently change account default).
     */
    fun selectSavedAddressForSession(address: UserAddress) {
        val next = address.toSessionAddress(DeliveryAddressSource.SAVED_ADDRESS)
        _uiState.update { cur ->
            syncLocationCache(next, cur.defaultAddress, cur.deviceGps)
            cur.copy(sessionAddress = next, addressVersion = cur.addressVersion + 1)
        }
    }

    /**
     * Set a one-time address picked on the map without modifying the account default address.
     */
    fun selectTemporaryMapAddress(
        addressLine: String,
        addressDetail: String,
        latitude: Double,
        longitude: Double,
        receiverName: String = "",
        receiverPhone: String = ""
    ) {
        val next = SessionDeliveryAddress(
            id = null,
            label = "Giao một lần",
            receiverName = receiverName,
            receiverPhone = receiverPhone,
            addressLine = addressLine.trim(),
            addressDetail = addressDetail.trim(),
            latitude = latitude,
            longitude = longitude,
            source = DeliveryAddressSource.TEMPORARY_MAP
        )
        _uiState.update { cur ->
            syncLocationCache(next, cur.defaultAddress, cur.deviceGps)
            cur.copy(sessionAddress = next, addressVersion = cur.addressVersion + 1)
        }
    }

    /**
     * Explicitly switch current session delivery point to device GPS (user initiated).
     */
    fun useDeviceGpsForSession(latitude: Double, longitude: Double, label: String = "Vị trí hiện tại") {
        if (!DeliveryEstimate.isValidCoordinate(latitude, longitude)) return
        val next = SessionDeliveryAddress(
            id = null,
            label = label,
            addressLine = label,
            latitude = latitude,
            longitude = longitude,
            source = DeliveryAddressSource.GPS_ONCE
        )
        _uiState.update { cur ->
            val gps = latitude to longitude
            syncLocationCache(next, cur.defaultAddress, gps)
            cur.copy(deviceGps = gps, sessionAddress = next, addressVersion = cur.addressVersion + 1)
        }
    }

    /**
     * Passive GPS update from OS sensor: updates `deviceGps` only, and NEVER silently overwrites
     * a user-selected saved/default/map session address!
     */
    fun updatePassiveDeviceGps(latitude: Double, longitude: Double) {
        if (!DeliveryEstimate.isValidCoordinate(latitude, longitude)) return
        val gps = latitude to longitude
        _uiState.update { cur ->
            val canAdoptAsSession = CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(cur.sessionAddress?.source) &&
                cur.defaultAddress == null
            val nextSession = if (canAdoptAsSession) {
                SessionDeliveryAddress(
                    label = "Vị trí hiện tại",
                    addressLine = "Vị trí hiện tại",
                    latitude = latitude,
                    longitude = longitude,
                    source = DeliveryAddressSource.GPS_ONCE
                )
            } else cur.sessionAddress
            syncLocationCache(nextSession, cur.defaultAddress, gps)
            cur.copy(deviceGps = gps, sessionAddress = nextSession)
        }
    }

    fun loadFavorites() {
        val expectedUid = _uiState.value.activeUid
        if (expectedUid.isBlank()) return
        _uiState.update { it.copy(favoritesLoading = true, favoritesError = null) }
        viewModelScope.launch {
            val coords = _uiState.value.activeCoordinates
            val filters = if (coords != null) {
                mapOf("lat" to coords.first.toString(), "lng" to coords.second.toString())
            } else emptyMap()
            runCatching { FoodHubClient.list<RestaurantDetail>("favorites", filters) }
                .onSuccess { list ->
                    if (_uiState.value.activeUid != expectedUid) return@onSuccess
                    _uiState.update { cur ->
                        cur.copy(
                            favoriteStores = list,
                            favoriteStoreIds = list.map { it.id }.toSet(),
                            favoritesLoading = false,
                            favoritesError = null
                        )
                    }
                }
                .onFailure { err ->
                    if (_uiState.value.activeUid != expectedUid) return@onFailure
                    _uiState.update { cur ->
                        cur.copy(
                            favoritesLoading = false,
                            favoritesError = FoodHubClient.extractReadableError(err, "Chưa tải được danh sách quán đã lưu.")
                        )
                    }
                }
        }
    }

    fun toggleFavorite(storeId: String, onError: (String) -> Unit = {}) {
        if (storeId.isBlank()) return
        val wasFav = storeId in _uiState.value.favoriteStoreIds
        val targetFav = !wasFav
        _uiState.update { cur ->
            val nextIds = if (targetFav) cur.favoriteStoreIds + storeId else cur.favoriteStoreIds - storeId
            val nextStores = if (targetFav) cur.favoriteStores else cur.favoriteStores.filterNot { it.id == storeId }
            cur.copy(favoriteStoreIds = nextIds, favoriteStores = nextStores)
        }
        viewModelScope.launch {
            runCatching {
                if (targetFav) FoodHubClient.create("favorites", mapOf("restaurantId" to storeId))
                else FoodHubClient.delete("favorites", storeId)
            }.onSuccess {
                FoodHubClient.invalidateCache("favorites")
                loadFavorites()
            }.onFailure { err ->
                _uiState.update { cur ->
                    val rollbackIds = if (wasFav) cur.favoriteStoreIds + storeId else cur.favoriteStoreIds - storeId
                    cur.copy(favoriteStoreIds = rollbackIds)
                }
                onError(FoodHubClient.extractReadableError(err, "Chưa thể cập nhật quán yêu thích."))
            }
        }
    }

    fun refreshUnreadNotifications() {
        val expectedUid = _uiState.value.activeUid
        if (expectedUid.isBlank()) return
        viewModelScope.launch {
            runCatching { FoodHubClient.list<NotificationItem>("notifications") }
                .onSuccess { list ->
                    if (_uiState.value.activeUid != expectedUid) return@onSuccess
                    _uiState.update { it.copy(unreadNotificationCount = list.count { n -> !n.isRead }) }
                }
        }
    }

    fun setUnreadNotificationCount(count: Int) {
        _uiState.update { it.copy(unreadNotificationCount = count.coerceAtLeast(0)) }
    }

    suspend fun fetchReorderPreview(orderId: String): Result<ReorderPreviewDto> {
        return runCatching {
            FoodHubClient.post<ReorderPreviewDto>("orders/$orderId/reorder-preview", emptyMap<String, Any>())
        }
    }

    private fun syncLocationCache(
        session: SessionDeliveryAddress?,
        defaultAddr: UserAddress?,
        gps: Pair<Double, Double>?
    ) {
        UserLocationCache.cachedCoordinates = when {
            session?.hasValidCoordinates == true -> session.latitude!! to session.longitude!!
            defaultAddr != null && DeliveryEstimate.isValidCoordinate(defaultAddr.latitude, defaultAddr.longitude) ->
                defaultAddr.latitude to defaultAddr.longitude
            else -> gps
        }
    }

    private fun UserAddress.toSessionAddress(source: DeliveryAddressSource): SessionDeliveryAddress =
        SessionDeliveryAddress(
            id = id.ifBlank { null },
            label = name.ifBlank { if (isDefault) "Địa chỉ mặc định" else "Địa chỉ đã lưu" },
            receiverName = name,
            receiverPhone = phone,
            addressLine = address,
            addressDetail = addressDetail,
            latitude = latitude.takeIf { it != 0.0 },
            longitude = longitude.takeIf { it != 0.0 },
            source = source
        )
}
