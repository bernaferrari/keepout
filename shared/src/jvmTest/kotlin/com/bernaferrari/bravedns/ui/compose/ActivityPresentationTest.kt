package com.bernaferrari.bravedns.ui.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.bernaferrari.bravedns.ui.compose.logs.RethinkActivityViewSwitch
import com.bernaferrari.bravedns.ui.compose.logs.RethinkLogKind
import com.bernaferrari.bravedns.ui.compose.logs.RethinkLogRow
import com.bernaferrari.bravedns.ui.compose.logs.RethinkLogRowModel
import com.bernaferrari.bravedns.ui.compose.navigation.RethinkActivityView
import com.bernaferrari.bravedns.ui.compose.theme.RethinkSharedTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ActivityPresentationTest {
    @Test
    fun insightsIsAnEnabledTabAndBecomesSelectedWhenTapped() = runSkikoComposeUiTest(size = Size(360f, 240f)) {
        setContent {
            RethinkSharedTheme(darkTheme = false, reducedMotion = true) {
                var selected by remember { mutableStateOf(RethinkActivityView.Log) }
                RethinkActivityViewSwitch(selected, { selected = it }, "Log", "Insights")
            }
        }

        onNodeWithText("Log").assertIsSelected()
        onNodeWithText("Insights").assertIsNotSelected().performClick().assertIsSelected()
        onNodeWithText("Log").assertIsNotSelected()
    }

    @Test
    fun rowsForTheSameHostAndTimeExposeTheirEventType() = runSkikoComposeUiTest(size = Size(360f, 240f)) {
        val connection = RethinkLogRowModel(
            id = "connection",
            destination = "example.org",
            appLabel = "Browser",
            typeLabel = "HTTPS",
            timeLabel = "09:40:57",
            isBlocked = true,
            allowedLabel = "Allowed",
            blockedLabel = "Blocked",
            details = emptyList(),
            reason = "App blocked",
        )
        val lookup = connection.copy(id = "lookup", kind = RethinkLogKind.Dns, kindLabel = "DNS lookup", reason = "Blocklist")
        setContent {
            RethinkSharedTheme(darkTheme = false, reducedMotion = true) {
                Column {
                    RethinkLogRow(connection, index = 0, itemCount = 2)
                    RethinkLogRow(lookup, index = 1, itemCount = 2)
                }
            }
        }

        onNodeWithText("Connection").assertExists()
        onNodeWithText("DNS lookup").assertExists()
    }
}
