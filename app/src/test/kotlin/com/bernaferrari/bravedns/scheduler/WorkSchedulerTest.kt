package com.bernaferrari.bravedns.scheduler

import androidx.work.WorkInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

        assertTrue(WorkScheduler.hasScheduledWork(enqueuedFirst))
        assertTrue(WorkScheduler.hasScheduledWork(runningFirst))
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
}
