package com.bernaferrari.bravedns.ui.compose.dns

import android.content.Context
import androidx.work.WorkInfo
import com.bernaferrari.bravedns.download.AppDownloadManager
import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalBlocklistControllerTest {
    @Test
    fun `initialOffer downloads known newer blocklist on fresh install`() {
        val prefs = mockk<PersistentState>()
        every { prefs.localBlocklistTimestamp } returns INIT_TIME_MS
        every { prefs.newestLocalBlocklistTimestamp } returns 200L

        assertEquals(LocalBlocklistOffer.Download, initialOffer(prefs))
    }

    @Test
    fun `initialOffer checks when no newer blocklist is known`() {
        val prefs = mockk<PersistentState>()
        every { prefs.localBlocklistTimestamp } returns 200L
        every { prefs.newestLocalBlocklistTimestamp } returns INIT_TIME_MS

        assertEquals(LocalBlocklistOffer.CheckUpdate, initialOffer(prefs))
    }

    @Test
    fun `initialOffer downloads when newer local blocklist exists despite missing remote timestamp`() {
        val prefs = mockk<PersistentState>()
        every { prefs.localBlocklistTimestamp } returns 100L
        every { prefs.newestLocalBlocklistTimestamp } returns 200L
        every { prefs.newestRemoteBlocklistTimestamp } returns INIT_TIME_MS

        assertEquals(LocalBlocklistOffer.Download, initialOffer(prefs))
    }

    private fun downloader(state: LocalBlocklistUiState): LocalBlocklistDownloader {
        mockkObject(Utilities)
        justRun { Utilities.showToastUiCentered(any(), any<String>(), any()) }
        return LocalBlocklistDownloader(
            state = state,
            context = mockk<Context>(),
            scope = mockk<CoroutineScope>(),
            persistentState = mockk(),
            appDownloadManager = mockk<AppDownloadManager>(),
            messages = LocalBlocklistMessages(
                updateFailed = "failed",
                updateNotRequired = "current",
                notAvailable = "not available",
                deleted = "deleted",
                startVpnFirst = "start",
                clipboardLabel = "label",
                stampCopied = "copied",
            ),
        )
    }

    @Test
    fun `check success offers download and settles request owned busy state`() {
        val state = LocalBlocklistUiState()
        state.checking = true
        state.downloading = true

        downloader(state).onDownloadStatus(DownloadManagerStatus.SUCCESS)

        assertEquals(LocalBlocklistOffer.Download, state.offer)
        assertEquals(false, state.checking)
        assertEquals(false, state.downloading)
        assertEquals(false, state.redownloading)
    }

    @Test
    fun `current check offers redownload and started does not turn checking on`() {
        val state = LocalBlocklistUiState()
        state.checking = true

        val downloader = downloader(state)
        downloader.onDownloadStatus(DownloadManagerStatus.NOT_REQUIRED)
        assertEquals(LocalBlocklistOffer.Redownload, state.offer)
        assertEquals(false, state.checking)

        downloader.onDownloadStatus(DownloadManagerStatus.STARTED)
        assertEquals(false, state.checking)
    }

    @Test
    fun `incompatible or failed check settles all busy flags`() {
        val state = LocalBlocklistUiState()
        state.checking = true
        state.downloading = true
        state.redownloading = true

        val downloader = downloader(state)
        downloader.onDownloadStatus(DownloadManagerStatus.NOT_AVAILABLE)
        assertEquals(LocalBlocklistOffer.CheckUpdate, state.offer)
        assertEquals(false, state.checking)
        assertEquals(false, state.downloading)
        assertEquals(false, state.redownloading)

        state.checking = true
        state.downloading = true
        state.redownloading = true
        downloader.onDownloadStatus(DownloadManagerStatus.FAILURE)
        assertEquals(false, state.checking)
        assertEquals(false, state.downloading)
        assertEquals(false, state.redownloading)
    }

    @Test
    fun `cancelled file follower does not duplicate failure but real file failure does`() {
        val state = LocalBlocklistUiState()
        val downloader = downloader(state)

        downloader.onWorkState(LocalBlocklistWork.SystemFile, WorkInfo.State.CANCELLED)
        verify(exactly = 0) { Utilities.showToastUiCentered(any(), "failed", any()) }

        downloader.onWorkState(LocalBlocklistWork.SystemFile, WorkInfo.State.FAILED)
        verify(exactly = 1) { Utilities.showToastUiCentered(any(), "failed", any()) }
    }

    @After
    fun tearDown() {
        unmockkObject(Utilities)
    }
}
