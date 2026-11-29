package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.WorkerParameters
import com.bernaferrari.bravedns.database.ConsoleLog
import com.bernaferrari.bravedns.database.ConsoleLogDAO
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LogExportWorkerTest {
    private val dao: ConsoleLogDAO = mockk()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        runCatching { stopKoin() }
        startKoin { modules(module { single { dao } }) }
    }

    @After fun tearDown() {
        stopKoin()
        unmockkAll()
    }

    @Test fun `csv rows escape commas quotes and newlines`() {
        assertEquals("123,plain", LogExportWorker.formatCsvRow(123L, "plain"))
        assertEquals("123,\"a,b\"", LogExportWorker.formatCsvRow(123L, "a,b"))
        assertEquals("123,\"say \"\"hi\"\"\"", LogExportWorker.formatCsvRow(123L, "say \"hi\""))
        assertEquals("123,\"line1\nline2\"", LogExportWorker.formatCsvRow(123L, "line1\nline2"))
    }

    @Test fun `successful export writes valid csv zip`() = runTest {
        coEvery { dao.exportHighWater() } returns 1
        coEvery { dao.exportPage(0, 1, 256) } returns listOf(
            ConsoleLog(id = 1, message = "hello,world", level = 2L, timestamp = 42L)
        )
        val output = File(context.cacheDir, "a.zip")
        output.delete()
        val worker = workerWith(output.absolutePath)

        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.success(), result)
        ZipInputStream(output.inputStream()).use { zip ->
            val entry = zip.nextEntry
            assertTrue(entry?.name?.endsWith(".csv") == true)
            assertEquals("42,\"hello,world\"\n", zip.readBytes().toString(Charsets.UTF_8))
        }
        output.delete()
    }

    @Test fun `failed export returns failure and retains previous zip`() = runTest {
        coEvery { dao.exportHighWater() } throws IllegalStateException("db unavailable")
        val output = File(context.cacheDir, "export-failure.zip")
        output.writeBytes(byteArrayOf(1, 2, 3))
        val worker = workerWith(output.absolutePath)

        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
        assertTrue(output.exists())
        assertEquals(3, output.length())
        output.delete()
    }

    @Test fun `late io failure retains existing bytes and removes staged export`() = runTest {
        val output = File(context.cacheDir, "late-failure.zip")
        val existing = byteArrayOf(9, 8, 7)
        output.writeBytes(existing)
        val firstPage = (1..256).map { ConsoleLog(id = it, message = "row$it", level = 1L, timestamp = it.toLong()) }
        coEvery { dao.exportHighWater() } returns 300
        coEvery { dao.exportPage(0, 300, 256) } returns firstPage
        coEvery { dao.exportPage(256, 300, 256) } throws java.io.IOException("late database failure")
        val worker = workerWith(output.absolutePath)

        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
        assertTrue(output.readBytes().contentEquals(existing))
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("console-export-") })
        output.delete()
    }

    @Test fun `late cancellation propagates and removes staged export`() = runTest {
        val output = File(context.cacheDir, "cancelled-export.zip")
        val firstPage = (1..256).map { ConsoleLog(id = it, message = "row$it", level = 1L, timestamp = it.toLong()) }
        coEvery { dao.exportHighWater() } returns 300
        coEvery { dao.exportPage(0, 300, 256) } returns firstPage
        coEvery { dao.exportPage(256, 300, 256) } throws kotlinx.coroutines.CancellationException("cancelled")
        val worker = workerWith(output.absolutePath)

        try {
            worker.doWork()
            fail("cancellation must propagate")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("console-export-") })
    }

    private fun workerWith(path: String): LogExportWorker {
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.inputData } returns Data.Builder().putString("filePath", path).build()
        return LogExportWorker(context, params)
    }
}
