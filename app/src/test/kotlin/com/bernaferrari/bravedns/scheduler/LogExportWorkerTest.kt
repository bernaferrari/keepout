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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        coEvery { dao.getLogsCursor(any()) } returns listOf(
            ConsoleLog(id = 1, message = "hello,world", level = 2L, timestamp = 42L)
        )
        val output = File(context.cacheDir, "export-success.zip")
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

    @Test fun `failed export returns failure and removes partial file`() = runTest {
        coEvery { dao.getLogsCursor(any()) } throws IllegalStateException("db unavailable")
        val output = File(context.cacheDir, "export-failure.zip")
        output.writeBytes(byteArrayOf(1, 2, 3))
        val worker = workerWith(output.absolutePath)

        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
        assertFalse(output.exists())
    }

    private fun workerWith(path: String): LogExportWorker {
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.inputData } returns Data.Builder().putString("filePath", path).build()
        return LogExportWorker(context, params)
    }
}
