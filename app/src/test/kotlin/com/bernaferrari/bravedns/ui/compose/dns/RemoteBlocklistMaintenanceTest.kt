/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteBlocklistMaintenanceTest {

    @Test
    fun `catalog availability opens editor while failure or incompatibility without files retries appropriately`() {
        assertEquals(
            RemoteCatalogOutcome.Open,
            remoteCatalogOutcome(DownloadManagerStatus.FAILURE, available = true),
        )
        assertEquals(
            RemoteCatalogOutcome.Retry,
            remoteCatalogOutcome(DownloadManagerStatus.SUCCESS, available = false),
        )
        assertEquals(
            RemoteCatalogOutcome.Incompatible,
            remoteCatalogOutcome(DownloadManagerStatus.NOT_AVAILABLE, available = false),
        )
    }

    @Test
    fun `known update offers download and current check can offer redownload`() {
        val state = RemoteBlocklistMaintenance()

        state.refreshPersisted(currentTimestamp = 100L, newestTimestamp = 200L)
        assertEquals(true, state.updateAvailable)
        assertEquals(false, state.checkUpdateVisible)
        assertEquals(false, state.redownloadVisible)

        state.refreshPersisted(currentTimestamp = 200L, newestTimestamp = 200L)
        assertEquals(false, state.updateAvailable)
        assertEquals(true, state.checkUpdateVisible)
        state.offerRedownload()
        assertEquals(false, state.checkUpdateVisible)
        assertEquals(true, state.redownloadVisible)
    }

    @Test
    fun `perform guards overlapping requests and clears busy after completion`() = runTest {
        val state = RemoteBlocklistMaintenance()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val first = async {
            state.perform(RemoteBlocklistMaintenanceAction.Check) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        runCurrent()
        assertEquals(true, state.checkUpdateInProgress)

        var secondRan = false
        state.perform(RemoteBlocklistMaintenanceAction.Download) { secondRan = true }
        assertFalse(secondRan)
        assertFalse(state.updateInProgress)

        release.complete(Unit)
        first.await()
        assertFalse(state.busy)
    }

    @Test
    fun `perform clears busy and rethrows original cancellation`() = runTest {
        val state = RemoteBlocklistMaintenance()
        val cancellation = CancellationException("stop")
        var thrown: Throwable? = null

        try {
            state.perform(RemoteBlocklistMaintenanceAction.Check) { throw cancellation }
        } catch (e: CancellationException) {
            thrown = e
        }

        assertSame(cancellation, thrown)
        assertFalse(state.busy)
    }

    @Test
    fun `apply result handles current incompatible and failed check transitions`() {
        val state = RemoteBlocklistMaintenance()
        state.refreshPersisted(currentTimestamp = 100L, newestTimestamp = 200L)

        state.applyResult(DownloadManagerStatus.NOT_REQUIRED, current = 100L, newest = 100L)
        assertEquals(true, state.redownloadVisible)
        assertEquals(false, state.checkUpdateVisible)

        state.applyResult(DownloadManagerStatus.NOT_AVAILABLE, current = 100L, newest = INIT_TIME_MS)
        assertEquals(false, state.updateAvailable)
        assertEquals(true, state.checkUpdateVisible)

        state.applyResult(DownloadManagerStatus.FAILURE, current = 100L, newest = INIT_TIME_MS)
        assertEquals(true, state.checkUpdateVisible)
    }
}
