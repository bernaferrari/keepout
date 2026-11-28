/*
 * Copyright 2023 RethinkDNS and its authors
 *
 * Copyright © 2017-2023 WireGuard LLC. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.util

import Logger
import Logger.LOG_QR_CODE
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.scale
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Reader
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Encapsulates the logic of scanning a barcode from a file,
 *
 * @property contentResolver - Resolver to read the incoming data
 * @property reader - An instance of zxing's [Reader] class to parse the image
 */
class QrCodeFromFileScanner(
    private val contentResolver: ContentResolver,
    private val reader: Reader,
) {

    internal fun calculateSampleSizeForPixelBudget(
        originalWidth: Int,
        originalHeight: Int,
        maxPixels: Long = MAX_SCAN_PIXELS,
    ): Int {
        require(originalWidth > 0 && originalHeight > 0) { "Invalid image dimensions" }
        var sampleSize = 1
        while (true) {
            val width = ceilDiv(originalWidth.toLong(), sampleSize.toLong())
            val height = ceilDiv(originalHeight.toLong(), sampleSize.toLong())
            if (width * height <= maxPixels) return sampleSize
            if (sampleSize >= MAX_SAMPLE_SIZE) break
            sampleSize *= 2
        }
        throw IllegalArgumentException("Image dimensions exceed supported bounds")
    }

    internal fun validateDecodedDimensions(width: Int, height: Int) {
        require(width > 0 && height > 0) { "Invalid decoded image dimensions" }
        require(width.toLong() * height.toLong() <= MAX_SCAN_PIXELS) { "Decoded image exceeds pixel budget" }
    }

    private fun ceilDiv(value: Long, divisor: Long): Long = (value + divisor - 1) / divisor

    private fun scanBitmapForResult(source: Bitmap): Result {
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        val bBitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
        return reader.decode(bBitmap, mapOf(DecodeHintType.TRY_HARDER to true))
    }

    internal fun calculateDownscaledDimensions(originalWidth: Int, originalHeight: Int, scaledSize: Int): Pair<Int, Int> {
        val clampedScaledSize = scaledSize.coerceAtLeast(1)
        return when {
            originalHeight > originalWidth -> {
                val width = (clampedScaledSize * originalWidth.toFloat() / originalHeight.toFloat()).toInt().coerceAtLeast(1)
                width to clampedScaledSize
            }
            originalWidth > originalHeight -> {
                val height = (clampedScaledSize * originalHeight.toFloat() / originalWidth.toFloat()).toInt().coerceAtLeast(1)
                clampedScaledSize to height
            }
            else -> clampedScaledSize to clampedScaledSize
        }
    }

    private fun downscaleBitmap(source: Bitmap, scaledSize: Int): Bitmap {
        val (newWidth, newHeight) = calculateDownscaledDimensions(source.width, source.height, scaledSize)
        return source.scale(newWidth, newHeight, false)
    }

    private fun scanDownscaledBitmap(originalBitmap: Bitmap): Result {
        val scaleBitmap = downscaleBitmap(originalBitmap, 500)
        return try {
            scanBitmapForResult(scaleBitmap)
        } finally {
            if (scaleBitmap !== originalBitmap) scaleBitmap.recycle()
        }
    }

    private suspend fun doScan(data: Uri): Result? {
        Logger.d(LOG_QR_CODE, "Starting to scan an image")
        val imageBytes = requireNotNull(
            contentResolver.openInputStream(data)?.use { input ->
                TunnelImportReader.readLimited(input, MAX_IMAGE_BYTES)
            },
        ) { "Can't open image stream" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Can't decode stream to Bitmap" }
        val sampleSize = calculateSampleSizeForPixelBudget(bounds.outWidth, bounds.outHeight)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val originalBitmap = requireNotNull(
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOptions),
        ) { "Can't decode stream to Bitmap" }
        return try {
            validateDecodedDimensions(originalBitmap.width, originalBitmap.height)
            scanBitmapForResult(originalBitmap).also {
                Logger.d(LOG_QR_CODE, "Found result in original image")
            }
        } catch (e: ReaderException) {
            Logger.e(LOG_QR_CODE, "Original image scan failed, trying downscaled image")
            scanDownscaledBitmap(originalBitmap)
        } finally {
            originalBitmap.recycle()
        }
    }

    /**
     * Attempts to parse incoming data
     *
     * @return result of the decoding operation
     * @throws NotFoundException when parser didn't find QR code in the image
     */
    suspend fun scan(data: Uri) = withContext(Dispatchers.Default) { doScan(data) }

    companion object {
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_SCAN_PIXELS = 2L * 1024 * 1024
        private const val MAX_SAMPLE_SIZE = 1 shl 30
        /**
         * Given a reference to a file, check if this file could be parsed by this class
         *
         * @return true if the file can be parsed, false if not
         */
        fun validContentType(contentResolver: ContentResolver, data: Uri): Boolean {
            return contentResolver.getType(data)?.startsWith("image/") == true
        }
    }
}
