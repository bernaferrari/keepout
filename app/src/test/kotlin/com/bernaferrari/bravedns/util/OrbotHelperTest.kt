package com.bernaferrari.bravedns.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class OrbotHelperTest {
    private val helper = OrbotHelper(
        ApplicationProvider.getApplicationContext(),
        mockk<PersistentState>(relaxed = true),
        mockk<AppConfig>(relaxed = true),
    )

    @Test
    fun loopbackHostsAreAcceptedAndRemoteHostsRejected() {
        assertTrue(helper.isLoopbackHost("127.0.0.1"))
        assertTrue(helper.isLoopbackHost("::1"))
        assertTrue(helper.isLoopbackHost("[::1]"))
        assertTrue(helper.isLoopbackHost("localhost"))
        assertTrue(helper.isLoopbackHost("LOCALHOST"))

        assertFalse(helper.isLoopbackHost("192.168.1.1"))
        assertFalse(helper.isLoopbackHost("8.8.8.8"))
        assertFalse(helper.isLoopbackHost("evil.com"))
        assertFalse(helper.isLoopbackHost(""))
        assertFalse(helper.isLoopbackHost(null))
    }

    @Test
    fun httpAddressBracketsIpv6Loopback() {
        assertEquals("http://[::1]:8080", helper.constructHttpAddress("::1", 8080))
        assertEquals("http://127.0.0.1:8080", helper.constructHttpAddress("127.0.0.1", 8080))
    }

    @Test
    fun httpAddressRejectsNonLoopbackInvalidPortAndMalformedHostWithoutThrowing() {
        assertNull(helper.constructHttpAddress("192.168.1.1", 8080))
        assertNull(helper.constructHttpAddress("127.0.0.1", 65536))
        assertNull(helper.constructHttpAddress("127.0.0.1:8080", 8080))
        assertNull(helper.constructHttpAddress("[::1", 8080))
    }
}
