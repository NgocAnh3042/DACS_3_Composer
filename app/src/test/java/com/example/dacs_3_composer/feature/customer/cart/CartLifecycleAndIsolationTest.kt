package com.example.dacs_3_composer.feature.customer.cart

import com.example.dacs_3_composer.core.model.Dish
import com.example.dacs_3_composer.core.model.DishItem
import com.example.dacs_3_composer.core.model.DishOption
import com.example.dacs_3_composer.core.model.DishOptionGroup
import com.example.dacs_3_composer.core.model.RestaurantDetail
import com.example.dacs_3_composer.core.model.SelectedDishOption
import com.example.dacs_3_composer.data.remote.FoodHubApiException
import com.example.dacs_3_composer.feature.customer.cart.presentation.CartViewModel
import com.example.dacs_3_composer.feature.customer.cart.presentation.InMemoryCartPersistenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CartLifecycleAndIsolationTest {

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun sampleDish(
        id: String = "10",
        name: String = "Phở Bò",
        price: Double = 50000.0,
        storeId: String = "1",
        storeName: String = "Phở Gia Truyền"
    ) = DishItem(
        id = id,
        name = name,
        price = price,
        description = "Phở bò truyền thống",
        imageUrl = "",
        category = "Món chính",
        isAvailable = true,
        restaurantId = storeId,
        restaurantName = storeName
    )

    @Test
    fun scenario12_restoresCartAfterProcessDeath_andSeparatesDistinctOptionLines() = runBlocking {
        val sharedDiskStore = InMemoryCartPersistenceStore()
        var activeUid: String? = "uid_user_a"

        // Process #1: User A adds same dish with 2 different option combinations
        val vmBeforeKill = CartViewModel(
            persistence = sharedDiskStore,
            uidProvider = { activeUid },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        val pho = sampleDish()
        vmBeforeKill.addToCart(
            dish = pho,
            quantity = 1,
            selectedOptions = listOf(SelectedDishOption("101", "Tô đặc biệt", 15000.0))
        )
        vmBeforeKill.addToCart(
            dish = pho,
            quantity = 2,
            selectedOptions = listOf(SelectedDishOption("100", "Tô vừa", 0.0))
        )
        assertEquals(2, vmBeforeKill.uiState.value.cartItems.size)
        assertEquals(165000.0, vmBeforeKill.getTotalPrice(), 0.01)

        // Simulate Android OS killing process and recreating a brand-new CartViewModel instance
        val vmAfterProcessDeath = CartViewModel(
            persistence = sharedDiskStore,
            uidProvider = { activeUid },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        assertEquals(2, vmAfterProcessDeath.uiState.value.cartItems.size)
        assertEquals(165000.0, vmAfterProcessDeath.getTotalPrice(), 0.01)
    }

    @Test
    fun scenario13_logoutAndSwitchAccount_neverLeaksPreviousUserCart() = runBlocking {
        val sharedDiskStore = InMemoryCartPersistenceStore()
        var activeUid: String? = "uid_user_a"

        val vm = CartViewModel(
            persistence = sharedDiskStore,
            uidProvider = { activeUid },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        vm.addToCart(sampleDish(id = "10", name = "Phở Bò", price = 50000.0), quantity = 2)
        assertEquals(1, vm.uiState.value.cartItems.size)

        // Logout -> cart in memory must immediately become empty!
        activeUid = null
        vm.onAccountChanged(null)
        assertTrue(vm.uiState.value.cartItems.isEmpty())
        assertEquals("", vm.uiState.value.currentRestaurantId)

        // Login as User B -> must NOT see User A's cart!
        activeUid = "uid_user_b"
        vm.onAccountChanged("uid_user_b")
        assertTrue(vm.uiState.value.cartItems.isEmpty())

        // User B adds their own item from Store 2
        vm.addToCart(sampleDish(id = "20", name = "Bún Chả", price = 55000.0, storeId = "2", storeName = "Bún Chả HN"), quantity = 1)
        assertEquals("20", vm.uiState.value.cartItems.single().dish.id)

        // Switch back to User A -> User A's own Phở Bò cart is intact!
        activeUid = "uid_user_a"
        vm.onAccountChanged("uid_user_a")
        assertEquals(1, vm.uiState.value.cartItems.size)
        assertEquals("10", vm.uiState.value.cartItems.single().dish.id)
        assertEquals(2, vm.uiState.value.cartItems.single().quantity)
    }

    @Test
    fun singleRestaurantRule_stagesConfirmationBeforeReplacingCart() = runBlocking {
        val vm = CartViewModel(
            persistence = InMemoryCartPersistenceStore(),
            uidProvider = { "uid_user_a" },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        assertTrue(vm.addToCart(sampleDish(id = "10", storeId = "1", storeName = "Quán 1"), quantity = 1))
        assertFalse(vm.addToCart(sampleDish(id = "99", name = "Pizza", storeId = "2", storeName = "Quán 2"), quantity = 1))

        assertNotNull(vm.uiState.value.pendingRestaurantSwitch)
        assertEquals("1", vm.uiState.value.currentRestaurantId)

        vm.confirmSwitchRestaurant()
        assertNull(vm.uiState.value.pendingRestaurantSwitch)
        assertEquals("2", vm.uiState.value.currentRestaurantId)
        assertEquals("99", vm.uiState.value.cartItems.single().dish.id)
    }

    @Test
    fun timeoutRetry_preservesStableIdempotencyKey_andClearsCartOnlyOnSuccess() = runBlocking {
        val store = InMemoryCartPersistenceStore()
        val vm = CartViewModel(
            persistence = store,
            uidProvider = { "uid_user_a" },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        vm.addToCart(sampleDish(id = "10", price = 50000.0), quantity = 1)

        val capturedKeys = mutableListOf<String>()

        // Attempt 1: Network timeout -> cart MUST NOT be cleared, and idempotencyKey must remain saved!
        var firstError: String? = null
        vm.placeOrder(
            customerName = "Khách A",
            customerPhone = "0901111111",
            customerAddress = "123 Lê Duẩn",
            customerLat = 16.06,
            customerLng = 108.21,
            restaurantId = "1",
            restaurantName = "Phở Gia Truyền",
            shippingFee = 15000.0,
            totalDishPrice = 50000.0,
            finalTotal = 65000.0,
            appliedPromotionId = null,
            appliedPromotionTitle = "",
            promotionDiscount = 0.0,
            paymentMethod = "CASH",
            orderSubmitter = { payload ->
                capturedKeys += payload["idempotencyKey"] as String
                throw IOException("SocketTimeoutException")
            },
            onSuccess = {},
            onFailure = { firstError = it }
        )
        assertNotNull(firstError)
        assertEquals(1, vm.uiState.value.cartItems.size) // Cart NOT prematurely wiped!

        // Attempt 2: User taps retry on exact same cart -> MUST reuse identical idempotencyKey & clear cart on success!
        var confirmedOrderId: String? = null
        vm.placeOrder(
            customerName = "Khách A",
            customerPhone = "0901111111",
            customerAddress = "123 Lê Duẩn",
            customerLat = 16.06,
            customerLng = 108.21,
            restaurantId = "1",
            restaurantName = "Phở Gia Truyền",
            shippingFee = 15000.0,
            totalDishPrice = 50000.0,
            finalTotal = 65000.0,
            appliedPromotionId = null,
            appliedPromotionTitle = "",
            promotionDiscount = 0.0,
            paymentMethod = "CASH",
            orderSubmitter = { payload ->
                capturedKeys += payload["idempotencyKey"] as String
                "501"
            },
            onSuccess = { confirmedOrderId = it },
            onFailure = {}
        )
        assertEquals(2, capturedKeys.size)
        assertEquals(capturedKeys[0], capturedKeys[1])
        assertEquals("501", confirmedOrderId)
        assertTrue(vm.uiState.value.cartItems.isEmpty())
    }

    @Test
    fun liveRevalidation_surfacesPriceChangesAndSoldOutItems() = runBlocking {
        val vm = CartViewModel(
            persistence = InMemoryCartPersistenceStore(),
            uidProvider = { "uid_user_a" },
            attachFirebaseAuthListener = false,
            overrideScope = testScope()
        )
        vm.addToCart(
            sampleDish(id = "10", name = "Phở Bò", price = 45000.0, storeId = "1"),
            quantity = 1,
            selectedOptions = listOf(SelectedDishOption("101", "Tô lớn", 10000.0))
        )
        vm.addToCart(sampleDish(id = "11", name = "Trà Đào", price = 25000.0, storeId = "1"), quantity = 1)

        vm.revalidateRestoredCart(
            fetchStore = { RestaurantDetail(id = "1", name = "Phở Gia Truyền", isOpen = true) },
            fetchStoreDishes = { emptyList() },
            fetchDishDetail = { id ->
                when (id) {
                    "10" -> Dish(
                        id = "10",
                        name = "Phở Bò",
                        price = 50000.0, // increased from 45k -> 50k
                        available = true,
                        restaurantId = "1",
                        optionGroups = listOf(
                            DishOptionGroup(
                                id = "1",
                                name = "Size",
                                minSelect = 1,
                                maxSelect = 1,
                                options = listOf(DishOption(id = "101", name = "Tô lớn", extraPrice = 15000.0, available = true))
                            )
                        )
                    )
                    "11" -> Dish(id = "11", name = "Trà Đào", price = 25000.0, available = false, restaurantId = "1")
                    else -> null
                }
            }
        )

        val state = vm.uiState.value
        assertTrue(state.revalidationWarnings.any { it.contains("50.000đ") || it.contains("50,000đ") })
        assertTrue(state.revalidationWarnings.any { it.contains("Trà Đào") && it.contains("ngừng bán") })
        val phoLine = state.cartItems.first { it.dish.id == "10" }
        assertEquals(65000.0, phoLine.unitPriceWithOptions, 0.01) // 50k + 15k live option price
        val teaLine = state.cartItems.first { it.dish.id == "11" }
        assertFalse(teaLine.dish.isAvailable)

        // Attempt to place order while sold-out item remains -> blocked cleanly!
        var blockedMsg: String? = null
        vm.placeOrder(
            customerName = "Khách A",
            customerPhone = "0901111111",
            customerAddress = "123 Lê Duẩn",
            customerLat = 16.06,
            customerLng = 108.21,
            restaurantId = "1",
            restaurantName = "Phở Gia Truyền",
            shippingFee = 15000.0,
            totalDishPrice = 90000.0,
            finalTotal = 105000.0,
            appliedPromotionId = null,
            appliedPromotionTitle = "",
            promotionDiscount = 0.0,
            paymentMethod = "CASH",
            orderSubmitter = { throw FoodHubApiException(409, "DISH_OUT_OF_STOCK", "Hết món") },
            onSuccess = {},
            onFailure = { blockedMsg = it }
        )
        assertTrue(blockedMsg.orEmpty().contains("Trà Đào"))
    }
}
