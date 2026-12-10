package com.example.dacs_3_composer.data.firebase

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.dacs_3_composer.MainActivity
import com.example.dacs_3_composer.R
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

data class DeepLinkOrderTarget(
    val orderId: String,
    val type: String,
    val receivedAtMs: Long = System.currentTimeMillis()
)

class FirebasePushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        registerToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val type = message.data["type"].orEmpty().lowercase()
        val orderId = message.data["orderId"].orEmpty()
        val title = message.notification?.title ?: message.data["title"] ?: "FoodHub"
        val body = message.notification?.body ?: message.data["body"].orEmpty()
        val eventId = message.data["eventId"]
            ?.takeIf { it.isNotBlank() }
            ?: "$type:$orderId:$title:$body"

        // Chống phát chuông lặp khi nhận lại cùng 1 sự kiện trong 60 giây (trừ thông báo kiểm tra thử)
        if (type != "system_test" && isDuplicateEvent(eventId)) return

        // Không phát chuông cho đơn thanh toán trực tuyến chưa trả tiền
        if (type == "pending_payment") return

        showNotification(title, body, type, orderId, eventId)
    }

    private fun registerToken(token: String) {
        if (FirebaseAuth.getInstance().currentUser == null || token.isBlank()) return
        serviceScope.launch {
            uploadTokenWithRetry(token)
        }
    }

    private fun showNotification(title: String, body: String, type: String, orderId: String, eventId: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Bỏ qua hiển thị thông báo: chưa được cấp quyền POST_NOTIFICATIONS")
            return
        }

        ensureNotificationChannels(this)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val isUrgentOrder = type in setOf("new_order", "driver_available_order", "order_available")
        val channelId = if (isUrgentOrder) CHANNEL_NEW_ORDERS else CHANNEL_UPDATES

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (orderId.isNotBlank()) putExtra(EXTRA_ORDER_ID, orderId)
            if (type.isNotBlank()) putExtra(EXTRA_NOTIFICATION_TYPE, type)
        }
        val reqCode = ((orderId.ifBlank { eventId }).hashCode() * 31 + type.hashCode()) and 0x7fffffff
        val pending = PendingIntent.getActivity(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_foodhub)
            .setColor(ContextCompat.getColor(this, R.color.foodhub_blue))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setSound(defaultSound)
            .setCategory(if (isUrgentOrder) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pending)

        // Thông báo test/chat dùng ID mới để luôn hiện banner ngay; đơn hàng gộp theo đơn + loại
        val notifyId = when {
            type == "system_test" || type == "chat" -> (System.currentTimeMillis() and 0x7fffffff).toInt()
            orderId.isNotBlank() -> "$type:$orderId".hashCode()
            else -> eventId.hashCode()
        }
        try {
            manager.notify(notifyId, builder.build())
        } catch (se: SecurityException) {
            Log.w(TAG, "Không thể hiển thị thông báo do thiếu quyền hệ thống", se)
        }
    }

    companion object {
        private const val TAG = "FoodHubPush"
        const val EXTRA_ORDER_ID = "foodhub_order_id"
        const val EXTRA_NOTIFICATION_TYPE = "foodhub_notification_type"
        const val CHANNEL_UPDATES = "foodhub_alerts_v2"
        const val CHANNEL_NEW_ORDERS = "foodhub_new_orders_v2"
        private const val DEDUP_WINDOW_MS = 60_000L

        private val recentEvents = ConcurrentHashMap<String, Long>()
        private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val _pendingOrderDeepLink = MutableStateFlow<DeepLinkOrderTarget?>(null)
        val pendingOrderDeepLink: StateFlow<DeepLinkOrderTarget?> = _pendingOrderDeepLink.asStateFlow()

        fun ensureNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val alertsChannel = NotificationChannel(
                CHANNEL_UPDATES,
                "Cập nhật đơn hàng & Tin nhắn",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo trạng thái đơn hàng, tin nhắn và thông tin giao hàng theo thời gian thực"
                setShowBadge(true)
                enableVibration(true)
                setSound(soundUri, audioAttr)
            }
            val ordersChannel = NotificationChannel(
                CHANNEL_NEW_ORDERS,
                "Đơn hàng mới (Nhà hàng & Tài xế)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo ưu tiên cao kèm chuông và rung khi có đơn mới cần xác nhận hoặc giao ngay"
                setShowBadge(true)
                enableVibration(true)
                setSound(soundUri, audioAttr)
            }
            manager.createNotificationChannel(alertsChannel)
            manager.createNotificationChannel(ordersChannel)
        }

        fun hasNotificationPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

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

        fun syncCurrentToken(onResult: ((Boolean) -> Unit)? = null) {
            if (FirebaseAuth.getInstance().currentUser == null) {
                onResult?.invoke(false)
                return
            }
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    if (token.isNullOrBlank()) {
                        onResult?.invoke(false)
                        return@addOnSuccessListener
                    }
                    serviceScope.launch {
                        val ok = uploadTokenWithRetry(token)
                        onResult?.invoke(ok)
                    }
                }
                .addOnFailureListener { err ->
                    Log.w(TAG, "Không lấy được FCM token từ FirebaseMessaging: ${err.message}")
                    onResult?.invoke(false)
                }
        }

        suspend fun syncCurrentTokenBlocking(): Boolean {
            if (FirebaseAuth.getInstance().currentUser == null) return false
            val token = runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull().orEmpty()
            if (token.isBlank()) return false
            return uploadTokenWithRetry(token)
        }

        fun unregisterCurrentToken() {
            if (FirebaseAuth.getInstance().currentUser == null) return
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                val clean = token.orEmpty().trim()
                serviceScope.launch {
                    val payload = JsonObject().apply {
                        if (clean.isNotBlank()) addProperty("token", clean)
                    }
                    runCatching { FoodHubClient.api.create("device-tokens/unregister", payload) }
                }
            }
        }

        private suspend fun uploadTokenWithRetry(token: String): Boolean {
            val payload = JsonObject().apply {
                addProperty("token", token)
                addProperty("platform", "android")
            }
            repeat(2) { attempt ->
                val ok = runCatching {
                    FoodHubClient.api.create("device-tokens", payload).isSuccessful
                }.getOrDefault(false)
                if (ok) {
                    Log.d(TAG, "Đã đồng bộ FCM token thiết bị lên máy chủ FoodHub")
                    return true
                }
                if (attempt == 0) delay(1_500L)
            }
            Log.w(TAG, "Đồng bộ FCM token thất bại sau 2 lần thử")
            return false
        }
    }
}
