package com.bernaferrari.bravedns.viewmodel

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class StatisticsWindowTest {
    @Test fun oneHourMovesWhileOpenAndResumesAtCurrentWallTime() = runTest {
        val window = SummaryStatisticsViewModel.TimeCategory.ONE_HOUR
        val clock = { 3_600_000L + testScheduler.currentTime }
        assertEquals(listOf(0L, 60_000L, 120_000L), window.rollingCutoffs(clock).take(3).toList())
        assertEquals(7_200_000L, window.rollingCutoffs { 10_800_000L }.first())
    }
}
