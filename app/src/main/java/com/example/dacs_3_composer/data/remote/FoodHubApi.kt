package com.example.dacs_3_composer.data.remote

import com.google.android.gms.tasks.Tasks
import com.example.dacs_3_composer.BuildConfig
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.QueryMap
import java.io.IOException
import java.lang.reflect.Type
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Structured API error carrying HTTP status, machine-readable backend `code`,
 * and clean Vietnamese user-facing `message` (never raw JSON).
 */
class FoodHubApiException(
    val statusCode: Int,
    val errorCode: String?,
    override val message: String,
    val detailsJson: JsonObject? = null
) : IOException(message)

interface FoodHubApi {
    @GET("{resource}") suspend fun list(@Path(value = "resource", encoded = true) resource: String, @QueryMap filters: Map<String, String> = emptyMap()): Response<JsonObject>
    @GET("{resource}/{id}") suspend fun get(@Path(value = "resource", encoded = true) resource: String, @Path(value = "id", encoded = true) id: String): Response<JsonObject>
    @POST("{resource}") suspend fun create(@Path(value = "resource", encoded = true) resource: String, @Body payload: JsonObject): Response<JsonObject>
    @PUT("{resource}/{id}") suspend fun put(@Path(value = "resource", encoded = true) resource: String, @Path(value = "id", encoded = true) id: String, @Body payload: JsonObject): Response<JsonObject>
    @PATCH("{resource}/{id}") suspend fun update(@Path(value = "resource", encoded = true) resource: String, @Path(value = "id", encoded = true) id: String, @Body payload: JsonObject): Response<JsonObject>
    @DELETE("{resource}/{id}") suspend fun delete(@Path(value = "resource", encoded = true) resource: String, @Path(value = "id", encoded = true) id: String): Response<JsonObject>
}

object FoodHubClient {
    // The selected product flavor supplies either the local ngrok URL or Alwaysdata.
    private val baseUrl = BuildConfig.FOODHUB_API_BASE_URL

    private data class CacheEntry(val json: JsonElement, val expiresAtMs: Long)

    private val responseCache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()

    @Volatile private var cachedTokenUid: String? = null
    @Volatile private var cachedIdToken: String? = null
    @Volatile private var cachedTokenExpiresAtMs: Long = 0L
    private val tokenLock = Any()

    private fun resolveFastIdToken(): String? {
        val user = FirebaseAuth.getInstance().currentUser ?: run {
            cachedTokenUid = null
            cachedIdToken = null
            cachedTokenExpiresAtMs = 0L
            responseCache.clear()
            return null
        }
        val uid = user.uid
        if (cachedTokenUid != null && cachedTokenUid != uid) {
            responseCache.clear()
        }
        val now = System.currentTimeMillis()
        val existing = cachedIdToken
        if (uid == cachedTokenUid && !existing.isNullOrBlank() && now < cachedTokenExpiresAtMs) {
            return existing
        }
        synchronized(tokenLock) {
            val nowLocked = System.currentTimeMillis()
            val lockedExisting = cachedIdToken
            if (uid == cachedTokenUid && !lockedExisting.isNullOrBlank() && nowLocked < cachedTokenExpiresAtMs) {
                return lockedExisting
            }
            val result = Tasks.await(user.getIdToken(false), 15, TimeUnit.SECONDS)
            val idToken = result.token
            if (idToken.isNullOrBlank()) throw IOException("Firebase không trả về ID token cho tài khoản hiện tại")
            val expSec = result.expirationTimestamp
            val validUntil = if (expSec > 0) (expSec * 1000L - 60_000L) else (nowLocked + 240_000L)
            cachedTokenUid = uid
            cachedIdToken = idToken
            cachedTokenExpiresAtMs = validUntil.coerceAtLeast(nowLocked + 30_000L)
            return idToken
        }
    }

    private fun computeCacheTtlMs(resource: String, filters: Map<String, String>): Long {
        if (filters["includeUnavailable"] == "1") return 0L
        return when (resource) {
            "stores", "dishes", "categories", "promotions", "vouchers", "addresses" -> 180_000L
            "users" -> 120_000L
            "reviews", "favorites", "admin/fee-policies", "drivers/me/ledger" -> 20_000L
            "orders", "orders/available", "drivers" -> 6_000L
            else -> 0L
        }
    }

    fun invalidateCache(vararg resources: String) {
        resources.forEach { invalidateCacheForResource(it) }
    }

    private fun invalidateCacheForResource(resource: String) {
        val base = resource.substringBefore('/')
        com.example.dacs_3_composer.data.repository.StaleListRepository.invalidate(base)
        when (base) {
            "dishes" -> responseCache.keys.removeIf { it.startsWith("dishes:") || it.startsWith("stores:") || it.startsWith("categories:") }
            "stores", "reviews", "favorites" -> responseCache.keys.removeIf { it.startsWith("stores:") || it.startsWith("dishes:") || it.startsWith("categories:") || it.startsWith("favorites:") || it.startsWith("reviews:") || it.startsWith("drivers:") }
            "addresses" -> responseCache.keys.removeIf { it.startsWith("addresses:") }
            "users" -> responseCache.keys.removeIf { it.startsWith("users:") || it.startsWith("stores:") || it.startsWith("dishes:") }
            "deliveries", "orders", "drivers" -> responseCache.keys.removeIf { it.startsWith("orders") || it.startsWith("drivers") || it.startsWith("admin") || it.startsWith("stores:") }
            "promotions", "vouchers", "admin" -> responseCache.keys.removeIf { it.startsWith("promotions:") || it.startsWith("vouchers:") || it.startsWith("stores:") || it.startsWith("admin") }
            else -> responseCache.keys.removeIf { it.startsWith("$base:") }
        }
    }

    fun parseApiException(statusCode: Int, rawBody: String?): FoodHubApiException {
        val parsed = rawBody?.takeIf { it.isNotBlank() }?.let {
            runCatching { gson.fromJson(it, JsonObject::class.java) }.getOrNull()
        }
        val code = parsed?.get("code")?.takeIf { !it.isJsonNull }?.asString
        val msg = parsed?.get("message")?.takeIf { !it.isJsonNull }?.asString
            ?: parsed?.get("error")?.takeIf { !it.isJsonNull }?.asString
            ?: when (statusCode) {
                401 -> "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
                403 -> "Bạn không có quyền thực hiện thao tác này."
                404 -> "Không tìm thấy dữ liệu yêu cầu."
                409 -> "Dữ liệu vừa thay đổi trạng thái. Vui lòng tải lại."
                422 -> "Thông tin gửi lên chưa hợp lệ."
                503 -> "Dịch vụ tạm thời gián đoạn. Vui lòng thử lại sau ít phút."
                else -> "Lỗi kết nối máy chủ ($statusCode)."
            }
        val details = parsed?.get("details")?.takeIf { it.isJsonObject }?.asJsonObject
        return FoodHubApiException(statusCode, code, msg, details)
    }

    fun extractReadableError(error: Throwable, fallback: String = "Đã xảy ra lỗi kết nối. Vui lòng thử lại."): String {
        if (error is FoodHubApiException) return error.message
        val raw = error.message?.trim().orEmpty()
        if (raw.startsWith("{") && raw.endsWith("}")) {
            val obj = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
            val clean = obj?.get("message")?.takeIf { !it.isJsonNull }?.asString
                ?: obj?.get("error")?.takeIf { !it.isJsonNull }?.asString
            if (!clean.isNullOrBlank()) return clean
        }
        return raw.ifBlank { fallback }
    }

    val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Timestamp::class.java, object : JsonSerializer<Timestamp>, JsonDeserializer<Timestamp> {
            private val formats = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss'Z'")
            override fun serialize(src: Timestamp?, typeOfSrc: Type?, context: JsonSerializationContext?): JsonElement =
                JsonPrimitive(src?.toDate()?.let { SimpleDateFormat(formats[0], Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(it) } ?: "")
            override fun deserialize(json: JsonElement?, typeOfT: Type?, context: JsonDeserializationContext?): Timestamp {
                val text = json?.asString.orEmpty()
                val date = formats.firstNotNullOfOrNull { pattern -> runCatching { SimpleDateFormat(pattern, Locale.US).parse(text) }.getOrNull() }
                    ?: text.toLongOrNull()?.let(::Date) ?: Date()
                return Timestamp(date)
            }
        }).create()

    private val retrofit by lazy {
        val authInterceptor = FirebaseAuthInterceptor(::resolveFastIdToken)
        RemoteNetworkFactory.createRetrofit(baseUrl, RemoteNetworkFactory.createOkHttpClient(authInterceptor), gson)
    }

    // Grouped services are the preferred entry point for new code. The generic API remains
    // available while existing callers are migrated incrementally in later refactor stages.
    val authApi: AuthApi by lazy { retrofit.create(AuthApi::class.java) }
    val orderApi: OrderApi by lazy { retrofit.create(OrderApi::class.java) }
    val restaurantApi: RestaurantApi by lazy { retrofit.create(RestaurantApi::class.java) }
    val searchHistoryApi: SearchHistoryApi by lazy { retrofit.create(SearchHistoryApi::class.java) }
    val api: FoodHubApi by lazy { retrofit.create(FoodHubApi::class.java) }

    suspend fun <T> listTyped(resource: String, itemClass: Class<T>, filters: Map<String, String>): List<T> {
        return withContext(Dispatchers.IO) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
            val ttl = computeCacheTtlMs(resource, filters)
            val reqKey = "$resource:list:$uid:${filters.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }}"
            if (ttl > 0L) {
                val hit = responseCache[reqKey]
                if (hit != null && System.currentTimeMillis() < hit.expiresAtMs && hit.json.isJsonArray) {
                    return@withContext hit.json.asJsonArray.map { gson.fromJson(it, itemClass) }
                }
            }
            val newDeferred = CompletableDeferred<JsonElement>()
            val existing = inFlightRequests.putIfAbsent(reqKey, newDeferred)
            val array = if (existing != null) {
                existing.await().asJsonArray
            } else {
                try {
                    val response = api.list(resource, filters)
                    if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
                    val fetched = response.body()?.getAsJsonArray("data") ?: JsonArray()
                    if (ttl > 0L) responseCache[reqKey] = CacheEntry(fetched, System.currentTimeMillis() + ttl)
                    newDeferred.complete(fetched)
                    fetched
                } catch (t: Throwable) {
                    newDeferred.completeExceptionally(t)
                    throw t
                } finally {
                    inFlightRequests.remove(reqKey, newDeferred)
                }
            }
            array.map { gson.fromJson(it, itemClass) }
        }
    }

    suspend fun <T> getTyped(resource: String, id: String, itemClass: Class<T>): T {
        return withContext(Dispatchers.IO) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
            val ttl = computeCacheTtlMs(resource, emptyMap())
            val reqKey = "$resource:get:$uid:$id"
            if (ttl > 0L) {
                val hit = responseCache[reqKey]
                if (hit != null && System.currentTimeMillis() < hit.expiresAtMs) {
                    return@withContext gson.fromJson(hit.json, itemClass)
                }
            }
            val newDeferred = CompletableDeferred<JsonElement>()
            val existing = inFlightRequests.putIfAbsent(reqKey, newDeferred)
            val value = if (existing != null) {
                existing.await()
            } else {
                try {
                    val response = api.get(resource, id)
                    if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
                    val fetched = response.body()?.get("data") ?: throw FoodHubApiException(500, "EMPTY_RESPONSE", "Máy chủ không trả về dữ liệu.")
                    if (ttl > 0L) responseCache[reqKey] = CacheEntry(fetched, System.currentTimeMillis() + ttl)
                    newDeferred.complete(fetched)
                    fetched
                } catch (t: Throwable) {
                    newDeferred.completeExceptionally(t)
                    throw t
                } finally {
                    inFlightRequests.remove(reqKey, newDeferred)
                }
            }
            gson.fromJson(value, itemClass)
        }
    }

    suspend fun createObject(resource: String, value: Any?): String = withContext(Dispatchers.IO) {
        val response = api.create(resource, gson.toJsonTree(value).asJsonObject)
        if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
        invalidateCacheForResource(resource)
        response.body()?.get("id")?.asString ?: ""
    }

    suspend fun updateObject(resource: String, id: String, value: Any?) = withContext(Dispatchers.IO) {
        val response = api.update(resource, id, gson.toJsonTree(value).asJsonObject)
        if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
        invalidateCacheForResource(resource)
    }

    suspend fun putObject(resource: String, id: String, value: Any?) = withContext(Dispatchers.IO) {
        val response = api.put(resource, id, gson.toJsonTree(value).asJsonObject)
        if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
        invalidateCacheForResource(resource)
    }

    suspend fun <T> getSingleTyped(resource: String, filters: Map<String, String>, itemClass: Class<T>): T {
        return withContext(Dispatchers.IO) {
            val response = api.list(resource, filters)
            if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
            val body = response.body() ?: throw FoodHubApiException(500, "EMPTY_RESPONSE", "Máy chủ không trả về dữ liệu.")
            val value = body.get("data")?.takeIf { !it.isJsonNull } ?: body
            gson.fromJson(value, itemClass)
        }
    }

    suspend fun <T> postTyped(resource: String, value: Any?, itemClass: Class<T>): T {
        return withContext(Dispatchers.IO) {
            val payload = value?.let { gson.toJsonTree(it).asJsonObject } ?: JsonObject()
            val response = api.create(resource, payload)
            if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
            invalidateCacheForResource(resource)
            val body = response.body() ?: throw FoodHubApiException(500, "EMPTY_RESPONSE", "Máy chủ không trả về dữ liệu.")
            val dataElem = body.get("data")?.takeIf { !it.isJsonNull } ?: body
            gson.fromJson(dataElem, itemClass)
        }
    }

    suspend fun <T> patchTyped(resource: String, id: String, value: Any?, itemClass: Class<T>): T {
        return withContext(Dispatchers.IO) {
            val payload = value?.let { gson.toJsonTree(it).asJsonObject } ?: JsonObject()
            val response = api.update(resource, id, payload)
            if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
            invalidateCacheForResource(resource)
            val body = response.body() ?: throw FoodHubApiException(500, "EMPTY_RESPONSE", "Máy chủ không trả về dữ liệu.")
            val dataElem = body.get("data")?.takeIf { !it.isJsonNull } ?: body
            gson.fromJson(dataElem, itemClass)
        }
    }

    suspend inline fun <reified T> getSingle(resource: String, filters: Map<String, String> = emptyMap()): T =
        getSingleTyped(resource, filters, T::class.java)

    suspend inline fun <reified T> post(resource: String, value: Any? = emptyMap<String, Any>()): T =
        postTyped(resource, value, T::class.java)

    suspend inline fun <reified T> patch(resource: String, id: String, value: Any?): T =
        patchTyped(resource, id, value, T::class.java)

    suspend inline fun <reified T> list(resource: String, filters: Map<String, String> = emptyMap()): List<T> =
        listTyped(resource, T::class.java, filters)

    suspend inline fun <reified T> get(resource: String, id: String): T =
        getTyped(resource, id, T::class.java)

    suspend inline fun <reified T> create(resource: String, value: T): String =
        createObject(resource, value)

    suspend inline fun <reified T> update(resource: String, id: String, value: T) =
        updateObject(resource, id, value)

    suspend fun delete(resource: String, id: String) = withContext(Dispatchers.IO) {
        val response = api.delete(resource, id)
        if (!response.isSuccessful) throw parseApiException(response.code(), response.errorBody()?.string())
        invalidateCacheForResource(resource)
    }
}
