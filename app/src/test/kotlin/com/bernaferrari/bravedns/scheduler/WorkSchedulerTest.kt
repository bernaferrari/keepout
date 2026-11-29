package com.bernaferrari.bravedns.scheduler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.Operation
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.bernaferrari.bravedns.service.PersistentState
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertNotEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WorkSchedulerTest {
    private fun workInfo(state: WorkInfo.State): WorkInfo {
        val info = mockk<WorkInfo>()
        every { info.state } returns state
        return info
    }

    @Test
    fun `running work is detected when terminal work comes last`() {
        val infos = listOf(
            workInfo(WorkInfo.State.RUNNING),
            workInfo(WorkInfo.State.SUCCEEDED),
            workInfo(WorkInfo.State.CANCELLED)
        )

        assertTrue(WorkScheduler.hasRunningWork(infos))
    }

    @Test
    fun `scheduled work is detected when terminal work comes last`() {
        val enqueuedFirst = listOf(
            workInfo(WorkInfo.State.ENQUEUED),
            workInfo(WorkInfo.State.FAILED),
            workInfo(WorkInfo.State.SUCCEEDED)
        )
        val runningFirst = listOf(
            workInfo(WorkInfo.State.RUNNING),
            workInfo(WorkInfo.State.SUCCEEDED)
        )
        val blocked = listOf(
            workInfo(WorkInfo.State.BLOCKED),
            workInfo(WorkInfo.State.SUCCEEDED)
        )

        assertTrue(WorkScheduler.hasScheduledWork(enqueuedFirst))
        assertTrue(WorkScheduler.hasScheduledWork(runningFirst))
        assertTrue(WorkScheduler.hasScheduledWork(blocked))
    }

    @Test
    fun `scheduled work is false for terminal empty or null work`() {
        assertFalse(WorkScheduler.hasScheduledWork(null))
        assertFalse(WorkScheduler.hasScheduledWork(emptyList()))
        assertFalse(
            WorkScheduler.hasScheduledWork(
                listOf(
                    workInfo(WorkInfo.State.FAILED),
                    workInfo(WorkInfo.State.SUCCEEDED),
                    workInfo(WorkInfo.State.CANCELLED)
                )
            )
        )
    }

    @After
    fun tearDown() = unmockkObject(WorkManager)

    @Test
    fun `periodic purge registrations use update policy and carry changed intervals`() {
        mockkObject(WorkManager)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = mockk<PersistentState>()
        val manager = mockk<WorkManager>()
        val operation = mockk<Operation>()
        val requests = mutableListOf<PeriodicWorkRequest>()
        io.mockk.every { WorkManager.getInstance(any<Context>()) } returns manager
        io.mockk.every { state.logRetentionHours } returnsMany listOf(1, 24)
        io.mockk.every {
            manager.enqueueUniquePeriodicWork(any(), any(), capture(requests))
        } returns operation
        val scheduler = WorkScheduler(context, state)

        scheduler.schedulePurgeConnectionsLog()
        scheduler.schedulePurgeConnectionsLog()

        verify(exactly = 2) {
            manager.enqueueUniquePeriodicWork(
                WorkScheduler.PURGE_CONNECTION_LOGS_JOB_TAG,
                ExistingPeriodicWorkPolicy.UPDATE,
                any<PeriodicWorkRequest>(),
            )
        }
        assertNotEquals(requests[0].workSpec.intervalDuration, requests[1].workSpec.intervalDuration)
    }
}
