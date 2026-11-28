package com.bernaferrari.bravedns.network

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class DnsWireFormatTest {
    @Test
    fun buildQueryUsesAsciiLabelByteLengths() {
        val query = DnsWireFormat.buildQuery("example.com")

        assertEquals(7, query[12].toInt())
        assertEquals('e'.code, query[13].toInt())
        assertEquals(3, query[20].toInt())
        assertEquals('c'.code, query[21].toInt())
        assertEquals(0, query[24].toInt())
        assertEquals(29, query.size)
    }

    @Test
    fun buildQueryUsesUtf8OctetLengthRatherThanCharacterLength() {
        val query = DnsWireFormat.buildQuery("é.example")

        assertEquals(2, query[12].toInt())
        assertContentEquals(byteArrayOf(0xC3.toByte(), 0xA9.toByte()), query.copyOfRange(13, 15))
        assertEquals(7, query[15].toInt())
        assertEquals('e'.code, query[16].toInt())
        assertEquals(0, query[23].toInt())
        assertEquals(28, query.size)
    }

    @Test
    fun parseAddressesHandlesZeroQuestions() {
        assertEquals(listOf("1.2.3.4"), DnsWireFormat.parseAddresses(response(questionCount = 0)))
    }

    @Test
    fun parseAddressesHandlesOneQuestion() {
        assertEquals(listOf("1.2.3.4"), DnsWireFormat.parseAddresses(response(questionCount = 1)))
    }

    @Test
    fun parseAddressesHandlesTwoQuestions() {
        assertEquals(listOf("1.2.3.4"), DnsWireFormat.parseAddresses(response(questionCount = 2)))
    }

    @Test
    fun parseAddressesRejectsTruncatedPacketsWithoutThrowing() {
        assertEquals(emptyList(), DnsWireFormat.parseAddresses(ByteArray(4)))
        assertEquals(emptyList(), DnsWireFormat.parseAddresses(response(questionCount = 1).copyOfRange(0, 15)))
        assertEquals(emptyList(), DnsWireFormat.parseAddresses(response(questionCount = 0).copyOfRange(0, 13)))
    }

    private fun response(questionCount: Int): ByteArray {
        val header = byteArrayOf(
            0x12, 0x34,
            0x81.toByte(), 0x80.toByte(),
            (questionCount shr 8).toByte(), questionCount.toByte(),
            0x00, 0x01,
            0x00, 0x00,
            0x00, 0x00,
        )
        val question = question()
        val answer = byteArrayOf(
            0xC0.toByte(), 0x0C,
            0x00, 0x01,
            0x00, 0x01,
            0x00, 0x00, 0x00, 0x3C,
            0x00, 0x04,
            0x01, 0x02, 0x03, 0x04,
        )
        return header + ByteArray(question.size * questionCount) { index -> question[index % question.size] } + answer
    }

    private fun question(): ByteArray =
        byteArrayOf(7) + "example".encodeToByteArray() + byteArrayOf(3) + "com".encodeToByteArray() +
            byteArrayOf(0, 0, 1, 0, 1)
}
