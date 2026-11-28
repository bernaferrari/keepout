package com.bernaferrari.bravedns.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objenesis.ObjenesisStd

class VpnInterfacePolicyTest {
    private val host = ObjenesisStd().newInstance(BraveVPNService::class.java)
    private val policy = VpnInterfacePolicy(host)

    @Test
    fun `dns port classification matches dns and private dns ports`() {
        assertTrue(policy.isDns(53))
        assertFalse(policy.isDns(443))
        assertTrue(policy.isPrivateDns(853))
        assertFalse(policy.isPrivateDns(53))
    }

    @Test
    fun `exponential base doubles by attempt`() {
        assertEquals(50L, policy.exp(0))
        assertEquals(100L, policy.exp(1))
        assertEquals(400L, policy.exp(3))
    }
}
