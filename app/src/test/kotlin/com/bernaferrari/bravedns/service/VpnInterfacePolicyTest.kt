package com.bernaferrari.bravedns.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.InternetProtocol
import io.mockk.every
import io.mockk.mockk
import java.net.InetAddress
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

    @Test
    fun `custom lan ipv6 dns matches configured address only`() {
        assertTrue(isCustomLanDnsAddress("fd00::53", "", "fd00::53", InternetProtocol.IPv6.id))
        assertFalse(isCustomLanDnsAddress("", "", "fd00::53", InternetProtocol.IPv6.id))
        assertFalse(isCustomLanDnsAddress("fd00::54", "", "fd00::53", InternetProtocol.IPv6.id))
        assertFalse(isCustomLanDnsAddress("10.0.0.53", "", "fd00::53", InternetProtocol.IPv6.id))
    }

    @Test
    fun `stale active network refresh updates metered and cellular together`() {
        val cm = mockk<ConnectivityManager>()
        val network = mockk<Network>()
        val capabilities = mockk<NetworkCapabilities>()
        every { cm.isActiveNetworkMetered } returns true
        every { cm.activeNetwork } returns network
        every { cm.getNetworkCapabilities(network) } returns capabilities
        every { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } returns false
        val networks = ConnectionMonitor.UnderlyingNetworks(
            ipv4Net = emptyList(),
            ipv6Net = emptyList(),
            vpnRoutes = null,
            useActive = true,
            minMtu = 0,
            isActiveNetworkMetered = false,
            isActiveNetworkCellular = true,
            activeSsid = null,
            lastUpdated = 0L,
            dnsServers = emptyMap<InetAddress, Network>(),
        )

        refreshUnderlyingNetworkStateIfStale(networks, cm, Constants.ACTIVE_NETWORK_CHECK_THRESHOLD_MS + 1L)

        assertTrue(networks.isActiveNetworkMetered)
        assertFalse(networks.isActiveNetworkCellular)
    }
}
