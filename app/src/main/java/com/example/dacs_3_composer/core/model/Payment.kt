package com.example.dacs_3_composer.core.model

data class Payment(
    val id: String = "",
    val userId: String = "",
    val orderId: String = "",
    val orderCode: String = "",
    val orderStatus: String = "",
    val orderPaymentStatus: String = "",
    val storeName: String = "",
    val customerName: String = "",
    val customerPhone: String = "",
    val amount: Double = 0.0,
    val paymentLinkId: String = "",
    val transactionId: String? = null,
    val paymentMethod: String = "PAYOS",
    val description: String = "",
    val paymentStatus: String = "PENDING",
    val cancelReason: String? = null,
    val refundRequestId: String? = null,
    val refundStatus: String? = null,
    val refundReason: String? = null,
    val refundReference: String? = null,
    val refundResolutionNote: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
