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
}
