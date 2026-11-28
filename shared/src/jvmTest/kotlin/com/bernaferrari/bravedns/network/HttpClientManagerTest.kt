package com.bernaferrari.bravedns.network

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertTrue

class HttpClientManagerTest {
    @Test
    fun concurrentClientAccessReturnsSingleInstances() {
        val executor = Executors.newFixedThreadPool(16)
        try {
            val genericResults = (1..32).map { executor.submit(Callable { HttpClientManager.genericClient(false) }) }.map { it.get() }
            assertTrue(genericResults.all { it === genericResults.first() })

            val billingResults = (1..32).map { executor.submit(Callable { HttpClientManager.billingClient(false) }) }.map { it.get() }
            assertTrue(billingResults.all { it === billingResults.first() })
        } finally {
            executor.shutdown()
        }
    }
}
