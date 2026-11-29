/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.download

import android.app.Application
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.bernaferrari.bravedns.customdownloader.RemoteBlocklistCoordinator
import com.bernaferrari.bravedns.download.AppDownloadManager.DownloadManagerStatus
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.Constants
import com.google.common.util.concurrent.ListenableFuture
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class RemoteBlocklistWorkTest {
    private fun workInfo(id: UUID, state: WorkInfo.State): WorkInfo = mockk {
        every { this@mockk.id } returns id
        every { this@mockk.state } returns state
    }

    @Test
    fun `active unique work selects unfinished work and ignores completed foreign work`() {
        val completed = UUID.randomUUID()
        val running = UUID.randomUUID()
        assertEquals(
            running,
            activeUniqueWorkId(
                listOf(
                    workInfo(completed, WorkInfo.State.SUCCEEDED),
                    workInfo(running, WorkInfo.State.RUNNING),
                )
            )
        )
        assertNull(activeUniqueWorkId(listOf(workInfo(completed, WorkInfo.State.SUCCEEDED))))
    }

    @Test
    fun `retained unique work prefers request even when it finished fast`() {
        val request = UUID.randomUUID()
        val foreign = UUID.randomUUID()
        val infos = listOf(
            workInfo(foreign, WorkInfo.State.SUCCEEDED),
            workInfo(request, WorkInfo.State.SUCCEEDED),
        )
        assertEquals(request, retainedUniqueWorkId(request, emptySet(), infos))
    }

    @Test
    fun `retained unique work falls back to unfinished but ignores foreign terminal row`() {
        val request = UUID.randomUUID()
        val running = UUID.randomUUID()
        val finished = UUID.randomUUID()
        assertEquals(running, retainedUniqueWorkId(request, emptySet(), listOf(workInfo(running, WorkInfo.State.ENQUEUED))))
        assertNull(retainedUniqueWorkId(request, setOf(finished), listOf(workInfo(finished, WorkInfo.State.FAILED))))
        assertNull(retainedUniqueWorkId(request, emptySet(), emptyList()))
    }

    @Test
    fun `remote work result distinguishes success failure and missing`() {
        assertEquals(DownloadManagerStatus.SUCCESS, remoteWorkStatus(workInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED)))
        assertEquals(DownloadManagerStatus.FAILURE, remoteWorkStatus(workInfo(UUID.randomUUID(), WorkInfo.State.FAILED)))
        assertEquals(DownloadManagerStatus.FAILURE, remoteWorkStatus(null))
    }

    @Test
    fun `existing unfinished unique work is joined without another check or enqueue`() = runTest {
        val manager = mockk<WorkManager>()
        val id = UUID.randomUUID()
        val running = workInfo(id, WorkInfo.State.RUNNING)
        val succeeded = workInfo(id, WorkInfo.State.SUCCEEDED)
        every {
            manager.getWorkInfosForUniqueWorkFlow(RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER)
        } returns flowOf(listOf(running))
        every { manager.getWorkInfoByIdFlow(id) } returns flowOf(succeeded)
        val persistentState = mockk<PersistentState>()

        val status = downloadRemoteBlocklistInUniqueWork(
            manager = manager,
            persistentState = persistentState,
            currentTs = 100L,
            isRedownload = false,
            checkUpdate = { _, _, _ -> throw AssertionError("update check must not run when joining active work") },
        )

        assertEquals(DownloadManagerStatus.SUCCESS, status)
        verify(exactly = 0) {
            manager.enqueueUniqueWork(any(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `incompatible forced remote redownload does not enqueue`() = runTest {
        val manager = mockk<WorkManager>()
        every {
            manager.getWorkInfosForUniqueWorkFlow(RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER)
        } returns flowOf(emptyList())
        val persistentState = mockk<PersistentState>()
        var newestRemote = 200L
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestRemoteBlocklistTimestamp = any() } answers { newestRemote = firstArg() }

        val status = downloadRemoteBlocklistInUniqueWork(
            manager = manager,
            persistentState = persistentState,
            currentTs = 100L,
            isRedownload = true,
            checkUpdate = { _, _, _ ->
                BlocklistDownloadHelper.BlocklistUpdateServerResponse(
                    version = Constants.UPDATE_CHECK_RESPONSE_VERSION,
                    update = false,
                    timestamp = 200L,
                )
            },
        )

        assertEquals(Constants.INIT_TIME_MS, newestRemote)
        assertEquals(DownloadManagerStatus.NOT_AVAILABLE, status)
        verify(exactly = 0) {
            manager.enqueueUniqueWork(any(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `failed remote preflight does not enqueue`() = runTest {
        val manager = mockk<WorkManager>()
        every {
            manager.getWorkInfosForUniqueWorkFlow(RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER)
        } returns flowOf(emptyList())
        val persistentState = mockk<PersistentState>()
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false

        val status = downloadRemoteBlocklistInUniqueWork(
            manager = manager,
            persistentState = persistentState,
            currentTs = 100L,
            isRedownload = false,
            checkUpdate = { _, _, _ -> null },
        )

        assertEquals(DownloadManagerStatus.FAILURE, status)
        verify(exactly = 0) {
            manager.enqueueUniqueWork(any(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `keep race adopts newly retained terminal work rather than old foreign terminal`() = runTest {
        val manager = mockk<WorkManager>()
        val oldId = UUID.randomUUID()
        val keptId = UUID.randomUUID()
        val oldFinished = workInfo(oldId, WorkInfo.State.SUCCEEDED)
        val keptFinished = workInfo(keptId, WorkInfo.State.SUCCEEDED)
        every { manager.getWorkInfosForUniqueWorkFlow(RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER) } returnsMany listOf(
            flowOf(listOf(oldFinished)),
            flowOf(listOf(oldFinished, keptFinished)),
        )
        every { manager.getWorkInfoByIdFlow(keptId) } returns flowOf(keptFinished)

        val operation = mockk<Operation>()
        val future = mockk<ListenableFuture<Operation.State.SUCCESS>>()
        every { future.isDone } returns true
        every { future.get() } returns Operation.SUCCESS
        every { operation.result } returns future
        val requestSlot = slot<OneTimeWorkRequest>()
        every {
            manager.enqueueUniqueWork(any(), any<ExistingWorkPolicy>(), capture(requestSlot))
        } returns operation

        val persistentState = mockk<PersistentState>()
        every { persistentState.appVersion } returns 1
        every { persistentState.routeRethinkInRethink } returns false
        every { persistentState.newestRemoteBlocklistTimestamp = any() } answers { }

        val status = downloadRemoteBlocklistInUniqueWork(
            manager = manager,
            persistentState = persistentState,
            currentTs = 100L,
            isRedownload = false,
            checkUpdate = { _, _, _ ->
                BlocklistDownloadHelper.BlocklistUpdateServerResponse(
                    version = Constants.UPDATE_CHECK_RESPONSE_VERSION,
                    update = true,
                    timestamp = 200L,
                )
            },
        )

        assertEquals(DownloadManagerStatus.SUCCESS, status)
        val request = requestSlot.captured
        assertEquals(RemoteBlocklistCoordinator::class.java.name, request.workSpec.workerClassName)
        assertTrue(request.tags.contains(RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER))
        assertEquals(200L, request.workSpec.input.getLong("blocklistTimestamp", 0L))
        assertTrue(request.workSpec.input.getLong("workerStartTime", 0L) > 0L)
        verify {
            manager.enqueueUniqueWork(
                RemoteBlocklistCoordinator.REMOTE_DOWNLOAD_WORKER,
                ExistingWorkPolicy.KEEP,
                any<OneTimeWorkRequest>(),
            )
        }
        verify { manager.getWorkInfoByIdFlow(keptId) }
    }
}
