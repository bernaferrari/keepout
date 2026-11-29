/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.security

import android.app.Application
import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import android.content.Intent
import com.bernaferrari.bravedns.scheduler.BugReportZipper
import com.bernaferrari.bravedns.ui.attachmentShareIntent
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class FileProviderPathsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun create(file: File): File {
        file.parentFile?.mkdirs()
        file.writeText("test")
        return file
    }

    private fun uriFor(file: File) =
        FileProvider.getUriForFile(context, BugReportZipper.FILE_PROVIDER_NAME, file)

    @Test
    fun allowedDiagnosticDirectoriesResolve() {
        val files = listOf(
            File(context.filesDir, "bugreport/report.txt"),
            File(context.filesDir, "tombstone/crash.txt"),
            File(context.filesDir, "pcap/capture.pcap"),
            File(context.filesDir, "support/diagnostics.zip"),
            File(context.cacheDir, "bugreport_share/550e8400-e29b-41d4-a716-446655440000/console-logs.txt"),
        ).map(::create)

        files.forEach { file -> assertNotNull(file.path, uriFor(file)) }

        val cacheUri = uriFor(files.last())
        val intent = attachmentShareIntent(cacheUri, "console", "text/plain")
        assertTrue(intent.hasExtra(Intent.EXTRA_STREAM))
        assertNull(intent.getStringExtra(Intent.EXTRA_TEXT))
        org.junit.Assert.assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNotNull(intent.clipData)
    }

    @Test
    fun sensitiveFilesOutsideAllowedDirectoriesAreRejected() {
        val files = listOf(
            File(context.filesDir, "wireguard/wg0.conf"),
            File(context.filesDir, "pip/identity_prod.json"),
            File(context.filesDir, "tcp/cfg"),
            File(context.filesDir, "rpnproxy/win"),
            File(context.filesDir, "root_secret.txt"),
        ).map(::create)

        files.forEach { file ->
            assertThrows(file.path, IllegalArgumentException::class.java) { uriFor(file) }
        }
    }
}
