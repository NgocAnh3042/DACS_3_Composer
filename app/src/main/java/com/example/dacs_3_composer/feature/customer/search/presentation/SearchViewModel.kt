package com.example.dacs_3_composer.feature.customer.search.presentation

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.SearchHistoryItemDto
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.example.dacs_3_composer.data.repository.StaleListRepository
import com.example.dacs_3_composer.domain.usecase.RecordSearchQueryUseCase
import com.example.dacs_3_composer.feature.shared.location.DeliveryEstimate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

data class SearchDishWrapper(
    val dish: Dish,
    val restaurantName: String,
    val restaurantOpen: Boolean = true,
    val distanceKm: Double? = null,
    val estimatedShippingFee: Double = 15000.0
)

enum class SearchResultTab(val label: String) {
    ALL("Tất cả"),
    DISHES("Món ăn"),
    RESTAURANTS("Nhà hàng")
}

enum class SearchPriceRange(val label: String, val minPrice: Double?, val maxPrice: Double?) {
    ANY("Mọi mức giá", null, null),
    UNDER_40K("Dưới 40.000đ", null, 40_000.0),
    RANGE_40_80K("40.000đ – 80.000đ", 40_000.0, 80_000.0),
    OVER_80K("Trên 80.000đ", 80_000.0, null)
}

enum class SearchSortOption(val label: String) {
    RELEVANT("Phù hợp"),
    NEAREST("Gần nhất"),
    PRICE_ASC("Giá tăng dần")
}

data class SearchFilterState(
    val onlyOpen: Boolean = false,
    val priceRange: SearchPriceRange = SearchPriceRange.ANY,
    val maxDistanceKm: Double? = null,
    val minRating: Double? = null,
    val sort: SearchSortOption = SearchSortOption.RELEVANT
) {
    val activeFilterCount: Int
        get() = (if (onlyOpen) 1 else 0) +
            (if (priceRange != SearchPriceRange.ANY) 1 else 0) +
            (if (maxDistanceKm != null) 1 else 0) +
            (if (minRating != null) 1 else 0) +
            (if (sort != SearchSortOption.RELEVANT) 1 else 0)
}

data class SearchUiState(
    val query: String = "",
    val selectedTab: SearchResultTab = SearchResultTab.ALL,
    val filters: SearchFilterState = SearchFilterState(),
    val restaurantResults: List<RestaurantDetail> = emptyList(),
    val dishResults: List<SearchDishWrapper> = emptyList(),
    val searchHistory: List<SearchHistoryItemDto> = emptyList(),
    val keywordSuggestions: List<String> = listOf("Phở", "Cơm tấm", "Bún bò", "Trà sữa", "Bánh mì", "Gà rán"),
    val isLoading: Boolean = false,
    val refreshFailed: Boolean = false
)

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val recordSearchQuery: RecordSearchQueryUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var lastRecordedQuery: String? = null
    private var searchJob: Job? = null
    private var activeCoords: Pair<Double, Double>? = null
    private val searchSeq = AtomicLong(0L)

    init {
        loadSearchHistory()
    }

    fun updateCoordinates(coords: Pair<Double, Double>?) {
        if (coords == activeCoords) return
        activeCoords = coords
        if (_uiState.value.query.isNotBlank() || _uiState.value.filters.activeFilterCount > 0) {
            triggerSearch(recordHistory = false)
        }
    }

    fun setTab(tab: SearchResultTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun updateFilters(transform: (SearchFilterState) -> SearchFilterState) {
        _uiState.update { it.copy(filters = transform(it.filters)) }
        triggerSearch(recordHistory = false)
    }

    fun clearAllFilters() {
        _uiState.update { it.copy(filters = SearchFilterState()) }
        triggerSearch(recordHistory = false)
    }

    fun loadSearchHistory() {
        viewModelScope.launch {
            runCatching { FoodHubClient.list<SearchHistoryItemDto>("search/history", mapOf("limit" to "15")) }
                .onSuccess { list -> _uiState.update { it.copy(searchHistory = list) } }
                .onFailure { Log.w("SearchViewModel", "Chưa tải được lịch sử tìm kiếm: ${it.message}") }
        }
    }

    fun deleteHistoryItem(itemId: String) {
        if (itemId.isBlank()) return
        _uiState.update { it.copy(searchHistory = it.searchHistory.filterNot { h -> h.id == itemId }) }
        viewModelScope.launch {
            runCatching { FoodHubClient.delete("search/history", itemId) }
                .onFailure { loadSearchHistory() }
        }
    }

    fun clearSearchHistory() {
        _uiState.update { it.copy(searchHistory = emptyList()) }
        viewModelScope.launch {
            runCatching { FoodHubClient.api.delete("search", "history") }
                .onFailure { loadSearchHistory() }
        }
    }

    fun searchRestaurantsAndDishes(query: String, recordHistory: Boolean = true) {
        val clean = query.trim()
        _uiState.update { it.copy(query = clean) }
        triggerSearch(recordHistory = recordHistory)
    }

    private fun triggerSearch(recordHistory: Boolean) {
        val state = _uiState.value
        val trimmedQuery = state.query.trim()
        val filters = state.filters
        val coords = activeCoords

        if (trimmedQuery.isBlank() && filters.activeFilterCount == 0) {
            searchJob?.cancel()
            searchSeq.incrementAndGet()
            _uiState.update {
                it.copy(restaurantResults = emptyList(), dishResults = emptyList(), isLoading = false, refreshFailed = false)
            }
            return
        }

        val token = searchSeq.incrementAndGet()
        searchJob?.cancel()
        _uiState.update { it.copy(isLoading = true) }

        val lowercaseQuery = trimmedQuery.lowercase(Locale.getDefault())
        if (recordHistory && lastRecordedQuery != lowercaseQuery && trimmedQuery.length >= 2) {
            lastRecordedQuery = lowercaseQuery
            viewModelScope.launch {
                recordSearchQuery(trimmedQuery)
                loadSearchHistory()
            }
        }

        searchJob = viewModelScope.launch {
            try {
                delay(220) // Debounce rapid typing & filter toggles
                combine(
                    StaleListRepository.observe("stores", RestaurantDetail::class.java),
                    StaleListRepository.observe("dishes", Dish::class.java)
                ) { stores, dishes -> stores to dishes }.collect { (storeSnapshot, dishSnapshot) ->
                    if (searchSeq.get() != token) return@collect
                    val (filteredStores, filteredDishes) = withContext(Dispatchers.Default) {
                        applySearchAndFilters(
                            stores = storeSnapshot.items,
                            dishes = dishSnapshot.items,
                            query = lowercaseQuery,
                            filters = filters,
                            coords = coords
                        )
                    }
                    if (searchSeq.get() != token) return@collect
                    _uiState.update { cur ->
                        cur.copy(
                            restaurantResults = filteredStores,
                            dishResults = filteredDishes,
                            isLoading = (storeSnapshot.refreshing || dishSnapshot.refreshing) &&
                                storeSnapshot.updatedAt == null && dishSnapshot.updatedAt == null,
                            refreshFailed = storeSnapshot.refreshError || dishSnapshot.refreshError
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SearchViewModel", "Lỗi tìm kiếm: ${e.message}", e)
                if (searchSeq.get() == token) {
                    _uiState.update { it.copy(isLoading = false, refreshFailed = true) }
                }
            }
        }
    }

    companion object {
        /**
         * Pure, unit-testable filter + sort engine shared across SearchViewModel and JUnit tests.
         */
        fun applySearchAndFilters(
            stores: List<RestaurantDetail>,
            dishes: List<Dish>,
            query: String,
            filters: SearchFilterState,
            coords: Pair<Double, Double>?
        ): Pair<List<RestaurantDetail>, List<SearchDishWrapper>> {
            val q = query.trim().lowercase(Locale.getDefault())
            val enrichedStores = stores.map { s ->
                DeliveryEstimate.enrichRestaurant(s, coords?.first, coords?.second)
            }
            val storeById = enrichedStores.associateBy { it.id }

            // Matching dishes first (so stores having matching dishes also surface!)
            val rawDishes = dishes.filter { dish ->
                val store = storeById[dish.restaurantId]
                val storeName = store?.name ?: dish.restaurantName
                val matchQ = q.isBlank() ||
                    dish.name.lowercase(Locale.getDefault()).contains(q) ||
                    dish.description.lowercase(Locale.getDefault()).contains(q) ||
                    dish.category.lowercase(Locale.getDefault()).contains(q) ||
                    storeName.lowercase(Locale.getDefault()).contains(q)
                val isStoreOpen = store?.let { it.isOpen && it.isAcceptingImmediate } ?: dish.restaurantOpen
                val matchOpen = !filters.onlyOpen || (dish.available && isStoreOpen)
                val matchMinP = filters.priceRange.minPrice == null || dish.price >= filters.priceRange.minPrice
                val matchMaxP = filters.priceRange.maxPrice == null || dish.price <= filters.priceRange.maxPrice
                val distKm = store?.distanceKm
                val matchDist = filters.maxDistanceKm == null || (distKm != null && distKm <= filters.maxDistanceKm)
                val ratingVal = if (dish.ratingCount > 0) dish.ratingAvg else (store?.rating ?: 0.0)
                val matchRating = filters.minRating == null || ratingVal >= filters.minRating
                matchQ && matchOpen && matchMinP && matchMaxP && matchDist && matchRating
            }.map { dish ->
                val store = storeById[dish.restaurantId]
                SearchDishWrapper(
                    dish = dish,
                    restaurantName = store?.name?.ifBlank { dish.restaurantName } ?: dish.restaurantName.ifBlank { "Cửa hàng đối tác" },
                    restaurantOpen = store?.let { it.isOpen && it.isAcceptingImmediate } ?: dish.restaurantOpen,
                    distanceKm = store?.distanceKm,
                    estimatedShippingFee = store?.shippingFee ?: 15000.0
                )
            }

            val dishMatchedStoreIds = rawDishes.map { it.dish.restaurantId }.toSet()
            val rawStores = enrichedStores.filter { store ->
                val matchQ = q.isBlank() ||
                    store.name.lowercase(Locale.getDefault()).contains(q) ||
                    store.description.lowercase(Locale.getDefault()).contains(q) ||
                    store.address.lowercase(Locale.getDefault()).contains(q) ||
                    store.id in dishMatchedStoreIds
                val matchOpen = !filters.onlyOpen || (store.isOpen && store.isAcceptingImmediate)
                val matchDist = filters.maxDistanceKm == null || (store.distanceKm != null && store.distanceKm <= filters.maxDistanceKm)
                val matchRating = filters.minRating == null || store.rating >= filters.minRating
                matchQ && matchOpen && matchDist && matchRating
            }

            val sortedStores = when (filters.sort) {
                SearchSortOption.NEAREST -> rawStores.sortedBy { it.distanceKm ?: Double.MAX_VALUE }
                SearchSortOption.PRICE_ASC -> rawStores.sortedBy { it.shippingFee }
                SearchSortOption.RELEVANT -> rawStores.sortedWith(
                    compareByDescending<RestaurantDetail> { it.isOpen && it.isAcceptingImmediate }
                        .thenByDescending { it.rating }
                        .thenBy { it.distanceKm ?: Double.MAX_VALUE }
                )
            }

            val sortedDishes = when (filters.sort) {
                SearchSortOption.NEAREST -> rawDishes.sortedBy { it.distanceKm ?: Double.MAX_VALUE }
                SearchSortOption.PRICE_ASC -> rawDishes.sortedBy { it.dish.price }
                SearchSortOption.RELEVANT -> rawDishes.sortedWith(
                    compareByDescending<SearchDishWrapper> { it.restaurantOpen }
                        .thenByDescending { it.dish.ratingAvg }
                        .thenBy { it.distanceKm ?: Double.MAX_VALUE }
                )
            }

            return sortedStores to sortedDishes
        }
    }
}
