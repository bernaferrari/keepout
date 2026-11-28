/*
 * Copyright 2026 RethinkDNS and its authors
 * Licensed under the Apache License, Version 2.0
 */
package com.bernaferrari.bravedns.ui

import Logger
import Logger.LOG_TAG_UI
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import com.bernaferrari.bravedns.util.Utilities
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal fun collectAllBugReportFiles(activity: FragmentActivity): List<BugReportFile> {
    val files = mutableListOf<BugReportFile>()
    val dir = activity.filesDir

    selectedReportFile(File(BugReportZipper.getZipFileName(dir)), FileType.ZIP)?.let(files::add)
    if (Utilities.isAtleastO()) {
        selectedReportFile(EnhancedBugReport.getTombstoneZipFile(activity), FileType.ZIP)?.let(files::add)
    }

    files += directoryReportFiles(File(dir, BugReportZipper.BUG_REPORT_DIR_NAME)) { file ->
            if (file.extension.lowercase() == "zip") FileType.ZIP else FileType.TEXT
        }
    if (Utilities.isAtleastO()) {
        files += directoryReportFiles(File(dir, EnhancedBugReport.TOMBSTONE_DIR_NAME)) { FileType.TEXT }
    }

    return files.sortedByDescending { it.file.lastModified() }
}

private fun selectedReportFile(file: File?, type: FileType): BugReportFile? {
    if (file == null || !file.isFile || file.length() == 0L) return null
    return BugReportFile(file = file, name = file.name, type = type, isSelected = true)
}

private fun directoryReportFiles(dir: File, typeOf: (File) -> FileType): List<BugReportFile> {
    if (!dir.isDirectory) return emptyList()
    return dir.listFiles().orEmpty()
        .filter { it.isFile && it.length() > 0 }
        .map { BugReportFile(file = it, name = it.name, type = typeOf(it), isSelected = true) }
}

internal fun copyRootDiagnosticToShareCache(filesDir: File, cacheDir: File, file: File): File {
    if (file.parentFile?.canonicalFile != filesDir.canonicalFile) return file
    val shareDir = File(cacheDir, "bugreport_share").apply { mkdirs() }
    return File(shareDir, file.name).also { file.copyTo(it, overwrite = true) }
}

internal fun createCombinedZip(cacheDir: File, files: List<File>): File? {
    val tempDir = File(cacheDir, "bugreport_share").apply { mkdirs() }
    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val zipFile = File(tempDir, "rethinkdns_bugreport_$timestamp.zip")

    return try {
        writeCombinedEntries(zipFile, files)
        zipFile
    } catch (e: java.io.IOException) {
        Logger.e(LOG_TAG_UI, "err creating combined zip: ${e.message}", e)
        zipFile.delete()
        null
    }
}

private fun writeCombinedEntries(zipFile: File, files: List<File>) {
    val addedEntries = mutableSetOf<String>()
    ZipOutputStream(FileOutputStream(zipFile)).use { output ->
        files.forEach { file ->
            if (file.extension == "zip") {
                addZipEntries(output, file, addedEntries)
            } else {
                addFileEntry(output, file, addedEntries)
            }
        }
    }
}

private fun addZipEntries(output: ZipOutputStream, file: File, addedEntries: MutableSet<String>) {
    ZipFile(file).use { archive ->
        val entries = archive.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory || !addedEntries.add(entry.name)) continue
            output.putNextEntry(ZipEntry(entry.name))
            archive.getInputStream(entry).use { input -> input.copyTo(output) }
            output.closeEntry()
        }
    }
}

private fun addFileEntry(output: ZipOutputStream, file: File, addedEntries: MutableSet<String>) {
    if (!addedEntries.add(file.name)) return
    output.putNextEntry(ZipEntry(file.name))
    FileInputStream(file).use { input -> input.copyTo(output) }
    output.closeEntry()
}

internal fun getFileUri(context: Context, file: File): Uri? {
    return try {
        FileProvider.getUriForFile(
            context,
            BugReportZipper.FILE_PROVIDER_NAME,
            file
        )
    } catch (e: IllegalArgumentException) {
        Logger.e(LOG_TAG_UI, "err getting file uri: ${e.message}", e)
        null
    }
}

internal fun formatFileSize(size: Long): String {
    return when {
        size < BYTES_IN_KB -> "$size B"
        size < BYTES_IN_MB -> "${size / BYTES_IN_KB} KB"
        else -> String.format(Locale.US, "%.1f MB", size / MB_DIVISOR)
    }
}

private const val BYTES_IN_KB = 1024L
private const val BYTES_IN_MB = 1024L * 1024L
private const val MB_DIVISOR = 1024.0 * 1024.0

internal data class BugReportFile(
    val file: File,
    val name: String,
    val type: FileType,
    val isSelected: Boolean
)

internal enum class FileType {
    ZIP,
    TEXT
}


