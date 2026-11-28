package com.bernaferrari.bravedns.util

import android.app.Application
import android.content.ContextWrapper
import android.widget.Toast
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UtilitiesTest {
    @Test
    fun `copyWithStream continues after a zero byte read`() {
        val payload = ByteArray(1_024) { (it % 251).toByte() }
        val input = ZeroOnceInputStream(payload)
        val output = ByteArrayOutputStream()

        assertTrue(Utilities.copyWithStream(input, output))
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test
    fun `showToastUiCentered unwraps application context wrappers`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val wrapped = ContextWrapper(application)

        Utilities.showToastUiCentered(wrapped, "wrapped toast", Toast.LENGTH_SHORT)
        ShadowLooper.idleMainLooper()

        assertEquals("wrapped toast", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `isUnspecifiedIp recognizes ipv4 and ipv6 unspecified forms`() {
        listOf("0.0.0.0", "::", "::0", "0:0:0:0:0:0:0:0").forEach {
            assertTrue(Utilities.isUnspecifiedIp(it))
        }
        listOf("1.1.1.1", "2001:db8::1").forEach {
            assertTrue(!Utilities.isUnspecifiedIp(it))
        }
    }

    private class ZeroOnceInputStream(private val bytes: ByteArray) : InputStream() {
        private var index = 0
        private var reads = 0

        override fun read(): Int = if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (index >= bytes.size) return -1
            reads += 1
            if (reads == 2) return 0
            val count = minOf(length, bytes.size - index)
            bytes.copyInto(buffer, offset, index, index + count)
            index += count
            return count
        }
    }
}
