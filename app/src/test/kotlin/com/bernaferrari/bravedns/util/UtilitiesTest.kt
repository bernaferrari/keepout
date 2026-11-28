package com.bernaferrari.bravedns.util

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UtilitiesTest {
    @Test
    fun `copyWithStream continues after a zero byte read`() {
        val payload = ByteArray(1_024) { (it % 251).toByte() }
        val input = ZeroOnceInputStream(payload)
        val output = ByteArrayOutputStream()

        assertTrue(Utilities.copyWithStream(input, output))
        assertArrayEquals(payload, output.toByteArray())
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
