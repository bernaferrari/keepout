package com.bernaferrari.bravedns.ui.compose.settings

import com.bernaferrari.bravedns.database.AppInfo
import kotlin.test.Test
import kotlin.test.assertEquals

class ProxyDialogAppOptionTest {
    @Test fun duplicateNamesAndDefaultLabelKeepTheirOwnPackagesInDisplayOrder() {
        val apps = listOf(AppInfo("b.vpn", "VPN"), AppInfo("a.vpn", "VPN"), AppInfo("default.app", "None"))
        val choices = proxyAppOptions(apps, "None")
        assertEquals(listOf("", "b.vpn", "a.vpn", "default.app"), choices.map { it.packageName })
        assertEquals(listOf("None", "VPN (b.vpn)", "VPN (a.vpn)", "None (default.app)"), choices.map { it.label })
    }
}
