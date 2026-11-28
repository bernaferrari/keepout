package com.bernaferrari.bravedns.wireguard

import com.bernaferrari.bravedns.database.WgHopMap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WgHopManagerTest {
    @Test
    fun canRouteRejectsSourceAlreadyUsedAsActiveHopTarget() {
        val mapping = WgHopMap(0, "wg1", "wg2", true, "")
        assertFalse(canRouteHop("wg2", listOf(mapping)))
    }

    @Test
    fun canRouteAllowsSourceWithOnlyOutgoingHop() {
        val mapping = WgHopMap(0, "wg2", "wg3", true, "")
        assertTrue(canRouteHop("wg2", listOf(mapping)))
        assertTrue(canRouteHop("wg4", listOf(mapping)))
    }
}
