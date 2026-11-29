/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.download

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Utilities
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class BlocklistFileAvailabilityTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val timestamp = 918273645L

    private fun localFile(metadata: Constants.Companion.OnDeviceBlocklistsMetadata): File =
        File(Utilities.localBlocklistFileDownloadPath(context, metadata.filename, timestamp))

    private fun writeLocalFiles(writeLast: (File) -> Unit = { it.writeText("x") }) {
        Constants.ONDEVICE_BLOCKLISTS_ADM.forEachIndexed { index, metadata ->
            val file = localFile(metadata)
            file.parentFile?.mkdirs()
            if (index == Constants.ONDEVICE_BLOCKLISTS_ADM.lastIndex) writeLast(file) else file.writeText("x")
        }
    }

    private fun remoteFile(): File {
        val dir = File(
            Utilities.blocklistDownloadBasePath(
                context,
                Constants.REMOTE_BLOCKLIST_DOWNLOAD_FOLDER_NAME,
                timestamp,
            )
        )
        dir.mkdirs()
        return File(dir, Constants.ONDEVICE_BLOCKLIST_FILE_TAG.removePrefix("/"))
    }

    @Test
    fun `zero missing directory and empty local files are unavailable but complete files are available`() {
        assertFalse(Utilities.hasLocalBlocklists(context, Constants.INIT_TIME_MS))
        assertFalse(Utilities.hasLocalBlocklists(context, timestamp))

        writeLocalFiles { it.mkdirs() }
        assertFalse(Utilities.hasLocalBlocklists(context, timestamp))
        cleanup()

        writeLocalFiles { it.writeBytes(ByteArray(0)) }
        assertFalse(Utilities.hasLocalBlocklists(context, timestamp))
        cleanup()

        writeLocalFiles()
        assertTrue(Utilities.hasLocalBlocklists(context, timestamp))
    }

    @Test
    fun `zero missing directory and empty remote catalog are unavailable but complete catalog is available`() {
        assertFalse(Utilities.hasRemoteBlocklists(context, Constants.INIT_TIME_MS))
        assertFalse(Utilities.hasRemoteBlocklists(context, timestamp))

        val file = remoteFile()
        file.delete()
        file.mkdirs()
        assertFalse(Utilities.hasRemoteBlocklists(context, timestamp))
        cleanup()

        remoteFile().writeBytes(ByteArray(0))
        assertFalse(Utilities.hasRemoteBlocklists(context, timestamp))
        cleanup()

        remoteFile().writeText("{}")
        assertTrue(Utilities.hasRemoteBlocklists(context, timestamp))
    }

    @After
    fun cleanup() {
        File(
            Utilities.blocklistCanonicalPath(context, Constants.LOCAL_BLOCKLIST_DOWNLOAD_FOLDER_NAME),
            timestamp.toString(),
        ).deleteRecursively()
        File(
            Utilities.blocklistCanonicalPath(context, Constants.REMOTE_BLOCKLIST_DOWNLOAD_FOLDER_NAME),
            timestamp.toString(),
        ).deleteRecursively()
    }
}
