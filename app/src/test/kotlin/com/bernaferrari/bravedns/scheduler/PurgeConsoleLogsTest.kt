package com.bernaferrari.bravedns.scheduler

import Logger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class PurgeConsoleLogsTest {
    @Test fun `does not disable console logs before threshold`() {
        val start = 1_000L
        val now = start + TimeUnit.MINUTES.toMillis(5)
        assertFalse(PurgeConsoleLogs.shouldDisableConsoleLogs(now, start, Logger.LoggerLevel.DEBUG.id))
    }

    @Test fun `does not disable console logs when start time is unset`() {
        assertFalse(
            PurgeConsoleLogs.shouldDisableConsoleLogs(
                TimeUnit.HOURS.toMillis(4),
                0L,
                Logger.LoggerLevel.DEBUG.id
            )
        )
    }

    @Test fun `disables console logs after three hours`() {
        val start = 1_000L
        val now = start + TimeUnit.HOURS.toMillis(PurgeConsoleLogs.MAX_TIME) + 1
        assertTrue(PurgeConsoleLogs.shouldDisableConsoleLogs(now, start, Logger.LoggerLevel.DEBUG.id))
    }

    @Test fun `does not disable console logs at error level`() {
        val start = 1_000L
        val now = start + TimeUnit.HOURS.toMillis(PurgeConsoleLogs.MAX_TIME) + 1
        assertFalse(PurgeConsoleLogs.shouldDisableConsoleLogs(now, start, Logger.LoggerLevel.ERROR.id))
    }
}
