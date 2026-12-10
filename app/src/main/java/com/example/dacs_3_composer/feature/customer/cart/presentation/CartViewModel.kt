package com.example.dacs_3_composer.feature.customer.cart.presentation

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.Promotion
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.SelectedDishOption
import com.example.dacs_3_composer.core.model.UserAddress
import com.example.dacs_3_composer.data.remote.FoodHubApiException
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class CartItem(
    val dish: DishItem,
    val quantity: Int,
    val selectedOptions: List<SelectedDishOption> = emptyList(),
    val note: String = ""
) {
    val lineKey: String
        get() {
            val optSig = selectedOptions
                .sortedBy { it.optionId }
                .joinToString(",") { "${it.optionId}:${it.name}" }
            return "${dish.id}|$optSig|${note.trim()}"
        }

    val optionsExtraPrice: Double
        get() = selectedOptions.sumOf { it.extraPrice }

    val unitPriceWithOptions: Double
        get() = dish.price + optionsExtraPrice

    val optionsSummary: String
        get() = selectedOptions.joinToString(", ") {
            if (it.extraPrice > 0) "${it.name} (+${formatMoney(it.extraPrice)})" else it.name
        }

    companion object {
        private fun formatMoney(amount: Double): String =
            NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount.toLong()) + "đ"
    }
}

data class PendingRestaurantSwitch(
    val dish: DishItem,
    val quantity: Int,
    val selectedOptions: List<SelectedDishOption>,
    val note: String
)

data class PersistedCartSnapshot(
    val items: List<CartItem> = emptyList(),
    val currentRestaurantId: String = "",
    val currentRestaurantName: String = "",
    val pendingIdempotencyKey: String? = null,
    val pendingPayloadFingerprint: String? = null
)

data class CartUiState(
    val activeUid: String = "",
    val cartItems: List<CartItem> = emptyList(),
    val currentRestaurantId: String = "",
    val currentRestaurantName: String = "",
    val availablePromotions: List<Promotion> = emptyList(),
    val pendingRestaurantSwitch: PendingRestaurantSwitch? = null,
    val revalidationWarnings: List<String> = emptyList(),
    val storeClosedNotice: String? = null,
    val isPlacingOrder: Boolean = false,
    val pendingIdempotencyKey: String? = null,
    val pendingPayloadFingerprint: String? = null
)

class CartViewModel(
    private val persistence: CartPersistenceStore = SqliteCartPersistenceStore,
    private val uidProvider: () -> String? = {
        runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
    },
    private val attachFirebaseAuthListener: Boolean = true,
    private val overrideScope: CoroutineScope? = null
) : ViewModel() {

    private val scope: CoroutineScope
        get() = overrideScope ?: viewModelScope

    private val gson = Gson()
    private val _uiState = MutableStateFlow(CartUiState())
    val uiState = _uiState.asStateFlow()

    // Sequence counter protecting against stale async revalidation responses overwriting newer cart edits
    private val revalidationSeq = AtomicLong(0L)

    private val authListener: FirebaseAuth.AuthStateListener? = if (attachFirebaseAuthListener) {
        FirebaseAuth.AuthStateListener { auth ->
            onAccountChanged(auth.currentUser?.uid)
        }
    } else null

    init {
        if (attachFirebaseAuthListener) {
            authListener?.let { listener ->
                runCatching { FirebaseAuth.getInstance().addAuthStateListener(listener) }
            }
        }
        onAccountChanged(uidProvider())
    }

    override fun onCleared() {
        if (attachFirebaseAuthListener) {
            authListener?.let { listener ->
                runCatching { FirebaseAuth.getInstance().removeAuthStateListener(listener) }
            }
        }
        super.onCleared()
    }

    /**
     * Switches the active account context cleanly.
     * - When logged out (`newUid == null`), clears in-memory state WITHOUT deleting the previous user's persisted cart,
     *   and guarantees zero leakage to any subsequent account!
     * - When logged in as `userB`, restores ONLY `userB`'s persisted cart and triggers live revalidation.
     */
    fun onAccountChanged(newUid: String?) {
        val cleanUid = newUid?.trim().orEmpty()
        if (cleanUid == _uiState.value.activeUid && (cleanUid.isNotEmpty() || _uiState.value.cartItems.isEmpty())) {
            return
        }
        revalidationSeq.incrementAndGet()

        if (cleanUid.isEmpty()) {
            _uiState.value = CartUiState()
            return
        }

        val restored = persistence.readAccountCartJson(cleanUid)?.let { raw ->
            runCatching { gson.fromJson(raw, PersistedCartSnapshot::class.java) }.getOrNull()
        } ?: PersistedCartSnapshot()

        _uiState.value = CartUiState(
            activeUid = cleanUid,
            cartItems = restored.items,
            currentRestaurantId = restored.currentRestaurantId,
            currentRestaurantName = restored.currentRestaurantName,
            pendingIdempotencyKey = restored.pendingIdempotencyKey,
            pendingPayloadFingerprint = restored.pendingPayloadFingerprint
        )

        if (restored.items.isNotEmpty()) {
            revalidateRestoredCart()
        }
    }

    private fun persistCurrentState(state: CartUiState = _uiState.value) {
        val uid = state.activeUid.ifBlank { uidProvider()?.trim().orEmpty() }
        if (uid.isBlank()) return
        if (state.cartItems.isEmpty() && state.pendingIdempotencyKey == null) {
            persistence.clearAccountCart(uid)
            return
        }
        val snapshot = PersistedCartSnapshot(
            items = state.cartItems,
            currentRestaurantId = state.currentRestaurantId,
            currentRestaurantName = state.currentRestaurantName,
            pendingIdempotencyKey = state.pendingIdempotencyKey,
            pendingPayloadFingerprint = state.pendingPayloadFingerprint
        )
        persistence.writeAccountCartJson(uid, gson.toJson(snapshot))
    }

    /**
     * Only sets restaurant metadata when the cart is empty or already belongs to this restaurant,
     * preventing accidental overwrite when browsing another store's menu!
     */
    fun setCurrentRestaurant(id: String, name: String) {
        _uiState.update { state ->
            if (state.cartItems.isNotEmpty() && state.currentRestaurantId.isNotBlank() && state.currentRestaurantId != id) {
                state
            } else {
                state.copy(
                    currentRestaurantId = id.ifBlank { state.currentRestaurantId },
                    currentRestaurantName = name.ifBlank { state.currentRestaurantName }
                )
            }
        }
    }

    fun dismissRevalidationWarnings() {
        _uiState.update { it.copy(revalidationWarnings = emptyList()) }
    }

    /**
     * Revalidates restored cart against live store, dish prices/availability, option prices, and vouchers.
     * Protected by `revalidationSeq` + `cartMutationFingerprint` so stale responses never overwrite newer edits!
     */
    fun revalidateRestoredCart(
        fetchStore: suspend (String) -> RestaurantDetail? = { storeId ->
            runCatching { FoodHubClient.get<RestaurantDetail>("stores", storeId) }.getOrNull()
        },
        fetchStoreDishes: suspend (String) -> List<Dish> = { storeId ->
            runCatching { FoodHubClient.list<Dish>("dishes", mapOf("restaurantId" to storeId)) }.getOrDefault(emptyList())
        },
        fetchDishDetail: suspend (String) -> Dish? = { dishId ->
            runCatching { FoodHubClient.get<Dish>("dishes", dishId) }.getOrNull()
        }
    ) {
        val startState = _uiState.value
        val storeId = startState.currentRestaurantId.ifBlank {
            startState.cartItems.firstOrNull()?.dish?.restaurantId.orEmpty()
        }
        if (startState.cartItems.isEmpty() || storeId.isBlank() || storeId == "RES_DEFAULT") return

        val token = revalidationSeq.incrementAndGet()
        val expectedUid = startState.activeUid
        val initialLineSignature = startState.cartItems.joinToString("||") { "${it.lineKey}#${it.quantity}" }

        scope.launch {
            try {
                val store = fetchStore(storeId)
                val liveDishes = fetchStoreDishes(storeId).associateBy { it.id }

                val warnings = mutableListOf<String>()
                var closedMsg: String? = null
                if (store != null && !store.isOpen) {
                    closedMsg = "Quán \"${store.name}\" hiện đang đóng cửa."
                    warnings += closedMsg
                }

                val updatedItems = startState.cartItems.map { item ->
                    val detailDish = fetchDishDetail(item.dish.id) ?: liveDishes[item.dish.id]
                    if (detailDish == null || !detailDish.available) {
                        warnings += "Món \"${item.dish.name}\" hiện đã ngừng bán. Vui lòng xóa khỏi giỏ để đặt đơn."
                        item.copy(dish = item.dish.copy(isAvailable = false))
                    } else {
                        val livePrice = detailDish.price
                        if (kotlin.math.abs(livePrice - item.dish.price) > 0.5) {
                            warnings += "Giá món \"${detailDish.name}\" đã cập nhật từ ${formatVnd(item.dish.price)} sang ${formatVnd(livePrice)}."
                        }
                        val liveOptionsMap = detailDish.optionGroups
                            .flatMap { it.options }
                            .associateBy { it.id }
                        var optionUnavailable = false
                        val refreshedOptions = item.selectedOptions.map { sel ->
                            val liveOpt = liveOptionsMap[sel.optionId]
                            if (liveOpt != null) {
                                if (!liveOpt.available) optionUnavailable = true
                                sel.copy(name = liveOpt.name, extraPrice = liveOpt.extraPrice)
                            } else if (detailDish.optionGroups.isNotEmpty()) {
                                optionUnavailable = true
                                sel
                            } else {
                                sel
                            }
                        }
                        if (optionUnavailable) {
                            warnings += "Một số tùy chọn của món \"${detailDish.name}\" vừa hết hàng."
                        }
                        item.copy(
                            dish = item.dish.copy(
                                name = detailDish.name,
                                price = livePrice,
                                imageUrl = detailDish.imageUrl.ifBlank { item.dish.imageUrl },
                                isAvailable = detailDish.available && !optionUnavailable
                            ),
                            selectedOptions = refreshedOptions
                        )
                    }
                }

                // Stale-request guard: only apply if neither sequence nor user nor cart lines changed mid-flight!
                _uiState.update { current ->
                    val currentSig = current.cartItems.joinToString("||") { "${it.lineKey}#${it.quantity}" }
                    if (revalidationSeq.get() != token || current.activeUid != expectedUid || currentSig != initialLineSignature) {
                        current
                    } else {
                        val next = current.copy(
                            cartItems = updatedItems,
                            currentRestaurantName = store?.name?.ifBlank { current.currentRestaurantName } ?: current.currentRestaurantName,
                            revalidationWarnings = warnings.distinct(),
                            storeClosedNotice = closedMsg
                        )
                        persistCurrentState(next)
                        next
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w("CartViewModel", "Không kiểm tra lại được giỏ hàng trực tuyến: ${e.message}")
            }
        }
    }

    fun fetchPromotionsFromFirebase() {
        scope.launch {
            runCatching { FoodHubClient.list<Promotion>("promotions") }
                .onSuccess { promotions -> _uiState.update { it.copy(availablePromotions = promotions) } }
                .onFailure { Log.e("CartViewModel", "Lỗi tải voucher MySQL: ${it.message}") }
        }
    }

    /**
     * Adds an item (with optional `selectedOptions` and `note`) to the cart.
     * - Enforces single-restaurant rule: if cart already holds items from another restaurant,
     *   stages `pendingRestaurantSwitch` so UI asks confirmation before replacing!
     * - Same dish with DIFFERENT options creates two distinct cart lines (`lineKey`).
     */
    fun addToCart(
        dish: DishItem,
        quantity: Int = 1,
        selectedOptions: List<SelectedDishOption> = emptyList(),
        note: String = "",
        forceReplaceRestaurant: Boolean = false
    ): Boolean {
        val safeQty = quantity.coerceAtLeast(1)
        val stateNow = _uiState.value
        val activeStoreId = stateNow.currentRestaurantId.ifBlank {
            stateNow.cartItems.firstOrNull()?.dish?.restaurantId.orEmpty()
        }

        if (!forceReplaceRestaurant &&
            stateNow.cartItems.isNotEmpty() &&
            activeStoreId.isNotBlank() &&
            dish.restaurantId.isNotBlank() &&
            activeStoreId != dish.restaurantId
        ) {
            _uiState.update {
                it.copy(
                    pendingRestaurantSwitch = PendingRestaurantSwitch(
                        dish = dish,
                        quantity = safeQty,
                        selectedOptions = selectedOptions,
                        note = note
                    )
                )
            }
            return false
        }

        revalidationSeq.incrementAndGet()
        val candidate = CartItem(dish = dish, quantity = safeQty, selectedOptions = selectedOptions, note = note.trim())

        _uiState.update { state ->
            val baseList = if (forceReplaceRestaurant) emptyList() else state.cartItems
            val existing = baseList.find { it.lineKey == candidate.lineKey }
            val items = if (existing != null) {
                baseList.map { item ->
                    if (item.lineKey == candidate.lineKey) item.copy(quantity = (item.quantity + safeQty).coerceAtMost(99))
                    else item
                }
            } else {
                baseList + candidate
            }
            val next = state.copy(
                activeUid = state.activeUid.ifBlank { uidProvider()?.trim().orEmpty() },
                cartItems = items,
                currentRestaurantId = dish.restaurantId.ifBlank { if (forceReplaceRestaurant) "" else state.currentRestaurantId },
                currentRestaurantName = dish.restaurantName.ifBlank { if (forceReplaceRestaurant) "" else state.currentRestaurantName },
                pendingRestaurantSwitch = null,
                // Cart contents changed -> reset pending checkout idempotency key!
                pendingIdempotencyKey = null,
                pendingPayloadFingerprint = null
            )
            persistCurrentState(next)
            next
        }
        return true
    }

    fun confirmSwitchRestaurant() {
        val pending = _uiState.value.pendingRestaurantSwitch ?: return
        addToCart(
            dish = pending.dish,
            quantity = pending.quantity,
            selectedOptions = pending.selectedOptions,
            note = pending.note,
            forceReplaceRestaurant = true
        )
    }

    fun dismissSwitchRestaurant() {
        _uiState.update { it.copy(pendingRestaurantSwitch = null) }
    }

    fun incrementCartLine(lineKey: String) {
        revalidationSeq.incrementAndGet()
        _uiState.update { state ->
            val items = state.cartItems.map {
                if (it.lineKey == lineKey) it.copy(quantity = (it.quantity + 1).coerceAtMost(99)) else it
            }
            val next = state.copy(cartItems = items, pendingIdempotencyKey = null, pendingPayloadFingerprint = null)
            persistCurrentState(next)
            next
        }
    }

    fun minusFromCartLine(lineKey: String) {
        revalidationSeq.incrementAndGet()
        _uiState.update { state ->
            val target = state.cartItems.find { it.lineKey == lineKey } ?: return@update state
            val items = if (target.quantity > 1) {
                state.cartItems.map { if (it.lineKey == lineKey) it.copy(quantity = it.quantity - 1) else it }
            } else {
                state.cartItems.filterNot { it.lineKey == lineKey }
            }
            val next = state.copy(
                cartItems = items,
                currentRestaurantId = if (items.isEmpty()) "" else state.currentRestaurantId,
                currentRestaurantName = if (items.isEmpty()) "" else state.currentRestaurantName,
                revalidationWarnings = if (items.isEmpty()) emptyList() else state.revalidationWarnings,
                storeClosedNotice = if (items.isEmpty()) null else state.storeClosedNotice,
                pendingIdempotencyKey = null,
                pendingPayloadFingerprint = null
            )
            persistCurrentState(next)
            next
        }
    }

    fun minusFromCart(dish: DishItem) {
        val target = _uiState.value.cartItems.lastOrNull { it.dish.id == dish.id } ?: return
        minusFromCartLine(target.lineKey)
    }

    fun getTotalPrice(): Double = _uiState.value.cartItems.sumOf { it.unitPriceWithOptions * it.quantity }

    fun clearCart() {
        revalidationSeq.incrementAndGet()
        val uid = _uiState.value.activeUid.ifBlank { uidProvider()?.trim().orEmpty() }
        _uiState.update {
            CartUiState(
                activeUid = uid,
                availablePromotions = it.availablePromotions
            )
        }
        if (uid.isNotBlank()) {
            persistence.clearAccountCart(uid)
        }
    }

    fun buildCheckoutFingerprint(
        restaurantId: String,
        items: List<CartItem>,
        customerAddress: String,
        customerPhone: String,
        paymentMethod: String,
        appliedPromotionId: String?,
        scheduledFor: String?,
        expectedPolicyCode: String? = null,
        expectedTotal: Double? = null
    ): String {
        val raw = buildString {
            append(restaurantId.trim()).append('|')
            append(items.sortedBy { it.lineKey }.joinToString(";") { "${it.lineKey}x${it.quantity}@${it.unitPriceWithOptions}" }).append('|')
            append(customerAddress.trim()).append('|')
            append(customerPhone.trim()).append('|')
            append(paymentMethod.trim().uppercase()).append('|')
            append(appliedPromotionId.orEmpty()).append('|')
            append(scheduledFor?.trim().orEmpty())
            if (!expectedPolicyCode.isNullOrBlank()) {
                append('|').append(expectedPolicyCode.trim())
            }
            if (expectedTotal != null) {
                append('|').append(expectedTotal.toLong())
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /**
     * Resolve or reuse a stable `idempotencyKey` for the exact current checkout payload.
     * Network timeouts do NOT mint a new key when the user retries the same cart!
     */
    fun resolveOrMintIdempotencyKey(fingerprint: String): String {
        val cur = _uiState.value
        if (!cur.pendingIdempotencyKey.isNullOrBlank() && cur.pendingPayloadFingerprint == fingerprint) {
            return cur.pendingIdempotencyKey
        }
        val freshKey = "ord_${UUID.randomUUID()}"
        _uiState.update { state ->
            val next = state.copy(pendingIdempotencyKey = freshKey, pendingPayloadFingerprint = fingerprint)
            persistCurrentState(next)
            next
        }
        return freshKey
    }

    /**
     * Places an order safely with:
     * - Button/request lock (`isPlacingOrder`) preventing double-clicks.
     * - Persistent `idempotencyKey` preserved across network timeouts & replayed safely on retry.
     * - Full option IDs, notes, `scheduledFor`, and `expectedTotal` / `expectedUnitPrice` verification.
     * - Cart cleared ONLY after server confirms `orderId`!
     */
    fun placeOrder(
        customerName: String,
        customerPhone: String,
        customerAddress: String,
        customerLat: Double,
        customerLng: Double,
        restaurantId: String,
        restaurantName: String,
        shippingFee: Double,
        totalDishPrice: Double,
        finalTotal: Double,
        appliedPromotionId: String?,
        appliedPromotionTitle: String,
        promotionDiscount: Double,
        paymentMethod: String,
        scheduledFor: String? = null,
        orderNote: String = "",
        expectedPolicyCode: String? = null,
        orderSubmitter: (suspend (Map<String, Any?>) -> String)? = null,
        onSuccess: (String) -> Unit,
        onFailure: (String) -> Unit
    ) {
        val currentState = _uiState.value
        if (currentState.isPlacingOrder) {
            return // Already submitting — ignore rapid duplicate clicks!
        }

        val uid = currentState.activeUid.ifBlank { uidProvider()?.trim().orEmpty() }
        if (uid.isBlank()) {
            onFailure("Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại!")
            return
        }

        val cartItems = currentState.cartItems
        if (cartItems.isEmpty()) {
            onFailure("Giỏ hàng đang trống!")
            return
        }

        val unavailable = cartItems.firstOrNull { !it.dish.isAvailable }
        if (unavailable != null) {
            onFailure("Món \"${unavailable.dish.name}\" hiện đã hết bán. Vui lòng xóa khỏi giỏ trước khi đặt.")
            return
        }

        val finalRestaurantId = when {
            restaurantId.isNotBlank() && restaurantId != "RES_DEFAULT" -> restaurantId
            currentState.currentRestaurantId.isNotBlank() -> currentState.currentRestaurantId
            else -> cartItems.firstOrNull()?.dish?.restaurantId.orEmpty()
        }

        val fingerprint = buildCheckoutFingerprint(
            restaurantId = finalRestaurantId,
            items = cartItems,
            customerAddress = customerAddress,
            customerPhone = customerPhone,
            paymentMethod = paymentMethod,
            appliedPromotionId = appliedPromotionId,
            scheduledFor = scheduledFor,
            expectedPolicyCode = expectedPolicyCode
        )
        val idempotencyKey = resolveOrMintIdempotencyKey(fingerprint)

        val itemsPayload = cartItems.map { item ->
            mapOf(
                "dishId" to item.dish.id,
                "quantity" to item.quantity,
                "optionIds" to item.selectedOptions.mapNotNull { it.optionId.toIntOrNull() },
                "expectedUnitPrice" to item.unitPriceWithOptions,
                "note" to item.note
            )
        }

        val requestPayload = mutableMapOf<String, Any?>(
            "idempotencyKey" to idempotencyKey,
            "restaurantId" to finalRestaurantId,
            "restaurantName" to restaurantName.ifBlank { currentState.currentRestaurantName }.ifBlank { "Nhà hàng đối tác" },
            "customerName" to customerName,
            "customerPhone" to customerPhone,
            "customerAddress" to customerAddress,
            "customerLat" to customerLat,
            "customerLng" to customerLng,
            "paymentMethod" to paymentMethod,
            "appliedPromotionId" to appliedPromotionId,
            "expectedTotal" to finalTotal,
            "note" to orderNote.trim(),
            "items" to itemsPayload
        )
        if (!expectedPolicyCode.isNullOrBlank()) {
            requestPayload["expectedPolicyCode"] = expectedPolicyCode.trim()
        }
        if (!scheduledFor.isNullOrBlank()) {
            requestPayload["scheduledFor"] = scheduledFor.trim()
        }

        _uiState.update { it.copy(isPlacingOrder = true) }

        scope.launch {
            try {
                val submitFn = orderSubmitter ?: { payload ->
                    FoodHubClient.createObject("orders", payload)
                }
                val orderId = submitFn(requestPayload)
                if (orderId.isBlank()) {
                    throw IOException("Máy chủ chưa trả về mã đơn hàng. Vui lòng bấm đặt lại để khôi phục kết quả.")
                }
                // ONLY clear cart after confirmed order creation!
                // Note: even for ONLINE PayOS, the server order now exists in `orders` (`PENDING_PAYMENT`),
                // so clearing cart prevents duplicate order creation while navigating to PaymentScreen.
                clearCart()
                onSuccess(orderId)
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isPlacingOrder = false) }
                throw ce
            } catch (apiEx: FoodHubApiException) {
                // Business rejection (409 PRICE_CHANGED / DISH_OUT_OF_STOCK / VOUCHER_EXHAUSTED / 422):
                // Reset idempotency key when payload is rejected for stale price/stock, and trigger live revalidation!
                val resetKey = apiEx.errorCode != "ORDER_REQUEST_IN_PROGRESS"
                _uiState.update { state ->
                    val next = state.copy(
                        isPlacingOrder = false,
                        pendingIdempotencyKey = if (resetKey) null else state.pendingIdempotencyKey,
                        pendingPayloadFingerprint = if (resetKey) null else state.pendingPayloadFingerprint
                    )
                    persistCurrentState(next)
                    next
                }
                if (apiEx.errorCode in setOf("PRICE_CHANGED", "DISH_OUT_OF_STOCK", "OPTION_UNAVAILABLE", "STORE_CLOSED")) {
                    revalidateRestoredCart()
                }
                onFailure(apiEx.message)
            } catch (e: Exception) {
                // Network timeout / IOException: KEEP `pendingIdempotencyKey` intact so retrying recovers the exact order!
                _uiState.update { it.copy(isPlacingOrder = false) }
                onFailure(e.message ?: "Mất kết nối mạng khi đặt hàng. Bạn có thể bấm thử lại an toàn mà không lo tạo trùng đơn.")
            }
        }
    }

    fun updateDeliveryInfo(
        newName: String,
        newPhone: String,
        newAddress: String,
        newAddressDetail: String,
        lat: Double,
        lng: Double
    ) {
        if (uidProvider().isNullOrBlank()) return
        scope.launch {
            runCatching {
                FoodHubClient.update("users", "me", mapOf("fullName" to newName, "phoneNumber" to newPhone))
                FoodHubClient.create(
                    "addresses",
                    UserAddress(
                        name = newName,
                        phone = newPhone,
                        address = newAddress,
                        addressDetail = newAddressDetail,
                        latitude = lat,
                        longitude = lng
                    )
                )
            }.onFailure { Log.e("CartViewModel", "Lỗi lưu địa chỉ MySQL: ${it.message}") }
        }
    }

    private fun formatVnd(amount: Double): String =
        NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount.toLong()) + "đ"
}
