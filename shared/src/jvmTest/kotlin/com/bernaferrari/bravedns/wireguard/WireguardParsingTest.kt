package com.bernaferrari.bravedns.wireguard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WireguardParsingTest {
    private fun peerWithEndpoint(endpoint: String): Peer =
        Peer.Builder()
            .parsePublicKey("test-public")
            .parseEndpoint(endpoint)
            .build()

    @Test
    fun bracketedIpv6EndpointIsNumericRatherThanUnresolved() {
        val peer = peerWithEndpoint("[2001:db8::1]:51820")

        assertNotNull(peer.getEndpoint())
        assertNull(peer.getEndpointText())
    }

    @Test
    fun hostnameEndpointRemainsUnresolvedText() {
        val peer = peerWithEndpoint("vpn.example.com:51820")

        assertNotNull(peer.getEndpoint())
        assertEquals("vpn.example.com:51820", peer.getEndpointText())
    }

    @Test
    fun negativeNetworkMasksAreRejected() {
        assertFailsWith<ParseException> { InetNetwork.parse("10.0.0.1/-5") }
        assertFailsWith<ParseException> { InetNetwork.parse("2001:db8::1/-1") }
    }

    @Test
    fun validNetworkMasksAndMasklessAddressesStillParse() {
        assertEquals(24, InetNetwork.parse("10.0.0.1/24").mask)
        assertEquals(32, InetNetwork.parse("10.0.0.1").mask)
    }

    @Test
    fun emptyEndpointHostsAreRejected() {
        assertFailsWith<ParseException> { InetEndpoint.parse(":51820") }
        assertFailsWith<ParseException> { InetEndpoint.parse("[]:51820") }
    }
}
