package com.example.dacs_3_composer.feature.customer.cart.presentation

import com.example.dacs_3_composer.data.cache.LocalJsonCache
import java.security.MessageDigest

/**
 * Abstraction for account-scoped durable local cart persistence so CartViewModel
 * can be verified deterministically in JVM JUnit tests (process death & account switch)
 * while using SQLite-backed LocalJsonCache in production.
 */
interface CartPersistenceStore {
    fun readAccountCartJson(uid: String): String?
    fun writeAccountCartJson(uid: String, json: String)
    fun clearAccountCart(uid: String)
}

object SqliteCartPersistenceStore : CartPersistenceStore {
    private fun keyForUid(uid: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(uid.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "cart_v2_$digest"
    }

    override fun readAccountCartJson(uid: String): String? {
        if (uid.isBlank()) return null
        return runCatching { LocalJsonCache.get().read(keyForUid(uid))?.payload }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    override fun writeAccountCartJson(uid: String, json: String) {
        if (uid.isBlank()) return
        runCatching { LocalJsonCache.get().write(keyForUid(uid), json, System.currentTimeMillis()) }
    }

    override fun clearAccountCart(uid: String) {
        if (uid.isBlank()) return
        runCatching { LocalJsonCache.get().write(keyForUid(uid), "", System.currentTimeMillis()) }
    }
}

class InMemoryCartPersistenceStore : CartPersistenceStore {
    private val map = LinkedHashMap<String, String>()

    override fun readAccountCartJson(uid: String): String? =
        if (uid.isBlank()) null else map[uid.trim()]?.takeIf { it.isNotBlank() }

    override fun writeAccountCartJson(uid: String, json: String) {
        if (uid.isBlank()) return
        map[uid.trim()] = json
    }

    override fun clearAccountCart(uid: String) {
        if (uid.isBlank()) return
        map.remove(uid.trim())
    }
}
