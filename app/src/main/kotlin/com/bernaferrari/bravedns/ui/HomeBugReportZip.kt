/*
 * Copyright 2026 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.ui

import android.content.Intent
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import com.bernaferrari.bravedns.R

internal fun createCombinedZip(cacheDir: File, files: List<File>): File? {
    if (files.isEmpty()) return null
    val outputFile = newDiagnosticShareFile(cacheDir, "rethinkdns_bugreport.zip")
    return try {
        ZipOutputStream(outputFile.outputStream().buffered()).use { zipOut ->
            writeCombinedEntries(zipOut, files)
        }
        outputFile
    } catch (e: java.io.IOException) {
        Logger.e(Logger.LOG_TAG_UI, "cannot create combined diagnostic zip", e)
        deleteDiagnosticShareAllocation(outputFile)
        null
    } catch (e: SecurityException) {
        Logger.e(Logger.LOG_TAG_UI, "combined diagnostic zip permission denied", e)
        deleteDiagnosticShareAllocation(outputFile)
        null
    }
}

private fun writeCombinedEntries(zipOut: ZipOutputStream, files: List<File>) {
    val entryNames = mutableSetOf<String>()
    files.forEach { file ->
        if (!file.isFile) throw java.io.IOException("Selected diagnostic file vanished: ${file.name}")
        if (file.name.endsWith(".zip")) {
            copyZipEntries(zipOut, file, entryNames)
        } else if (entryNames.add(file.name)) {
            copyPlainEntry(zipOut, file, file.name)
        }
    }
}

private fun copyZipEntries(zipOut: ZipOutputStream, file: File, entryNames: MutableSet<String>) {
    ZipFile(file).use { zipIn ->
        zipIn.entries().asSequence().filter { !it.isDirectory }.forEach { entry ->
            copyZipEntry(zipOut, zipIn, entry, entryNames)
        }
    }
}

private fun copyZipEntry(
    zipOut: ZipOutputStream,
    zipIn: ZipFile,
    entry: ZipEntry,
    entryNames: MutableSet<String>,
) {
    if (!entryNames.add(entry.name)) return
    zipOut.putNextEntry(ZipEntry(entry.name))
    zipIn.getInputStream(entry).use { input -> input.copyTo(zipOut) }
    zipOut.closeEntry()
}

private fun copyPlainEntry(zipOut: ZipOutputStream, file: File, entryName: String) {
    zipOut.putNextEntry(ZipEntry(entryName))
    file.inputStream().use { input -> input.copyTo(zipOut) }
    zipOut.closeEntry()
}

internal fun bugReportEmailIntent(
    activity: FragmentActivity,
    attachmentUri: android.net.Uri,
    singleFile: Boolean,
    firstFile: File,
): Intent {
    return Intent(Intent.ACTION_SEND).apply {
        type = if (singleFile) mimeTypeFor(firstFile) else "application/zip"
        putExtra(Intent.EXTRA_EMAIL, arrayOf(activity.getString(R.string.about_mail_to)))
        putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.about_mail_bugreport_subject))
        putExtra(Intent.EXTRA_STREAM, attachmentUri)
        clipData = android.content.ClipData.newRawUri(
            attachmentUri.lastPathSegment ?: "bugreport",
            attachmentUri,
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal suspend fun createBugReportAttachmentUri(
    activity: FragmentActivity,
    selectedFiles: List<File>,
) = withContext(Dispatchers.IO) {
    val snapshot = if (selectedFiles.size == 1) {
        copyDiagnosticToShareCache(activity.cacheDir, selectedFiles[0])
    } else {
        createCombinedZip(activity.cacheDir, selectedFiles)
    }
    val uri = snapshot?.let { getFileUri(activity, it) }
    if (uri == null) snapshot?.let(::deleteDiagnosticShareAllocation)
    uri
}
