package com.example.dacs_3_composer.data.repository

import com.example.dacs_3_composer.data.cache.LocalJsonCache
import com.example.dacs_3_composer.data.remote.FoodHubClient
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.JsonArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class CachedList<T>(
    val items: List<T> = emptyList(),
    val refreshing: Boolean = false,
    val updatedAt: Long? = null,
    val refreshError: Boolean = false,
    val stale: Boolean = false
)

data class CachedObject<T>(
    val value: T? = null,
    val refreshing: Boolean = false,
    val updatedAt: Long? = null,
    val refreshError: Boolean = false,
    val stale: Boolean = false
)

/**
 * High-speed Stale-While-Revalidate repository:
 * - L1 RAM cache serves decoded objects in <0.1ms (zero disk I/O & zero main-thread JSON parsing).
 * - L2 SQLite cache decodes strictly on Dispatchers.Default (never blocking UI thread).
 * - Skips redundant network fetches while within `ttlMs` (unless `forceRefresh = true`),
 *   and delegates network calls to `FoodHubClient` to share in-flight deduplication & HTTP ETag/gzip cache.
 */
object StaleListRepository {
    private data class RamListEntry(val items: List<Any>, val savedAt: Long, val payloadHash: Int)
    private data class RamObjectEntry(val value: Any, val savedAt: Long)

    private val cache by lazy { LocalJsonCache.get() }
    private val ramLists = ConcurrentHashMap<String, RamListEntry>()
    private val ramObjects = ConcurrentHashMap<String, RamObjectEntry>()

    fun invalidate(resourcePrefix: String? = null) {
        if (resourcePrefix.isNullOrBlank()) {
            ramLists.clear()
            ramObjects.clear()
            return
        }
        val base = resourcePrefix.substringBefore('/')
        ramLists.keys.removeIf { it.contains(":$base:") }
        ramObjects.keys.removeIf { it.contains(":$base:") }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> observe(
        resource: String,
        itemClass: Class<T>,
        filters: Map<String, String> = emptyMap(),
        ttlMs: Long = ttlFor(resource),
        forceRefresh: Boolean = false
    ): Flow<CachedList<T>> = flow {
        val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        val filterKey = filters.toSortedMap().entries.joinToString("&") { "${it.key}=${it.value}" }
        val key = "$uid:$resource:$filterKey"
        val nowStart = System.currentTimeMillis()

        // L1 RAM fast-path (instant, zero disk I/O, zero Gson parsing)
        val ramHit = ramLists[key]
        if (ramHit != null) {
            val ramItems = ramHit.items as? List<T> ?: emptyList()
            val isFresh = !forceRefresh && (nowStart - ramHit.savedAt) < ttlMs
            if (isFresh) {
                emit(CachedList(ramItems, refreshing = false, updatedAt = ramHit.savedAt, stale = false))
                return@flow
            }
            emit(CachedList(ramItems, refreshing = true, updatedAt = ramHit.savedAt, stale = true))
        }

        // L2 SQLite disk fallback — decoded strictly OFF the main thread
        var current: List<T> = (ramHit?.items as? List<T>) ?: emptyList()
        var savedAt: Long? = ramHit?.savedAt
        var existingPayloadHash: Int? = ramHit?.payloadHash

        if (ramHit == null) {
            val diskPair = withContext(Dispatchers.IO) {
                val entry = cache.read(key) ?: return@withContext null
                val decoded = withContext(Dispatchers.Default) { decode(entry.payload, itemClass) }
                Triple(decoded, entry.savedAt, entry.payload.hashCode())
            }
            if (diskPair != null) {
                current = diskPair.first
                savedAt = diskPair.second
                existingPayloadHash = diskPair.third
                ramLists[key] = RamListEntry(current, savedAt, existingPayloadHash)
                val isFresh = !forceRefresh && (nowStart - savedAt) < ttlMs
                if (isFresh) {
                    emit(CachedList(current, refreshing = false, updatedAt = savedAt, stale = false))
                    return@flow
                }
            }
            emit(CachedList(current, refreshing = true, updatedAt = savedAt, stale = savedAt == null || nowStart - savedAt > ttlMs))
        }

        try {
            // Share FoodHubClient's in-flight deduplication, ETag HTTP cache, and gzip decompression!
            val fresh = FoodHubClient.listTyped(resource, itemClass, filters)
            val now = System.currentTimeMillis()
            val freshJson = withContext(Dispatchers.Default) { FoodHubClient.gson.toJson(fresh) }
            val freshHash = freshJson.hashCode()
            ramLists[key] = RamListEntry(fresh, now, freshHash)
            if (existingPayloadHash != freshHash) {
                withContext(Dispatchers.IO) { cache.write(key, freshJson, now) }
            }
            emit(CachedList(fresh, refreshing = false, updatedAt = now, stale = false))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emit(CachedList(current, refreshing = false, updatedAt = savedAt, refreshError = true, stale = current.isNotEmpty()))
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> observeObject(
        resource: String,
        id: String,
        itemClass: Class<T>,
        ttlMs: Long = 3 * 60_000L,
        forceRefresh: Boolean = false
    ): Flow<CachedObject<T>> = flow {
        val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        val key = "$uid:$resource:item:$id"
        val nowStart = System.currentTimeMillis()

        val ramHit = ramObjects[key]
        if (ramHit != null) {
            val value = ramHit.value as? T
            val isFresh = !forceRefresh && value != null && (nowStart - ramHit.savedAt) < ttlMs
            if (isFresh) {
                emit(CachedObject(value, refreshing = false, updatedAt = ramHit.savedAt, stale = false))
                return@flow
            }
            emit(CachedObject(value, refreshing = true, updatedAt = ramHit.savedAt, stale = true))
        }

        var current: T? = ramHit?.value as? T
        var savedAt: Long? = ramHit?.savedAt

        if (ramHit == null) {
            val diskPair = withContext(Dispatchers.IO) {
                val entry = cache.read(key) ?: return@withContext null
                val decoded = withContext(Dispatchers.Default) {
                    runCatching { FoodHubClient.gson.fromJson(entry.payload, itemClass) }.getOrNull()
                }
                decoded?.let { it to entry.savedAt }
            }
            if (diskPair != null) {
                current = diskPair.first
                savedAt = diskPair.second
                ramObjects[key] = RamObjectEntry(current, savedAt)
                val isFresh = !forceRefresh && (nowStart - savedAt) < ttlMs
                if (isFresh) {
                    emit(CachedObject(current, refreshing = false, updatedAt = savedAt, stale = false))
                    return@flow
                }
            }
            emit(CachedObject(current, refreshing = true, updatedAt = savedAt, stale = savedAt == null || nowStart - savedAt > ttlMs))
        }

        try {
            val fresh = FoodHubClient.getTyped(resource, id, itemClass)
            val now = System.currentTimeMillis()
            ramObjects[key] = RamObjectEntry(fresh, now)
            withContext(Dispatchers.IO) {
                cache.write(key, FoodHubClient.gson.toJson(fresh), now)
            }
            emit(CachedObject(fresh, refreshing = false, updatedAt = now, stale = false))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emit(CachedObject(current, refreshing = false, updatedAt = savedAt, refreshError = true, stale = current != null))
        }
    }

    private fun <T> decode(json: String, itemClass: Class<T>): List<T> = try {
        val array = FoodHubClient.gson.fromJson(json, JsonArray::class.java) ?: JsonArray()
        array.map { FoodHubClient.gson.fromJson(it, itemClass) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun ttlFor(resource: String): Long = when (resource) {
        "orders" -> 12_000L
        "stores", "dishes", "categories" -> 3 * 60_000L
        else -> 45_000L
    }
}
