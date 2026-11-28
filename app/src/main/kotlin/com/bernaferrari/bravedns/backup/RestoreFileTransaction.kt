package com.bernaferrari.bravedns.backup

import java.io.File
import java.io.IOException

/** Stages copies before databases close and retains originals until the restore commits. */
internal class RestoreFileTransaction(
    private val databaseDir: File,
    private val workDir: File,
    private val names: List<String>,
) {
    private val staged = File(workDir, "staged")
    private val originals = File(workDir, "originals")
    private val moved = mutableListOf<String>()
    private val installed = mutableListOf<String>()

    val hasUnrestoredOriginals: Boolean
        get() = moved.isNotEmpty()

    fun stage(source: File) {
        check((staged.isDirectory || staged.mkdirs()) && (originals.isDirectory || originals.mkdirs())) {
            "Cannot create restore staging directories"
        }
        names.forEach { name ->
            val original = File(source, name)
            if (original.isDirectory) {
                if (!original.copyRecursively(File(staged, name))) throw IOException("Cannot stage $name")
            } else if (original.isFile) original.copyTo(File(staged, name))
        }
    }

    fun install() {
        try {
            names.forEach { name ->
                val current = File(databaseDir, name)
                if (current.exists()) {
                    move(current, File(originals, name))
                    moved += name
                }
            }
            names.forEach { name ->
                val replacement = File(staged, name)
                if (replacement.exists()) {
                    move(replacement, File(databaseDir, name))
                    installed += name
                }
            }
        } catch (error: IOException) {
            runCatching { rollback() }.onFailure(error::addSuppressed)
            throw error
        }
    }

    fun rollback() {
        var failure: IOException? = null

        fun record(error: IOException) {
            val existing = failure
            if (existing == null) failure = error else existing.addSuppressed(error)
        }

        installed.toList().forEach { name ->
            try {
                val file = File(databaseDir, name)
                if (file.exists() && !file.deleteRecursively()) throw IOException("Cannot remove restored $name")
                installed.remove(name)
            } catch (error: IOException) {
                record(error)
            }
        }
        moved.toList().forEach { name ->
            try {
                move(File(originals, name), File(databaseDir, name))
                moved.remove(name)
                installed.remove(name)
            } catch (error: IOException) {
                record(error)
            }
        }
        failure?.let { throw it }
    }

    fun commit() {
        workDir.deleteRecursively()
        moved.clear()
        installed.clear()
    }

    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("Cannot replace database file ${to.name}")
    }
}
