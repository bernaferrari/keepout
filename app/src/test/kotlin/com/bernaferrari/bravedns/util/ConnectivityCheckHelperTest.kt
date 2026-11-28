package com.bernaferrari.bravedns.util

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ConnectivityCheckHelperTest {
    @Test
    fun `extractProbeHost extracts hostname from urls`() {
        assertEquals("example.com", ConnectivityCheckHelper.extractProbeHost("https://example.com/generate_204"))
    }

    @Test
    fun `extractProbeHost extracts bracketed ipv6 host from urls`() {
        assertEquals(
            "2001:4860:4860::8888",
            ConnectivityCheckHelper.extractProbeHost("https://[2001:4860:4860::8888]:443/dns-query")
        )
    }

    @Test
    fun `extractProbeHost keeps bare ip literals unchanged`() {
        assertEquals("1.1.1.1", ConnectivityCheckHelper.extractProbeHost("1.1.1.1"))
        assertEquals("2606:4700:4700::1111", ConnectivityCheckHelper.extractProbeHost("2606:4700:4700::1111"))
    }
}
