/*
 * Copyright 2020 RethinkDNS and its authors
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
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.bernaferrari.bravedns.ui


import android.os.Build
import Logger
import Logger.LOG_TAG_UI
import Logger.LOG_TAG_VPN
import android.Manifest
import android.app.UiModeManager
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import android.net.VpnService
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bernaferrari.bravedns.NonStoreAppUpdater
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.AppDatabase
import com.bernaferrari.bravedns.database.EventDao
import com.bernaferrari.bravedns.database.RefreshDatabase
import com.bernaferrari.bravedns.service.AppUpdater
import com.bernaferrari.bravedns.service.EventLogger
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.VpnController
import com.bernaferrari.bravedns.service.WireguardManager

import com.bernaferrari.bravedns.ui.compose.dns.ConfigureRethinkScreenType
import com.bernaferrari.bravedns.ui.compose.navigation.HomeAboutActions
import com.bernaferrari.bravedns.ui.compose.navigation.HomeScreenDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeCoreDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeDiagnosticsDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeAppsDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeDnsDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeProxyDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeRpnDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeSettingsDependencies
import com.bernaferrari.bravedns.ui.compose.navigation.HomeConfigureActions
import com.bernaferrari.bravedns.ui.compose.navigation.HomeDnsActions
import com.bernaferrari.bravedns.ui.compose.navigation.HomeWgActions
import com.bernaferrari.bravedns.ui.compose.navigation.RethinkRoute
import com.bernaferrari.bravedns.ui.compose.navigation.configureRethinkBasicRoute
import com.bernaferrari.bravedns.ui.compose.navigation.wireGuardEditorRoute
import com.bernaferrari.bravedns.ui.compose.wireguard.WgType
import com.bernaferrari.bravedns.ui.compose.navigation.HomeScreenRoot
import com.bernaferrari.bravedns.ui.compose.theme.RethinkTheme
import com.bernaferrari.bravedns.ui.compose.theme.RethinkColorPreset
import com.bernaferrari.bravedns.ui.compose.settings.AppLockScreen
import com.bernaferrari.bravedns.ui.compose.settings.checkBiometricRequired
import com.bernaferrari.bravedns.ui.compose.settings.AppLockResult
import com.bernaferrari.bravedns.ui.compose.home.HomeEnvironment
import com.bernaferrari.bravedns.ui.compose.home.HomeHealthIssue
import com.bernaferrari.bravedns.ui.compose.home.HomePauseDuration
import com.bernaferrari.bravedns.ui.compose.home.HomeProtectionActions
import com.bernaferrari.bravedns.ui.compose.home.VpnControllerPauseControls
import com.bernaferrari.bravedns.ui.compose.home.adjustPause
import com.bernaferrari.bravedns.ui.compose.home.pauseProtection
import com.bernaferrari.bravedns.util.UIUtils
import com.bernaferrari.bravedns.util.UIUtils.openNetworkSettings
import com.bernaferrari.bravedns.util.UIUtils.openUrl
import com.bernaferrari.bravedns.util.UIUtils.openVpnProfile
import com.bernaferrari.bravedns.util.UIUtils.sendEmailIntent
import com.bernaferrari.bravedns.util.Themes
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.getPackageMetadata
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import com.bernaferrari.bravedns.util.disableFrostTemporarily
import com.bernaferrari.bravedns.util.handleFrostEffectIfNeeded

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.util.concurrent.TimeUnit

class HomeScreenActivity : FragmentActivity() {
    private val persistentState by inject<PersistentState>()
    private val appUpdateManager by inject<AppUpdater>()
    private val nonStoreAppUpdater by inject<NonStoreAppUpdater>()
    private val rdb by inject<RefreshDatabase>()
    private val appConfig by inject<AppConfig>()
    private val appDatabase by inject<AppDatabase>()
    private val eventDao by inject<EventDao>()
    private val eventLogger by inject<EventLogger>()

    private val homeViewModel by viewModel<com.bernaferrari.bravedns.ui.compose.home.HomeScreenViewModel>()
    private val aboutViewModel by viewModel<com.bernaferrari.bravedns.ui.compose.about.AboutViewModel>()
    private val consoleLogRepository by inject<com.bernaferrari.bravedns.database.ConsoleLogRepository>()
    private val consoleLogDao by inject<com.bernaferrari.bravedns.database.ConsoleLogDAO>()
    private val appDownloadManager by inject<com.bernaferrari.bravedns.download.AppDownloadManager>()
    private val connectionTrackerRepository by inject<com.bernaferrari.bravedns.database.ConnectionTrackerRepository>()
    private val dnsLogRepository by inject<com.bernaferrari.bravedns.database.DnsLogRepository>()

    private var appInBackground = false

    /**
     * The user pressed Start (or Turn on protection) and another app's always-on VPN stopped it.
     * Returning from Android's VPN settings with the conflict gone continues the start; nothing
     * else ever starts protection on resume. In memory only, so it never outlives this session.
     */
    private var startPendingAlwaysOnConflict = false
    private val pendingDialog = MutableStateFlow<HomeDialog?>(null)
    private val pendingBugReportSheet = MutableStateFlow(false)
    private var snackbarHostState: SnackbarHostState? = null
    private var homeNavRequest by mutableStateOf<RethinkRoute?>(null)

    private val intentRouter = HomeIntentRouter()
    private val billingController = HomeBillingController()
    private val backupController = HomeBackupController(
        activity = this,
        onRestorePrompt = { showRestoreDialog(it) },
        onRestartRefresh = {
            io {
                com.bernaferrari.bravedns.backup.RestoreRestart.refreshBlocklists(this, persistentState)
                rdb.refresh(RefreshDatabase.ACTION_REFRESH_RESTORE)
            }
        },
    )

    private val updateCoordinator by lazy {
        HomeUpdateCoordinator(
            activity = this,
            persistentState = persistentState,
            appUpdateManager = appUpdateManager,
            nonStoreAppUpdater = nonStoreAppUpdater,
            showDownloadDialog = { source, title, message -> showDownloadDialog(source, title, message) },
            onUpdateDownloaded = { showUpdateCompleteSnackbar() },
        )
    }

    private lateinit var startForResult: androidx.activity.result.ActivityResultLauncher<Intent>
    private lateinit var notificationPermissionResult: androidx.activity.result.ActivityResultLauncher<String>

    private fun Context.isDarkThemeOn(): Boolean {
        return resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                UI_MODE_NIGHT_YES
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { homeViewModel.pollDnsHealth() }
        }
        com.bernaferrari.bravedns.util.SensitiveWindowProtection.apply(window)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = 0x00000000,
                darkScrim = 0x00000000
            ),
            navigationBarStyle = SystemBarStyle.auto(
                lightScrim = 0x00000000,
                darkScrim = 0x00000000
            )
        )
        applyTransparentSystemBarChrome(window)


        val resolvedThemePreference =
            Themes.resolveThemePreference(isDarkThemeOn(), persistentState.theme)

        val homeStartDestination =
            if (persistentState.firstTimeLaunch && !isAppRunningOnTv()) {
                RethinkRoute.Welcome
            } else {
                RethinkRoute.Home
            }

        handleFrostEffectIfNeeded(resolvedThemePreference)

        registerForActivityResult()
        backupController.observeRestoreWorker()
        // Private DNS reads the active network, which changes as protection starts and stops.
        VpnController.connectionStatus.onEach { refreshHomeEnvironment() }.launchIn(lifecycleScope)

        handleIncomingIntents(intent)

        updateCoordinator.initUpdateCheck()



        // Re-asserting the mode builds the whole AppConfig graph and writes a preference; keep
        // that off the main thread so the first frame is not waiting on it.
        lifecycleScope.launch(Dispatchers.Default) {
            appConfig.changeBraveMode(appConfig.getBraveMode().mode)
        }

        setContent {
            var composeThemePreference by remember { mutableIntStateOf(persistentState.theme) }
            var composeThemeColorPreset by remember { mutableIntStateOf(persistentState.themeColorPreset) }

            val colorPreset = RethinkColorPreset.fromId(composeThemeColorPreset)
            RethinkTheme(
                themePreference = composeThemePreference,
                colorPreset = colorPreset
            ) {
                val hostState = remember { SnackbarHostState() }
                DisposableEffect(hostState) {
                    snackbarHostState = hostState
                    onDispose {
                        if (snackbarHostState == hostState) {
                            snackbarHostState = null
                        }
                    }
                }
                val homeState by homeViewModel.uiState.collectAsStateWithLifecycle()
                val aboutState by aboutViewModel.uiState.collectAsStateWithLifecycle()
                // Built once: everything in it lives as long as the Activity.
                val homeDependencies = remember {
                    homeScreenDependencies(
                        onThemeModeChanged = { composeThemePreference = it },
                        onThemeColorChanged = { composeThemeColorPreset = it },
                    )
                }

                var isUnlocked by rememberAppUnlockState {
                    checkBiometricRequired(this@HomeScreenActivity, persistentState)
                }
                val homeStateHolder = rememberSaveableStateHolder()
                var homeDialogState by rememberSaveable(stateSaver = HomeDialog.Saver) {
                    mutableStateOf(pendingDialog.value ?: HomeDialog.Hidden)
                }
                var showBugReportSheet by rememberSaveable { mutableStateOf(false) }
                val incomingDialog by pendingDialog.collectAsStateWithLifecycle()
                val incomingBugReport by pendingBugReportSheet.collectAsStateWithLifecycle()
                LaunchedEffect(incomingDialog) {
                    val dialog = incomingDialog ?: return@LaunchedEffect
                    homeDialogState = dialog
                    pendingDialog.value = null
                }
                LaunchedEffect(incomingBugReport) {
                    if (!incomingBugReport) return@LaunchedEffect
                    showBugReportSheet = true
                    pendingBugReportSheet.value = false
                }

                if (!isUnlocked) {
                    AppLockScreen(
                        persistentState = persistentState,
                        onAuthResult = { result ->
                            when (result) {
                                AppLockResult.Success, AppLockResult.NotRequired -> {
                                    isUnlocked = true
                                }

                                AppLockResult.Failure -> {
                                    finish()
                                }

                                AppLockResult.Pending -> {
                                    // Waiting for user interaction
                                }
                            }
                        }
                    )
                } else {
                    homeStateHolder.SaveableStateProvider("unlocked-home") {
                    // Keep HomeScreenRoot composed while paused so rememberNavBackStack survives.
                    PauseOverlayHost {
                        HomeScreenRoot(
                            homeUiState = homeState,
                            aboutUiState = aboutState,
                            dependencies = homeDependencies,
                            startDestination = homeStartDestination,
                            homeNavRequest = homeNavRequest,
                            onHomeNavConsumed = { homeNavRequest = null },
                            snackbarHostState = hostState,
                        )
                    }
                    }
                }

                if (isUnlocked) {
                if (showBugReportSheet) {
                    BugReportFilesSheet(activity = this, onDismiss = { showBugReportSheet = false })
                }
                HomeDialogHost(
                    dialog = homeDialogState,
                    onDismiss = { homeDialogState = HomeDialog.Hidden },
                    actions = HomeDialogHostActions(
                        onRestoreConfirm = { uriString ->
                            val uri = uriString.toUri()
                            backupController.startRestore(uri)
                        },
                        onDownloadConfirm = { download, isUpdateAvailable ->
                            if (isUpdateAvailable) {
                                if (download.source == AppUpdater.InstallSource.STORE) {
                                    appUpdateManager.completeUpdate()
                                } else {
                                    updateCoordinator.initiateDownload()
                                }
                            }
                        },
                        onDownloadLater = {
                            persistentState.lastAppUpdateCheck = System.currentTimeMillis()
                        },
                        onAlwaysOnStop = { stopVpnService() },
                        onOpenVpnProfile = { openVpnProfile(this@HomeScreenActivity) },
                        onAlwaysOnConflictDismissed = { startPendingAlwaysOnConflict = false },
                        onPrivateDnsSettings = {
                            openNetworkSettings(
                                this@HomeScreenActivity,
                                Settings.ACTION_WIRELESS_SETTINGS
                            )
                        },
                        onCopyStats = { dump ->
                            copyToClipboard("stats_dump", dump)
                            showToastUiCentered(
                                this@HomeScreenActivity,
                                getString(R.string.copied_clipboard),
                                Toast.LENGTH_SHORT
                            )
                        },
                        onNoLogEmail = { sendEmailIntent(this@HomeScreenActivity) },
                        onContactEmail = { sendEmailIntent(this@HomeScreenActivity) },
                        onAccessibilityAppInfo = {
                            UIUtils.openAndroidAppInfo(this@HomeScreenActivity, packageName)
                        },
                    )
                )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntents(intent)
        Logger.v(LOG_TAG_UI, "home screen activity received new intent")
    }

    override fun onResume() {
        super.onResume()
        refreshHomeEnvironment()
        continueStartAfterAlwaysOnConflict()
        // if app is coming from background, don't reset the activity stack
        if (appInBackground) {
            appInBackground = false
            Logger.d(LOG_TAG_UI, "app restored from background, maintaining activity stack")
        }
    }

    // check if app running on TV
    private fun isAppRunningOnTv(): Boolean {
        return try {
            val uiModeManager: UiModeManager = getSystemService(UI_MODE_SERVICE) as UiModeManager
            uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        } catch (_: Exception) {
            false
        }
    }

    private fun isInForeground(): Boolean {
        return !this.isFinishing && !this.isDestroyed
    }

    private fun handleIncomingIntents(intent: Intent?) {
        backupController.handleIncomingIntent()
        applyIntentResult(intentRouter.parse(intent), intent)
    }

    private fun applyIntentResult(result: HomeIntentResult?, intent: Intent?) {
        when (result) {
            is HomeIntentResult.Navigate -> homeNavRequest = result.route
            HomeIntentResult.AccessibilityCrash -> showDialog(HomeDialog.AccessibilityCrash)
            HomeIntentResult.RpnAccountAlert -> {
                if (intent != null) {
                    billingController.applyNotification(intent)
                }
                homeNavRequest = RethinkRoute.RpnAccount
            }
            HomeIntentResult.Ignored, null -> Unit
        }
    }

    private fun showDialog(dialog: HomeDialog) {
        pendingDialog.value = dialog
    }

    private fun showRestoreDialog(uri: Uri) {
        if (!isInForeground()) return
        showDialog(HomeDialog.Restore(uri.toString()))
    }


    private fun showUpdateCompleteSnackbar() {
        lifecycleScope.launch {
            val result =
                snackbarHostState?.showSnackbar(
                    message = getString(R.string.update_complete_snack_message),
                    actionLabel = getString(R.string.update_complete_action_snack),
                    duration = SnackbarDuration.Indefinite
                )
            if (result == SnackbarResult.ActionPerformed) {
                appUpdateManager.completeUpdate()
            }
        }
    }

    private fun showDownloadDialog(
        source: AppUpdater.InstallSource,
        title: String,
        message: String
    ) {
        if (!isInForeground()) return
        showDialog(HomeDialog.Download(source, title, message))
    }

    override fun onStop() {
        super.onStop()
        updateCoordinator.unregister()
        // mark that app is going to background
        appInBackground = true
        Logger.v(LOG_TAG_UI, "home screen activity is stopped, app going to background")
    }


    /** What the nav host needs from this Activity, grouped the way its routes use it. */
    private fun homeScreenDependencies(
        onThemeModeChanged: (Int) -> Unit,
        onThemeColorChanged: (Int) -> Unit,
    ) = HomeScreenDependencies(
        core = HomeCoreDependencies(
            persistentState = persistentState,
            appConfig = appConfig,
            eventLogger = eventLogger,
            connectionTrackerRepository = connectionTrackerRepository,
            dnsLogRepository = dnsLogRepository,
        ),
        protection = homeProtectionActions,
        diagnostics = HomeDiagnosticsDependencies(
            eventDao = eventDao,
            consoleLogRepository = consoleLogRepository,
            appDatabase = appDatabase,
            onShareConsoleLogs = { shareConsoleLogs() },
            onConsoleLogsDeleteComplete = {
                showToastUiCentered(this, getString(R.string.config_add_success_toast), Toast.LENGTH_SHORT)
            },
        ),
        apps = HomeAppsDependencies(
            refreshDatabase = rdb,
        ),
        dns = homeDnsDependencies(),
        proxy = HomeProxyDependencies(
            wgActions = HomeWgActions(
                onWgCreateClick = {
                    homeNavRequest = wireGuardEditorRoute(WireguardManager.INVALID_CONF_ID, WgType.DEFAULT)
                },
                onWgImportClick = { backupController.launchFileImport() },
                onWgQrScanClick = { backupController.launchQrScanner() },
            ),
        ),
        rpn = HomeRpnDependencies(
            canCheckout = !Utilities.isFdroidFlavour(),
        ),
        settings = HomeSettingsDependencies(
            isDebug = DEBUG,
            configureActions = HomeConfigureActions(
                onConfigureDnsClick = { navigateToDnsDetailIfAllowed() },
                onOpenAccessibilitySettings = {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onNavigateToProxy = { homeNavRequest = RethinkRoute.ProxySettings() },
            ),
            aboutActions = homeAboutActions(),
            onOpenVpnProfile = { UIUtils.openVpnProfile(this) },
            onThemeModeChanged = onThemeModeChanged,
            onThemeColorChanged = onThemeColorChanged,
        ),
    )

    private fun homeDnsDependencies() = HomeDnsDependencies(
        appDownloadManager = appDownloadManager,
        actions = HomeDnsActions(
            onDnsCustomDnsClick = { startCustomDnsActivity() },
            onDnsRethinkPlusDnsClick = { startRethinkPlusDnsActivity() },
            onDnsLocalBlocklistConfigureClick = { startLocalBlocklistConfigureActivity() },
            onConfigureOtherDns = { index -> homeNavRequest = RethinkRoute.ConfigureOtherDns(index) },
        ),
    )

    private fun homeAboutActions() = HomeAboutActions(
        onTelegramClick = { openUrl(this, getString(R.string.about_telegram_link)) },
        onBugReportClick = { aboutViewModel.triggerBugReport() },
        onWhatsNewClick = { showNewFeaturesDialog() },
        onAppUpdateClick = { updateCoordinator.checkForUpdate(AppUpdater.UserPresent.INTERACTIVE) },
        onWebsiteClick = { openUrl(this, getString(R.string.about_website_link)) },
        onGithubClick = { openUrl(this, getString(R.string.about_github_link)) },
        onFaqClick = { openUrl(this, getString(R.string.about_faq_link)) },
        onDocsClick = { openUrl(this, getString(R.string.about_docs_link)) },
        onPrivacyPolicyClick = { openUrl(this, getString(R.string.about_privacy_policy_link)) },
        onTermsOfServiceClick = { openUrl(this, getString(R.string.about_terms_link)) },
        onLicenseClick = { openUrl(this, getString(R.string.about_license_link)) },
        onTwitterClick = { openUrl(this, getString(R.string.about_twitter_handle)) },
        onEmailClick = { disableFrostTemporarily(); sendEmailIntent(this) },
        onRedditClick = { openUrl(this, getString(R.string.about_reddit_handle)) },
        onElementClick = { openUrl(this, getString(R.string.about_matrix_handle)) },
        onMastodonClick = { openUrl(this, getString(R.string.about_mastodom_handle)) },
        onGeneralSettingsClick = { homeNavRequest = RethinkRoute.MiscSettings() },
        onAppInfoClick = { UIUtils.openAndroidAppInfo(this, packageName) },
        onVpnProfileClick = { openVpnProfile(this) },
        onNotificationClick = { openNotificationSettings() },
        onStatsClick = { openStatsDialog() },
        onDbStatsClick = { openDatabaseDumpDialog() },
        onFlightRecordClick = { initiateFlightRecord() },
        onEventLogsClick = { openEventLogs() },
        onFossClick = { openUrl(this, getString(R.string.about_foss_link)) },
        onFlossFundsClick = { openUrl(this, getString(R.string.about_floss_fund_link)) },
    )

    private val homeProtectionActions by lazy {
        HomeProtectionActions(
            onStartStop = { handleMainScreenBtnClickEvent() },
            onTurnOnFromWelcome = { turnOnFromWelcome() },
            onPause = { duration -> pauseFromHome(duration) },
            onResume = { VpnController.resumeApp() },
            onHealthAction = { issue -> fixHealthIssue(issue) },
            onDismissProtectedCard = { homeViewModel.dismissProtectedCard() },
            onAllowNotifications = { requestNotificationPermission() },
            onDeclineNotifications = {
                persistentState.shouldRequestNotificationPermission = false
                refreshHomeEnvironment()
            },
            onAdjustPause = { adjustment -> adjustPause(adjustment, VpnControllerPauseControls) },
        )
    }

    private fun handleMainScreenBtnClickEvent() {
        Utilities.delay(TimeUnit.MILLISECONDS.toMillis(500L), lifecycleScope) { }
        handleVpnActivation()
    }

    /** Welcome's "Turn on protection": the same start as Home's, never a stop. */
    private fun turnOnFromWelcome() {
        homeViewModel.armProtectedCard()
        if (VpnController.hasTunnel() || VpnController.sessionActive.value) return
        handleVpnActivation()
    }

    /** The hero's Pause menu: the notification's pause, for 15 minutes, an hour or until resumed. */
    private fun pauseFromHome(duration: HomePauseDuration) {
        if (!pauseProtection(duration, VpnControllerPauseControls)) {
            showToastUiCentered(this, getString(R.string.hsf_pause_vpn_failure), Toast.LENGTH_SHORT)
        }
    }

    private fun fixHealthIssue(issue: HomeHealthIssue) {
        when (issue) {
            HomeHealthIssue.OtherAlwaysOnVpn -> openVpnProfile(this)
            HomeHealthIssue.PrivateDnsOverride ->
                openNetworkSettings(this, Settings.ACTION_WIRELESS_SETTINGS)
            HomeHealthIssue.DnsFailing -> homeNavRequest = RethinkRoute.DnsDetail()
        }
    }

    /**
     * Facts Home shows as banners and cards: another always-on VPN, Private DNS, and whether the
     * notification ask applies. The store-capture build pins a protected state with no tunnel;
     * it reports none of these, so its Home reads as it always has.
     */
    private fun refreshHomeEnvironment() {
        if (VpnController.pinnedState != null) {
            homeViewModel.updateEnvironment(HomeEnvironment())
            return
        }
        lifecycleScope.launch {
            val environment = withContext(Dispatchers.IO) {
                HomeEnvironment(
                    otherAlwaysOnVpn = Utilities.isOtherVpnHasAlwaysOn(this@HomeScreenActivity),
                    privateDnsActive = Utilities.isPrivateDnsActive(this@HomeScreenActivity),
                    canAskForNotifications = canAskForNotifications(),
                )
            }
            homeViewModel.updateEnvironment(environment)
        }
    }

    private fun continueStartAfterAlwaysOnConflict() {
        if (!startPendingAlwaysOnConflict) return
        if (Utilities.isOtherVpnHasAlwaysOn(this)) return
        startPendingAlwaysOnConflict = false
        if (VpnController.hasTunnel() || VpnController.sessionActive.value) return
        prepareAndStartVpn()
    }

    private fun handleVpnActivation() {
        if (handleAlwaysOnVpn()) return

        if (VpnController.hasTunnel() || VpnController.sessionActive.value) {
            stopVpnService()
        } else {
            prepareAndStartVpn()
        }
    }

    private fun handleAlwaysOnVpn(): Boolean {
        if (Utilities.isOtherVpnHasAlwaysOn(this)) {
            // Only a blocked start resumes on return from settings; a stop never does.
            startPendingAlwaysOnConflict =
                !(VpnController.hasTunnel() || VpnController.sessionActive.value)
            showAlwaysOnDisableDialog()
            return true
        }

        if (VpnController.isAlwaysOn(this) && VpnController.hasTunnel()) {
            showAlwaysOnStopDialog()
            return true
        }

        return false
    }

    private fun showAlwaysOnStopDialog() {
        val message =
            if (VpnController.isVpnLockdown()) {
                UIUtils.htmlToSpannedText(getString(R.string.always_on_dialog_lockdown_stop_message))
                    .toString()
            } else {
                getString(R.string.always_on_dialog_stop_message)
            }
        showDialog(HomeDialog.AlwaysOnStop(message))
    }

    private fun showAlwaysOnDisableDialog() {
        showDialog(HomeDialog.AlwaysOnDisable)
    }

    private fun navigateToDnsDetailIfAllowed() {
        if (Utilities.isPrivateDnsActive(this)) {
            showPrivateDnsDialog()
            return
        }
        homeNavRequest = RethinkRoute.DnsDetail()
    }

    private fun startCustomDnsActivity() {
        homeNavRequest = RethinkRoute.DnsList
    }

    private fun startRethinkPlusDnsActivity() {
        homeNavRequest = configureRethinkBasicRoute(ConfigureRethinkScreenType.DB_LIST)
    }

    private fun startLocalBlocklistConfigureActivity() {
        homeNavRequest = configureRethinkBasicRoute(ConfigureRethinkScreenType.LOCAL)
    }

    private fun showPrivateDnsDialog() {
        showDialog(HomeDialog.PrivateDns)
    }

    private fun shareConsoleLogs() {
        lifecycleScope.launch {
            val logs = withContext(Dispatchers.IO) {
                consoleLogDao.getLogsCursor(
                    androidx.room3.RoomRawQuery("SELECT * FROM ConsoleLog order by id"),
                )
            }
            if (logs.isEmpty()) {
                showToastUiCentered(
                    this@HomeScreenActivity,
                    getString(R.string.about_bug_no_log_dialog_title),
                    Toast.LENGTH_SHORT,
                )
                return@launch
            }
            val text = buildString {
                for (log in logs) {
                    append(log.timestamp)
                    append('\t')
                    append(log.message)
                    append('\n')
                }
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.console_log_title))
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(
                Intent.createChooser(intent, getString(R.string.about_bug_report_desc)),
            )
        }
    }

    private fun prepareAndStartVpn() {
        if (prepareVpnService()) {
            startVpnService()
        }
    }

    private fun stopVpnService() {
        VpnController.stop("home", this)
    }

    /**
     * Starts the tunnel. The notification permission is no longer asked here, on top of VPN
     * consent: Home asks later with a card once protection is on ([canAskForNotifications]).
     */
    private fun startVpnService() {
        VpnController.start(this, true)
    }

    /** Android 13+, not granted, and the user hasn't declined (the card or the system prompt). */
    private fun canAskForNotifications(): Boolean {
        if (!Utilities.isAtleastT()) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return persistentState.shouldRequestNotificationPermission
    }

    private fun requestNotificationPermission() {
        // The explicit SDK check (canAskForNotifications() also has one) lets lint see the guard.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canAskForNotifications()) {
            refreshHomeEnvironment()
            return
        }
        notificationPermissionResult.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Throws(ActivityNotFoundException::class)
    private fun prepareVpnService(): Boolean {
        val prepareVpnIntent: Intent? =
            try {
                Logger.i(LOG_TAG_VPN, "Preparing VPN service")
                VpnService.prepare(this)
            } catch (e: NullPointerException) {
                Logger.e(LOG_TAG_VPN, "Device does not support system-wide VPN mode.", e)
                return false
            }
        if (prepareVpnIntent != null) {
            Logger.i(LOG_TAG_VPN, "VPN service needs consent, asking the system")
            requestVpnConsent(prepareVpnIntent)
            return false
        }
        Logger.i(LOG_TAG_VPN, "VPN service is prepared, starting VPN service")
        return true
    }

    /**
     * Android's own VPN consent, with no in-app dialog before it (the Welcome screen carries the
     * reassurance). The result arrives in [startForResult], which starts the tunnel on OK.
     */
    private fun requestVpnConsent(prepareVpnIntent: Intent) {
        try {
            startForResult.launch(prepareVpnIntent)
        } catch (e: ActivityNotFoundException) {
            Logger.e(LOG_TAG_VPN, "Activity not found to start VPN service", e)
            showToastUiCentered(
                this,
                getString(R.string.hsf_vpn_prepare_failure),
                Toast.LENGTH_LONG
            )
        }
    }

    private fun registerForActivityResult() {
        startForResult =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                when (result.resultCode) {
                    Activity.RESULT_OK -> {
                        startVpnService()
                    }

                    Activity.RESULT_CANCELED -> {
                        // No protection, so no "You're protected" card waiting for a later start.
                        homeViewModel.dismissProtectedCard()
                        showToastUiCentered(
                            this,
                            getString(R.string.hsf_vpn_prepare_failure),
                            Toast.LENGTH_LONG
                        )
                    }

                    else -> {
                        stopVpnService()
                    }
                }
            }

        notificationPermissionResult =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {
                persistentState.shouldRequestNotificationPermission = it
                refreshHomeEnvironment()
                if (it) {
                    Logger.i(LOG_TAG_UI, "User accepted notification permission")
                } else {
                    Logger.w(LOG_TAG_UI, "User rejected notification permission")
                    lifecycleScope.launch {
                        snackbarHostState?.showSnackbar(
                            message = getString(R.string.hsf_notification_permission_failure),
                            duration = SnackbarDuration.Long
                        )
                    }
                }
            }
    }

    private fun initiateFlightRecord() {
        io { VpnController.performFlightRecording() }
        Toast.makeText(this, R.string.flight_recording_started, Toast.LENGTH_SHORT).show()
    }

    private fun openEventLogs() {
        homeNavRequest = RethinkRoute.Events
    }

    private fun getVersionName(): String {
        return Utilities.getPackageMetadata(packageManager, packageName)?.versionName ?: ""
    }

    private fun openStatsDialog() {
        io {
            val stat = VpnController.getNetStat()
            val formatedStat = UIUtils.formatNetStat(stat)
            val vpnStats = VpnController.vpnStats()
            val stats = formatedStat + vpnStats
            uiCtx {
                val displayText = if (formatedStat == null) "No Stats" else stats
                showDialog(HomeDialog.Stats(displayText, stats))
            }
        }
    }

    private fun copyToClipboard(label: String, text: String): ClipboardManager? {
        val clipboard = ContextCompat.getSystemService(this, ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        return clipboard
    }

    private fun openDatabaseDumpDialog() {
        homeNavRequest = RethinkRoute.Database
    }

    private fun openNotificationSettings() {
        val packageName = packageName
        try {
            val intent = Intent()
            if (Utilities.isAtleastO()) {
                intent.action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            } else {
                intent.action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                intent.addCategory(Intent.CATEGORY_DEFAULT)
                intent.data = android.net.Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            showToastUiCentered(
                this,
                getString(R.string.notification_screen_error),
                Toast.LENGTH_SHORT
            )
            Logger.w(LOG_TAG_UI, "activity not found ${e.message}", e)
        }
    }

    private fun showNewFeaturesDialog() {
        val v = getVersionName().take(7)
        val title = getString(R.string.about_whats_new, v)
        showDialog(HomeDialog.NewFeatures(title))
    }

    companion object {
        const val EXTRA_NAV_TARGET = "extra_nav_target"
        const val NAV_TARGET_DOMAIN_CONNECTIONS = "nav_target_domain_connections"
        const val NAV_TARGET_APP_INFO = "nav_target_app_info"
        const val NAV_TARGET_NETWORK_LOGS = "nav_target_network_logs"
        const val NAV_TARGET_WG_MAIN = "nav_target_wg_main"
        const val EXTRA_DC_TYPE = "extra_dc_type"
        const val EXTRA_DC_FLAG = "extra_dc_flag"
        const val EXTRA_DC_DOMAIN = "extra_dc_domain"
        const val EXTRA_DC_ASN = "extra_dc_asn"
        const val EXTRA_DC_IP = "extra_dc_ip"
        const val EXTRA_DC_IS_BLOCKED = "extra_dc_is_blocked"
        const val EXTRA_DC_TIME_CATEGORY = "extra_dc_time_category"
        const val EXTRA_APP_INFO_UID = "extra_app_info_uid"
    }

    private fun io(f: suspend () -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) { f() }
    }

    private suspend fun uiCtx(f: suspend () -> Unit) {
        withContext(Dispatchers.Main) { f() }
    }
}

// No-receiver host so HomeScreenRoot callbacks keep Activity `this`, not BoxScope.
@Composable
private fun PauseOverlayHost(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) { content() }
}
