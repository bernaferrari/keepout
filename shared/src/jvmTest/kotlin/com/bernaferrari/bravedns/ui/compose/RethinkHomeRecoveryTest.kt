/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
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
    fun coldStartKeepsTheButtonAndActivityInPlace() {
        for ((w, scale) in listOf(360f to 1f, 412f to 1.4f, 412f to 1f)) {
            runSkikoComposeUiTest(size = Size(w, 915f), density = Density(1f, scale)) {
                val stage = mutableStateOf(0)
                val labels = listOf("Not protected", "Not protected", "Starting", "Protected")
                val strings = demoHomeStrings.copy(inactiveSubtitle = "Turn on protection to secure your traffic")
                setContent {
                    RethinkSharedTheme(darkTheme = false, reducedMotion = true) {
                        RethinkHomeScreen(uiState = RethinkHomeUiState(
                            isVpnActive = stage.value >= 2,
                            startPending = stage.value == 1,
                            waiting = stage.value == 2,
                            protectionStatus = labels[stage.value],
                            dnsLine = if (stage.value == 3) "DNS: Rethink DNS · Default" else ""
                        ), strings = strings, onStartStopClick = {}, onDnsClick = {}, onPause = {})
                    }
                }
                val buttons = listOf(strings.start, strings.start, strings.stop, strings.pause)
                val positions = labels.indices.map { i ->
                    runOnIdle { stage.value = i }
                    onNodeWithText(labels[i]).assertIsDisplayed()
                    if (i == 1) onNodeWithText(strings.start).assertIsNotEnabled()
                    listOf(buttons[i], strings.last24Hours).map {
                        onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top
                    }
                }
                assertEquals(1, positions.distinct().size, "width=$w scale=$scale positions=$positions")
            }
        }
    }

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
