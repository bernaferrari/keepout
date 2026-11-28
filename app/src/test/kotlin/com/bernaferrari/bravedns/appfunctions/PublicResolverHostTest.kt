package com.bernaferrari.bravedns.appfunctions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicResolverHostTest {
    @Test fun `endpoint URLs expose only their bare host`() {
        assertEquals(
            "dns.example",
            publicResolverHost("https://user:password@dns.example:8443/dns-query?dns=secret"),
        )
        assertEquals("dns.example", publicResolverHost("tls://dns.example:853"))
        assertEquals("dns.example", publicResolverHost("quic://dns.example"))
        assertEquals("1.1.1.1", publicResolverHost("http://1.1.1.1:53/dns-query"))
    }

    @Test fun `simple hostnames and IP literals remain visible`() {
        assertEquals("dns.example", publicResolverHost("dns.example"))
        assertEquals("1.1.1.1", publicResolverHost("1.1.1.1"))
        assertEquals("[2001:db8::1]", publicResolverHost("[2001:db8::1]"))
    }

    @Test fun `empty malformed and unsupported resolver values are hidden`() {
        assertNull(publicResolverHost(null))
        assertNull(publicResolverHost(""))
        assertNull(publicResolverHost("   "))
        assertNull(publicResolverHost("udp://dns.example"))
        assertNull(publicResolverHost("https://"))
        assertNull(publicResolverHost("not a host"))
    }
}
