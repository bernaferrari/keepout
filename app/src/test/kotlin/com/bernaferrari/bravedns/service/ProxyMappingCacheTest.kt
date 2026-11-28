package com.bernaferrari.bravedns.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProxyMappingCacheTest {
    @Test fun `readers see old complete snapshot while update is suspended`() = runTest {
        val cache = ProxyMappingCache<String>()
        cache.update { setOf("old") }
        val gate = CompletableDeferred<Unit>()
        val update = async(StandardTestDispatcher(testScheduler)) {
            cache.update {
                gate.await()
                setOf("new")
            }
        }
        runCurrent()

        assertEquals(setOf("old"), cache.snapshot)
        gate.complete(Unit)
        advanceUntilIdle()
        update.await()
        assertEquals(setOf("new"), cache.snapshot)
    }

    @Test fun `failed write keeps previous snapshot`() = runTest {
        val cache = ProxyMappingCache<String>()
        cache.update { setOf("old") }

        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                cache.update { throw IllegalStateException("write failed") }
            }
        }
        assertEquals(setOf("old"), cache.snapshot)
    }

    @Test fun `cancelled first update still commits before second update`() = runTest {
        val cache = ProxyMappingCache<String>()
        val firstEntered = CompletableDeferred<Unit>()
        val finishFirst = CompletableDeferred<Unit>()
        val first = async(StandardTestDispatcher(testScheduler)) {
            cache.update {
                firstEntered.complete(Unit)
                finishFirst.await()
                it + "first"
            }
        }
        runCurrent()
        firstEntered.await()
        val second = async(StandardTestDispatcher(testScheduler)) {
            cache.update { it + "second" }
        }
        runCurrent()
        first.cancel()
        finishFirst.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("first", "second"), cache.snapshot)
        assertEquals(2, second.await())
    }
}
