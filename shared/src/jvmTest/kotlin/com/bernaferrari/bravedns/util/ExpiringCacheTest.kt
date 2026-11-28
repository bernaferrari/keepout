package com.bernaferrari.bravedns.util

import com.bernaferrari.bravedns.util.ExpiringCache.RemovalCause
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExpiringCacheTest {
    @Test
    fun deterministicClockCoversExpiryLruReplacementAndManualInvalidation() {
        var now = 0L
        val removals = mutableListOf<Triple<Int, String, RemovalCause>>()
        val cache = ExpiringCache<Int, String>(
            maxSize = 2,
            expireAfterWriteMs = 100,
            onRemoval = { key, value, cause -> removals += Triple(key, value, cause) },
            clock = { now },
        )

        cache.put(1, "one")
        now = 10
        cache.put(2, "two")
        now = 20
        assertEquals("one", cache.getIfPresent(1))
        cache.put(3, "three")

        assertEquals(null, cache.getIfPresent(2))
        assertEquals(listOf(Triple(2, "two", RemovalCause.SIZE)), removals)

        now = 25
        cache.put(1, "replacement")
        assertEquals(
            listOf(
                Triple(2, "two", RemovalCause.SIZE),
                Triple(1, "one", RemovalCause.REPLACED),
            ),
            removals,
        )

        now = 121
        assertNull(cache.getIfPresent(3))
        assertEquals("replacement", cache.getIfPresent(1))
        cache.invalidate(1)
        cache.put(4, "four")
        cache.invalidateAll()

        assertEquals(
            listOf(
                Triple(2, "two", RemovalCause.SIZE),
                Triple(1, "one", RemovalCause.REPLACED),
                Triple(3, "three", RemovalCause.EXPIRED),
                Triple(1, "replacement", RemovalCause.MANUAL),
                Triple(4, "four", RemovalCause.MANUAL),
            ),
            removals,
        )
        assertEquals(0, cache.size())
    }

    @Test
    fun removalCallbacksCanReenterCacheWithoutDeadlockingOrCorruptingState() {
        var now = 0L
        lateinit var cache: ExpiringCache<Int, String>
        val events = mutableListOf<String>()
        cache = ExpiringCache(
            maxSize = 3,
            expireAfterWriteMs = 1_000,
            onRemoval = { key, _, cause ->
                events += "$key:$cause"
                if (key == 1 && cause == RemovalCause.MANUAL) {
                    events += "size:${cache.size()}"
                    cache.put(2, "reentered")
                }
            },
            clock = { now },
        )

        cache.put(1, "one")
        cache.invalidate(1)

        assertEquals(listOf("1:MANUAL", "size:0"), events)
        assertEquals("reentered", cache.getIfPresent(2))
        now = 1_001
        assertNull(cache.getIfPresent(2))
    }

    @Test
    fun hugeTtlSaturatesInsteadOfOverflowingIntoImmediateExpiry() {
        var now = Long.MAX_VALUE - 10
        val cache = ExpiringCache<Int, String>(
            maxSize = 1,
            expireAfterWriteMs = Long.MAX_VALUE / 2,
            clock = { now },
        )

        cache.put(1, "still-valid")
        assertEquals("still-valid", cache.getIfPresent(1))

        now = Long.MAX_VALUE
        assertNull(cache.getIfPresent(1))
    }

    @Test
    fun concurrentAccessDoesNotThrowOrCorruptTheMap() {
        val cache = ExpiringCache<Int, Int>(maxSize = 128, expireAfterWriteMs = 250)
        val threads = 8
        val iterations = 2_000
        val executor = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val workers = (0 until threads).map { thread ->
            executor.submit {
                try {
                    start.await()
                    repeat(iterations) { iteration ->
                        val key = (thread * 31 + iteration) % 192
                        when ((thread + iteration) % 4) {
                            0 -> cache.put(key, iteration)
                            1 -> cache.getIfPresent(key)
                            2 -> cache.invalidate(key)
                            else -> if (iteration % 97 == 0) cache.invalidateAll() else cache.put(key, iteration)
                        }
                    }
                } catch (error: Throwable) {
                    errors += error
                }
            }
        }

        start.countDown()
        workers.forEach { it.get(15, TimeUnit.SECONDS) }
        executor.shutdown()
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        assertTrue(errors.isEmpty(), "unexpected concurrent cache errors: ${errors.joinToString()}")
        assertTrue(cache.size() <= 128)
    }
}
