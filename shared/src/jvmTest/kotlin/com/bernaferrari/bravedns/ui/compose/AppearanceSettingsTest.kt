package com.bernaferrari.bravedns.ui.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.bernaferrari.bravedns.ui.compose.settings.RethinkAppearanceMode
import com.bernaferrari.bravedns.ui.compose.settings.RethinkAppearanceSettingsCard
import com.bernaferrari.bravedns.ui.compose.settings.rethinkAppearancePresets
import com.bernaferrari.bravedns.ui.compose.settings.rethinkAppearanceStrings
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AppearanceSettingsTest {
    @Test fun summaryReflectsSelectionAndSearchReopensCollapsedPicker() = runSkikoComposeUiTest {
        val reveal = mutableIntStateOf(0)
        val preset = mutableIntStateOf(2)
        setContent {
            MaterialTheme {
                RethinkAppearanceSettingsCard(
                    selectedMode = RethinkAppearanceMode.Dark,
                    selectedPresetId = preset.intValue,
                    presets = rethinkAppearancePresets,
                    strings = rethinkAppearanceStrings,
                    dynamicColor = Color.Black,
                    dynamicSupported = false,
                    onModeSelected = {},
                    onPresetSelected = { preset.intValue = it.id },
                    revealRequest = reveal.intValue,
                )
            }
        }
        onNodeWithText("Dark · Coral").assertExists()
        onNodeWithContentDescription("Blue").assertDoesNotExist()
        onNodeWithText(rethinkAppearanceStrings.heading).performClick()
        onNodeWithContentDescription("Blue").performClick()
        onNodeWithText(rethinkAppearanceStrings.heading).performClick()
        onNodeWithText("Dark · Blue").assertExists()
        onNodeWithContentDescription("Blue").assertDoesNotExist()
        runOnIdle { reveal.intValue++ }
        onNodeWithContentDescription("Blue").assertExists()
    }
}
