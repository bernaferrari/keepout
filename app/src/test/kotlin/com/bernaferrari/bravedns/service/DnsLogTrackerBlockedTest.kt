package com.bernaferrari.bravedns.service

import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.database.DnsLogRepository
import io.mockk.mockk
import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DnsLogTrackerBlockedTest {
    private val tracker = DnsLogTracker(
        mockk<DnsLogRepository>(relaxed = true),
        mockk<PersistentState>(relaxed = true),
        ApplicationProvider.getApplicationContext()
    )

    @Test
    fun `isBlockedDnsDestination detects ipv4 and ipv6 unspecified destinations`() {
        assertTrue(tracker.isBlockedDnsDestination(false, InetAddress.getByName("0.0.0.0")))
        assertTrue(tracker.isBlockedDnsDestination(false, InetAddress.getByName("::")))
    }

    @Test
    fun `isBlockedDnsDestination preserves an existing blocked state`() {
        assertTrue(tracker.isBlockedDnsDestination(true, InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun `isBlockedDnsDestination allows routable destinations when not already blocked`() {
        assertFalse(tracker.isBlockedDnsDestination(false, InetAddress.getByName("1.1.1.1")))
        assertFalse(tracker.isBlockedDnsDestination(false, InetAddress.getByName("2001:db8::1")))
    }
}
