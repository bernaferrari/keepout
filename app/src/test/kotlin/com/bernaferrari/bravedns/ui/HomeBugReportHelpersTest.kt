package com.bernaferrari.bravedns.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.scheduler.EnhancedBugReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HomeBugReportHelpersTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun successiveShareSnapshotsAreImmutableAndUseDifferentPaths() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val source = temporaryFolder.newFile("report.txt")

        source.writeText("first")
        val first = copyDiagnosticToShareCache(cacheDir, source)
        source.writeText("second")
        val second = copyDiagnosticToShareCache(cacheDir, source)

        requireNotNull(first)
        requireNotNull(second)
        assertNotEquals(first.absolutePath, second.absolutePath)
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
        assertEquals("report.txt", first.name)
        assertEquals("report.txt", second.name)
    }

    @Test
    fun shareFileRejectsPathTraversalNames() {
        val cacheDir = temporaryFolder.newFolder("cache")
        listOf("", "../x.txt", "a/b.txt", ".", "..").forEach { name ->
            try {
                newDiagnosticShareFile(cacheDir, name)
                error("accepted invalid name $name")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun formatFileSizeUsesBytesKilobytesAndMegabytes() {
        assertEquals("512 B", formatFileSize(512))
        assertEquals("2 KB", formatFileSize(2 * 1024))
        assertEquals("1.5 MB", formatFileSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun createCombinedZipUsesUniqueShareCacheAndMergesEntriesWithoutDuplicates() {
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
        assertEquals("rethinkdns_bugreport.zip", combined.name)
        assertEquals("bugreport_share", combined.parentFile?.parentFile?.name)
        ZipFile(combined).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("shared.txt", "zip-only.txt", "plain.txt"), names)
            assertEquals("from zip", zip.getInputStream(zip.getEntry("shared.txt")).readBytes().decodeToString())
            assertEquals("plain", zip.getInputStream(zip.getEntry("plain.txt")).readBytes().decodeToString())
        }
        assertTrue(combined.length() > 0)
    }


    @Test
    fun createCombinedZipFailsClosedWhenSelectedFileVanishes() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val missing = File(cacheDir, "missing.txt")
        val before = File(cacheDir, "bugreport_share").listFiles()?.size ?: 0

        val combined = createCombinedZip(cacheDir, listOf(missing))

        assertEquals(null, combined)
        assertEquals(before, File(cacheDir, "bugreport_share").listFiles()?.size ?: 0)
    }

    @Test
    fun tombstoneCollectionUsesProductionNamesZipSourcesAndSkipsLegacyArchive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rolling = File(BugReportZipper.getZipFileName(context.noBackupFilesDir))
        val tombstoneZip = File(context.filesDir, EnhancedBugReport.TOMBSTONE_ZIP_FILE_NAME)
        val legacyRoot = File(context.filesDir, BugReportZipper.BUG_REPORT_FILE_NAME)
        val legacyDir = File(context.filesDir, "bugreport")
        val tombstones = File(context.filesDir, EnhancedBugReport.TOMBSTONE_DIR_NAME)
        rolling.delete(); tombstoneZip.delete(); legacyRoot.delete(); legacyDir.deleteRecursively(); tombstones.deleteRecursively()
        tombstones.mkdirs()
        rolling.writeText("rolling")
        tombstoneZip.writeText("tombstone zip")
        legacyRoot.writeText("legacy root archive")
        legacyDir.mkdirs()
        File(legacyDir, "legacy.txt").writeText("legacy")
        val active = File(tombstones, EnhancedBugReport.PREFIX_GO_CRASH + "active.txt").apply { writeText("active") }
        val closed = File(tombstones, EnhancedBugReport.PREFIX_GO_CRASH + "closed.txt").apply { writeText("closed") }
        val kotlinCrash = File(tombstones, EnhancedBugReport.PREFIX_KOTLIN + "closed.txt").apply { writeText("kotlin") }
        val profile = File(tombstones, EnhancedBugReport.PREFIX_GO_CRASH + "profile.pprof").apply { writeText("profile") }
        EnhancedBugReport.markFileAsActive(active.name)
        EnhancedBugReport.markFileAsActive(closed.name)
        EnhancedBugReport.markFileAsClosed(closed.name)

        try {
            val files = collectAllBugReportFiles(context)
            val names = files.map { it.file.name }

            assertTrue(files.any { it.file == rolling && it.type == FileType.ZIP })
            assertTrue(files.any { it.file == tombstoneZip && it.type == FileType.ZIP })
            assertTrue(files.any { it.file == closed && it.type == FileType.TEXT })
            assertTrue(files.any { it.file == kotlinCrash && it.type == FileType.TEXT })
            assertTrue(files.any { it.file == profile && it.type == FileType.TEXT })
            assertFalse(names.contains(active.name))
            assertFalse(files.any { it.file.parentFile == context.filesDir && it.file.name == BugReportZipper.BUG_REPORT_FILE_NAME })
            assertFalse(files.any { it.file.parentFile == legacyDir })
        } finally {
            EnhancedBugReport.markFileAsClosed(active.name)
            rolling.delete(); tombstoneZip.delete(); legacyRoot.delete(); legacyDir.deleteRecursively(); tombstones.deleteRecursively()
        }
    }

    @Test
    fun sharePruningRemovesOnlyOwnedOldUuidFilesAndLeavesUnrelatedDirectory() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val root = File(cacheDir, "bugreport_share").apply { mkdirs() }
        val oldUuid = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        File(oldUuid, "old.txt").writeText("old")
        val unrelated = File(root, "not-a-uuid").apply { mkdirs() }
        File(unrelated, "keep.txt").writeText("keep")
        val oldTime = System.currentTimeMillis() - 8L * 24L * 60L * 60L * 1000L
        oldUuid.setLastModified(oldTime)
        unrelated.setLastModified(oldTime)

        newDiagnosticShareFile(cacheDir, "new.txt")

        assertFalse(oldUuid.exists())
        assertTrue(File(unrelated, "keep.txt").isFile)
    }

    @Test
    fun sharePruningDoesNotDescendIntoNestedDirectoriesAndDoesNotFollowLinkedDirectories() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val root = File(cacheDir, "bugreport_share").apply { mkdirs() }
        val nestedUuid = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val nested = File(nestedUuid, "nested").apply { mkdirs() }
        File(nested, "keep.txt").writeText("keep")
        nestedUuid.setLastModified(System.currentTimeMillis() - 8L * 24L * 60L * 60L * 1000L)

        val outside = temporaryFolder.newFolder("outside")
        File(outside, "keep.txt").writeText("outside")
        val linkedUuid = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val link = File(linkedUuid, "linked")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        linkedUuid.setLastModified(System.currentTimeMillis() - 8L * 24L * 60L * 60L * 1000L)

        newDiagnosticShareFile(cacheDir, "new.txt")

        assertTrue(File(nested, "keep.txt").isFile)
        assertTrue(nestedUuid.isDirectory)
        assertTrue(File(outside, "keep.txt").isFile)
        assertFalse(link.exists())
    }

}
