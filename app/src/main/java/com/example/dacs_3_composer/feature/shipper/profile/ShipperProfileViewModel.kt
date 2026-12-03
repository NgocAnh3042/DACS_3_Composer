package com.example.dacs_3_composer.feature.shipper.profile

import android.util.Log
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.DriverLedgerReportDto
import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.ReviewDto
import com.example.dacs_3_composer.core.model.User
import com.example.dacs_3_composer.data.repository.UserRepository
import com.example.dacs_3_composer.data.repository.MenuRepository
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private data class DriverProfile(
    val vehicleName: String = "",
    val ratingAvg: Double = 0.0,
    val ratingCount: Int = 0
)

class ShipperProfileViewModel : ViewModel() {

    private val repository = UserRepository()
    private val imageRepository = MenuRepository()
    private val auth = FirebaseAuth.getInstance()

    private val _user = MutableStateFlow(User())
    val user: StateFlow<User> = _user

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _totalOrders = MutableStateFlow(0)
    val totalOrders: StateFlow<Int> = _totalOrders

    private val _totalEarnings = MutableStateFlow(0.0)
    val totalEarnings: StateFlow<Double> = _totalEarnings

    private val _driverRatingAvg = MutableStateFlow(0.0)
    val driverRatingAvg: StateFlow<Double> = _driverRatingAvg

    private val _driverRatingCount = MutableStateFlow(0)
    val driverRatingCount: StateFlow<Int> = _driverRatingCount

    private val _driverReviews = MutableStateFlow<List<ReviewDto>>(emptyList())
    val driverReviews: StateFlow<List<ReviewDto>> = _driverReviews

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _avatarPreview = MutableStateFlow<Uri?>(null)
    val avatarPreview: StateFlow<Uri?> = _avatarPreview

    init {
        loadProfile()
    }

    fun loadProfile() {
        viewModelScope.launch {
            _isLoading.value = _user.value.uid.isBlank()
            _errorMessage.value = null
            try {
                // Tải song song toàn bộ hồ sơ, điểm sao, đánh giá tài xế và thu nhập thực nhận 85% trong 1 đợt duy nhất!
                coroutineScope {
                    val userDeferred = async { repository.getCurrentUser() }
                    val driverDeferred = async { runCatching { FoodHubClient.get<DriverProfile>("drivers", "me") }.getOrNull() }
                    val reviewsDeferred = async { runCatching { FoodHubClient.list<ReviewDto>("reviews", mapOf("scope" to "driver")) }.getOrNull() }
                    val ledgerDeferred = async { runCatching { FoodHubClient.get<DriverLedgerReportDto>("drivers/me", "ledger") }.getOrNull() }
                    val ordersDeferred = async { runCatching { FoodHubClient.list<Order>("orders") }.getOrNull() }

                    val profile = userDeferred.await()
                    val driver = driverDeferred.await()
                    val reviews = reviewsDeferred.await()
                    val ledger = ledgerDeferred.await()
                    val orders = ordersDeferred.await()

                    _user.value = profile.copy(vehicleName = driver?.vehicleName.orEmpty())
                    if (driver != null) {
                        _driverRatingAvg.value = driver.ratingAvg
                        _driverRatingCount.value = driver.ratingCount
                    }
                    if (reviews != null) {
                        _driverReviews.value = reviews
                        if (_driverRatingCount.value == 0 && reviews.isNotEmpty()) {
                            val ratings = reviews.mapNotNull { it.driverRating ?: it.rating.takeIf { r -> r in 1..5 } }
                            if (ratings.isNotEmpty()) {
                                _driverRatingCount.value = ratings.size
                                _driverRatingAvg.value = ratings.average()
                            }
                        }
                    }

                    // Ưu tiên số liệu thu nhập thực nhận (85%) từ sổ cái chính thức; dự phòng cộng effectiveDriverEarning()
                    if (ledger != null && (ledger.summary.completedTrips > 0 || ledger.summary.driverEarning > 0.0)) {
                        _totalOrders.value = ledger.summary.completedTrips
                        _totalEarnings.value = ledger.summary.driverEarning
                    } else if (orders != null) {
                        val completed = orders.filter { it.status == "COMPLETED" }
                        _totalOrders.value = completed.size
                        _totalEarnings.value = completed.sumOf { it.effectiveDriverEarning() }
                    }
                }
            } catch (e: Exception) {
                Log.e("Profile", "Lỗi tải thông tin: ${e.message}")
                _errorMessage.value = "Không tải được hồ sơ tài xế. Vui lòng thử lại."
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun updateProfile(
        name: String,
        phone: String,
        address: String,
        vehicleName: String,
        imageUri: Uri?,
        onDone: () -> Unit
    ) {
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            try {
                var avatarUrl = _user.value.avatarUrl

                if (imageUri != null) {
                    avatarUrl = imageRepository.uploadImage(imageUri, "ml_default")
                }

                val updatedUser = _user.value.copy(
                    fullName = name.trim(),
                    name = name,
                    phone = phone,
                    address = address,
                    vehicleName = vehicleName,
                    avatarUrl = avatarUrl
                )

                FoodHubClient.update("users", "me", mapOf(
                    "name" to name.trim(), "phone" to phone.trim(),
                    "address" to address.trim(), "avatarUrl" to avatarUrl
                ))
                if (vehicleName != _user.value.vehicleName) {
                    FoodHubClient.update("drivers", "me", mapOf("vehicleName" to vehicleName.trim()))
                }
                _user.value = updatedUser
                _avatarPreview.value = null
                onDone()
            } catch (e: Exception) {
                Log.e("UpdateProfile", "Lỗi lưu dữ liệu: ${e.message}")
                _errorMessage.value = e.localizedMessage ?: "Cập nhật thất bại, vui lòng kiểm tra lại!"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun changeAvatar(uri: Uri) {
        if (_isLoading.value) return
        _avatarPreview.value = uri
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            try {
                val uploadedUrl = imageRepository.uploadImage(uri, "ml_default")
                FoodHubClient.update("users", "me", mapOf("avatarUrl" to uploadedUrl))
                _user.value = _user.value.copy(avatarUrl = uploadedUrl)
            } catch (e: Exception) {
                Log.e("ShipperAvatar", "Không lưu được ảnh đại diện", e)
                _errorMessage.value = e.localizedMessage ?: "Không cập nhật được ảnh đại diện"
            } finally {
                _avatarPreview.value = null
                _isLoading.value = false
            }
        }
    }
    fun logout(onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                // 1. Gọi lệnh đăng xuất của Firebase Auth
                auth.signOut()

                // 2. Xóa sạch dữ liệu User trong StateFlow về mặc định
                _user.value = User()
                _totalOrders.value = 0
                _totalEarnings.value = 0.0

                // 3. Kích hoạt callback để chuyển màn hình trên UI
                onSuccess()
            } catch (e: Exception) {
                Log.e("Logout", "Lỗi khi đăng xuất: ${e.message}")
                _errorMessage.value = "Không thể đăng xuất, vui lòng thử lại!"
            }
        }
    }
}
