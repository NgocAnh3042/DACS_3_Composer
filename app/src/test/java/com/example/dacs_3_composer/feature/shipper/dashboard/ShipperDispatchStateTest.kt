package com.example.dacs_3_composer.feature.shipper.dashboard

import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShipperDispatchStateTest {

    private fun sampleOrder(
        id: String,
        status: String,
        shipperId: String = ""
    ): Order = Order(
        id = id,
        code = "ORD-$id",
        status = status,
        shipperId = shipperId
    )

    @Test
    fun resolveActiveDeliveryOrder_ignoresUnassignedAvailableOrders() {
        val orders = listOf(
            sampleOrder(id = "101", status = OrderStatus.ACCEPTED.name, shipperId = ""),
            sampleOrder(id = "102", status = OrderStatus.ACCEPTED.name, shipperId = "")
        )

        val active = resolveActiveDeliveryOrder(orders, currentShipperId = "driver_uid_1")
        assertNull("Unassigned orders must NEVER be treated as active delivery", active)
    }

    @Test
    fun resolveActiveDeliveryOrder_ignoresOtherDriversOrders() {
        val orders = listOf(
            sampleOrder(id = "101", status = OrderStatus.SHIPPING.name, shipperId = "driver_uid_other"),
            sampleOrder(id = "102", status = OrderStatus.ACCEPTED.name, shipperId = "")
        )

        val active = resolveActiveDeliveryOrder(orders, currentShipperId = "driver_uid_1")
        assertNull(active)
    }

    @Test
    fun resolveActiveDeliveryOrder_afterCompletingOneOrder_doesNotAutoClaimNextUnassigned() {
        val orders = listOf(
            sampleOrder(id = "101", status = OrderStatus.COMPLETED.name, shipperId = "driver_uid_1"),
            sampleOrder(id = "102", status = OrderStatus.ACCEPTED.name, shipperId = "")
        )

        val active = resolveActiveDeliveryOrder(orders, currentShipperId = "driver_uid_1")
        val history = resolveHistoryOrders(orders, currentShipperId = "driver_uid_1")

        assertNull("Completing order 101 must leave active delivery null instead of auto-claiming 102", active)
        assertEquals(listOf("101"), history.map { it.id })
    }

    @Test
    fun resolveActiveDeliveryOrder_returnsOnlyDriversOwnActiveOrder() {
        val orders = listOf(
            sampleOrder(id = "101", status = OrderStatus.ACCEPTED.name, shipperId = ""),
            sampleOrder(id = "102", status = OrderStatus.SHIPPING.name, shipperId = "driver_uid_1")
        )

        val active = resolveActiveDeliveryOrder(orders, currentShipperId = "driver_uid_1")
        assertEquals("102", active?.id)
    }

    @Test
    fun resolveSelectedPreviewOrder_switchesCleanlyAndHandlesRemovedOrder() {
        val o1 = sampleOrder(id = "201", status = OrderStatus.ACCEPTED.name)
        val o2 = sampleOrder(id = "202", status = OrderStatus.ACCEPTED.name)

        // Defaults to first order
        assertEquals("201", resolveSelectedPreviewOrder(listOf(o1, o2), null)?.id)
        // Switches explicitly to second order
        assertEquals("202", resolveSelectedPreviewOrder(listOf(o1, o2), "202")?.id)
        // If selected order 202 disappears (claimed by another driver), falls back to remaining 201
        assertEquals("201", resolveSelectedPreviewOrder(listOf(o1), "202")?.id)
        // Empty list returns null
        assertNull(resolveSelectedPreviewOrder(emptyList(), "201"))
    }

    @Test
    fun resolveActiveDeliveryOrders_supportsBatchUpToTwoOwnedOrders() {
        val orders = listOf(
            sampleOrder(id = "301", status = OrderStatus.ACCEPTED.name, shipperId = ""),
            sampleOrder(id = "302", status = OrderStatus.SHIPPING.name, shipperId = "driver_uid_1"),
            sampleOrder(id = "303", status = OrderStatus.ACCEPTED.name, shipperId = "driver_uid_other"),
            sampleOrder(id = "304", status = OrderStatus.ACCEPTED.name, shipperId = "driver_uid_1"),
            sampleOrder(id = "305", status = OrderStatus.ACCEPTED.name, shipperId = "driver_uid_1")
        )

        val activeBatch = resolveActiveDeliveryOrders(orders, currentShipperId = "driver_uid_1")
        assertEquals(listOf("302", "304"), activeBatch.map { it.id })
        assertEquals("302", resolveActiveDeliveryOrder(orders, currentShipperId = "driver_uid_1")?.id)
    }
}
