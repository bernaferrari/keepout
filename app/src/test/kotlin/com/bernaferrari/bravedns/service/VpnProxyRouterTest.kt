package com.bernaferrari.bravedns.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objenesis.ObjenesisStd

class VpnProxyRouterTest {
    private val host = ObjenesisStd().newInstance(BraveVPNService::class.java)
    private val router = VpnProxyRouter(host)

    @Test
    fun `special app detection delegates proxy app matching`() {
        val matching = snapshot(packageName = "com.test.app", socks5ProxyAppName = "com.test.app")
        val different = snapshot(packageName = "com.test.app", socks5ProxyAppName = "com.other.app")

        assertTrue(router.isSpecialApp(matching))
        assertFalse(router.isSpecialApp(different))
    }

    private fun snapshot(packageName: String, socks5ProxyAppName: String?) = ProxyRoutingSnapshot(
        uid = 1000,
        packageName = packageName,
        appExcludedFromProxy = false,
        isDnsFirewallMode = true,
        isProxyEnabled = true,
        isOrbotProxyEnabled = false,
        isCustomSocks5Enabled = true,
        isCustomHttpProxyEnabled = false,
        isDnsProxyActive = false,
        orbotProxyAppName = null,
        socks5ProxyAppName = socks5ProxyAppName,
        httpProxyAppName = null,
        dnsProxyAppName = null,
        orbotProxyAssignedToApp = false,
    )
}
