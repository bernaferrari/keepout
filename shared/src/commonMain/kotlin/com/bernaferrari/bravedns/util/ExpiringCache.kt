/*
 * Copyright 2026 RethinkDNS and its authors
 */
package com.bernaferrari.bravedns.util

import com.bernaferrari.bravedns.platform.PlatformLock
import com.bernaferrari.bravedns.platform.currentTimeMillis

class ExpiringCache<K, V>(
    private val maxSize: Long,
    private val expireAfterWriteMs: Long,
    private val onRemoval: ((key: K, value: V, cause: RemovalCause) -> Unit)? = null,
    private val clock: () -> Long = ::currentTimeMillis,
) {
    enum class RemovalCause {
        EXPIRED,
        SIZE,
        MANUAL,
        REPLACED,
    }

    private data class Entry<V>(val value: V, val expiresAtMs: Long)
    private data class Removal<K, V>(val key: K, val value: V, val cause: RemovalCause)

    private val lock = PlatformLock()
    private val map = LinkedHashMap<K, Entry<V>>()
    private var nextExpiryAtMs: Long = Long.MAX_VALUE

    fun getIfPresent(key: K): V? {
        var removals: List<Removal<K, V>> = emptyList()
        val value = lock.withLock {
            val now = clock()
            var collected: MutableList<Removal<K, V>>? = null
            if (now >= nextExpiryAtMs) {
                collected = mutableListOf()
                purgeExpiredLocked(now, collected)
            }
            val entry = map[key]
            val result = if (entry == null) {
                null
            } else if (entry.expiresAtMs <= now) {
                val removalList = collected ?: mutableListOf<Removal<K, V>>().also { collected = it }
                map.remove(key)?.let { removalList += Removal(key, it.value, RemovalCause.EXPIRED) }
                null
            } else {
                // refresh LRU order
                map.remove(key)
                map[key] = entry
                entry.value
            }
            removals = collected ?: emptyList()
            result
        }
        notifyRemovals(removals)
        return value
    }

    fun put(key: K, value: V) {
        val removals = mutableListOf<Removal<K, V>>()
        lock.withLock {
            val now = clock()
            purgeExpiredLocked(now, removals)
            map[key]?.let { removals += Removal(key, it.value, RemovalCause.REPLACED) }
            map.remove(key)
            val expiresAt = if (expireAfterWriteMs > Long.MAX_VALUE - now) {
                Long.MAX_VALUE
            } else {
                now + expireAfterWriteMs
            }
            map[key] = Entry(value, expiresAt)
            nextExpiryAtMs = minOf(nextExpiryAtMs, expiresAt)
            trimToMaxSizeLocked(removals)
        }
        notifyRemovals(removals)
    }

    fun invalidate(key: K) {
        val removal = lock.withLock {
            map.remove(key)?.let { Removal(key, it.value, RemovalCause.MANUAL) }
        }
        if (removal != null) notifyRemovals(listOf(removal))
    }

    fun invalidateAll() {
        val removals = lock.withLock {
            val removed = map.map { (key, entry) -> Removal(key, entry.value, RemovalCause.MANUAL) }
            map.clear()
            nextExpiryAtMs = Long.MAX_VALUE
            removed
        }
        notifyRemovals(removals)
    }

    fun size(): Int = lock.withLock { map.size }

    private fun trimToMaxSizeLocked(removals: MutableList<Removal<K, V>>) {
        var trimming = true
        while (map.size > maxSize && trimming) {
            val eldest = map.entries.firstOrNull()
            val entry = eldest?.let { map.remove(it.key) }
            if (eldest == null || entry == null) {
                trimming = false
            } else {
                removals += Removal(eldest.key, entry.value, RemovalCause.SIZE)
            }
        }
    }

    private fun purgeExpiredLocked(now: Long, removals: MutableList<Removal<K, V>>) {
        if (now < nextExpiryAtMs) return
        val expiredKeys = map.entries.filter { it.value.expiresAtMs <= now }.map { it.key }
        expiredKeys.forEach { key ->
            map.remove(key)?.let { removals += Removal(key, it.value, RemovalCause.EXPIRED) }
        }
        nextExpiryAtMs = map.values.minOfOrNull { it.expiresAtMs } ?: Long.MAX_VALUE
    }

    private fun notifyRemovals(removals: List<Removal<K, V>>) {
        removals.forEach { onRemoval?.invoke(it.key, it.value, it.cause) }
    }
}
