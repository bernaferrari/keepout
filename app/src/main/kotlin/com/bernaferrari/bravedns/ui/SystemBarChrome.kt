/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui

import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat

@Suppress("DEPRECATION")
internal fun applyTransparentSystemBarChrome(window: Window, sdkInt: Int = Build.VERSION.SDK_INT) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.statusBarColor = AndroidColor.TRANSPARENT
    window.navigationBarColor = AndroidColor.TRANSPARENT
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    window.clearFlags(
        WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
    )
    if (sdkInt >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.navigationBarDividerColor = AndroidColor.TRANSPARENT
    }
    if (sdkInt >= Build.VERSION_CODES.Q && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
    }
}
