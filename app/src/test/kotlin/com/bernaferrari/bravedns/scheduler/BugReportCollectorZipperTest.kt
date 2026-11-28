package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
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
    fun `oldest entry handles zip entries without extended timestamps`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zip = File(context.cacheDir, "entries-without-extended-time.zip")
        zip.delete()
        ZipOutputStream(zip.outputStream()).use { output ->
            listOf("old.txt", "new.txt").forEachIndexed { index, name ->
                val entry = ZipEntry(name)
                entry.time = -1L
                output.putNextEntry(entry)
                output.write((index + 1).toString().toByteArray())
                output.closeEntry()
            }
        }

        ZipFile(zip).use { zipFile ->
            val oldest = BugReportZipper.getOldestEntry(zipFile)
            assertTrue(oldest == "old.txt" || oldest == "new.txt")
        }
        zip.delete()
    }

    @Test
    fun `oversized or empty input does not leave corrupt zero byte zip`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val input = File(context.cacheDir, "oversized-bugreport.txt")
        RandomAccessFile(input, "rw").use { it.setLength(10L * 1024L * 1024L + 1L) }
        val zip = File(BugReportZipper.getZipFileName(context.filesDir))
        zip.delete()

        BugReportZipper.rezipAll(context.filesDir, input)

        assertFalse(zip.exists())

        input.writeBytes(byteArrayOf())
        BugReportZipper.rezipAll(context.filesDir, input)
        assertFalse(zip.exists())
        input.delete()
    }

    @Test
    fun `valid input creates readable zip atomically`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val input = File(context.cacheDir, "valid-bugreport.txt")
        input.writeText("bug report")
        val zip = File(BugReportZipper.getZipFileName(context.filesDir))
        zip.delete()

        BugReportZipper.rezipAll(context.filesDir, input)

        assertTrue(zip.isFile)
        assertTrue(zip.length() > 0L)
        ZipFile(zip).use { zipFile ->
            val entry = zipFile.getEntry(input.name)
            assertTrue(entry != null)
            assertEquals("bug report", zipFile.getInputStream(entry).bufferedReader().readText())
        }
        input.delete()
        zip.delete()
    }
}
