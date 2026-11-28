package com.bernaferrari.bravedns.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnConnectionStateTest {
    @Test fun pauseWinsOverHealthUntilResumeAndStaleOwnersStayDetached() {
        val states = VpnConnectionState<Any>()
        val service = Any()
        val replacement = Any()

        states.attach(service)
        assertNull(states.status.value)
        assertTrue(states.setPaused(service, true))
        states.health(service, BraveVPNService.State.WORKING)
        states.health(service, null)
        states.health(service, BraveVPNService.State.NEW)
        assertEquals(BraveVPNService.State.PAUSED, states.status.value)

        assertTrue(states.setPaused(service, false))
        assertEquals(BraveVPNService.State.NEW, states.status.value)
        states.health(service, BraveVPNService.State.WORKING)
        assertEquals(BraveVPNService.State.WORKING, states.status.value)

        states.detach(service)
        assertNull(states.status.value)
        states.health(service, BraveVPNService.State.WORKING)
        assertNull(states.status.value)

        states.attach(replacement)
        states.health(service, BraveVPNService.State.FAILING)
        assertNull(states.status.value)
        states.health(replacement, BraveVPNService.State.WORKING)
        assertEquals(BraveVPNService.State.WORKING, states.status.value)
    }

    @Test fun remoteDnsMetadataIsAtomicScopedAndClearedWithOwner() {
        val states = VpnConnectionState<Any>()
        val service = Any()
        val stale = Any()

        states.remoteDns(stale, "stale.example", true)
        assertEquals(null to false, snapshotMetadata(states))

        states.attach(service)
        states.remoteDns(service, "dns.example", true)
        assertEquals("dns.example" to true, snapshotMetadata(states))
        assertEquals(BraveVPNService.State.WORKING, states.status.value)

        assertTrue(states.setPaused(service, true))
        states.remoteDns(service, "later.example", false)
        assertEquals("later.example" to false, snapshotMetadata(states))
        assertEquals(BraveVPNService.State.PAUSED, states.status.value)

        states.detach(service)
        assertEquals(null to false, snapshotMetadata(states))
        assertNull(states.status.value)
        assertFalse(states.setPaused(service, true))
    }

    private fun snapshotMetadata(states: VpnConnectionState<Any>) =
        states.snapshot(requested = false, on = false).let { it.serverName to it.isEch }
}
