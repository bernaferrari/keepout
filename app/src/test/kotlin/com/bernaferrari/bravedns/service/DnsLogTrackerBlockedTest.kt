package com.bernaferrari.bravedns.service

import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.database.DnsLogRepository
import com.bernaferrari.bravedns.net.doh.Transaction
import com.celzero.firestack.backend.Backend
import io.mockk.mockk
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
        ApplicationProvider.getApplicationContext()
    )

    @Test fun absentAnswersNeedEvidenceBeforeCountingAsBlocked() = runTest {
        val transaction = Transaction().apply {
            type = 1L
            status = Transaction.Status.COMPLETE
            response = "--"
        }
        assertFalse(tracker.makeDnsLogObj(transaction).isBlocked)
        transaction.upstreamBlock = true
        assertTrue(tracker.makeDnsLogObj(transaction).isBlocked)
        transaction.upstreamBlock = false
        transaction.blocklist = "list"
        assertTrue(tracker.makeDnsLogObj(transaction).isBlocked)
    }

    @Test fun explicitBlocksAndMultipleAnswersKeepTheirOrder() = runTest {
        val transaction = Transaction().apply {
            type = 1L
            id = Backend.BlockAll
            status = Transaction.Status.COMPLETE
            response = "192.0.2.1,192.0.2.2"
        }
        val log = tracker.makeDnsLogObj(transaction)
        assertTrue(log.isBlocked)
        assertEquals(log.response, log.responseIps.substringBefore(','))
        // A country code, when available, is rendered as "CC (address)".
        val addresses = log.responseIps.split(',').map { it.substringAfter('(').removeSuffix(")") }
        assertEquals(listOf("192.0.2.1", "192.0.2.2"), addresses)
    }

    @Test fun pendingTextIsBoundedAndErrorsUseTheStatus() = runTest {
        val transaction = Transaction()
        assertEquals("START", tracker.makeDnsLogObj(transaction).response)
        transaction.response = "a".repeat(150)
        assertEquals("a".repeat(100), tracker.makeDnsLogObj(transaction).response)
        transaction.status = Transaction.Status.SEND_FAIL
        assertEquals("SEND_FAIL", tracker.makeDnsLogObj(transaction).response)
    }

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
