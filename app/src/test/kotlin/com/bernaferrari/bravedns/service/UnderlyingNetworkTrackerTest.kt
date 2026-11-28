package com.bernaferrari.bravedns.service

import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UnderlyingNetworkTrackerTest {
    @Test
    fun dnsServerSetComparisonUsesAddressEquality() {
        val current = setOf(networkProperties(dns = listOf(ipv4("1.1.1.1"))))
        val equalNewInstance = setOf(networkProperties(dns = listOf(ipv4("1.1.1.1"))))
        val changed = setOf(networkProperties(dns = listOf(ipv4("8.8.8.8"))))

        assertFalse(hasDnsServerSetChanged(current, equalNewInstance))
        assertTrue(hasDnsServerSetChanged(current, changed))
    }

    @Test
    fun linkAddressSetComparisonUsesAddressEquality() {
        val current = setOf(networkProperties(link = listOf(ipv4("10.0.0.2"))))
        val equalNewInstance = setOf(networkProperties(link = listOf(ipv4("10.0.0.2"))))
        val changed = setOf(networkProperties(link = listOf(ipv4("10.0.0.3"))))

        assertFalse(hasLinkAddressSetChanged(current, equalNewInstance))
        assertTrue(hasLinkAddressSetChanged(current, changed))
    }

    private fun networkProperties(
        dns: List<InetAddress> = emptyList(),
        link: List<InetAddress> = emptyList()
    ): ConnectionMonitor.NetworkProperties {
        val linkAddresses = link.map { address ->
            mockk<LinkAddress>().also { linkAddress ->
                every { linkAddress.address } returns address
            }
        }
        val linkProperties = mockk<LinkProperties> {
            every { dnsServers } returns dns
            every { this@mockk.linkAddresses } returns linkAddresses
        }
        return ConnectionMonitor.NetworkProperties(
            mockk<Network>(),
            mockk<NetworkCapabilities>(),
            linkProperties,
            "test",
            null
        )
    }

    private fun ipv4(address: String): InetAddress {
        val bytes = address.split('.').map { it.toInt().toByte() }.toByteArray()
        return InetAddress.getByAddress(bytes)
    }
}
