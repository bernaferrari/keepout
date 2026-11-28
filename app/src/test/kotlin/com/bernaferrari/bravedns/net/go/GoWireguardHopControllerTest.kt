package com.bernaferrari.bravedns.net.go

import org.junit.Assert.assertEquals
import org.junit.Test
import org.objenesis.ObjenesisStd

class GoWireguardHopControllerTest {
    @Test
    fun socks5UrlEncodesSpacesAsPercent20() {
        val controller = ObjenesisStd().newInstance(GoWireguardHopController::class.java)
        val url = controller.constructSocks5ProxyUrl("user name", "pass word", "127.0.0.1", 1080)
        assertEquals("socks5://user%20name:pass%20word@127.0.0.1:1080", url)
    }

    @Test
    fun proxyUrlCredentialRedactionPreservesHostPortAndPath() {
        assertEquals(
            "http://example.com:8080/path",
            redactProxyUrlCredentials("http://user:pass@example.com:8080/path")
        )
        assertEquals(
            "socks5://example.com:1080",
            redactProxyUrlCredentials("socks5://user:pass@example.com:1080")
        )
        assertEquals(
            "http://example.com:8080/path",
            redactProxyUrlCredentials("http://example.com:8080/path")
        )
    }
}
