package com.example.dacs_3_composer.data.firebase

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.dacs_3_composer.MainActivity
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class DeepLinkOrderTarget(
    val orderId: String,
    val type: String,
    val receivedAtMs: Long = System.currentTimeMillis()
)

class FirebasePushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { registerToken(token) }

    override fun onMessageReceived(message: RemoteMessage) {
        val type = message.data["type"].orEmpty().lowercase()
        val orderId = message.data["orderId"].orEmpty()
        val title = message.notification?.title ?: message.data["title"] ?: "FoodHub"
        val body = message.notification?.body ?: message.data["body"].orEmpty()
        val eventId = message.data["eventId"]
            ?.takeIf { it.isNotBlank() }
            ?: "$type:$orderId:$title:$body"

        // Chống phát chuông lặp khi nhận lại cùng 1 sự kiện hoặc do retry mạng trong 60 giây
        if (isDuplicateEvent(eventId)) return

        // Không phát chuông cho đơn thanh toán trực tuyến chưa trả tiền
        if (type == "pending_payment") return

        showNotification(title, body, type, orderId, eventId)
    }

    private fun registerToken(token: String) {
        if (FirebaseAuth.getInstance().currentUser == null) return
        serviceScope.launch {
            val payload = JsonObject().apply {
                addProperty("token", token)
                addProperty("platform", "android")
            }
            runCatching { FoodHubClient.api.create("device-tokens", payload) }
        }
    }

    private fun showNotification(title: String, body: String, type: String, orderId: String, eventId: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val isNewOrder = type == "new_order"
        val channelId = if (isNewOrder) CHANNEL_NEW_ORDERS else CHANNEL_UPDATES

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val updatesChannel = NotificationChannel(
                CHANNEL_UPDATES,
                "Cập nhật FoodHub",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setShowBadge(true)
            }
            val ordersChannel = NotificationChannel(
                CHANNEL_NEW_ORDERS,
                "Đơn hàng mới (Nhà hàng)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo ưu tiên kèm âm thanh khi có đơn hàng mới cần xác nhận"
                setShowBadge(true)
                enableVibration(true)
            }
            manager.createNotificationChannel(updatesChannel)
            manager.createNotificationChannel(ordersChannel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (orderId.isNotBlank()) putExtra(EXTRA_ORDER_ID, orderId)
            if (type.isNotBlank()) putExtra(EXTRA_NOTIFICATION_TYPE, type)
        }
        val reqCode = (orderId.hashCode() * 31 + type.hashCode()) and 0x7fffffff
        val pending = PendingIntent.getActivity(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setNumber(1)
            .setPriority(if (isNewOrder) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pending)

        if (isNewOrder) {
            builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        }

        // Dùng notificationId ổn định theo đơn & loại để không tạo hàng loạt thông báo trùng
        val notifyId = if (orderId.isNotBlank()) "$type:$orderId".hashCode() else eventId.hashCode()
        manager.notify(notifyId, builder.build())
    }

    companion object {
        const val EXTRA_ORDER_ID = "foodhub_order_id"
        const val EXTRA_NOTIFICATION_TYPE = "foodhub_notification_type"
        private const val CHANNEL_UPDATES = "foodhub_updates"
        private const val CHANNEL_NEW_ORDERS = "foodhub_new_orders"
        private const val DEDUP_WINDOW_MS = 60_000L

        private val recentEvents = ConcurrentHashMap<String, Long>()
        private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val _pendingOrderDeepLink = MutableStateFlow<DeepLinkOrderTarget?>(null)
        val pendingOrderDeepLink: StateFlow<DeepLinkOrderTarget?> = _pendingOrderDeepLink.asStateFlow()

        fun dispatchOrderDeepLink(orderId: String?, type: String?) {
            val clean = orderId?.trim().orEmpty()
            if (clean.isNotBlank()) {
                _pendingOrderDeepLink.value = DeepLinkOrderTarget(clean, type.orEmpty())
            }
        }

        fun consumeOrderDeepLink(orderId: String) {
            if (_pendingOrderDeepLink.value?.orderId == orderId) {
                _pendingOrderDeepLink.value = null
            }
        }

        internal fun isDuplicateEvent(eventId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            recentEvents.entries.removeIf { (_, ts) -> (nowMs - ts) > DEDUP_WINDOW_MS }
            val prev = recentEvents.putIfAbsent(eventId, nowMs)
            return prev != null && (nowMs - prev) <= DEDUP_WINDOW_MS
        }

        fun syncCurrentToken() {
            if (FirebaseAuth.getInstance().currentUser == null) return
            com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                serviceScope.launch {
                    val payload = JsonObject().apply {
                        addProperty("token", token)
                        addProperty("platform", "android")
                    }
                    runCatching { FoodHubClient.api.create("device-tokens", payload) }
                }
            }
        }
    }
}
