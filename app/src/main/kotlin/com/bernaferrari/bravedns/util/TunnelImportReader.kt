package com.bernaferrari.bravedns.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object TunnelImportReader {
    const val MAX_CONFIG_BYTES = 1024 * 1024
    const val MAX_AGGREGATE_BYTES = 16 * 1024 * 1024
    const val MAX_ENTRIES = 256
    private const val BUFFER_BYTES = 8 * 1024

    suspend fun readConfig(input: InputStream): ByteArray = readLimited(input, MAX_CONFIG_BYTES)

    suspend fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes.toLong()) throw IOException("Input exceeds $maxBytes bytes")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    suspend fun forEachConfig(
        input: InputStream,
        maxConfigBytes: Int = MAX_CONFIG_BYTES,
        maxAggregateBytes: Int = MAX_AGGREGATE_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        accept: suspend (String, ByteArray) -> Unit,
    ) {
        ZipInputStream(input).use { zip ->
            val buffer = ByteArray(BUFFER_BYTES)
            var entries = 0
            var aggregateBytes = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                entries++
                if (entries > maxEntries) throw IOException("Archive exceeds $maxEntries entries")
                val configName = configEntryName(entry.name)
                if (configName == null) {
                    aggregateBytes += drainEntry(zip, buffer, maxAggregateBytes - aggregateBytes)
                } else {
                    val bytes = readEntry(zip, buffer, maxConfigBytes, maxAggregateBytes - aggregateBytes)
                    aggregateBytes += bytes.size.toLong()
                    accept(configName, bytes)
                }
            }
        }
    }

    private suspend fun readEntry(
        zip: ZipInputStream,
        buffer: ByteArray,
        maxConfigBytes: Int,
        remainingAggregateBytes: Long,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        var total = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = zip.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxConfigBytes) throw IOException("Configuration exceeds $maxConfigBytes bytes")
            if (total.toLong() > remainingAggregateBytes) throw IOException("Archive expanded input exceeds its limit")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private suspend fun drainEntry(
        zip: ZipInputStream,
        buffer: ByteArray,
        remainingAggregateBytes: Long,
    ): Long {
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = zip.read(buffer)
            if (read == -1) break
            total += read
            if (total > remainingAggregateBytes) throw IOException("Archive expanded input exceeds its limit")
        }
        return total
    }

    private fun configEntryName(rawName: String): String? {
        val name = rawName.substringAfterLast('/')
        if (!name.endsWith(".conf", ignoreCase = true)) return null
        return name.substring(0, name.length - ".conf".length)
    }
}
