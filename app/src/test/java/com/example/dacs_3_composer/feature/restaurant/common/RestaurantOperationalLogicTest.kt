package com.example.dacs_3_composer.feature.restaurant.common

import com.example.dacs_3_composer.core.model.Order
import com.example.dacs_3_composer.core.model.OrderItem
import com.example.dacs_3_composer.core.model.OrderStatus
import com.example.dacs_3_composer.data.firebase.FirebasePushService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestaurantOperationalLogicTest {

    private fun order(
        id: String,
        status: String,
        time: String = "2026-11-30 10:00:00",
        scheduledFor: String? = null,
        estimatedReadyAt: String? = null
    ) = Order(
        id = id,
        code = "FH$id",
        status = status,
        time = time,
        scheduledFor = scheduledFor,
        estimatedReadyAt = estimatedReadyAt,
        totalDishPrice = 85000.0,
        totalPrice = 107000.0,
        items = listOf(OrderItem(dishId = "1", name = "Bún bò", quantity = 2, price = 42500.0))
    )

    @Test
    fun classifyAndCountOrders_excludesPendingPaymentAndMaps4Groups() {
        val list = listOf(
            order("1", OrderStatus.PENDING_PAYMENT.name),
            order("2", OrderStatus.PENDING.name),
            order("3", OrderStatus.PROCESSING.name),
            order("4", OrderStatus.ACCEPTED.name),
            order("5", OrderStatus.SHIPPING.name),
            order("6", OrderStatus.COMPLETED.name),
            order("7", OrderStatus.CANCELLED.name)
        )

        assertNull(classifyRestaurantOrderGroup(list[0]))
        val counts = computeRestaurantOrderCounts(list)
        assertEquals(1, counts.newCount)
        assertEquals(1, counts.preparingCount)
        assertEquals(2, counts.handoverCount)
        assertEquals(2, counts.historyCount)
    }

    @Test
    fun findUrgentRestaurantOrders_returnsEmptyWhenNoActiveOrders() {
        val completedOnly = listOf(order("1", OrderStatus.COMPLETED.name))
        val alerts = findUrgentRestaurantOrders(completedOnly, nowEpochSec = parseServerTimestampEpochSec("2026-11-30 11:00:00")!!)
        assertTrue("Must not fabricate urgent alerts when there are no active orders", alerts.isEmpty())
    }

    @Test
    fun findUrgentRestaurantOrders_prioritizesOverduePrepScheduledAndLongestWaitingNew() {
        val nowSec = parseServerTimestampEpochSec("2026-11-30 10:30:00")!!
        val list = listOf(
            order("10", OrderStatus.PROCESSING.name, time = "2026-11-30 10:00:00", estimatedReadyAt = "2026-11-30 10:25:00"),
            order("11", OrderStatus.PENDING.name, time = "2026-11-30 10:10:00", scheduledFor = "2026-11-30 11:00:00"),
            order("12", OrderStatus.PENDING.name, time = "2026-11-30 10:20:00")
        )

        val alerts = findUrgentRestaurantOrders(list, nowEpochSec = nowSec)
        assertEquals(3, alerts.size)
        assertEquals(UrgentOrderKind.PREP_OVERDUE, alerts[0].kind)
        assertEquals("10", alerts[0].order.id)
        assertTrue(alerts[0].isCritical)
        assertEquals(UrgentOrderKind.SCHEDULED_DUE_SOON, alerts[1].kind)
        assertEquals(UrgentOrderKind.NEW_WAITING, alerts[2].kind)
    }

    @Test
    fun formatVnd_usesVietnameseDotGroupingAndNoDecimals() {
        assertEquals("35.000đ", formatVnd(35000L))
        assertEquals("-10.000đ", formatVnd(-10000L))
        assertEquals("0đ", formatVnd(0.0))
    }

    @Test
    fun notificationDedup_blocksDuplicateEventWithin60Seconds() {
        val key = "test_evt_unique_${System.nanoTime()}"
        val t0 = 1_700_000_000_000L
        assertFalse(FirebasePushService.isDuplicateEvent(key, t0))
        assertTrue(FirebasePushService.isDuplicateEvent(key, t0 + 10_000L))
        assertFalse(FirebasePushService.isDuplicateEvent(key, t0 + 70_000L))
    }
}
