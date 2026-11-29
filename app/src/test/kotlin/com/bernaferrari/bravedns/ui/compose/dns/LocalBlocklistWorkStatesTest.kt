/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

import androidx.work.WorkInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class LocalBlocklistWorkStatesTest {
    private fun info(id: UUID, state: WorkInfo.State): WorkInfo = mockk {
        every { this@mockk.id } returns id
        every { this@mockk.state } returns state
    }

    @Test
    fun `terminal history present at subscription is ignored`() = runTest {
        val old = info(UUID.randomUUID(), WorkInfo.State.FAILED)
        val states = flowOf(listOf(old)).localBlocklistWorkStates().toList()
        assertEquals(emptyList<WorkInfo.State>(), states)
    }

    @Test
    fun `active work and its completion emit once despite older terminal history`() = runTest {
        val oldId = UUID.randomUUID()
        val activeId = UUID.randomUUID()
        val old = info(oldId, WorkInfo.State.FAILED)
        val running = info(activeId, WorkInfo.State.RUNNING)
        val succeeded = info(activeId, WorkInfo.State.SUCCEEDED)

        val states = flowOf(
            listOf(old),
            listOf(old, running),
            listOf(old, succeeded),
        ).localBlocklistWorkStates().toList()

        assertEquals(listOf(WorkInfo.State.RUNNING, WorkInfo.State.SUCCEEDED), states)
    }

    @Test
    fun `repeated identical snapshots do not repeat emissions`() = runTest {
        val id = UUID.randomUUID()
        val running = info(id, WorkInfo.State.RUNNING)
        val succeeded = info(id, WorkInfo.State.SUCCEEDED)

        val states = flowOf(
            emptyList(),
            listOf(running),
            listOf(running),
            listOf(succeeded),
            listOf(succeeded),
        ).localBlocklistWorkStates().toList()

        assertEquals(listOf(WorkInfo.State.RUNNING, WorkInfo.State.SUCCEEDED), states)
    }

    @Test
    fun `newly added terminal after baseline emits once for fast finish`() = runTest {
        val id = UUID.randomUUID()
        val succeeded = info(id, WorkInfo.State.SUCCEEDED)
        val states = flowOf(
            emptyList(),
            listOf(succeeded),
            listOf(succeeded),
        ).localBlocklistWorkStates().toList()
        assertEquals(listOf(WorkInfo.State.SUCCEEDED), states)
    }

    @Test
    fun `older completed failure does not mask a live request`() = runTest {
        val failed = info(UUID.randomUUID(), WorkInfo.State.FAILED)
        val activeId = UUID.randomUUID()
        val running = info(activeId, WorkInfo.State.RUNNING)
        val succeeded = info(activeId, WorkInfo.State.SUCCEEDED)
        val states = flowOf(
            listOf(failed, running),
            listOf(failed, succeeded),
        ).localBlocklistWorkStates().toList()
        assertEquals(listOf(WorkInfo.State.RUNNING, WorkInfo.State.SUCCEEDED), states)
    }
}
