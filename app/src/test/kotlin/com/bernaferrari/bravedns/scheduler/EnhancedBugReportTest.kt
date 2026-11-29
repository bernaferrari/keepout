package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EnhancedBugReportTest {
    @Test fun `empty tombstone folder does not leave corrupt zip`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.filesDir, EnhancedBugReport.TOMBSTONE_DIR_NAME)
        folder.deleteRecursively()
        folder.mkdirs()
        val zip = File(context.filesDir, EnhancedBugReport.TOMBSTONE_ZIP_FILE_NAME)
        zip.writeBytes(byteArrayOf())

        EnhancedBugReport.addLogsToZipFile(context)

        assertFalse(zip.exists())
        folder.deleteRecursively()
    }

    @Test fun `tombstone zip omits files still active in current session`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.filesDir, EnhancedBugReport.TOMBSTONE_DIR_NAME)
        folder.deleteRecursively()
        folder.mkdirs()
        val active = File(folder, "tombstone_active.txt").apply { writeText("active") }
        val inactive = File(folder, "tombstone_done.txt").apply { writeText("done") }
        EnhancedBugReport.markFileAsActive(active.name)
        try {
            EnhancedBugReport.addLogsToZipFile(context)

            val zip = File(context.filesDir, EnhancedBugReport.TOMBSTONE_ZIP_FILE_NAME)
            ZipFile(zip).use { zipFile ->
                val names = zipFile.entries().toList().map { it.name }
                assertFalse(names.contains(active.name))
                assertTrue(names.contains(inactive.name))
            }
            zip.delete()
        } finally {
            EnhancedBugReport.markFileAsClosed(active.name)
            folder.deleteRecursively()
        }
    }
}
