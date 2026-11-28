package com.bernaferrari.bravedns.util

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.Reader
import com.google.zxing.Result
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QrCodeFromFileScannerTest {
    private val scanner = QrCodeFromFileScanner(mockk<ContentResolver>(), mockk<Reader>())

    @Test
    fun `calculateDownscaledDimensions clamps extreme aspect ratios`() {
        assertEquals(500 to 1, scanner.calculateDownscaledDimensions(10_000, 5, 500))
        assertEquals(1 to 500, scanner.calculateDownscaledDimensions(5, 10_000, 500))
        assertEquals(500 to 500, scanner.calculateDownscaledDimensions(100, 100, 500))
    }

    @Test
    fun `doScan falls back to the downscaled bitmap`() = runTest {
        val reader = RecordingReader(failOriginalOnly = true)
        val scanner = scannerFor(reader, width = 10_000, height = 5)

        val result = scanner.scan(Uri.parse("content://test/qr"))

        assertEquals("ok", result?.text)
        assertEquals(listOf(10_000 to 5, 500 to 1), reader.dimensions)
    }

    @Test
    fun `doScan propagates a fallback failure after recycling`() = runTest {
        val reader = RecordingReader(failOriginalOnly = false)
        val scanner = scannerFor(reader, width = 10_000, height = 5)

        val failure = runCatching { scanner.scan(Uri.parse("content://test/qr")) }.exceptionOrNull()

        assertTrue(failure is NotFoundException)
        assertEquals(listOf(10_000 to 5, 500 to 1), reader.dimensions)
    }


    @Test
    fun `pixel budget sampling decodes moderate oversized image before scan`() = runTest {
        val reader = RecordingReader(failOriginalOnly = true)
        val scanner = scannerFor(reader, width = 2_100, height = 1_000)

        val result = scanner.scan(Uri.parse("content://test/qr"))

        assertEquals("ok", result?.text)
        assertEquals(listOf(1_050 to 500), reader.dimensions)
    }

    @Test
    fun `sample size uses pixels rather than long edge and handles extremes`() {
        assertEquals(1, scanner.calculateSampleSizeForPixelBudget(10_000, 5))
        assertEquals(2, scanner.calculateSampleSizeForPixelBudget(2_100, 1_000))
        assertTrue(scanner.calculateSampleSizeForPixelBudget(Int.MAX_VALUE, Int.MAX_VALUE) > 0)
        assertTrue(runCatching { scanner.calculateSampleSizeForPixelBudget(0, 10) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { scanner.calculateSampleSizeForPixelBudget(10, -1) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun scannerFor(reader: Reader, width: Int, height: Int): QrCodeFromFileScanner {
        val imageBytes = ByteArrayOutputStream().use { output ->
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        val contentResolver = mockk<ContentResolver>()
        every { contentResolver.openInputStream(any()) } answers { ByteArrayInputStream(imageBytes) }
        return QrCodeFromFileScanner(contentResolver, reader)
    }

    private class RecordingReader(private val failOriginalOnly: Boolean) : Reader {
        val dimensions = mutableListOf<Pair<Int, Int>>()

        override fun decode(image: BinaryBitmap): Result = throw NotFoundException.getNotFoundInstance()

        override fun decode(image: BinaryBitmap, hints: MutableMap<DecodeHintType, *>?): Result {
            dimensions += image.width to image.height
            if (image.width == 10_000 || !failOriginalOnly) {
                throw NotFoundException.getNotFoundInstance()
            }
            return Result("ok", null, null, BarcodeFormat.QR_CODE)
        }

        override fun reset() = Unit
    }
}
