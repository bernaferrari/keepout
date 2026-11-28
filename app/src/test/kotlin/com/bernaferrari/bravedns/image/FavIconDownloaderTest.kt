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
    fun `duckduckgo domain url is empty for ip literals and single label hosts`() {
        assertEquals("", FavIconDownloader.getDomainUrlFromFdqnDuckduckgo("192.168.1.1"))
        assertEquals("", FavIconDownloader.getDomainUrlFromFdqnDuckduckgo("localhost"))
    }

    @Test
    fun `duckduckgo domain url uses registrable domain`() {
        assertEquals(
            "https://icons.duckduckgo.com/ip2/example.com.ico",
            FavIconDownloader.getDomainUrlFromFdqnDuckduckgo("sub.example.com")
        )
    }
}
