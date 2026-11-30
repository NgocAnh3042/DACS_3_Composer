package com.example.dacs_3_composer

import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.feature.customer.common.CustomerDeliveryAddressPolicy
import com.example.dacs_3_composer.feature.customer.common.DeliveryAddressSource
import com.example.dacs_3_composer.feature.customer.common.formatCustomerVnd
import com.example.dacs_3_composer.feature.customer.common.mapComplaintStatusVi
import com.example.dacs_3_composer.feature.customer.common.mapRefundStatusVi
import com.example.dacs_3_composer.feature.customer.common.resolveStoreOperationalPresentation
import com.example.dacs_3_composer.feature.customer.search.presentation.SearchFilterState
import com.example.dacs_3_composer.feature.customer.search.presentation.SearchPriceRange
import com.example.dacs_3_composer.feature.customer.search.presentation.SearchSortOption
import com.example.dacs_3_composer.feature.customer.search.presentation.SearchViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomerExperienceLogicTest {

    @Test
    fun deliveryAddressPolicy_neverSilentlyOverwritesSavedOrMapAddressWithGps() {
        assertTrue(CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(null))
        assertTrue(CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(DeliveryAddressSource.GPS_ONCE))
        assertFalse(CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(DeliveryAddressSource.SAVED_ADDRESS))
        assertFalse(CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(DeliveryAddressSource.ACCOUNT_DEFAULT))
        assertFalse(CustomerDeliveryAddressPolicy.shouldAcceptGpsUpdate(DeliveryAddressSource.TEMPORARY_MAP))
    }

    @Test
    fun deliveryAddressPolicy_flagsIncompatibleFarCartAddress() {
        // HCM Q1 -> Hanoi (>1000 km) must be flagged incompatible
        val (compatibleFar, distFar) = CustomerDeliveryAddressPolicy.checkCartCompatibility(
            storeLat = 10.7769, storeLng = 106.7009,
            newAddressLat = 21.0285, newAddressLng = 105.8542
        )
        assertFalse(compatibleFar)
        assertTrue((distFar ?: 0.0) > CustomerDeliveryAddressPolicy.MAX_DELIVERY_DISTANCE_KM)

        // HCM Q1 -> nearby Q3 (~2 km) must be compatible
        val (compatibleNear, distNear) = CustomerDeliveryAddressPolicy.checkCartCompatibility(
            storeLat = 10.7769, storeLng = 106.7009,
            newAddressLat = 10.7840, newAddressLng = 106.6900
        )
        assertTrue(compatibleNear)
        assertTrue((distNear ?: 99.0) <= CustomerDeliveryAddressPolicy.MAX_DELIVERY_DISTANCE_KM)
    }

    @Test
    fun searchFilterEngine_appliesOnlyOpenPriceRangeDistanceAndSort() {
        val stores = listOf(
            RestaurantDetail(
                id = "1", name = "Phở Ngon Q1", rating = 4.8, ratingCount = 50,
                latitude = 10.777, longitude = 106.701, isOpen = true, isAcceptingImmediate = true,
                operationalStatus = "OPEN"
            ),
            RestaurantDetail(
                id = "2", name = "Phở Đêm Tạm Nghỉ", rating = 4.9, ratingCount = 20,
                latitude = 10.778, longitude = 106.702, isOpen = true, isAcceptingImmediate = false,
                operationalStatus = "PAUSED"
            ),
            RestaurantDetail(
                id = "3", name = "Cơm Tấm Xa", rating = 3.5, ratingCount = 5,
                latitude = 10.950, longitude = 106.850, isOpen = true, isAcceptingImmediate = true,
                operationalStatus = "OPEN"
            )
        )
        val dishes = listOf(
            Dish(id = "d1", name = "Phở tái", price = 55000.0, restaurantId = "1", available = true, ratingAvg = 4.7, ratingCount = 12),
            Dish(id = "d2", name = "Phở đặc biệt", price = 95000.0, restaurantId = "1", available = true, ratingAvg = 4.9, ratingCount = 8),
            Dish(id = "d3", name = "Phở bò quán nghỉ", price = 45000.0, restaurantId = "2", available = true, ratingAvg = 4.8, ratingCount = 4),
            Dish(id = "d4", name = "Cơm sườn", price = 35000.0, restaurantId = "3", available = true, ratingAvg = 3.5, ratingCount = 3)
        )

        val (resStores, resDishes) = SearchViewModel.applySearchAndFilters(
            stores = stores,
            dishes = dishes,
            query = "phở",
            filters = SearchFilterState(
                onlyOpen = true,
                priceRange = SearchPriceRange.RANGE_40_80K,
                maxDistanceKm = 5.0,
                minRating = 4.0,
                sort = SearchSortOption.PRICE_ASC
            ),
            coords = 10.7769 to 106.7009
        )

        // Store 2 is PAUSED -> excluded; Store 3 doesn't match "phở" and > 5km -> excluded
        assertEquals(listOf("1"), resStores.map { it.id })
        // Only d1 (55,000đ) falls in 40k-80k from an open store! d2 (95k) & d3 (paused store) excluded.
        assertEquals(listOf("d1"), resDishes.map { it.dish.id })
    }

    @Test
    fun refundAndComplaintStatusMappers_neverShowRefundedOnNewRequest() {
        val (pendingLabel, _, _) = mapRefundStatusVi("PENDING_REVIEW")
        assertEquals("Đã tiếp nhận", pendingLabel)
        assertFalse(pendingLabel.contains("Đã hoàn"))

        val (processingLabel, _, _) = mapRefundStatusVi("PROCESSING")
        assertEquals("Đang xử lý", processingLabel)

        val (approvedLabel, _, _) = mapRefundStatusVi("APPROVED")
        assertEquals("Đã chấp thuận", approvedLabel)

        val (completedLabel, _, _) = mapRefundStatusVi("COMPLETED")
        assertEquals("Đã hoàn tiền", completedLabel)

        val (compOpen, _, _) = mapComplaintStatusVi("OPEN")
        assertEquals("Đã tiếp nhận", compOpen)
    }

    @Test
    fun storeOperationalPresentation_distinguishesOpenPausedOutsideHoursClosed() {
        val paused = RestaurantDetail(id = "1", isOpen = true, isAcceptingImmediate = false, operationalStatus = "PAUSED", operationalStatusLabel = "Tạm nghỉ")
        assertEquals("Tạm nghỉ", resolveStoreOperationalPresentation(paused).label)

        val outside = RestaurantDetail(id = "2", isOpen = true, isAcceptingImmediate = false, operationalStatus = "OUTSIDE_HOURS", operationalStatusLabel = "Ngoài giờ bán")
        assertEquals("Ngoài giờ bán", resolveStoreOperationalPresentation(outside).label)

        val open = RestaurantDetail(id = "3", isOpen = true, isAcceptingImmediate = true, operationalStatus = "OPEN", operationalStatusLabel = "Đang nhận đơn")
        assertEquals("Đang nhận đơn", resolveStoreOperationalPresentation(open).label)
    }

    @Test
    fun formatCustomerVnd_formatsConsistentVietnameseCurrency() {
        assertEquals("35.000đ", formatCustomerVnd(35000.0))
        assertEquals("125.000đ", formatCustomerVnd(125000L))
    }
}
