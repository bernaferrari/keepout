package com.bernaferrari.bravedns.ui.compose.apps

import com.bernaferrari.bravedns.service.FirewallManager

/** Android adapter over Rethink's live, tracked installed-app catalog. */
object AndroidAppCatalog : AppCatalog {
    override suspend fun appsForUid(uid: Int): List<AppCatalogEntry> {
        FirewallManager.ensureLoaded()
        return FirewallManager.appsForTraffic(uid).map { app ->
            AppCatalogEntry(uid = uid, packageName = app.packageName, appName = app.name)
        }
    }
}
