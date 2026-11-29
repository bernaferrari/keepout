/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.download

import android.content.Context
import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.download.BlocklistDownloadHelper.BlocklistUpdateServerResponse
import com.bernaferrari.bravedns.scheduler.WorkScheduler
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.RethinkBlocklistManager.DownloadType
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Utilities
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BlocklistMaintenanceTest {
    private val context = mockk<Context>(relaxed = true)
    private val persistentState = mockk<PersistentState>()

    private fun response(update: Boolean, timestamp: Long) = BlocklistUpdateServerResponse(
        version = Constants.UPDATE_CHECK_RESPONSE_VERSION,
        update = update,
        timestamp = timestamp,
    )

    @Test
    fun `direct local and remote checks return own outcomes and write only relevant timestamps`() = runTest {
        var newestLocal = 999L
        var newestRemote = 999L
        every { persistentState.localBlocklistTimestamp } returns 100L
        every { persistentState.remoteBlocklistTimestamp } returns 200L
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestLocalBlocklistTimestamp = any() } answers { newestLocal = firstArg() }
        every { persistentState.newestRemoteBlocklistTimestamp = any() } answers { newestRemote = firstArg() }
        mockkObject(BlocklistDownloadHelper.Companion)
        val localResponse = CompletableDeferred<BlocklistUpdateServerResponse>()
        coEvery {
            BlocklistDownloadHelper.checkBlocklistUpdate(100L, any(), any(), any())
        } coAnswers { localResponse.await() }
        coEvery {
            BlocklistDownloadHelper.checkBlocklistUpdate(200L, any(), any(), any())
        } returns response(update = true, timestamp = 200L)

        val manager = AppDownloadManager(context, persistentState)
        val localRequest = async { manager.isDownloadRequired(DownloadType.LOCAL) }
        runCurrent()
        val remote = manager.isDownloadRequired(DownloadType.REMOTE)
        localResponse.complete(response(update = true, timestamp = 300L))
        val local = localRequest.await()

        assertEquals(DownloadManagerStatus.SUCCESS, local)
        assertEquals(DownloadManagerStatus.NOT_REQUIRED, remote)
        assertEquals(300L, newestLocal)
        assertEquals(Constants.INIT_TIME_MS, newestRemote)
    }

    @Test
    fun `incompatible forced redownload clears stale offer before any local enqueue decision`() = runTest {
        var newestLocal = 300L
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestLocalBlocklistTimestamp = any() } answers { newestLocal = firstArg() }
        mockkObject(BlocklistDownloadHelper.Companion, Utilities, WorkScheduler)
        every { Utilities.isWebsiteFlavour() } returns false
        every { Utilities.isFdroidFlavour() } returns true
        coEvery {
            BlocklistDownloadHelper.checkBlocklistUpdate(100L, any(), any(), any())
        } returns response(update = false, timestamp = 300L)

        val status = AppDownloadManager(context, persistentState)
            .downloadLocalBlocklist(100L, isRedownload = true)

        assertEquals(DownloadManagerStatus.NOT_AVAILABLE, status)
        assertEquals(Constants.INIT_TIME_MS, newestLocal)
        verify(exactly = 0) { WorkScheduler.isWorkScheduled(any(), any()) }
        verify(exactly = 0) { WorkScheduler.isWorkRunning(any(), any()) }
    }

    @Test
    fun `failed download preflight preserves offer and valid current response clears it`() = runTest {
        var newestLocal = 300L
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestLocalBlocklistTimestamp = any() } answers { newestLocal = firstArg() }
        mockkObject(BlocklistDownloadHelper.Companion, Utilities, WorkScheduler)
        every { Utilities.isWebsiteFlavour() } returns false
        every { Utilities.isFdroidFlavour() } returns true
        coEvery {
            BlocklistDownloadHelper.checkBlocklistUpdate(100L, any(), any(), any())
        } returns null

        assertEquals(
            DownloadManagerStatus.FAILURE,
            AppDownloadManager(context, persistentState).downloadLocalBlocklist(100L, isRedownload = false),
        )
        assertEquals(300L, newestLocal)

        unmockkAll()
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestLocalBlocklistTimestamp = any() } answers { newestLocal = firstArg() }
        mockkObject(BlocklistDownloadHelper.Companion, Utilities, WorkScheduler)
        every { Utilities.isWebsiteFlavour() } returns false
        every { Utilities.isFdroidFlavour() } returns true
        coEvery {
            BlocklistDownloadHelper.checkBlocklistUpdate(100L, any(), any(), any())
        } returns response(update = true, timestamp = 100L)

        assertEquals(
            DownloadManagerStatus.NOT_REQUIRED,
            AppDownloadManager(context, persistentState).downloadLocalBlocklist(100L, isRedownload = false),
        )
        assertEquals(Constants.INIT_TIME_MS, newestLocal)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }
}
