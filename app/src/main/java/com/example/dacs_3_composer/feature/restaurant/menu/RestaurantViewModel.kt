package com.example.dacs_3_composer.feature.restaurant.menu

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.DishOptionGroup
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.ActivityLogRepository
import com.example.dacs_3_composer.data.repository.MenuRepository
import com.example.dacs_3_composer.data.repository.RestaurantStoreRepository
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class RestaurantViewModel : ViewModel() {
    private val repository = MenuRepository()
    private val activityLogRepository = ActivityLogRepository()
    private val auth = FirebaseAuth.getInstance()

    private val _dishes = MutableStateFlow<List<Dish>>(emptyList())
    val dishes: StateFlow<List<Dish>> = _dishes.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val restaurantUid: String
        get() = auth.currentUser?.uid.orEmpty()

    init {
        fetchDishes()
    }

    fun fetchDishes() {
        if (restaurantUid.isEmpty()) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val store = RestaurantStoreRepository.ensureStore()
                val fetched = FoodHubClient.list<Dish>(
                    "dishes",
                    mapOf("restaurantId" to store.id, "includeUnavailable" to "1")
                )
                _dishes.value = fetched
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Không tải được thực đơn.")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun saveDishWithOptions(
        existingDish: Dish?,
        name: String,
        price: Double,
        category: String,
        description: String,
        imageUri: Uri?,
        optionGroups: List<DishOptionGroup>,
        idempotencyKey: String,
        onSuccess: () -> Unit
    ) {
        if (restaurantUid.isEmpty() || _isSaving.value) return
        viewModelScope.launch {
            _isSaving.value = true
            try {
                val store = RestaurantStoreRepository.ensureStore()
                var imageUrl = existingDish?.imageUrl.orEmpty()
                if (imageUri != null) {
                    imageUrl = repository.uploadImage(imageUri, "ml_default")
                }

                val optionPayload = optionGroups.map { g ->
                    mapOf(
                        "id" to g.id.takeIf { it.isNotBlank() && !it.startsWith("tmp-") },
                        "name" to g.name.trim(),
                        "minSelect" to g.minSelect,
                        "maxSelect" to g.maxSelect,
                        "options" to g.options.map { o ->
                            mapOf(
                                "id" to o.id.takeIf { it.isNotBlank() && !it.startsWith("tmp-") },
                                "name" to o.name.trim(),
                                "extraPrice" to o.extraPrice,
                                "available" to o.available
                            )
                        }
                    )
                }

                val payload = mutableMapOf<String, Any?>(
                    "restaurantId" to store.id,
                    "name" to name.trim(),
                    "price" to price,
                    "category" to category.trim(),
                    "description" to description.trim(),
                    "imageUrl" to imageUrl,
                    "available" to (existingDish?.available ?: true),
                    "isHidden" to (existingDish?.isHidden ?: false),
                    "optionGroups" to optionPayload
                )

                if (existingDish == null) {
                    payload["idempotencyKey"] = idempotencyKey
                    FoodHubClient.createObject("dishes", payload)
                    logMenu("Thêm món mới", "Đã thêm món \"${name.trim()}\" vào danh mục ${category.trim()}", imageUrl)
                    _notice.value = "Đã thêm món \"${name.trim()}\"."
                } else {
                    FoodHubClient.updateObject("dishes", existingDish.id, payload)
                    logMenu("Cập nhật món", "Đã cập nhật món \"${name.trim()}\"", imageUrl)
                    _notice.value = "Đã lưu thay đổi cho món \"${name.trim()}\"."
                }

                FoodHubClient.invalidateCache("dishes", "stores", "categories")
                fetchDishes()
                onSuccess()
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Chưa lưu được món ăn. Dữ liệu bạn nhập vẫn được giữ lại.")
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun toggleDishAvailability(dish: Dish) {
        bulkUpdateDishes(
            dishIds = listOf(dish.id),
            available = !dish.available,
            pausePreset = if (!dish.available) "clear" else null,
            successMessage = if (!dish.available) "Đã bật bán món \"${dish.name}\"." else "Đã chuyển \"${dish.name}\" sang hết món."
        )
    }

    fun pauseDish(dish: Dish, preset: String) {
        val msg = if (preset == "30m") "Đã tạm ngừng \"${dish.name}\" trong 30 phút."
        else "Đã đánh dấu \"${dish.name}\" hết hàng hôm nay."
        bulkUpdateDishes(dishIds = listOf(dish.id), pausePreset = preset, successMessage = msg)
    }

    fun setDishHidden(dish: Dish, hidden: Boolean) {
        bulkUpdateDishes(
            dishIds = listOf(dish.id),
            isHidden = hidden,
            available = if (hidden) false else dish.available,
            successMessage = if (hidden) "Đã ẩn món \"${dish.name}\" khỏi thực đơn khách." else "Đã hiện lại món \"${dish.name}\"."
        )
    }

    fun duplicateDish(dish: Dish) {
        if (_isSaving.value) return
        viewModelScope.launch {
            _isSaving.value = true
            try {
                FoodHubClient.post<Any>("dishes/${dish.id}/duplicate", emptyMap<String, Any>())
                logMenu("Nhân bản món", "Đã nhân bản món \"${dish.name}\"")
                FoodHubClient.invalidateCache("dishes", "categories")
                fetchDishes()
                _notice.value = "Đã nhân bản món \"${dish.name}\"."
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Không thể nhân bản món lúc này.")
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun moveDishToTop(dish: Dish) {
        val current = _dishes.value
        val minSort = (current.minOfOrNull { it.sortOrder } ?: 0) - 1
        viewModelScope.launch {
            try {
                val store = RestaurantStoreRepository.ensureStore()
                FoodHubClient.post<Any>(
                    "dishes/bulk",
                    mapOf(
                        "restaurantId" to store.id,
                        "dishIds" to listOf(dish.id),
                        "sortOrders" to listOf(mapOf("id" to dish.id, "sortOrder" to minSort))
                    )
                )
                FoodHubClient.invalidateCache("dishes")
                fetchDishes()
                _notice.value = "Đã đưa \"${dish.name}\" lên đầu danh sách."
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Chưa đổi được thứ tự món.")
            }
        }
    }

    fun bulkUpdateDishes(
        dishIds: List<String>,
        available: Boolean? = null,
        pausePreset: String? = null,
        isHidden: Boolean? = null,
        category: String? = null,
        successMessage: String = "Đã cập nhật hàng loạt thực đơn.",
        onDone: () -> Unit = {}
    ) {
        if (dishIds.isEmpty() || _isSaving.value) return
        viewModelScope.launch {
            _isSaving.value = true
            try {
                val store = RestaurantStoreRepository.ensureStore()
                val payload = mutableMapOf<String, Any?>(
                    "restaurantId" to store.id,
                    "dishIds" to dishIds
                )
                if (available != null) payload["available"] = available
                if (pausePreset != null) payload["pausePreset"] = pausePreset
                if (isHidden != null) payload["isHidden"] = isHidden
                if (!category.isNullOrBlank()) payload["category"] = category.trim()

                FoodHubClient.post<Any>("dishes/bulk", payload)
                FoodHubClient.invalidateCache("dishes", "stores", "categories")
                fetchDishes()
                _notice.value = successMessage
                onDone()
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Không thể cập nhật món.")
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun deleteDish(dishId: String) {
        val dishName = _dishes.value.find { it.id == dishId }?.name ?: "Món ăn"
        if (_isSaving.value) return
        viewModelScope.launch {
            _isSaving.value = true
            try {
                repository.deleteDish(dishId)
                logMenu("Xóa món ăn", "Đã xóa món \"$dishName\" khỏi thực đơn")
                FoodHubClient.invalidateCache("dishes", "categories")
                fetchDishes()
                _notice.value = "Đã xóa món \"$dishName\"."
            } catch (e: Exception) {
                _error.value = FoodHubClient.extractReadableError(e, "Không thể xóa món.")
            } finally {
                _isSaving.value = false
            }
        }
    }

    private suspend fun logMenu(title: String, desc: String, imageUrl: String = "") {
        if (restaurantUid.isBlank()) return
        runCatching {
            activityLogRepository.logActivity(
                restaurantId = restaurantUid,
                type = "menu",
                title = title,
                description = desc,
                imageUrl = imageUrl
            )
        }
    }

    fun clearError() { _error.value = null }
    fun clearNotice() { _notice.value = null }
}
