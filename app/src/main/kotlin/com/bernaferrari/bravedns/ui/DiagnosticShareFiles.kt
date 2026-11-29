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

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID

private const val SHARE_ROOT_NAME = "bugreport_share"
private const val SHARE_RETENTION_MILLIS = 7L * 24L * 60L * 60L * 1000L

internal fun newDiagnosticShareFile(cacheDir: File, name: String): File {
    require(name.isNotBlank() && name == File(name).name && name != "." && name != "..") {
        "Invalid diagnostic share name"
    }
    val root = File(cacheDir, SHARE_ROOT_NAME)
    pruneDiagnosticShareCache(root)
    ensureDiagnosticShareRoot(root)
    val directory = File(root, UUID.randomUUID().toString())
    if (!directory.mkdir()) throw IOException("Cannot allocate diagnostic share file")
    return File(directory, name)
}

private fun ensureDiagnosticShareRoot(root: File) {
    if (isLinkAtThisLevel(root)) throw IOException("Diagnostic share cache must not be a symlink")
    if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
        throw IOException("Cannot create diagnostic share cache")
    }
}

internal fun deleteDiagnosticShareAllocation(file: File) {
    val directory = file.parentFile ?: return
    if (directory.parentFile?.name != SHARE_ROOT_NAME) return
    deleteOwnedAllocationDirectory(directory)
}

private fun deleteOwnedAllocationDirectory(directory: File): Boolean {
    if (!isExactUuidName(directory.name) || isLinkAtThisLevel(directory) || !directory.isDirectory) return false
    val children = directory.listFiles() ?: return false
    var fullyClean = true
    children.forEach { child ->
        if (isLinkAtThisLevel(child) || child.isFile) {
            if (!child.delete()) fullyClean = false
        } else {
            fullyClean = false
        }
    }
    return fullyClean && directory.delete()
}

private fun isExactUuidName(name: String): Boolean {
    return runCatching { UUID.fromString(name).toString() == name }.getOrDefault(false)
}

private fun isLinkAtThisLevel(file: File): Boolean {
    return try {
        val parent = file.parentFile?.canonicalFile ?: return true
        file.canonicalFile != File(parent, file.name)
    } catch (_: IOException) {
        true
    }
}

private fun pruneDiagnosticShareCache(root: File) {
    if (!root.isDirectory || isLinkAtThisLevel(root)) return
    val cutoff = System.currentTimeMillis() - SHARE_RETENTION_MILLIS
    root.listFiles().orEmpty().forEach { child ->
        if (!child.isDirectory || isLinkAtThisLevel(child)) return@forEach
        if (!isExactUuidName(child.name)) return@forEach
        if (child.lastModified() < cutoff) deleteOwnedAllocationDirectory(child)
    }
}

internal fun attachmentShareIntent(uri: Uri, title: String, mimeType: String): Intent {
    return Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(title, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
