package com.bernaferrari.bravedns.ui.compose.settings

import com.bernaferrari.bravedns.database.AppInfo

/** The package is the selection. Labels are display-only and need not be unique. */
data class ProxyDialogAppOption(
    val packageName: String,
    val label: String,
    val iconLookupName: String = label,
)

fun proxyAppOptions(apps: List<AppInfo>, defaultApp: String): List<ProxyDialogAppOption> {
    val counts = apps.groupingBy { it.appName }.eachCount()
    return buildList {
        add(ProxyDialogAppOption("", defaultApp))
        for (app in apps) {
            val name = app.appName.ifBlank { app.packageName }
            val ambiguous = name == defaultApp || counts.getValue(app.appName) > 1
            val label = if (ambiguous && name != app.packageName) "$name (${app.packageName})" else name
            add(ProxyDialogAppOption(app.packageName, label, name))
        }
    }
}
