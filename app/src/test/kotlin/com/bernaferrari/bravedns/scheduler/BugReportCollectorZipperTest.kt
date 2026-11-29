package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BugReportCollectorZipperTest {
    @Test
    fun `logcat command has no blank arguments and pairs each format with dash v`() {
        val command = BugReportCollector.buildLogcatCommand()

        assertTrue(command.none { it.isBlank() })
        assertEquals(
            listOf("threadtime", "printable", "uid", "year", "descriptive"),
            command.filterIndexed { index, value -> value != "-v" && command.getOrNull(index - 1) == "-v" }
        )
        assertEquals(listOf("logcat", "-d"), command.take(2))
        assertEquals(listOf("-b", "main,crash,events,system"), command.takeLast(2))
    }

    @Test
    fun `diagnostic preferences contain only safe typed fields`() {
        val state = mockk<com.bernaferrari.bravedns.service.PersistentState> {
            every { braveMode } returns 2
            every { internetProtocolType } returns 1
            every { preventDnsLeaks } returns true
            every { protocolTranslationType } returns false
            every { logsEnabled } returns true
        }

        val output = BugReportCollector.diagnosticPreferences(state)

        assertEquals(
            "brave_mode=2\ninternet_protocol=1\nprevent_dns_leaks=true\nprotocol_translation=false\nlocal_logs=true\n",
            output
        )
        verify(exactly = 0) { state.snapshotPreferences() }
    }

    @Test
    fun `archive failure leaves previous zip and exit watermark unchanged`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noBackup = context.noBackupFilesDir
        val zip = File(BugReportZipper.getZipFileName(noBackup))
        zip.delete()
        zip.writeBytes(byteArrayOf(9, 8, 7))
        val report = File(context.cacheDir, "unpublished-report.txt").apply { writeText("report") }
        val state = mockk<com.bernaferrari.bravedns.service.PersistentState>()
        var watermark = 100L
        io.mockk.every { state.lastAppExitInfoTimestamp } answers { watermark }
        io.mockk.every { state.lastAppExitInfoTimestamp = any() } answers { watermark = firstArg() }

        val published = BugReportCollector.publishReport(noBackup, report, 200L, state) { _, _, _ -> false }

        assertFalse(published)
        assertEquals(100L, watermark)
        assertEquals(3, zip.length())
        zip.delete()
        report.delete()
    }

    @Test
    fun `successful publication advances watermark once`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val report = File(context.cacheDir, "published-report.txt").apply { writeText("report") }
        val state = mockk<com.bernaferrari.bravedns.service.PersistentState>()
        var watermark = 100L
        io.mockk.every { state.lastAppExitInfoTimestamp } answers { watermark }
        io.mockk.every { state.lastAppExitInfoTimestamp = any() } answers { watermark = firstArg() }

        val published = BugReportCollector.publishReport(context.noBackupFilesDir, report, 200L, state) { _, _, _ -> true }

        assertTrue(published)
        assertEquals(200L, watermark)
        report.delete()
    }

    @Test
    fun `oversized or empty input does not leave corrupt zero byte zip`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val input = File(context.cacheDir, "oversized-bugreport.txt")
        RandomAccessFile(input, "rw").use { it.setLength(BugReportZipper.MAX_BYTES + 1L) }
        val zip = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        zip.delete()

        assertFalse(BugReportZipper.rezipAll(context.noBackupFilesDir, input))
        assertFalse(zip.exists())

        input.writeBytes(byteArrayOf())
        assertFalse(BugReportZipper.rezipAll(context.noBackupFilesDir, input))
        assertFalse(zip.exists())
        input.delete()
    }

    @Test
    fun `valid inputs create unique readable text entries`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val input = File(context.cacheDir, "valid-bugreport.txt")
        input.writeText("first")
        val zip = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        zip.delete()

        assertTrue(BugReportZipper.rezipAll(context.noBackupFilesDir, input))
        input.writeText("second")
        assertTrue(BugReportZipper.rezipAll(context.noBackupFilesDir, input))

        ZipFile(zip).use { zipFile ->
            val entries = zipFile.entries().toList()
            assertEquals(2, entries.size)
            assertNotEquals(entries[0].name, entries[1].name)
            assertTrue(entries.all { it.name.endsWith(".txt") })
            val bodies = entries.map { zipFile.getInputStream(it).readBytes().decodeToString() }.toSet()
            assertEquals(setOf("first", "second"), bodies)
        }
        input.delete()
        zip.delete()
    }

    @Test
    fun `merge preserves timestamps and keeps newest twenty nine existing reports`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zip = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        zip.delete()
        ZipOutputStream(zip.outputStream()).use { output ->
            repeat(35) { index ->
                val entry = ZipEntry("report_$index.txt").apply { time = 10_000L + index * 2_000L }
                output.putNextEntry(entry)
                output.write("report-$index".toByteArray())
                output.closeEntry()
            }
        }
        val input = File(context.cacheDir, "new-bugreport.txt").apply { writeText("new") }

        assertTrue(BugReportZipper.rezipAll(context.noBackupFilesDir, input))

        ZipFile(zip).use { zipFile ->
            val entries = zipFile.entries().toList()
            assertEquals(30, entries.size)
            assertFalse(entries.any { it.name == "report_0.txt" })
            assertTrue(entries.any { it.name == "report_34.txt" })
            val report7 = zipFile.getEntry("report_7.txt")
            assertEquals(10_000L + 7 * 2_000L, report7.time)
        }
        input.delete()
        zip.delete()
    }

    @Test
    fun `oversize diagnostics are bounded with truncation marker and archive successfully`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val report = File(context.cacheDir, "bounded-bugreport.txt")
        report.delete()
        val budget = 4_096L
        val chunk = ByteArray(budget.toInt()) { 'a'.code.toByte() }
        report.outputStream().buffered().use { output ->
            val writer = BugReportCollector.BudgetedReportWriter(output, budget)
            assertFalse(writer.appendBulk(chunk, chunk.size))
            writer.appendTruncationMarker()
            writer.finish()
        }

        assertTrue(report.length() <= budget)
        assertTrue(report.readText().contains("[truncated: byte budget exhausted]"))
        val zip = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        zip.delete()
        assertTrue(BugReportZipper.rezipAll(context.noBackupFilesDir, report))
        ZipFile(zip).use { zipFile ->
            val entries = zipFile.entries().toList()
            assertEquals(1, entries.size)
            assertTrue(zipFile.getInputStream(entries[0]).readBytes().isNotEmpty())
        }
        report.delete()
        zip.delete()
    }

    @Test
    fun `corrupt archive is rebuilt but unreadable archive path propagates failure`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zip = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        zip.delete()
        zip.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        val input = File(context.cacheDir, "rebuild-bugreport.txt").apply { writeText("new") }

        assertTrue(BugReportZipper.rezipAll(context.noBackupFilesDir, input))
        ZipFile(zip).use { assertEquals(1, it.entries().toList().size) }

        zip.delete()
        zip.mkdir()
        try {
            BugReportZipper.rezipAll(context.noBackupFilesDir, input)
            fail("ordinary archive read failure must propagate")
        } catch (_: Exception) {
            assertTrue(zip.isDirectory)
        }
        zip.deleteRecursively()
        input.delete()
    }

    @Test
    fun `budgeted writer propagates output failure instead of treating it as optional input`() {
        val failing = object : java.io.OutputStream() {
            override fun write(b: Int) { throw IOException("sink failed") }
        }
        val writer = BugReportCollector.BudgetedReportWriter(failing, 1024L)

        try {
            writer.append("report")
            fail("sink failure must propagate")
        } catch (_: IOException) {
        }
    }

    @Test
    fun `before rename cancellation preserves original archive and watermark`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noBackup = context.noBackupFilesDir
        val zip = File(BugReportZipper.getZipFileName(noBackup))
        zip.delete()
        ZipOutputStream(zip.outputStream()).use { }
        val originalBytes = zip.readBytes()
        val report = File(context.cacheDir, "cancelled-report.txt").apply { writeText("report") }
        val state = mockk<com.bernaferrari.bravedns.service.PersistentState>()
        var watermark = 100L
        io.mockk.every { state.lastAppExitInfoTimestamp } answers { watermark }
        io.mockk.every { state.lastAppExitInfoTimestamp = any() } answers { watermark = firstArg() }

        try {
            BugReportCollector.publishReport(noBackup, report, 200L, state) { dir, input, checkActive ->
                BugReportZipper.rezipAll(dir, input) {
                    checkActive()
                    throw kotlinx.coroutines.CancellationException("cancel before rename")
                }
            }
            fail("cancellation must propagate")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }

        assertEquals(100L, watermark)
        assertTrue(zip.isFile)
        assertTrue(zip.readBytes().contentEquals(originalBytes))
        assertTrue(noBackup.listFiles().orEmpty().none { it.name.startsWith("rethinkdns-bugreport-") })
        report.delete()
        zip.delete()
    }

}
