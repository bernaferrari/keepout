/*
 * Copyright 2025 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.rpnproxy

import Logger
import Logger.LOG_TAG_PROXY
import android.content.Context
import android.text.format.DateUtils
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.database.CountryConfig
import com.bernaferrari.bravedns.database.CountryConfigRepository
import com.bernaferrari.bravedns.database.RpnProxyRepository
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusRepository
import com.bernaferrari.bravedns.iab.BillingBackendClient
import com.bernaferrari.bravedns.iab.PurchaseDetail
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.ProxyManager
import com.bernaferrari.bravedns.service.VpnController
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Constants.Companion.RPN_PROXY_FOLDER_NAME
import com.bernaferrari.bravedns.util.UIUtils
import com.bernaferrari.bravedns.util.Utilities
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.IPMetadata
import com.celzero.firestack.backend.RouterStats
import com.celzero.firestack.backend.RpnEntitlement
import com.celzero.firestack.backend.RpnServers
import com.celzero.firestack.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.ConcurrentHashMap

object RpnProxyManager : KoinComponent {
    private val applicationContext: Context by inject()

    private const val TAG = "RpnMgr"

    private val db: RpnProxyRepository by inject()
    private val countryConfigRepo: CountryConfigRepository by inject()
    private val persistentState by inject<PersistentState>()
    private val billingBackendClient by inject<BillingBackendClient>()
    private val subscriptionStatusRepository: SubscriptionStatusRepository by inject()

    private const val WIN_ID = 4
    private const val WIN_NAME = "WIN"
    private const val WIN_ENTITLEMENT_FILE_NAME = "win_response.json"
    private const val WIN_STATE_FILE_NAME = "win_state.json"
    const val MAX_WIN_SERVERS = 5
    const val AUTO_SERVER_ID   = "AUTO"
    const val AUTO_COUNTRY_CODE = "AUTO"

    private val winRegistrationMutex = Mutex()
    private val registrationMaterialProvider by lazy {
        WinRegistrationMaterialProvider(object : WinEntitlementSource {
            override suspend fun purchase(): PurchaseDetail? = getEffectivePurchaseDetail()
                ?: subscriptionStatusRepository.getCurrentSubscription()?.let {
                    subscriptionStateMachine.createPurchaseDetailFromSubscription(it)
                }
            override suspend fun deviceId(account: String) = billingBackendClient.getDeviceId(account)
            override suspend fun localEntitlement() = getWinEntitlement()
            override suspend fun query(purchase: PurchaseDetail, deviceId: String) =
                billingBackendClient.queryEntitlement(purchase.accountId, deviceId, purchase, purchase.purchaseToken)
            override suspend fun persist(payload: String) = storeWinEntitlement(payload)
        }, ::extractWsObject)
    }
    private val registrationCoordinator by lazy {
        WinRegistrationCoordinator(object : WinRegistrationBackend {
            override suspend fun isRegistered() = VpnController.isWinRegistered()
            override suspend fun isStale(): Boolean {
                val entitlement = VpnController.getActiveEntitlement()
                return WinEntitlementFreshness.requiresRefresh(entitlement?.expiry(), entitlement?.status())
            }
            override suspend fun material(forceServer: Boolean) = registrationMaterialProvider.resolve(forceServer)
            override suspend fun savedState() = getWinExistingData()
            override suspend fun unregister() = VpnController.unregisterWin()
            override suspend fun register(material: WinRegistrationMaterial, state: ByteArray?) =
                VpnController.registerAndFetchWinConfig(material.entitlement, state, material.deviceId)
            override suspend fun persistState(state: ByteArray) = updateWinConfigState(state)
            override suspend fun expired(purchaseToken: String) = subscriptionStateMachine.subscriptionExpired(purchaseToken)
        }, winRegistrationMutex)
    }

    private val ssidController by lazy { RpnSsidController() }
    private val hopSelector by lazy {
        RpnHopSelector(
            rpnWinPrefix = Backend.RpnWin,
            autoServerId = AUTO_SERVER_ID,
            matchesSsid = ssidController::matchesSsidList,
        )
    }
    private val entitlementStore by lazy {
        RpnWinEntitlementStore(
            context = applicationContext,
            db = db,
            winId = WIN_ID,
            winName = WIN_NAME,
            stateFileName = WIN_STATE_FILE_NAME,
            entitlementFileName = WIN_ENTITLEMENT_FILE_NAME,
            folderName = RPN_PROXY_FOLDER_NAME,
            extractWs = ::extractWsObject,
        )
    }
    private val winServerController by lazy {
        RpnWinServerController(
            countryConfigRepo = countryConfigRepo,
            autoServerId = AUTO_SERVER_ID,
            autoCountryCode = AUTO_COUNTRY_CODE,
            addWinServer = { VpnController.addNewWinServer(it) },
            removeWinServer = { VpnController.removeWinServer(it) },
            handleRpnHop = { key, changed -> VpnController.handleRpnHop(key, changed) },
            refreshProxies = { VpnController.refreshOrPauseOrResumeOrReAddProxies() },
            notifyConnectionMonitor = { VpnController.notifyConnectionMonitor(enforcePolicyChange = it) },
            notifyServerAdded = ::notifyServerAddedToTun,
            clearServerMeta = ::clearServerMeta,
            removeProxyMapping = { ProxyManager.removeProxyId(it) },
            fetchLocations = { fetchAndConstructWinLocations() },
            retryLocationFetch = { retryLocationFetch() },
        )
    }

    /**
     * Emits a list of [CountryConfig] objects that were selected by the user but are
     * no longer present in the server list returned by the tunnel after an update.
     */
    private val _serverRemovedEvent = MutableSharedFlow<List<CountryConfig>>(
        replay = 0,
        extraBufferCapacity = 1
    )
    val serverRemovedEvent: SharedFlow<List<CountryConfig>> = _serverRemovedEvent.asSharedFlow()

    data class ServerKeyMeta(
        val selectedAt: Long
    )

    // Tracks per-server-key metadata (selection time, last tunnel-start ts, cached client IPs).
    // Populated from CountryConfig.lastModified on startup; overwritten on every runtime
    // enable/disable; sinceTs / ip[46]Meta updated by RpnConfigDetailActivity after each poll.
    private val serverKeyMeta = ConcurrentHashMap<String, ServerKeyMeta>()

    private val subscriptionStateMachine: SubscriptionStateMachineV2 by inject()
    private val stateObserverJob = SupervisorJob()
    private val stateObserverScope = CoroutineScope(Dispatchers.IO + stateObserverJob)

    private val purchaseActivationCoordinator by lazy {
        RpnPurchaseActivationCoordinator(
            persistentStateProvider = { persistentState },
            subscriptionStatusRepositoryProvider = { subscriptionStatusRepository },
            subscriptionStateMachineProvider = { subscriptionStateMachine },
            billingBackendClientProvider = { billingBackendClient },
            registrationCoordinatorProvider = { registrationCoordinator },
            countryConfigRepoProvider = { countryConfigRepo },
            winServerControllerProvider = { winServerController },
            storeWinEntitlement = ::storeWinEntitlement,
            fetchAndConstructWinLocations = ::fetchAndConstructWinLocations,
            syncWinServers = ::syncWinServers,
            extractWsObject = ::extractWsObject,
            getIsTestEntitlement = ::getIsTestEntitlement,
            rpnMode = ::rpnMode,
            tag = TAG
        )
    }

    private val subscriptionLifecycleObserver by lazy {
        RpnSubscriptionLifecycleObserver(
            subscriptionStateMachineProvider = { subscriptionStateMachine },
            subscriptionStatusRepositoryProvider = { subscriptionStatusRepository },
            stateObserverScope = stateObserverScope,
            io = ::io,
            deactivateRpn = ::deactivateRpn,
            activateRpn = purchaseActivationCoordinator::activateRpn,
            debug = DEBUG,
            tag = TAG
        )
    }

    private val winServerSyncCoordinator: RpnWinServerSyncCoordinator by lazy {
        RpnWinServerSyncCoordinator(
            db = db,
            countryConfigRepo = countryConfigRepo,
            entitlementStore = entitlementStore,
            registrationCoordinatorProvider = { registrationCoordinator },
            winServerControllerProvider = { winServerController },
            winRegistrationMutex = winRegistrationMutex,
            serverKeyMeta = serverKeyMeta,
            winId = WIN_ID,
            autoServerId = AUTO_SERVER_ID,
            autoCountryCode = AUTO_COUNTRY_CODE,
            ensureAutoServerExists = ::ensureAutoServerExists,
            syncWinServers = ::syncWinServers,
            notifyServerAddedToTun = ::notifyServerAddedToTun,
            emitRemovedServers = { _serverRemovedEvent.tryEmit(it) },
            tag = TAG
        )
    }

    private const val CD_DEFAULT_DNS = "tls://p0.freedns.controld.com"
    private const val CD_PRIVACY_DNS = "tls://p2.freedns.controld.com"
    private const val CD_PARENTAL_FILTER_DNS = "tls://family.freedns.controld.com"
    private const val CD_SECURITY_FILTER_DNS = "tls://p1.freedns.controld.com"

    init {
        io {
            try {
                load()
                subscriptionLifecycleObserver.startStateObserver()
                Logger.i(
                    LOG_TAG_PROXY,
                    "$TAG; RpnProxyManager initialized with state machine integration"
                )
            } catch (e: Exception) {
                Logger.e(LOG_TAG_PROXY, "$TAG; error during initialization: ${e.message}", e)
            }
        }
    }

    enum class RpnTunMode(val id: Int) {
        NONE(Settings.AutoModeLocal),
        ANTI_CENSORSHIP(Settings.AutoModeHybrid),
        HIDE_IP(Settings.AutoModeRemote);

        companion object {
            fun fromId(id: Int) = entries.first { it.id == id }

            fun getTunModeForAuto(): Int {
                return when (rpnMode()) {
                    RpnMode.NONE -> NONE.id
                    RpnMode.ANTI_CENSORSHIP -> ANTI_CENSORSHIP.id
                    RpnMode.HIDE_IP -> HIDE_IP.id
                }
            }
        }
    }

    enum class RpnMode(val id: Int) {
        NONE(0),
        ANTI_CENSORSHIP(1),
        HIDE_IP(2);

        companion object {
            fun fromId(id: Int) = RpnMode.entries.first { it.id == id }
        }

        fun isAntiCensorship() = this == ANTI_CENSORSHIP

        fun isHideIp() = this == HIDE_IP

        fun isNone() = this == NONE
    }

    enum class RpnState(val id: Int) {
        DISABLED(0),
        PAUSED(1), // not used in the app, but kept for future use
        ENABLED(2);

        companion object {
            fun fromId(id: Int) = RpnState.entries.first { it.id == id }
        }

        fun isEnabled() = this == ENABLED
        fun isPaused() = this == PAUSED
        fun isInactive() = this == DISABLED
    }

    /**
     * Server-side DNS filter options. [id] is stable (persisted); do not reorder.
     *
     * The Go tun SetDNSConfig accepts a CSV of filter presets:
     *   "family", "security", "privacy", "default"
     * Use [tunTypesFromSet] to build the CSV for a multi-select combination and
     * [setFromCsv] to restore a persisted CSV back to a [Set] of modes.
     */
    enum class DnsMode(val id: Int, val url: String, val tunType: String) {
        // presets from go-tun, see below
        // SetDNSConfig sets the DNS filter preset configuration. v is a csv of filter presets:
        // "family", "security", "social", "privacy", "default".
        DEFAULT(0,  CD_DEFAULT_DNS, "default"),
        PRIVACY(1,  CD_PRIVACY_DNS, "privacy"),
        PARENTAL(2, CD_PARENTAL_FILTER_DNS, "family"),
        SECURITY(3, CD_SECURITY_FILTER_DNS, "security");

        companion object {
            fun fromId(id: Int): DnsMode  = entries.firstOrNull { it.id == id }  ?: DEFAULT
            fun fromUrl(url: String): DnsMode = entries.firstOrNull { it.url == url } ?: DEFAULT

            /**
             * Parses a comma-separated string of [DnsMode.tunType] values (e.g.`"privacy,family"`)
             * back into a [Set] of [DnsMode] entries. Unknown tokens are silently ignored.
             * Returns a set containing [DEFAULT] if [csv] is blank or yields no valid entries.
             */
            fun setFromCsv(csv: String): Set<DnsMode> =
                RpnDnsCsv.setFromCsv(csv, entries, DnsMode::tunType, DEFAULT)

            /**
             * Converts a [Set] of [DnsMode] entries to a comma-separated string of their
             * [tunType] values suitable for [PersistentState.rpnDnsTunTypes] and for passing
             * to the Go tunnels SetDNSConfig.
             *
             * The entries are sorted by [id] so the string is deterministic.
             *
             * An empty [modes] set is treated as [DEFAULT].
             */
            fun tunTypesFromSet(modes: Set<DnsMode>): String =
                RpnDnsCsv.tunTypesFromSet(modes, DnsMode::id, DnsMode::tunType, DEFAULT)
        }
    }

    fun isRpnActive(): Boolean {
        val isEnabled = rpnState().isEnabled()
        val isActive = !rpnMode().isNone()
        return isEnabled && isActive
    }

    fun isRpnEnabled() = RpnState.fromId(persistentState.rpnState).isEnabled()

    fun rpnMode() = RpnMode.fromId(persistentState.rpnMode)

    fun rpnState() = RpnState.fromId(persistentState.rpnState)

    fun setRpnMode(mode: RpnMode) {
        if (rpnMode() == mode) {
            Logger.i(LOG_TAG_PROXY, "$TAG; rpn mode already set to ${mode.name}, skipping")
            return
        }
        persistentState.rpnMode = mode.id
        Logger.i(LOG_TAG_PROXY, "$TAG; rpn mode set to ${mode.name}")
    }

    fun setRpnState(state: RpnState) {
        if (rpnState() == state) {
            Logger.i(LOG_TAG_PROXY, "$TAG; rpn state already set to ${state.name}, skipping")
            return
        }
        persistentState.rpnState = state.id
        Logger.i(LOG_TAG_PROXY, "$TAG; rpn state set to ${state.name}")
    }

    fun deactivateRpn(reason: String = "manual deactivation") {
        Logger.i(LOG_TAG_PROXY, "$TAG; deactivating RPN, reason: $reason, current state: ${rpnState().name}")
        if (persistentState.rpnState == RpnState.DISABLED.id) {
            Logger.i(LOG_TAG_PROXY, "$TAG; rpn already deactivated, skipping")
            return
        }

        // no need to check the state, as user can manually deactivate RPN
        persistentState.rpnState = RpnState.DISABLED.id
        serverKeyMeta.clear()
    }

    /**
     * Stops proxying by setting the RPN mode to [RpnMode.NONE].
     *
     * This is a soft-stop: the RPN remains in [RpnState.ENABLED] so it can be
     * restarted without re-authentication. Use [deactivateRpn] for a full
     * tear-down when the subscription is revoked.
     */
    suspend fun stopProxy() {
        Logger.i(LOG_TAG_PROXY, "$TAG; stopProxy: current mode=${rpnMode()}, state=${rpnState()}")
        if (!isRpnActive()) {
            Logger.i(LOG_TAG_PROXY, "$TAG; stopProxy: already stopped, skipping")
            return
        }
        setRpnMode(RpnMode.NONE)
        winRegistrationMutex.withLock { VpnController.unregisterWin() }
        Logger.i(LOG_TAG_PROXY, "$TAG; stopProxy: proxy routing stopped (mode=NONE, state=${rpnState()})")
    }

    /**
     * Restarts proxying after a [stopProxy] call.
     *
     * Returns `true` if the proxy was started, `false` if there is no valid
     * subscription (caller should surface an appropriate error).
     *
     * The mode is restored to [RpnMode.ANTI_CENSORSHIP] (the default active
     * routing mode).  This mirrors what [activateRpn] sets on first activation.
     */
    suspend fun startProxy() {
        Logger.i(LOG_TAG_PROXY, "$TAG; startProxy: current mode=${rpnMode()}, state=${rpnState()}")
        if (isRpnActive()) {
            Logger.i(LOG_TAG_PROXY, "$TAG; startProxy: proxy already running (mode=${rpnMode()})")
            VpnController.handleRpnProxies()
            return
        }
        setRpnMode(RpnMode.ANTI_CENSORSHIP)
        setRpnState(RpnState.ENABLED)
        VpnController.handleRpnProxies()
        Logger.i(LOG_TAG_PROXY, "$TAG; startProxy: proxy routing started (mode=ANTI_CENSORSHIP)")
    }


    suspend fun activateRpn(purchase: PurchaseDetail, newPayload: String? = null) =
        purchaseActivationCoordinator.activateRpn(purchase, newPayload)

    suspend fun getSessionTokenFromPayload(payload: String): String {
        try {
            val ws = extractWsObject(payload) ?: return ""
            val ent = VpnController.getEntitlementDetails(ws, billingBackendClient.getDeviceId())
            val sessionToken = ent?.token()
            Logger.i(LOG_TAG_PROXY, "$TAG; session token parsed from payload? ${sessionToken?.isNotEmpty()}")
            return sessionToken ?: ""
        } catch (e: Exception) {
            Logger.e(LOG_TAG_PROXY, "$TAG; error parsing session token from payload: ${e.message}", e)
        }
        return ""
    }

    suspend fun getExpiryFromPayload(payload: String): Long? {
        if (payload.isEmpty()) return null
        try {
            val ws = extractWsObject(payload) ?: return null
            val ent = VpnController.getEntitlementDetails(ws, billingBackendClient.getDeviceId())
            val timestamp = ent?.expiry()
            Logger.i(LOG_TAG_PROXY, "$TAG; expiry parsed from payload: $timestamp")
            return timestamp
        } catch (e: Exception) {
            Logger.w(LOG_TAG_PROXY, "$TAG; error parsing expiry from payload: ${e.message}")
        }
        return null
    }

    suspend fun getEntitlementDetails(): RpnEntitlement? {
        val entitlement = getWinEntitlement()
        if (entitlement == null) {
            Logger.d(LOG_TAG_PROXY, "$TAG; getEntitlementDetails: null entitlement, querying server for refresh")
            return null
        }

        return try {
            val entitlement = VpnController.getEntitlementDetails(getWinEntitlement(), billingBackendClient.getDeviceId())
            return entitlement
        } catch (e: Exception) {
            Logger.w(LOG_TAG_PROXY, "$TAG; getEntitlementDetails: ${e.message}")
            null
        }
    }

    suspend fun getIsTestEntitlement(retryAttempt: Int = 0): Boolean {
        return try {
            val entitlement = VpnController.getEntitlementDetails(getWinEntitlement(), billingBackendClient.getDeviceId())
            // RpnEntitlement.test() returns Boolean: true = test, false = production
            if (entitlement == null) {
                Logger.d(LOG_TAG_PROXY, "$TAG; getIsTestEntitlement: null entitlement, querying server for refresh, attempt: $retryAttempt")
                return persistentState.appTestMode
            }
            entitlement.test()
        } catch (e: Exception) {
            Logger.w(LOG_TAG_PROXY, "$TAG; getIsTestEntitlement: ${e.message}")
            persistentState.appTestMode
        }
    }


    suspend fun consumePurchaseIfTest() = purchaseActivationCoordinator.consumePurchaseIfTest()

    /**
     * Represents the outcome of a full RPN reset operation.
     */
    sealed class ResetResult {
        /** All steps completed successfully. */
        object Success : ResetResult()
        /** One of the required steps failed; [reason] is a human-readable description. */
        data class Failure(val reason: String) : ResetResult()
    }

    suspend fun resetAndRefetchRpn(): ResetResult = purchaseActivationCoordinator.resetAndRefetchRpn()

    suspend fun updateBillingAndAccountExpiry(newBillingExpiry: Long, newAccountExpiry: Long): Boolean =
        purchaseActivationCoordinator.updateBillingAndAccountExpiry(newBillingExpiry, newAccountExpiry)

    /**
     * Extracts the "ws" JSON object from a payload string.
     *
     * The payload can arrive in two shapes:
     *
     * Shape 1 – full purchase originalJson (from Play Billing's Purchase.getOriginalJson()).
     *   The "ws" object is nested inside the "developerPayload" string value which is itself
     *   a JSON string that must be parsed a second time:
     *   { ..., "developerPayload": "{\"ws\":{...}}", ... }
     *
     * Shape 2 – already-extracted developerPayload string stored in the DB.
     *   The "ws" object is top-level inside this string:
     *   { "ws": { "cid": "...", "sessiontoken": "...", "expiry": "...", ... } }
     *
     * Both shapes are handled: try top-level "ws" first; if absent, look inside
     * "developerPayload" for a nested "ws".
     */
    fun extractWsObject(payload: String): ByteArray? {
        if (payload.isEmpty()) return null
        return try {
            val json = JSONObject(payload)

            // Shape 2: "ws" is top-level (already-extracted developerPayload).
            val ws = json.optJSONObject("ws")
            if (ws != null) return ws.toString().toByteArray()

            // Shape 1: "ws" is embedded inside the "developerPayload" string value.
            val devPayloadStr = json.optString("developerPayload", "")
            if (devPayloadStr.isNotEmpty()) {
                val devPayloadJson = JSONObject(devPayloadStr)
                val wsFromDev = devPayloadJson.optJSONObject("ws")
                if (wsFromDev != null) return wsFromDev.toString().toByteArray()
            }

            Logger.w(LOG_TAG_PROXY, "$TAG; extractWsObject: ws not found in payload")
            null
        } catch (e: Exception) {
            Logger.w(LOG_TAG_PROXY, "$TAG; extractWsObject: failed to parse entitlement payload: ${e.message}")
            null
        }
    }

    suspend fun storeWinEntitlement(payload: String) {
        entitlementStore.storeWinEntitlement(payload)
    }

    fun getRpnProductId(): String {
        return subscriptionStateMachine.getSubscriptionData()?.purchaseDetail?.productId.orEmpty()
    }

    enum class RpnType(val id: Int) {
        EXIT(0),
        WIN(1);

        companion object {
            fun fromId(id: Int) = entries.first { it.id == id }
        }
    }

    data class RpnProps(val id: String, val status: Int, val type: String, val addr: String, val created: Long, val expires: Long, val who: String, val locations: RpnServers) {
        override fun toString(): String {
            val cts = getTime(created)
            val ets = getTime(expires)
            val s = applicationContext.getString(UIUtils.getProxyStatusStringRes(status))
            return "id = $id\nstatus = $s\ntype = $type\naddr = $addr\ncreated = $cts\nexpires = $ets\nwho = $who\nlocations = $locations"
        }
    }

    data class WinProxyDetails(
        val countryCode: String,
        val name: String,
        val address: String,
        val who: String,
        val latencyMs: Int?,
        val lastConnectedMs: Long?,
        val isActive: Boolean
    )

    suspend fun getWinProxyDetails(countryCode: String): WinProxyDetails? {
        val normalized = countryCode.trim().uppercase()
        if (normalized.isBlank()) return null
        val server = getWinServers().firstOrNull { it.cc.equals(normalized, ignoreCase = true) }
            ?: return null
        val row = db.getProxyById(WIN_ID)
        return WinProxyDetails(
            countryCode = server.cc,
            name = server.name.ifBlank { server.city.ifBlank { WIN_NAME } },
            address = server.address,
            who = "",
            latencyMs = row?.latency?.takeIf { it > 0 },
            lastConnectedMs = row?.lastRefreshTime?.takeIf { it > 0L },
            isActive = row?.isActive ?: server.isActive
        )
    }

    private fun getTime(time: Long): String {
        return  Utilities.convertLongToTime(time, Constants.TIME_FORMAT_4)
    }

    suspend fun load(): Int = winServerSyncCoordinator.load()


    // This function is called from RpnProxiesUpdateWorker
    suspend fun recoverMissingWin(isCurrent: suspend () -> Boolean): Boolean =
        registrationCoordinator.register(isCurrent = { isRpnActive() && isCurrent() })

    suspend fun registerProxy(type: RpnType): Boolean =
        winServerSyncCoordinator.registerProxy(type)


    suspend fun retryLocationFetch() = winServerSyncCoordinator.retryLocationFetch()


    /**
     * Get all WIN servers.
     * Prefers in-memory cache; falls back to DB; if empty (or only the synthetic AUTO entry
     * exists), fetches from the tunnel API, syncs DB, and updates cache.
     *
     * **Important:** AUTO is a local synthetic entry created by [ensureAutoServerExists].
     */
    suspend fun getWinServers(): List<CountryConfig> = winServerController.getWinServers()

    /** Persist a country-level favourite and keep every server in that country in sync. */
    suspend fun setCountryFavourite(cc: String, favourite: Boolean) {
        winServerController.setCountryFavourite(cc, favourite)
    }

    /** Most-used country codes, in descending user-selection order. */
    suspend fun getFrequentCountryCodes(limit: Int = 5): List<String> =
        countryConfigRepo.getTopFrequentCcs(limit)

    suspend fun getWinEntitlement(): ByteArray? = entitlementStore.getWinEntitlement()

    /**
     * Get current subscription data including purchase details and status.
     * Used by UI fragments to display subscription information.
     */
    fun getSubscriptionData(): SubscriptionStateMachineV2.SubscriptionData? {
        return try {
            subscriptionStateMachine.getSubscriptionData()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_PROXY, "$TAG; error getting subscription data: ${e.message}", e)
            null
        }
    }

    /**
     * Get current subscription state.
     * Used by UI to display the current state of the subscription.
     */
    fun getSubscriptionState(): SubscriptionStateMachineV2.SubscriptionState {
        return subscriptionStateMachine.getCurrentState()
    }

    fun getCurrentSubscription(): SubscriptionStateMachineV2.SubscriptionData? {
        return subscriptionStateMachine.getSubscriptionData()
    }

    fun getEffectivePurchaseDetail(): PurchaseDetail? = subscriptionLifecycleObserver.getEffectivePurchaseDetail()

    suspend fun updateCancelledSubscription(accountId: String, purchaseToken: String): Boolean =
        subscriptionLifecycleObserver.updateCancelledSubscription(accountId, purchaseToken)

    suspend fun updateRevokedSubscription(accountId: String, purchaseToken: String): Boolean =
        subscriptionLifecycleObserver.updateRevokedSubscription(accountId, purchaseToken)

    suspend fun tryReactivateLinkedPurchase(
        accountId: String,
        deviceId: String,
        linkedToken: String,
    ): Boolean = purchaseActivationCoordinator.tryReactivateLinkedPurchase(accountId, deviceId, linkedToken)

    suspend fun processRpnPurchase(purchase: PurchaseDetail?, existingSubs: SubscriptionStatus): Boolean =
        purchaseActivationCoordinator.processRpnPurchase(purchase, existingSubs)

    fun collectSubscriptionState(): Flow<SubscriptionStateMachineV2.SubscriptionState> {
        return subscriptionStateMachine.currentState
    }

    fun hasValidSubscription(): Boolean {
        val valid = subscriptionStateMachine.hasValidSubscription()
        Logger.i(LOG_TAG_PROXY, "$TAG; using state machine for subscription check, valid: $valid")
        return valid
    }

    suspend fun setHopForWinServer(key: String, enabled: Boolean) {
        winServerController.setHopForWinServer(key, enabled)
    }

    suspend fun getSelectedCCs(): Set<CountryConfig> = winServerController.getSelectedCCs()

    /**
     * Returns the epoch-millisecond timestamp at which [key] was last added to the tunnel
     * Returns 0 if the server has not been added to the tunnel since the last process start.
     */
    fun getSelectedSinceTs(key: String): Long {
        return serverKeyMeta[key]?.selectedAt ?: 0L
    }

    /**
     * Records the epoch-ms timestamp at which [key] was last added to the VPN tunnel.
     *
     * Must be called immediately after every successful [VpnController.addNewWinServer] call,
     * regardless of whether it is the user explicitly enabling a server ([enableWinServer]),
     * the tunnel being re-established on a phone reboot / VPN reconnect
     * ([BraveVPNService.handleRpnProxies]), or a periodic refresh ([updateWinProxy]).
     */
    fun notifyServerAddedToTun(key: String) {
        if (key.isEmpty()) return
        val now = System.currentTimeMillis()
        serverKeyMeta[key] = ServerKeyMeta(selectedAt = now)
        if (DEBUG) Logger.d(LOG_TAG_PROXY, "$TAG; notifyServerAddedToTun: key=$key, ts=$now")
    }

    /**
     * Removes the in-memory tunnel timestamp for [key].
     * Called when a server is explicitly removed from the tunnel (e.g. [disableWinServer]).
     */
    private fun clearServerMeta(key: String) {
        serverKeyMeta.remove(key)
    }

    suspend fun getEnabledConfigs(): Set<CountryConfig> = winServerController.getEnabledConfigs()

    suspend fun updateWinProxy(): List<CountryConfig>? =
        winServerSyncCoordinator.updateWinProxy()


    private fun io(f: suspend () -> Unit) {
        stateObserverScope.launch { f() }
    }

    suspend fun getWinExistingData(): ByteArray? = entitlementStore.getWinExistingData()

    suspend fun updateWinConfigState(byteArray: ByteArray?): Boolean =
        entitlementStore.updateWinConfigState(byteArray)

    suspend fun fetchAndConstructWinLocations(): Pair<Set<CountryConfig>, List<String>> =
        winServerSyncCoordinator.fetchAndConstructWinLocations()


    /**
     * Enables a WIN server by its key.
     * Updates the database and in-memory cache upon successful activation.
     */
    suspend fun enableWinServer(key: String): Pair<Boolean, String> =
        winServerController.enableWinServer(key)

    suspend fun setLockdownForWinServer(key: String, lockdown: Boolean) {
        winServerController.setLockdownForWinServer(key, lockdown)
    }

    suspend fun setCatchAllForWinServer(key: String, catchAll: Boolean) {
        winServerController.setCatchAllForWinServer(key, catchAll)
    }

    suspend fun setMobileOnlyForWinServer(key: String, mobileOnly: Boolean) {
        winServerController.setMobileOnlyForWinServer(key, mobileOnly)
    }

    suspend fun setSsidEnabledForWinServer(key: String, ssidEnabled: Boolean) {
        winServerController.setSsidEnabledForWinServer(key, ssidEnabled)
    }

    suspend fun disableWinServer(key: String): Pair<Boolean, String> =
        winServerController.disableWinServer(key)

    /**
     * Ensures AUTO server exists in database. Creates it if it doesn't exist.
     * AUTO server is a special server that represents automatic server selection.
     */
    suspend fun ensureAutoServerExists() {
        winServerController.ensureAutoServerExists()
    }

    /**
     * Gets AUTO server from database/cache.
     *
     * If the AUTO server is absent from both the in-memory cache and the database (e.g. on first
     * launch or if [load] hasn't been called yet), [ensureAutoServerExists] is invoked to create
     * and persist it, and the newly-created entry is returned.  This makes the function
     * self-healing so that callers never see a spurious null.
     */
    suspend fun getAutoServer(): CountryConfig? = winServerController.getAutoServer()

    /**
     * Updates AUTO server state in database and cache
     */
    suspend fun updateAutoServerState(autoServer: CountryConfig) {
        winServerController.updateAutoServerState(autoServer)
    }

    /**
     * Syncs fetched servers with database and cache.
     * This should be called after fetchAndConstructWinLocations.
     * AUTO server is protected and never deleted.
     */
    suspend fun syncWinServers(servers: Set<CountryConfig>) {
        winServerController.syncWinServers(servers)
    }

    /**
     * Refreshes WIN servers from API and returns information about removed servers.
     * This is useful for UI to detect and notify users about removed selected servers.
     * Returns a Pair of:
     * - First: List of all current servers after refresh
     * - Second: List of CountryConfig objects that were removed and were in the selected list
     */
    suspend fun refreshWinServers(): Pair<List<CountryConfig>, List<CountryConfig>> =
        winServerController.refreshWinServers()

    suspend fun getAllPossibleConfigIdsForApp(
        uid: Int,
        ip: String,
        port: Int,
        domain: String,
        usesMobileNw: Boolean,
        ssid: String,
        isWifiActive: Boolean = ssid.isNotEmpty(),
    ): List<String> {
        val allProxyIdsForApp = try {
            ProxyManager.getProxyIdsForApp(uid)
        } catch (e: Exception) {
            Logger.e(LOG_TAG_PROXY, "$TAG; error getting proxy ids for app $uid: ${e.message}", e)
            emptyList()
        }
        val allIds = allProxyIdsForApp.toList()
        val rpnProxyIdsForApp = allIds.filter { it.startsWith(Backend.RpnWin) }
        val servers = winServerController.snapshot()
        return hopSelector.collectProxyIds(
            uid = uid,
            ip = ip,
            port = port,
            domain = domain,
            usesMobileNw = usesMobileNw,
            ssid = ssid,
            allProxyIdsForApp = allIds,
            rpnProxyIdsForApp = rpnProxyIdsForApp,
            servers = servers,
            isWifiActive = isWifiActive,
            resolveAutoId = { VpnController.getWinByKey("")?.id() ?: Backend.Block },
        )
    }

    fun matchesSsidList(ssidList: String, ssid: String): Boolean =
        ssidController.matchesSsidList(ssidList, ssid)

    /**
     * Update SSID based status for a country
     * @param cc Country code
     * @param ssidBased Whether SSID-based connection is enabled
     */
    suspend fun updateSsidBased(key: String, ssidBased: Boolean) {
        winServerController.updateSsidBased(key, ssidBased)
    }

    /**
     * Update SSID list for a country
     * @param cc Country code
     * @param ssids JSON string of SSID items
     */
    suspend fun updateSsids(key: String, ssids: String) {
        winServerController.updateSsids(key, ssids)
    }

    suspend fun getCountryConfigByKey(key: String): CountryConfig? =
        winServerController.getCountryConfigByKey(key)

    /**
     * Cleanup method to cancel observer job and release resources.
     * Should be called when the manager is no longer needed.
     */
    fun cleanup() {
        try {
            stateObserverJob.cancel()
            Logger.i(LOG_TAG_PROXY, "$TAG; cleanup: observer job cancelled")
        } catch (e: Exception) {
            Logger.e(LOG_TAG_PROXY, "$TAG; cleanup: error cancelling observer job: ${e.message}", e)
        }
    }

    data class RpnStats(val routerStats: RouterStats?, val mtu: Long?, val status: Int?, val ip4: Boolean?, val ip6: Boolean?, val clientV4: IPMetadata?)
    suspend fun stats(): String {
        val sb = StringBuilder()
        sb.append("   Rpn active: ${isRpnActive()}\n\n")

        if (!isRpnActive()) return sb.toString()

        val enabledServers = winServerController.snapshot().filter { it.isEnabled }
        enabledServers.forEach {
            val id = if (it.key.equals(AUTO_SERVER_ID, true)) {
                Backend.RpnWin
            } else {
                it.key
            }
            val stats = VpnController.getRpnStats(id)
            val routerStats = stats?.routerStats
            sb.append("   id: ${it.id}, name: ${it.name}\n")
            sb.append("   addr: ${routerStats?.addrs}").append("\n")
            sb.append("   mtu: ${stats?.mtu}\n")
            sb.append("   status: ${routerStats?.status}\n")
            sb.append("   statusReason: ${routerStats?.statusReason}\n")
            sb.append("   ip4: ${stats?.ip4}\n")
            sb.append("   ip6: ${stats?.ip6}\n")
            sb.append("   rx: ${routerStats?.rx}\n")
            sb.append("   tx: ${routerStats?.tx}\n")
            sb.append("   lastRx: ${getRelativeTimeSpan(routerStats?.lastRx)}\n")
            sb.append("   lastTx: ${getRelativeTimeSpan(routerStats?.lastTx)}\n")
            sb.append("   lastGoodRx: ${getRelativeTimeSpan(routerStats?.lastGoodRx)}\n")
            sb.append("   lastGoodTx: ${getRelativeTimeSpan(routerStats?.lastGoodTx)}\n")
            sb.append("   lastRxErr: ${routerStats?.lastRxErr}\n")
            sb.append("   lastTxErr: ${routerStats?.lastTxErr}\n")
            sb.append("   lastOk: ${getRelativeTimeSpan(routerStats?.lastOK)}\n")
            sb.append("   lastOpen: ${getRelativeTimeSpan(routerStats?.lastOpen)}\n")
            sb.append("   hdl: ${routerStats?.hdl}\n")
            sb.append("   since: ${getRelativeTimeSpan(routerStats?.since)}\n")
            sb.append("   errRx: ${routerStats?.errRx}\n")
            sb.append("   errTx: ${routerStats?.errTx}\n")
            sb.append("   extra: ${routerStats?.extra}\n")
            sb.append("   client4: ${stats?.clientV4}\n\n")
            val s = sb.toString()
            Logger.d(LOG_TAG_PROXY, "$TAG; id: $id stats:\n$s")
        }
        if (sb.isEmpty()) {
            sb.append("   N/A\n\n")
        }
        return sb.toString()
    }

    data class ActiveRpnAddlInfo(val key: String, val name: String, val cc: String, val city: String, val addr: String, val pubPub: String, val load: Int, val allowed: String, val count: Int, val excluded: Boolean, val link: Int, val premium: Boolean)

    private fun getRelativeTimeSpan(t: Long?): CharSequence? {
        if (t == null) return "0"

        if (t < 0) return "-1"

        val now = System.currentTimeMillis()
        // returns a string describing 'time' as a time relative to 'now'
        return DateUtils.getRelativeTimeSpanString(
            t,
            now,
            DateUtils.SECOND_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        )
    }

}
