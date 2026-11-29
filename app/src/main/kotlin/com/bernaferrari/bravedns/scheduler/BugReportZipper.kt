/*
 * Copyright 2021 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.scheduler

import com.bernaferrari.bravedns.BuildConfig
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object BugReportZipper {
    const val BUG_REPORT_FILE_NAME = "rethinkdns.bugreport.zip"
    const val MAX_ENTRIES = 30
    const val MAX_BYTES = 10L * 1024L * 1024L
    private const val LARGE_ARCHIVE_EXISTING_ENTRIES = 10
    const val FILE_PROVIDER_NAME = BuildConfig.APPLICATION_ID + ".provider"

    fun getZipFileName(noBackupFilesDir: File): String {
        return File(noBackupFilesDir, BUG_REPORT_FILE_NAME).absolutePath
    }

    /** Adds [file] to the rotating archive. Returns false only when the input itself is unusable. */
    @Suppress("NestedBlockDepth") // Streams must stay nested so the old archive is closed around the whole staged copy.
    fun rezipAll(
        noBackupFilesDir: File,
        file: File,
        checkActive: () -> Unit = {},
    ): Boolean {
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_BYTES) return false

        val zipPath = File(getZipFileName(noBackupFilesDir))
        val staged = File.createTempFile("rethinkdns-bugreport-", ".zip", noBackupFilesDir)
        try {
            val old = try {
                if (zipPath.isFile && zipPath.length() > 0L) ZipFile(zipPath) else null
            } catch (_: ZipException) {
                // The old archive is structurally corrupt; only the new report can be retained.
                null
            }

            old.use { archive ->
                FileOutputStream(staged).use { rawOutput ->
                    ZipOutputStream(BufferedOutputStream(rawOutput)).use { output ->
                        archive?.let { copyRetainedEntries(output, it, zipPath.length(), checkActive) }
                        addReportEntry(output, file)
                    }
                }
            }

            ZipFile(staged).use { committed ->
                if (!committed.entries().hasMoreElements()) throw IOException("Staged bug report archive is empty")
            }
            checkActive()
            if (!staged.renameTo(zipPath)) {
                throw IOException("Cannot commit bug report archive to ${zipPath.name}")
            }
            return true
        } finally {
            staged.delete()
        }
    }

    private fun copyRetainedEntries(
        output: ZipOutputStream,
        zipFile: ZipFile,
        archiveBytes: Long,
        checkActive: () -> Unit,
    ) {
        val limit = if (archiveBytes > MAX_BYTES) LARGE_ARCHIVE_EXISTING_ENTRIES else MAX_ENTRIES - 1
        val retained = zipFile.entries().toList()
            .filter { !it.isDirectory }
            .sortedByDescending { it.time }
            .take(limit)
            .sortedBy { it.time }
        val copiedNames = mutableSetOf<String>()
        retained.forEach { entry ->
            checkActive()
            if (!copiedNames.add(entry.name)) return@forEach
            val copy = ZipEntry(entry.name).apply {
                if (entry.time >= 0L) time = entry.time
            }
            output.putNextEntry(copy)
            zipFile.getInputStream(entry).use { input -> input.copyTo(output) }
            output.closeEntry()
        }
    }

    private fun addReportEntry(output: ZipOutputStream, file: File) {
        val entryName = "bugreport_${System.currentTimeMillis()}_${UUID.randomUUID()}.txt"
        val entry = ZipEntry(entryName).apply {
            if (file.lastModified() > 0L) time = file.lastModified()
        }
        output.putNextEntry(entry)
        file.inputStream().use { input -> input.copyTo(output) }
        output.closeEntry()
    }
}
