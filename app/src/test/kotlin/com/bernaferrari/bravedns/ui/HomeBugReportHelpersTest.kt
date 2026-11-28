package com.bernaferrari.bravedns.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class HomeBugReportHelpersTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun copyRootDiagnosticToShareCacheCopiesOnlyFilesDirChildren() {
        val filesDir = temporaryFolder.newFolder("files")
        val cacheDir = temporaryFolder.newFolder("cache")
        val rootFile = File(filesDir, "rethinkdns.bugreport.zip").apply { writeText("root") }
        val nestedDir = File(filesDir, "bugreport").apply { mkdirs() }
        val nestedFile = File(nestedDir, "already-nested.txt").apply { writeText("nested") }

        val copied = copyRootDiagnosticToShareCache(filesDir, cacheDir, rootFile)
        val unchanged = copyRootDiagnosticToShareCache(filesDir, cacheDir, nestedFile)

        assertEquals(File(cacheDir, "bugreport_share").canonicalFile, copied.parentFile.canonicalFile)
        assertEquals(rootFile.name, copied.name)
        assertEquals("root", copied.readText())
        assertEquals(nestedFile, unchanged)
    }

    @Test
    fun formatFileSizeUsesBytesKilobytesAndMegabytes() {
        assertEquals("512 B", formatFileSize(512))
        assertEquals("2 KB", formatFileSize(2 * 1024))
        assertEquals("1.5 MB", formatFileSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun createCombinedZipUsesShareCacheAndMergesEntriesWithoutDuplicates() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val sourceZip = temporaryFolder.newFile("source.zip")
        ZipOutputStream(sourceZip.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("shared.txt"))
            zip.write("from zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("zip-only.txt"))
            zip.write("zip only".toByteArray())
            zip.closeEntry()
        }
        val duplicateText = temporaryFolder.newFile("shared.txt").apply { writeText("duplicate ignored") }
        val plainText = temporaryFolder.newFile("plain.txt").apply { writeText("plain") }

        val combined = createCombinedZip(cacheDir, listOf(sourceZip, duplicateText, plainText))

        requireNotNull(combined)
        assertEquals(File(cacheDir, "bugreport_share").canonicalFile, combined.parentFile.canonicalFile)
        ZipFile(combined).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("shared.txt", "zip-only.txt", "plain.txt"), names)
            assertEquals("from zip", zip.getInputStream(zip.getEntry("shared.txt")).readBytes().decodeToString())
            assertEquals("plain", zip.getInputStream(zip.getEntry("plain.txt")).readBytes().decodeToString())
        }
        assertTrue(combined.length() > 0)
    }
}
