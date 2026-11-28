package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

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
}
