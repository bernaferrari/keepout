package com.bernaferrari.bravedns.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelImportReaderTest {
    @Test
    fun `readConfig accepts exact per-file budget`() = runTest {
        val bytes = ByteArray(TunnelImportReader.MAX_CONFIG_BYTES) { 'a'.code.toByte() }

        val read = TunnelImportReader.readConfig(ByteArrayInputStream(bytes))

        assertEquals(bytes.size, read.size)
    }

    @Test
    fun `readConfig rejects one byte over per-file budget`() = runTest {
        val bytes = ByteArray(TunnelImportReader.MAX_CONFIG_BYTES + 1)

        val failure = runCatching { TunnelImportReader.readConfig(ByteArrayInputStream(bytes)) }.exceptionOrNull()

        assertTrue(failure is IOException)
    }


    @Test
    fun `zip config accepts exact per-entry budget`() = runTest {
        val zip = zipBytes("one.conf" to ByteArray(TunnelImportReader.MAX_CONFIG_BYTES))
        var size = 0

        TunnelImportReader.forEachConfig(ByteArrayInputStream(zip)) { _, bytes -> size = bytes.size }

        assertEquals(TunnelImportReader.MAX_CONFIG_BYTES, size)
    }

    @Test
    fun `zip config rejects one byte over per-entry budget`() = runTest {
        val zip = zipBytes("one.conf" to ByteArray(TunnelImportReader.MAX_CONFIG_BYTES + 1))

        val failure = runCatching {
            TunnelImportReader.forEachConfig(ByteArrayInputStream(zip)) { _, _ -> }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
    }

    @Test
    fun `zip reader accepts mixed archive configs and drains ordinary text entries`() = runTest {
        val zip = zipBytes(
            "nested/one.CONF" to "config-one".toByteArray(),
            "notes.txt" to "ordinary text".toByteArray(),
            "two.conf" to "config-two".toByteArray(),
        )
        val accepted = linkedMapOf<String, String>()

        TunnelImportReader.forEachConfig(ByteArrayInputStream(zip)) { name, bytes ->
            accepted[name] = bytes.decodeToString()
        }

        assertEquals(linkedMapOf("one" to "config-one", "two" to "config-two"), accepted)
    }

    @Test
    fun `zip reader enforces aggregate expanded input across all entries`() = runTest {
        val zip = zipBytes(
            "ignored.txt" to ByteArray(7),
            "one.conf" to ByteArray(7),
        )

        val failure = runCatching {
            TunnelImportReader.forEachConfig(
                ByteArrayInputStream(zip),
                maxAggregateBytes = 10,
            ) { _, _ -> }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
    }

    @Test
    fun `zip reader enforces entry count`() = runTest {
        val zip = zipBytes(
            "one.conf" to byteArrayOf(1),
            "two.conf" to byteArrayOf(2),
            "three.conf" to byteArrayOf(3),
        )

        val failure = runCatching {
            TunnelImportReader.forEachConfig(ByteArrayInputStream(zip), maxEntries = 2) { _, _ -> }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
    }

    @Test
    fun `read cancellation stops without consuming further chunks`() = runTest {
        var reads = 0
        lateinit var job: Job
        val input = object : InputStream() {
            override fun read(): Int = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads++
                job.cancel()
                buffer[offset] = 1
                return 1
            }
        }
        job = launch { TunnelImportReader.readConfig(input) }

        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, reads)
    }


    @Test
    fun `zip cancellation stops before the next entry`() = runTest {
        val zip = zipBytes(
            "one.conf" to byteArrayOf(1),
            "two.conf" to byteArrayOf(2),
        )
        var accepted = 0
        lateinit var job: Job
        job = launch {
            TunnelImportReader.forEachConfig(ByteArrayInputStream(zip)) { _, _ ->
                accepted++
                job.cancel()
            }
        }

        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, accepted)
    }

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
