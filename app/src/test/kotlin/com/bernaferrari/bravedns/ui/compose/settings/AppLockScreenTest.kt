package com.bernaferrari.bravedns.ui.compose.settings

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockScreenTest {
    @Test
    fun biometricTimeoutFailsClosedForInvalidOrBackwardTimes() {
        val now = TimeUnit.DAYS.toMillis(30)
        assertTrue(isBiometricTimeoutElapsed(0L, 15L, now))
        assertTrue(isBiometricTimeoutElapsed(now + 1L, 15L, now))
        assertTrue(isBiometricTimeoutElapsed(now, 0L, now))
    }

    @Test
    fun biometricTimeoutUsesWallClockElapsedTime() {
        val now = TimeUnit.DAYS.toMillis(30)
        val last = now - TimeUnit.MINUTES.toMillis(14)
        assertFalse(isBiometricTimeoutElapsed(last, 15L, now))
        assertTrue(isBiometricTimeoutElapsed(now - TimeUnit.MINUTES.toMillis(15), 15L, now))
        assertTrue(isBiometricTimeoutElapsed(now - TimeUnit.MINUTES.toMillis(16), 15L, now))
    }

    @Test
    fun legacyUptimeTimestampForcesOneWallClockReauth() {
        assertTrue(isBiometricTimeoutElapsed(TimeUnit.MINUTES.toMillis(5), 15L, TimeUnit.DAYS.toMillis(30)))
    }
}
