package com.bernaferrari.bravedns.iab

import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BillingApiFactoryTest {
    @Test
    fun didTokensAreSeparatedByEnvironment() {
        val factory = BillingApiFactory(mockk<PersistentState>())

        factory.setDidToken(test = true, "test-tok")

        assertEquals("test-tok", factory.didToken(test = true))
        assertNull(factory.didToken(test = false))

        factory.setDidToken(test = false, "prod-tok")

        assertEquals("prod-tok", factory.didToken(test = false))
        assertEquals("test-tok", factory.didToken(test = true))
    }
    @Test
    fun fallbackRunsAfterPrimaryServerFailure() = kotlinx.coroutines.test.runTest {
        var primaryCalls = 0
        var fallbackCalls = 0
        val result = withBillingFallback(
            test = false,
            operation = "/op",
            primary = {
                primaryCalls++
                BillingHttpResponse(500, null, "server error")
            },
            fallback = {
                fallbackCalls++
                BillingHttpResponse(200, null, null)
            },
        )

        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
        assertEquals(200, result.code)
    }

    @Test
    fun fallbackNetworkFailureAfterServerFailureIsNotRetriedAgain() = kotlinx.coroutines.test.runTest {
        var primaryCalls = 0
        var fallbackCalls = 0

        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                withBillingFallback(
                    test = false,
                    operation = "/op",
                    primary = {
                        primaryCalls++
                        BillingHttpResponse(500, null, "server error")
                    },
                            fallback = {
                        fallbackCalls++
                        throw java.io.IOException("offline")
                    },
                )
            }
        }

        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun testEnvironmentNeverFallsBackAfterServerFailure() = kotlinx.coroutines.test.runTest {
        var fallbackCalls = 0
        val result = withBillingFallback(
            test = true,
            operation = "/op",
            primary = { BillingHttpResponse(500, null, "server error") },
            fallback = {
                fallbackCalls++
                BillingHttpResponse(200, null, null)
            },
        )

        assertEquals(500, result.code)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun cancellationDoesNotTriggerFallback() = kotlinx.coroutines.test.runTest {
        var fallbackCalls = 0

        org.junit.Assert.assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            kotlinx.coroutines.runBlocking {
                withBillingFallback(
                    test = false,
                    operation = "/op",
                    primary = { throw kotlinx.coroutines.CancellationException("cancelled") },
                    fallback = {
                        fallbackCalls++
                        BillingHttpResponse(200, null, null)
                    },
                )
            }
        }

        assertEquals(0, fallbackCalls)
    }

}
