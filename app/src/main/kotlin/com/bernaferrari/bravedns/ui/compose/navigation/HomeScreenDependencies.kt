/*
 * Copyright 2024 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.ui.compose.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.AppDatabase
import com.bernaferrari.bravedns.database.ConnectionTrackerRepository
import com.bernaferrari.bravedns.database.ConsoleLogRepository
import com.bernaferrari.bravedns.database.DnsLogRepository
import com.bernaferrari.bravedns.database.EventDao
import com.bernaferrari.bravedns.database.RefreshDatabase
import com.bernaferrari.bravedns.download.AppDownloadManager
import com.bernaferrari.bravedns.service.EventLogger
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.ui.compose.home.HomeProtectionActions
import com.bernaferrari.bravedns.ui.compose.settings.AppLockResult

/*
 * What the Home nav graph needs from its host, grouped by the part of the app that uses it. Each
 * group feeds one `*Entries` builder, so a screen's dependencies are found next to its routes.
 * Screen-local ViewModels are resolved inside the Nav3 entries with `koinViewModel()`; these
 * holders carry only singletons, host-owned actions and Activity callbacks.
 */

@Stable
class HomeScreenDependencies(
    val core: HomeCoreDependencies,
    val protection: HomeProtectionActions,
    val diagnostics: HomeDiagnosticsDependencies,
    val apps: HomeAppsDependencies,
    val dns: HomeDnsDependencies,
    val proxy: HomeProxyDependencies,
    val rpn: HomeRpnDependencies,
    val settings: HomeSettingsDependencies,
)

/** Services nearly every screen reads: settings, config, the event log and the two log stores. */
@Stable
class HomeCoreDependencies(
    val persistentState: PersistentState,
    val appConfig: AppConfig,
    val eventLogger: EventLogger,
    val connectionTrackerRepository: ConnectionTrackerRepository,
    val dnsLogRepository: DnsLogRepository,
)

/** Logs & diagnostics: events, the app's console log and the database inspector. */
@Stable
class HomeDiagnosticsDependencies(
    val eventDao: EventDao,
    val consoleLogRepository: ConsoleLogRepository,
    val appDatabase: AppDatabase,
    val onShareConsoleLogs: () -> Unit,
    val onConsoleLogsDeleteComplete: () -> Unit,
)

/** The Apps tab: the app list, an app's detail and its rules. */
@Stable
class HomeAppsDependencies(
    val refreshDatabase: RefreshDatabase,
)

/** DNS: the resolver screens, blocklists and the other-DNS endpoint lists. */
@Stable
class HomeDnsDependencies(
    val appDownloadManager: AppDownloadManager,
    val actions: HomeDnsActions,
)

/** Proxies: per-app proxy mapping, Orbot, TCP proxy and WireGuard. */
@Stable
class HomeProxyDependencies(
    val wgActions: HomeWgActions,
)

/** The Rethink Proxy Network: account, purchases and (where this channel can sell) checkout. */
@Stable
class HomeRpnDependencies(
    /** False on channels without a store; the Checkout route then explains it is unavailable. */
    val canCheckout: Boolean,
)

/** The Settings tab and the host-owned actions its screens trigger. */
@Stable
class HomeSettingsDependencies(
    val isDebug: Boolean,
    val configureActions: HomeConfigureActions,
    val aboutActions: HomeAboutActions,
    val onOpenVpnProfile: () -> Unit,
    val onThemeModeChanged: ((Int) -> Unit)? = null,
    val onThemeColorChanged: ((Int) -> Unit)? = null,
    val onAppLockResult: (AppLockResult) -> Unit = {},
)

/** Settings actions that need the Activity (a dialog first, or another app's screen). */
@Immutable
data class HomeConfigureActions(
    /** The DNS tile checks Private DNS first (a dialog on the Activity). */
    val onConfigureDnsClick: () -> Unit,
    val onOpenAccessibilitySettings: () -> Unit,
    val onNavigateToProxy: () -> Unit,
)

@Immutable
data class HomeAboutActions(
    val onTelegramClick: () -> Unit,
    val onBugReportClick: () -> Unit,
    val onWhatsNewClick: () -> Unit,
    val onAppUpdateClick: () -> Unit,
    val onWebsiteClick: () -> Unit,
    val onGithubClick: () -> Unit,
    val onFaqClick: () -> Unit,
    val onDocsClick: () -> Unit,
    val onPrivacyPolicyClick: () -> Unit,
    val onTermsOfServiceClick: () -> Unit,
    val onLicenseClick: () -> Unit,
    val onTwitterClick: () -> Unit,
    val onEmailClick: () -> Unit,
    val onRedditClick: () -> Unit,
    val onElementClick: () -> Unit,
    val onMastodonClick: () -> Unit,
    val onGeneralSettingsClick: () -> Unit,
    val onAppInfoClick: () -> Unit,
    val onVpnProfileClick: () -> Unit,
    val onNotificationClick: () -> Unit,
    val onStatsClick: () -> Unit,
    val onDbStatsClick: () -> Unit,
    val onFlightRecordClick: () -> Unit,
    val onEventLogsClick: () -> Unit,
    val onFossClick: () -> Unit,
    val onFlossFundsClick: () -> Unit,
)

@Immutable
data class HomeDnsActions(
    val onDnsCustomDnsClick: () -> Unit,
    val onDnsRethinkPlusDnsClick: () -> Unit,
    val onDnsLocalBlocklistConfigureClick: () -> Unit,
    val onConfigureOtherDns: (Int) -> Unit,
)

@Immutable
data class HomeWgActions(
    val onWgCreateClick: () -> Unit,
    val onWgImportClick: () -> Unit,
    val onWgQrScanClick: () -> Unit,
)
