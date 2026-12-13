package com.bernaferrari.bravedns.service

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnNetworkUpdateTest {
    private val unchanged = BraveVPNService.NetworkChanges(false, false, false, false)

    @Test fun onlyAutomaticRoutesRestartForRouteChanges() {
        val change = unchanged.copy(routesChanged = true)
        assertEquals(VpnNetworkUpdate(false, false, false), change.updateForConnection(false, false))
        assertEquals(VpnNetworkUpdate(true, true, false), change.updateForConnection(true, false))
    }

    @Test fun networkAndSsidChangesDoNotRequireATunnelRestart() {
        val wifi = unchanged.copy(ssidChanged = true)
        val handoff = unchanged.copy(netChanged = true)
        assertEquals(VpnNetworkUpdate(false, false, true), wifi.updateForConnection(true, false))
        assertEquals(VpnNetworkUpdate(true, false, true), handoff.updateForConnection(true, false))
    }

    @Test fun mtuAndForcedRestartsAreIndependentOfDnsAndProxies() {
        val restart = VpnNetworkUpdate(false, true, false)
        assertEquals(restart, unchanged.copy(mtuChanged = true).updateForConnection(false, false))
        assertEquals(restart, unchanged.updateForConnection(true, true))
        assertEquals(VpnNetworkUpdate(true, true, true), BraveVPNService.NetworkChanges().updateForConnection(true, false))
    }
}
