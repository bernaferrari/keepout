/*
 * Copyright 2021 RethinkDNS and its authors
 * Copyright 2019 Jigsaw Operations LLC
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
package com.bernaferrari.bravedns.net.go

import Logger
import Logger.LOG_TAG_PROXY
import Logger.LOG_TAG_VPN
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.database.Severity
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager.AUTO_SERVER_ID
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.ui.compose.settings.DialStrategies
import com.bernaferrari.bravedns.ui.compose.settings.RetryStrategies
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.Client
import com.celzero.firestack.backend.Proxy
import com.celzero.firestack.backend.RpnEntitlement
import com.celzero.firestack.backend.RpnOps
import com.celzero.firestack.backend.RpnProxy
import com.celzero.firestack.backend.RpnServers
import com.celzero.firestack.intra.Tunnel
import com.celzero.firestack.settings.Settings




/**
 * Focused RpnController collaborator extracted from GoVpnAdapter.
 */
private fun rethrowIfCancellation(error: Exception) {
    if (error is kotlinx.coroutines.CancellationException) throw error
}

@Suppress("TooManyFunctions", "NestedBlockDepth", "TooGenericExceptionCaught")
internal class GoRpnController(private val host: GoVpnAdapter) {
    private val queries = GoRpnQueries(host)

    companion object {
        private const val TAG = "TunAdapter;"
    }

    private val tunnel: Tunnel
        get() = host.tunnel

    private fun proxyRecovery(): ProxyRecoveryCoordinator = host.proxyRecovery()

    private fun logEvent(severity: Severity, msg: String, details: String) = host.logEvent(severity, msg, details)

    private val persistentState: PersistentState
        get() = host.persistentState

    private val installProxyDns: (Tunnel, Proxy) -> Unit
        get() = host.installProxyDns

    private suspend fun removeResolver(id: String): Boolean = host.removeResolver(id)

    private suspend fun removeHopLocked(src: String): Pair<Boolean, String> = host.removeHopLocked(src)

    private fun showHopFailureNotification(src: String, hop: String, err: String? = "") =
        host.showHopFailureNotification(src, hop, err)

    private suspend fun refreshResolvers() = host.refreshResolvers()

    private suspend fun setDialStrategy(mode: Int = persistentState.dialStrategy, retry: Int = persistentState.retryStrategy) = host.setDialStrategy(mode, retry)


    suspend fun getRpnProps(rpnType: RpnProxyManager.RpnType): Pair<RpnProxyManager.RpnProps?, String?> = queries.getRpnProps(rpnType)

    suspend fun getRpnLocations(rpnType: RpnProxyManager.RpnType): Pair<RpnServers?, String?> = queries.getRpnLocations(rpnType)

    suspend fun getRpnClientInfoById(id: String): Client? = queries.getRpnClientInfoById(id)

    suspend fun testRpnProxy(): Boolean = queries.testRpnProxy()

    suspend fun getEntitlementDetails(prevBytes: ByteArray?, deviceId: String): RpnEntitlement? = queries.getEntitlementDetails(prevBytes, deviceId)

    suspend fun registerAndFetchWinIfNeeded(prevBytes: ByteArray? = null, deviceId: String): ByteArray? =
        registerAndFetchWinIfNeeded(prevBytes, null, deviceId)

    suspend fun registerAndFetchWinIfNeeded(prevBytes: ByteArray?, stateBytes: ByteArray?, deviceId: String): ByteArray? {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_PROXY, "$TAG no tunnel, skip register win(rpn)")
            return null
        }
        try {
            if (tunnel.proxies.rpn().win() != null) {
                Logger.i(LOG_TAG_PROXY, "$TAG win(rpn) already registered")
                return null
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.i(LOG_TAG_PROXY, "$TAG win(rpn) not registered, fall through")
        }
        return try {
            val rpn = tunnel.proxies.rpn()
            Logger.i(LOG_TAG_PROXY, "$TAG start win(rpn) reg, existing bytes size: ${prevBytes?.size}, device-len: ${deviceId.length}")
            if (DEBUG) Logger.i(LOG_TAG_PROXY, "$TAG win(rpn) reg bytes: ${prevBytes?.toString()}")
            val bytes = rpn.registerWin(prevBytes, stateBytes, deviceId, constructRpnOps())
            Logger.i(LOG_TAG_PROXY, "$TAG win(rpn) registered, ${bytes?.size} bytes")
            logEvent(Severity.MEDIUM, "register win(rpn)", "win(rpn) registered, ${bytes?.size} bytes")
            bytes
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err register win(rpn), prev: ${prevBytes?.size} bytes: ${e.message}", e)
            logEvent(Severity.CRITICAL, "register win(rpn)", "error registering win(rpn): ${e.message}")
            null
        }
    }

    fun constructRpnOps(): RpnOps {
        val rpnOps = RpnOps()
        val dnsConfig = persistentState.rpnDnsTunTypes
        if (dnsConfig.isEmpty()) {
            rpnOps.setDNSConfig(RpnProxyManager.DnsMode.DEFAULT.tunType)
        } else {
            rpnOps.setDNSConfig(dnsConfig)
        }
        rpnOps.excludeCCs = persistentState.rpnAutoExcludedCcs
        // no need to check for config in AUTO mode
        if (!persistentState.rpnConfigHandlingManual) {
            Logger.v(LOG_TAG_PROXY, "$TAG, using default RpnOps config: $rpnOps")
            return rpnOps
        }

        // for now remove the permanent config, always send false
        // persistentState.rpnUsePermanentConfig is not used
        rpnOps.setPermaCreds(false)
        rpnOps.setRotateCreds(persistentState.rpnAlwaysChangeIdentity)
        rpnOps.setPort(persistentState.rpnPort)
        Logger.v(LOG_TAG_PROXY, "$TAG, using custom RpnOps config: $rpnOps")
        return rpnOps
    }

    suspend fun addRpnDns(id: String) {
        // The dns mode is selected from four predefined options (Default, Anti-Ad,
        // Parental Control, Security). In the future, this will be replaced with
        // a user configurable screen allowing users to choose custom blocklists.
        // The selected configuration will then be reflected in the DNS URL used here.
        // or a screen to choose multiple user-added dns as well.
        addRpnProxyDns(id)
    }

    suspend fun addRpnProxyDns(id: String) {
        Logger.v(LOG_TAG_VPN, "$TAG addRpnProxyDns, id: $id")
        try {
            val p = tunnel.proxies.rpn().win().get(id)
            if (p == null) {
                Logger.w(LOG_TAG_VPN, "$TAG addRpnProxyDns; rpn proxy not found for id: $id")
                return
            }
            installProxyDns(tunnel, p)
            val type = persistentState.rpnDnsTunTypes
            logEvent(
                Severity.LOW,
                "rpn dns($id) added",
                "id: $id, selected: $type"
            )
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG addRpnProxyDns: dns err;", e)
            logEvent(
                Severity.HIGH,
                "rpn dns($id) error",
                "error adding rpn dns, reason: ${e.message}"
            )
        }
        Logger.v(LOG_TAG_VPN, "$TAG rpn addDnsProxyTransport done")
    }

    suspend fun refreshRpnProxy(id: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip refresh rpn proxy")
            return false
        }

        return try {
            // if id is empty or AUTO, resolve to the current win proxy id from the tunnel
            if (id.isEmpty() || id.equals(AUTO_SERVER_ID, true) || id == Backend.RpnWin) {
                tunnel.proxies.rpn().win().refresh()
            } else {
                tunnel.proxies.rpn().win().get(id).refresh()
            }
            // refresh the dns resolvers regardless of split dns
            refreshResolvers()
            Logger.i(LOG_TAG_PROXY, "$TAG refreshed rpn proxy $id")
            true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.i(LOG_TAG_PROXY, "$TAG err refresh rpn proxies: ${e.message}")
            false
        }
    }

    suspend fun reconnectRpnProxy(id: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip reconnect rpn proxy")
            return true
        }

        return try {
            // if id is empty or AUTO, resolve to the current win proxy id from the tunnel
            val iid = if (id.isEmpty() || id.equals(AUTO_SERVER_ID, true)) tunnel.proxies.rpn().win().id() else id
            Logger.vv(LOG_TAG_PROXY, "initiating reconnect for id: $iid")
            val p = tunnel.proxies.rpn().win().fork(iid)
            Logger.i(LOG_TAG_PROXY, "$TAG reconnected rpn proxy: ${p.id()}")
            logEvent(Severity.LOW, "reconnect rpn proxy", "reconnected rpn proxy: ${p.id()}")
            true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err reconnect rpn proxy: ${e.message}")
            logEvent(
                Severity.CRITICAL,
                "reconnect rpn proxy",
                "error reconnecting rpn proxy: ${e.message}"
            )
            false
        }
    }

    suspend fun isWinRegistered(): Boolean = queries.isWinRegistered()

    suspend fun getWinProxyId(): String? = queries.getWinProxyId()

    suspend fun getWinIdentifier(): String? = queries.getWinIdentifier()

    suspend fun getWinByKey(key: String): Proxy? = queries.getWinByKey(key)

    suspend fun getActiveWinKidsProxies(): Set<String> = queries.getActiveWinKidsProxies()

    suspend fun initiateRpnPing(id: String): Boolean = queries.initiateRpnPing(id)

    suspend fun getWinExpiryTs(): Long? = queries.getWinExpiryTs()

    suspend fun updateWin(): ByteArray? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip update win(rpn)")
            return null
        }
        val rpn: RpnProxy? = try {
            tunnel.proxies.rpn().win()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get win(rpn) for update: ${e.message}")
            null
        }
        return try {
            val bytes = rpn?.update(constructRpnOps())
            Logger.i(LOG_TAG_PROXY, "$TAG updated win(rpn), ${bytes?.size} bytes")
            logEvent(Severity.MEDIUM, "update win(rpn)", "win(rpn) updated, ${bytes?.size} bytes")
            bytes
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err update win(rpn): ${e.message}", e)
            logEvent(Severity.CRITICAL, "update win(rpn)", "error updating win(rpn): ${e.message}")
            null
        }
    }

    suspend fun onRpnOptsChange() {
        if (!RpnProxyManager.isRpnActive()) {
            Logger.i(LOG_TAG_PROXY, "$TAG rpn dns change, rpn not active")
            return
        }

        try {
            // update win will fetch the new dns config from persistent state and apply it to the
            // win proxy, these updates will not return the bytes like the manual call
            // so it's safe to ignore the return value here
            updateWin()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err on rpn dns change: ${e.message}")
        }
    }

    suspend fun stopRpnProxy(): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip stop win(rpn) proxy")
            return false
        }

        return try {
            tunnel.proxies.rpn().win().stop()
            Logger.i(LOG_TAG_PROXY, "$TAG stopped win(rpn) proxy")
            logEvent(Severity.HIGH, "stop win(rpn) proxy", "stopped win(rpn) proxy")
            true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err stop win(rpn) proxy: ${e.message}", e)
            logEvent(Severity.CRITICAL, "stop win(rpn) proxy", "error stopping win(rpn) proxy: ${e.message}")
            false
        }
    }

    suspend fun addNewWinServer(key: String): Pair<Boolean, String> = proxyRecovery().mutate {
        addNewWinServerLocked(key)
    }

    suspend fun addNewWinServerLocked(key: String, isCurrent: suspend () -> Boolean = { true }): Pair<Boolean, String> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip add new win(rpn) server")
            return Pair(false, "No tunnel connected")
        }
        if (key.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$TAG empty country code for new win(rpn) server")
            return Pair(false, "Empty country code for server")
        }
        return try {
            // skip auto, as it will be already added while registering win
            if (key.equals(AUTO_SERVER_ID, true)) {
                Logger.w(LOG_TAG_PROXY, "$TAG auto server id, skipping add")
                return Pair(true, "Already added")
            }

            val win = tunnel.proxies.rpn().win()

            val alreadyAdded = win.has(key)
            if (alreadyAdded) {
                Logger.i(LOG_TAG_PROXY, "$TAG already added win(rpn) server: $key")
                return Pair(true, "Already added server: $key")
            }

            val kids = win.kids()
            val prevServerCount = kids?.len() ?: 0
            if (prevServerCount >= RpnProxyManager.MAX_WIN_SERVERS) {
                Logger.w(LOG_TAG_PROXY, "$TAG max win servers reached: $prevServerCount, skipping add")
                return Pair(false, "Max servers reached: $prevServerCount, skipping add")
            }
            Logger.i(LOG_TAG_PROXY, "$TAG kids: $kids")

            Logger.d(LOG_TAG_PROXY, "$TAG init add new win(rpn) server: $key")
            if (!isCurrent()) return Pair(false, "Server selection changed during recovery")
            val res = win.fork(key)
            logEvent(Severity.MEDIUM, "add new win(rpn) server", "Added new server: $key, id? ${res.id()}")
            return Pair(true, "Added new server: $key")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err add new win(rpn) server: ${e.message}", e)
            logEvent(Severity.CRITICAL, "add new win(rpn) server", "Error adding new server: ${e.message}")
            Pair(false, e.message ?: "Error adding new server")
        }
    }

    suspend fun handleOnRpnAddedOrUpdated(id: String) {
        addRpnDns(id)
        handleRpnHop(id)
    }

    suspend fun handleRpnHop(hopId: String, configChanged: Boolean = false): Pair<Boolean, String> =
        proxyRecovery().mutate { handleRpnHopLocked(hopId, configChanged) }

    suspend fun handleRpnHopLocked(hopId: String, configChanged: Boolean): Pair<Boolean, String> {
        val config = RpnProxyManager.getCountryConfigByKey(hopId)
        if (config == null) {
            Logger.w(LOG_TAG_PROXY, "$TAG no rpn config found for hop id: $hopId")
            return Pair(false, "No rpn config found for hop id: $hopId")
        }
        return if (config.hopEnabled) {
            addRpnHop(hopId)
        } else if (configChanged){
            val rpnWinId = Backend.RpnWin + hopId
            removeHopLocked(rpnWinId)
        } else {
            Logger.i(LOG_TAG_PROXY, "$TAG hop not enabled for $hopId, skipping add/remove")
            Pair(true, "Hop not enabled, skipping add/remove")
        }
    }

    suspend fun addRpnHop(hopId: String): Pair<Boolean, String> {
        // assumption: by this time the add call should have happened
        val origin = getWinProxyId()
        if (origin.isNullOrEmpty()) {
            Logger.w(LOG_TAG_VPN, "$TAG addRpnHop; no origin win proxy id found, skip add hop for $hopId")
            return Pair(false, "No origin win proxy id found, cannot add hop")
        }
        val win = tunnel.proxies.rpn().win()
        Logger.vv(LOG_TAG_VPN, "$TAG addRpnHop; hopId: $hopId")
        // see if the id which is passed is already in the list, if not no need to proceed
        if (!win.has(hopId)) {
            Logger.i(LOG_TAG_VPN, "$TAG addRpnHop; no hop found for $origin")
            return Pair(false, "No hop found for $origin")
        }
        // Note: see if the hop is already added, if so no need to redo this
        try {
            val rpnWinId = Backend.RpnWin + hopId
            tunnel.proxies.hop(rpnWinId, origin)
            logEvent(Severity.LOW, "set hop", "set hop for $origin -> $rpnWinId")
            Logger.i(LOG_TAG_VPN, "$TAG addRpnHop; new hop for $origin -> $rpnWinId")
            return Pair(true, "Set hop for $origin -> $hopId")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG addRpnHop; err setting hop for $origin -> $hopId; ${e.message}")
            showHopFailureNotification(origin, hopId, err = e.message)
            logEvent(Severity.HIGH, "set hop error", "error setting hop for $origin -> $hopId, reason: ${e.message}")
            return Pair(false, "Error setting hop: ${e.message}")
        }
    }

    suspend fun removeWinServer(key: String): Pair<Boolean, String> = proxyRecovery().mutate {
        removeWinServerLocked(key)
    }

    suspend fun removeWinServerLocked(key: String): Pair<Boolean, String> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip remove win(rpn) server")
            return Pair(false, "No tunnel connected")
        }
        if (key.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$TAG empty country code for remove win(rpn) server")
            return Pair(false, "Empty country code for server")
        }
        // AUTO is the base win proxy and cannot be removed via purge
        if (key.equals(AUTO_SERVER_ID, true)) {
            Logger.w(LOG_TAG_PROXY, "$TAG auto server cannot be removed, skipping")
            return Pair(false, "Auto server cannot be removed")
        }
        return try {
            val win = tunnel.proxies.rpn().win()
            val res = win.purge(key)
            Logger.i(LOG_TAG_PROXY, "$TAG remove win(rpn) server: $res")
            logEvent(Severity.MEDIUM, "remove win(rpn) server", "Removed server: $key")
            return Pair(true, "Removed server: $key")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err remove win(rpn) server: ${e.message}", e)
            logEvent(Severity.CRITICAL, "remove win(rpn) server", "Error removing server: ${e.message}")
            Pair(false, e.message ?: "Error removing server")
        }
    }

    // Generated RPN JNI accessor declares Exception.
    @Suppress("TooGenericExceptionCaught")
    suspend fun getActiveEntitlement(): RpnEntitlement? = queries.getActiveEntitlement()

    suspend fun unregisterWin(): Boolean {
        proxyRecovery().invalidate()
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip unregister win(rpn)")
            return false
        }
        return try {
            val rpn = tunnel.proxies.rpn()
            // remove all the dns resolvers when unregistered
            val kids = rpn.win().kids()
            Logger.vv(LOG_TAG_PROXY, "$TAG unregister win, kids: $kids")
            if (kids.len() > 0) {
                for (i in 0 until kids.len()) {
                    try {
                        removeResolver(kids.get(i).key)
                    } catch (e: Exception) {
                        rethrowIfCancellation(e) }
                }
            }
            val res = rpn.unregisterWin()
            Logger.i(LOG_TAG_PROXY, "$TAG unregister win(rpn): $res")
            logEvent(Severity.MEDIUM, "unregister win(rpn)", "unregister win(rpn): $res")
            res
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err unregister win(rpn): ${e.message}")
            logEvent(Severity.CRITICAL, "unregister win(rpn)", "error unregistering win(rpn): ${e.message}")
            false
        }
    }

    suspend fun setRpnAutoMode(): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip set rpn auto mode")
            return false
        }
        if (!RpnProxyManager.isRpnEnabled()) {
            Logger.i(LOG_TAG_PROXY, "$TAG rpn is not enabled, skip set rpn auto mode")
            return false
        }
        return try {
            val mode = RpnProxyManager.RpnTunMode.getTunModeForAuto()
            val prev = Settings.setAutoMode(mode)

            if (mode == prev) return false

            if (!RpnProxyManager.rpnMode().isNone()) { // reset if mode is anti-censorship/hide ip
                // set dial strategy to split_auto and retry to retry_after_split regardless
                // of what is set in the settings
                val dialMode = DialStrategies.SPLIT_AUTO.mode
                val retryMode = RetryStrategies.RETRY_AFTER_SPLIT.mode
                setDialStrategy(mode = dialMode, retry = retryMode)
            } else {
                // set dial strategy to default values
                setDialStrategy()
            }
            Logger.i(LOG_TAG_PROXY, "$TAG set auto mode to: $mode, prev? $prev")
            true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err set rpn auto mode: ${e.message}", e)
            false
        }
    }

    // JNI reports checked native failures without a narrower Kotlin exception contract.
    @Suppress("TooGenericExceptionCaught")
    suspend fun isProxyReachable(proxyId: String, csv: String): Boolean {
        if (!tunnel.isConnected) return false
        return try {
            tunnel.proxies.getProxy(proxyId).router().reaches(csv)
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.w(LOG_TAG_PROXY, "$TAG reachability failed for $proxyId", error)
            false
        }
    }

    suspend fun isRpnReachable(csv: String): Boolean = queries.isRpnReachable(csv)

    suspend fun registerSeProxyIfNeeded() {
        if (!persistentState.autoProxyEnabled) return

        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_PROXY, "$TAG no tunnel, skip register se proxy")
            return
        }
    }

    suspend fun unregisterSeProxyIfNeeded() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_PROXY, "$TAG no tunnel, skip unregister se proxy")
            return
        }
    }
}
