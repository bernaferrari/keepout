package com.bernaferrari.bravedns.image

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FavIconDownloaderTest {
    @Test
    fun `icon URLs are limited to DNS hostnames for the two disclosed providers`() {
        listOf("192.168.1.1", "localhost", "printer.local", "host.internal", "host.example", "name/path.com",
            "a.dnsleaktest.com", "123e4567-e89b-12d3-a456-426614174000.example.com").forEach { host ->
            assertEquals(host, emptyList<String>(), FavIconDownloader.iconUrls(host))
        }
        assertEquals(
            listOf("https://favicons.nextdns.io/sub.example.com@2x.png", "https://icons.duckduckgo.com/ip2/sub.example.com.ico"),
            FavIconDownloader.iconUrls("Sub.Example.Com."),
        )
    }
}
