/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import com.bernaferrari.bravedns.ui.compose.home.RethinkHomeScreen
import com.bernaferrari.bravedns.ui.compose.home.RethinkHomeUiState
import com.bernaferrari.bravedns.ui.compose.theme.RethinkSharedTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RethinkHomeRecoveryTest {
    @Test
    fun reconnectingKeepsControlsInPlace() = assertStableRecovery(width = 360f, fontScale = 1f)

    @Test
    fun reconnectingKeepsControlsInPlaceWithLargeText() = assertStableRecovery(width = 412f, fontScale = 1.4f)

    @Test
    fun disabledLoggingExplainsWhyActivityIsUnavailable() = runSkikoComposeUiTest(size = Size(360f, 915f)) {
        setContent {
            RethinkSharedTheme(darkTheme = false, reducedMotion = true) {
                RethinkHomeScreen(
                    uiState = RethinkHomeUiState(logsEnabled = false, dnsBlockedToday = 5),
                    strings = demoHomeStrings,
                    onStartStopClick = {},
                )
            }
        }

        onNodeWithText(demoHomeStrings.loggingOff).assertIsDisplayed()
        onNodeWithText(demoHomeStrings.nothingStopped).assertDoesNotExist()
        onNodeWithText(demoHomeStrings.connections).assertDoesNotExist()
    }

    private fun assertStableRecovery(width: Float, fontScale: Float) = runSkikoComposeUiTest(
        size = Size(width, 915f),
        density = Density(1f, fontScale),
    ) {
        val recovering = mutableStateOf(false)
        val dns = "DNS: Keepout · Default"
        val labels = listOf(dns, demoHomeStrings.pause, demoHomeStrings.last24Hours)
        setContent {
            RethinkSharedTheme(darkTheme = false, reducedMotion = true) {
                RethinkHomeScreen(
                    uiState = RethinkHomeUiState(
                        isVpnActive = true,
                        isProtectionFailing = recovering.value,
                        dnsLine = dns,
                    ),
                    strings = demoHomeStrings,
                    onStartStopClick = {},
                    onDnsClick = {},
                    onPause = {},
                )
            }
        }
        val originalPositions = labels.map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }

        runOnIdle { recovering.value = true }

        onNodeWithText(demoHomeStrings.reconnecting).assertIsDisplayed()
        val recoveryPositions = labels.map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(originalPositions, recoveryPositions)
    }
}
