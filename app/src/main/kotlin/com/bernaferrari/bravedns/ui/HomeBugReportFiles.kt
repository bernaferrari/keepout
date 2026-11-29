/*
 * Copyright 2026 RethinkDNS and its authors
 * Licensed under the Apache License, Version 2.0
 */
package com.bernaferrari.bravedns.ui

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import java.io.File

internal enum class FileType { ZIP, TEXT }

internal data class BugReportFile(
    val file: File,
    val type: FileType,
    val isSelected: Boolean = true,
) {
    val name: String get() = file.name
}

internal fun collectAllBugReportFiles(context: Context): List<BugReportFile> {
    return collectBugReportFiles(
        context.noBackupFilesDir,
        File(context.filesDir, EnhancedBugReport.TOMBSTONE_DIR_NAME),
        EnhancedBugReport.getTombstoneZipFile(context),
    ).map { (file, type) -> BugReportFile(file, type) }.sortedByDescending { it.file.lastModified() }
}

internal fun getFileUri(context: Context, file: File): Uri? {
    return try {
        FileProvider.getUriForFile(context, BugReportZipper.FILE_PROVIDER_NAME, file)
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal fun formatFileSize(bytes: Long): String {
    val kb = 1024.0
    val mb = kb * 1024
    return when {
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> "${(bytes / kb).toInt()} KB"
        else -> "$bytes B"
    }
}

internal fun selectedReportFile(file: File, type: FileType): Pair<File, FileType>? {
    return if (file.isFile && file.length() > 0L) file to type else null
}

internal fun collectBugReportFiles(
    noBackupFilesDir: File,
    tombstoneDir: File,
    tombstoneZip: File? = null,
): List<Pair<File, FileType>> {
    val files = mutableListOf<Pair<File, FileType>>()
    selectedReportFile(File(BugReportZipper.getZipFileName(noBackupFilesDir)), FileType.ZIP)?.let(files::add)
    tombstoneZip?.let { selectedReportFile(it, FileType.ZIP) }?.let(files::add)
    files += directoryReportFiles(tombstoneDir) { file ->
        if (!file.isFile || EnhancedBugReport.isFileActive(file.name)) {
            null
        } else {
            val type = if (file.extension.lowercase() == "zip") FileType.ZIP else FileType.TEXT
            selectedReportFile(file, type)
        }
    }
    return files
}

private fun directoryReportFiles(
    directory: File,
    selector: (File) -> Pair<File, FileType>?,
): List<Pair<File, FileType>> {
    return directory.listFiles().orEmpty().mapNotNull(selector)
}

internal fun copyDiagnosticToShareCache(cacheDir: File, file: File): File? {
    val outputFile = try {
        newDiagnosticShareFile(cacheDir, file.name)
    } catch (_: java.io.IOException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    return try {
        file.copyTo(outputFile, overwrite = false)
        outputFile
    } catch (_: java.io.IOException) {
        deleteDiagnosticShareAllocation(outputFile)
        null
    } catch (_: SecurityException) {
        deleteDiagnosticShareAllocation(outputFile)
        null
    }
}

internal fun mimeTypeFor(file: File): String {
    return when {
        file.extension.lowercase() == "zip" -> "application/zip"
        file.extension.lowercase() in setOf("txt", "log") -> "text/plain"
        else -> "application/octet-stream"
    }
}

