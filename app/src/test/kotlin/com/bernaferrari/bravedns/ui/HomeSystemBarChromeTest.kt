/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.Window
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HomeSystemBarChromeTest {
    private fun newWindow(): Window =
        Robolectric.buildActivity(Activity::class.java).create().get().window

    private fun assertCommonChrome(window: Window) {
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        assertTrue(
            window.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0,
        )
        assertEquals(
            0,
            window.attributes.flags and
                (WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION),
        )
    }

    @Test
    @Config(sdk = [24])
    fun api24AppliesOnlyPrePieChromeWithoutCrashing() {
        val window = newWindow()
        applyTransparentSystemBarChrome(window, sdkInt = 24)
        assertCommonChrome(window)
    }

    @Test
    @Config(sdk = [28])
    fun api28AlsoAppliesNavigationDividerWithoutContrastApis() {
        val window = newWindow()
        applyTransparentSystemBarChrome(window, sdkInt = 28)
        assertCommonChrome(window)
        assertEquals(Color.TRANSPARENT, window.navigationBarDividerColor)
    }

    @Test
    @Config(sdk = [29])
    fun api29DisablesSystemBarContrastEnforcement() {
        val window = newWindow()
        window.isNavigationBarContrastEnforced = true
        window.isStatusBarContrastEnforced = true
        applyTransparentSystemBarChrome(window, sdkInt = 29)
        assertCommonChrome(window)
        assertEquals(Color.TRANSPARENT, window.navigationBarDividerColor)
        assertFalse(window.isNavigationBarContrastEnforced)
        assertFalse(window.isStatusBarContrastEnforced)
    }
}
