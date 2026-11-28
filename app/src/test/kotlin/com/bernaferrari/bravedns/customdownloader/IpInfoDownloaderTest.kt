package com.bernaferrari.bravedns.customdownloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IpInfoDownloaderTest {
    @Test fun `lan ip detection covers unspecified loopback and private addresses`() {
        assertEquals(true, IpInfoDownloader.isLanIp("0.0.0.0"))
        assertEquals(true, IpInfoDownloader.isLanIp("::"))
        assertEquals(true, IpInfoDownloader.isLanIp("127.0.0.1"))
        assertEquals(true, IpInfoDownloader.isLanIp("192.168.1.1"))
        assertEquals(false, IpInfoDownloader.isLanIp("8.8.8.8"))
    }

    @Test fun `rate limit cooldown is monotonic capped and overflow safe`() {
        var previous = 0L
        for (attempt in 0..100) {
            val cooldown = IpInfoDownloader.computeRateLimitCooldownMs(attempt)
            assertTrue(cooldown >= previous)
            assertTrue(cooldown <= IpInfoDownloader.MAX_COOLDOWN_MILLIS)
            previous = cooldown
        }
        assertEquals(IpInfoDownloader.MAX_COOLDOWN_MILLIS, IpInfoDownloader.computeRateLimitCooldownMs(100))
    }
}
