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

import com.bernaferrari.bravedns.data.SmartDnsProfile
import Logger
import Logger.LOG_TAG_VPN
import android.content.Context
import android.content.res.Resources
import android.widget.Toast
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.data.AppConfig.Companion.DOH_INDEX
import com.bernaferrari.bravedns.data.AppConfig.Companion.DOT_INDEX
import com.bernaferrari.bravedns.data.AppConfig.Companion.FALLBACK_DNS_IF_NET_DNS_EMPTY
import com.bernaferrari.bravedns.data.AppConfig.TunnelOptions
import com.bernaferrari.bravedns.database.ConnectionTrackerRepository
import com.bernaferrari.bravedns.database.DnsCryptRelayEndpoint
import com.bernaferrari.bravedns.database.EventSource
import com.bernaferrari.bravedns.database.EventType
import com.bernaferrari.bravedns.database.Severity
import com.bernaferrari.bravedns.net.doh.Transaction
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager.AUTO_SERVER_ID
import com.bernaferrari.bravedns.service.BraveVPNService
import com.bernaferrari.bravedns.service.EventLogger
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.ProxyManager.ID_WG_BASE
import com.bernaferrari.bravedns.service.RethinkBlocklistManager
import com.bernaferrari.bravedns.service.WireguardManager
import com.bernaferrari.bravedns.ui.compose.settings.DialStrategies
import com.bernaferrari.bravedns.ui.compose.settings.RetryStrategies
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Constants.Companion.ONDEVICE_BLOCKLIST_FILE_TAG
import com.bernaferrari.bravedns.util.Constants.Companion.REMOTE_BLOCKLIST_DOWNLOAD_FOLDER_NAME
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.blocklistDir
import com.bernaferrari.bravedns.util.Utilities.blocklistFile
import com.bernaferrari.bravedns.util.Utilities.isAtleastS
import com.bernaferrari.bravedns.util.Utilities.isPlayStoreFlavour
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.Client
import com.celzero.firestack.backend.DNSResolver
import com.celzero.firestack.backend.DNSTransport
import com.celzero.firestack.backend.GoMetrics
import com.celzero.firestack.backend.NetStat
import com.celzero.firestack.backend.Proxies
import com.celzero.firestack.backend.Proxy
import com.celzero.firestack.backend.RDNS
import com.celzero.firestack.backend.RouterStats
import com.celzero.firestack.backend.RpnEntitlement
import com.celzero.firestack.backend.RpnOps
import com.celzero.firestack.backend.RpnServer
import com.celzero.firestack.backend.RpnServers
import com.celzero.firestack.intra.Controller
import com.celzero.firestack.intra.DefaultDNS
import com.celzero.firestack.intra.Intra
import com.celzero.firestack.intra.Tunnel
import com.celzero.firestack.settings.Settings
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


/**
 * This is a VpnAdapter that captures all traffic and routes it through a go-tun2socks instance with
 * custom logic for Intra.
 */
class GoVpnAdapter(
    internal var context: Context,
    internal var externalScope: CoroutineScope,
    tunFd: Long,
    ifaceAddresses: String,
    mtu: Int,
    nwMtu: Int,
    opts: TunnelOptions,
    internal val persistentState: PersistentState,
    internal val appConfig: AppConfig,
    internal val connTrackerDb: ConnectionTrackerRepository,
    internal val eventLogger: EventLogger,
    internal val installProxyDns: (Tunnel, Proxy) -> Unit = { session, proxy -> Intra.addProxyDNS(session, proxy) },
) {
    // The Intra session object from go-tun2socks.  Initially null.
    internal var tunnel: Tunnel

    private val nativeProbes = NativeProbeRunner { error ->
        Logger.w(LOG_TAG_VPN, "$TAG native reachability probe failed", error)
    }

    private var dnsTransportsOrNull: GoDnsTransports? = null

    private fun dnsTransports(): GoDnsTransports {
        dnsTransportsOrNull?.let { return it }
        val created =
            GoDnsTransports(
                tunnel = { tunnel },
                context = context,
                appConfig = appConfig,
                callbacks =
                    object : GoDnsTransports.Callbacks {
                        override fun runOnUi(block: suspend () -> Unit) = ui(block)

                        override suspend fun resolver() = getResolver()

                        override suspend fun convertRdnsStamp(stamp: String): String {
                            var b32Stamp: String? = null
                            try {
                                val r = getRDNS(RethinkBlocklistManager.RethinkBlocklistType.REMOTE)
                                val flags = r?.stampToFlags(stamp)
                                b32Stamp = r?.flagsToStamp(flags, Backend.EB32)
                            } catch (e: Exception) {
                                Logger.e(LOG_TAG_VPN, "$TAG err get base32 stamp: ${e.message}")
                            }
                            return b32Stamp ?: stamp
                        }

                        override fun logEvent(severity: Severity, msg: String, details: String) {
                            this@GoVpnAdapter.logEvent(severity, msg, details)
                        }

                        override fun ipString(url: String): String = getIpString(context, url)

                        override suspend fun addMultipleDnsAsPlus() {
                            this@GoVpnAdapter.addMultipleDnsAsPlus()
                        }

                        override fun onDnsFailure(dnsType: String, message: String) {
                            showDnsFailureNotification(dnsType, message)
                        }
                    }
            )
        dnsTransportsOrNull = created
        return created
    }

    init {
        val defaultDns = newDefaultTransport(appConfig.getDefaultDns())
        Logger.i(LOG_TAG_VPN, "$TAG connect tunnel with new params")
        tunnel =
            Intra.connect(
                tunFd,
                nwMtu.toLong(),
                mtu.toLong(),
                ifaceAddresses,
                opts.fakeDns,
                defaultDns,
                opts.bridge
            ) // may throw exception
        setTunMode(opts)
        logEvent(
            Severity.LOW,
            "tunnel connected",
            "tunnel connected with new params"
        )
    }

    suspend fun initResolverProxiesPcap(opts: TunnelOptions) {
        Logger.v(LOG_TAG_VPN, "$TAG initResolverProxiesPcap")
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip init resolver proxies")
            return
        }

        // TODO: ideally the values required for transport, alg and rdns should be set in the
        // opts itself.
        applySmartDnsProfile()
        setRDNS()
        addTransport()
        // Plus do not throw exception if the dns is not added, so check the status for client err
        val plusDnsStatus = getDnsStatus(Backend.Plus)
        if(plusDnsStatus == null || plusDnsStatus == Transaction.Status.CLIENT_ERROR.id) addMultipleDnsAsPlus()
        setWireguardTunnelModeIfNeeded(opts.tunProxyMode)
        setSocks5TunnelModeIfNeeded(opts.tunProxyMode)
        setHttpProxyIfNeeded(opts.tunProxyMode)
        setDnsAlg()
        notifyLoopback()
        setDialStrategy()
        setTransparency()
        undelegatedDomains()
        setExperimentalWireGuardSettings()
        setAutoDialsParallel()
        setAutoMode()
        registerSeProxyIfNeeded()
        setFloodWgMode()
        onLowMemory()
        Logger.v(LOG_TAG_VPN, "$TAG initResolverProxiesPcap done")
    }

    private val pcapMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile
    var captureBackendIdentity: Any = Any()
        private set

    suspend fun setPcapMode(pcapFilePath: String): Boolean = pcapMutex.withLock {
        Logger.v(LOG_TAG_VPN, "$TAG setPcapMode")
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set pcap mode")
            logEvent(
                Severity.CRITICAL,
                "set pcap mode error",
                "no tunnel connected, cannot set pcap mode"
            )
            return@withLock pcapFilePath.isEmpty()
        }

        // validate pcap file path before setting
        if (pcapFilePath.isNotEmpty() && pcapFilePath != "0") {
            val file = File(pcapFilePath)
            if (!file.exists() || !file.canWrite()) {
                Logger.e(LOG_TAG_VPN, "$TAG invalid pcap file path, file does not exist or not writable: $pcapFilePath")
                return@withLock false
            }
        }

        try {
            Logger.i(LOG_TAG_VPN, "$TAG set pcap mode: $pcapFilePath")
            tunnel.setPcap(pcapFilePath)
            logEvent(
                Severity.LOW,
                "set pcap mode",
                "pcap mode set with file path: $pcapFilePath"
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err setting pcap($pcapFilePath): ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "set pcap mode error",
                "error setting pcap mode with file path: $pcapFilePath, reason: ${e.message}"
            )
            return@withLock false
        }
        Logger.v(LOG_TAG_VPN, "$TAG setPcapMode done")
        true
    }

    suspend fun addTransport() {
        applySmartDnsProfile()
        dnsTransports().addTransport()
    }

    internal suspend fun removeResolver(id: String): Boolean = dnsTransports().removeResolver(id)

    suspend fun unlink() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip unlink")
            return
        }
        try {
            tunnel.unlink()
            logEvent(
                Severity.LOW,
                "tunnel unlinked",
                "tunnel unlinked successfully"
            )
            Logger.i(LOG_TAG_VPN, "$TAG tunnel unlinked")
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err dispose: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "tunnel unlink error",
                "error unlinking tunnel, reason: ${e.message}"
            )
        }
    }

    fun setTunMode(tunnelOptionsWithoutMtu: TunnelOptions) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set-tun-mode")
            return
        }
        try {
            Settings.setTunMode(
                tunnelOptionsWithoutMtu.tunDnsMode.mode.toInt(),
                tunnelOptionsWithoutMtu.tunFirewallMode.mode,
                tunnelOptionsWithoutMtu.ptMode.id
            )
            logEvent(
                Severity.LOW,
                "set tun mode",
                "dns mode: ${tunnelOptionsWithoutMtu.tunDnsMode}, firewall mode: ${tunnelOptionsWithoutMtu.tunFirewallMode}, pt mode: ${tunnelOptionsWithoutMtu.ptMode}"
            )
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err set tun mode: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "set tun mode error",
                "error setting tun mode, reason: ${e.message}"
            )
        }
    }

    suspend fun setRDNS() {
        // always set the remote blocklist
        setRDNSRemote()

        // Set brave dns to tunnel - Local/Remote
        Logger.d(LOG_TAG_VPN, "$TAG set brave dns to tunnel (local/remote)")

        // enable local blocklist if enabled
        if (persistentState.blocklistEnabled && !isPlayStoreFlavour()) {
            setRDNSLocal()
        } else {
            try {
                // remove local blocklist, if any
                getRDNSResolver()?.setRdnsLocal(null, null, null, null)
                Logger.i(LOG_TAG_VPN, "$TAG local-rdns disabled")
            } catch (_: Exception) { }
        }
    }

    private suspend fun setRDNSRemote() {
        Logger.d(LOG_TAG_VPN, "$TAG init remote rdns mode")
        try {
            val remoteDir =
                blocklistDir(
                    context,
                    REMOTE_BLOCKLIST_DOWNLOAD_FOLDER_NAME,
                    persistentState.remoteBlocklistTimestamp
                ) ?: return
            val remoteFile =
                blocklistFile(remoteDir.absolutePath, ONDEVICE_BLOCKLIST_FILE_TAG)
            if (remoteFile?.exists() == true) {
                getRDNSResolver()?.setRdnsRemote(remoteFile.absolutePath)
                Logger.i(LOG_TAG_VPN, "$TAG remote-rdns enabled")
                logEvent(
                    Severity.LOW,
                    "set remote rdns",
                    "enabled remote rdns from file: ${remoteFile.absolutePath}"
                )
            } else {
                Logger.w(LOG_TAG_VPN, "$TAG filetag.json for remote-rdns missing, file? $remoteDir/$remoteFile")
                logEvent(
                    Severity.MEDIUM,
                    "set remote rdns error",
                    "filetag.json for remote-rdns missing, cannot enable remote rdns"
                )
            }
        } catch (ex: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG cannot set remote-rdns: ${ex.message}", ex)
            logEvent(
                Severity.HIGH,
                "set remote rdns error",
                "error enabling remote rdns, reason: ${ex.message}"
            )
        }
    }

    suspend fun addDnscryptRelay(relay: DnsCryptRelayEndpoint) {
        dnsTransports().addDnscryptRelay(relay)
    }

    suspend fun removeDnscryptRelay(relay: DnsCryptRelayEndpoint) {
        dnsTransports().removeDnscryptRelay(relay)
    }

    /**
     * TODO - Move these code to common place and set the tunnel mode and other parameters. Return
     * the tunnel to the adapter.
     */
    internal suspend fun setSocks5Proxy( tunProxyMode: AppConfig.TunProxyMode, userName: String?, password: String?, ipAddress: String?, port: Int ) = wireguardHopController.setSocks5Proxy(tunProxyMode, userName, password, ipAddress, port)

    internal fun constructSocks5ProxyUrl( userName: String?, password: String?, ipAddress: String?, port: Int ): String = wireguardHopController.constructSocks5ProxyUrl(userName, password, ipAddress, port)

    internal fun showDnsFailureToast(url: String) {
        ui {
            val msg =
                context.getString(
                    R.string.two_argument_colon,
                    url,
                    context.getString(R.string.dns_proxy_connection_failure)
                )
            showToastUiCentered(context.applicationContext, msg, Toast.LENGTH_LONG)
        }
    }

    internal fun showDnsFailureNotification(dnsType: String, message: String) {
        DnsFailureNotifications.show(context, persistentState, ::ui, dnsType, message)
    }

    internal fun showWireguardFailureToast(message: String) = wireguardHopController.showWireguardFailureToast(message)

    internal suspend fun setWireguardTunnelModeIfNeeded(tunProxyMode: AppConfig.TunProxyMode) = wireguardHopController.setWireguardTunnelModeIfNeeded(tunProxyMode)

    internal suspend fun addHopIfAny(origin: String) = wireguardHopController.addHopIfAny(origin)

    suspend fun hopStatus(src: String, hop: String): Pair<Int?, String> = wireguardHopController.hopStatus(src, hop)

    suspend fun removeHop(src: String): Pair<Boolean, String> = wireguardHopController.removeHop(src)

    internal suspend fun removeHopLocked(src: String): Pair<Boolean, String> = wireguardHopController.removeHopLocked(src)

    suspend fun testHop(src: String, hop: String): Pair<Boolean, String?> = wireguardHopController.testHop(src, hop)

    internal fun showHopFailureNotification(src: String, hop: String, err: String? = "") = wireguardHopController.showHopFailureNotification(src, hop, err)

    internal suspend fun setWireGuardDns(id: String): Boolean = wireguardHopController.setWireGuardDns(id)

    suspend fun setCustomProxy(tunProxyMode: AppConfig.TunProxyMode) = wireguardHopController.setCustomProxy(tunProxyMode)

    internal suspend fun setSocks5TunnelModeIfNeeded(tunProxyMode: AppConfig.TunProxyMode) = wireguardHopController.setSocks5TunnelModeIfNeeded(tunProxyMode)

    suspend fun getProxyStatusById(id: String): Pair<Int?, String> {
        return try {
            if (id == Backend.RpnWin) {
                val status = tunnel.proxies.rpn().win().status()
                Logger.d(LOG_TAG_VPN, "$TAG rpn-win status: $status")
                return Pair(status, "")
            }
            val status = getProxies()?.getProxy(id)?.status()
            Logger.d(LOG_TAG_VPN, "$TAG proxy status($id): $status")
            Pair(status, "")
        } catch (ex: Exception) {
            Logger.i(LOG_TAG_VPN, "$TAG err getProxy($id), reason: ${ex.message}")
            Pair(null, ex.message.orEmpty())
        }
    }

    internal suspend fun setHttpProxyIfNeeded(tunProxyMode: AppConfig.TunProxyMode) = wireguardHopController.setHttpProxyIfNeeded(tunProxyMode)

    suspend fun removeWgProxy(id: Int) = wireguardHopController.removeWgProxy(id)

    internal suspend fun removeWgProxyLocked(id: Int) = wireguardHopController.removeWgProxyLocked(id)

    suspend fun addWgProxy(id: String, force: Boolean = false) = wireguardHopController.addWgProxy(id, force)

    internal suspend fun addWgProxyLocked(id: String, force: Boolean) = wireguardHopController.addWgProxyLocked(id, force)

    suspend fun handleOnWgAdded(id: String) = wireguardHopController.handleOnWgAdded(id)

    internal suspend fun checkAndAddProxyForHopIfNeeded(id: String) = wireguardHopController.checkAndAddProxyForHopIfNeeded(id)

    suspend fun closeConnections(connIds: List<String>, isUid: Boolean = false, reason: String) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip closeConns")
            logEvent(Severity.CRITICAL, "close connections", "closeConnections called with no tunnel")
            return
        }

        if (connIds.isEmpty()) {
            val res = tunnel.closeConns("") // closes all connections
            Logger.i(LOG_TAG_VPN, "$TAG close all connections($connIds), res: $res")
            return
        }

        val connIdsStr = connIds.joinToString(",")
        // there maybe chance that the res can be empty, when the conns are already closed
        val res = tunnel.closeConns(connIdsStr)
        val closedConns = res.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        // check if all connections are closed. for any connIds not present in the result,
        // mark their database entries as closed. These connections were either closed when
        // the tunnel was disconnected or were missed during database update.
        val diff = connIds.filter { !closedConns.contains(it) }
        // check if the elements in the diff has the size equal to the connIds size,
        // there can be case where the connIds contains uid,
        if (diff.isNotEmpty()) {
            try {
                if (isUid) {
                    // close the connections for all the uids in the diff
                    val uids = diff.mapNotNull { it.toIntOrNull() }
                    connTrackerDb.closeConnectionForUids(uids, reason)
                    // event for closed conns is not needed, as bulk update triggers unnecessary events
                    Logger.i(LOG_TAG_VPN, "$TAG closeConns: $connIds, res: $res, uids: $uids, reason: $reason")
                } else {
                    connTrackerDb.closeConnections(diff, reason)
                    logEvent(Severity.LOW, "close conns", "close all connections, res: ${closedConns.size}")
                    Logger.i(LOG_TAG_VPN, "$TAG closeConns: $connIds, res: $res, ids: $diff, reason: $reason")
                }
            } catch (e: Exception) {
                Logger.i(LOG_TAG_VPN, "$TAG err closing connections: ${e.message}")
                logEvent(Severity.MEDIUM, "close conns error", "err closing connections for diff: $diff, reason: ${e.message}")
            }
        }
        Logger.i(LOG_TAG_VPN, "$TAG close connection: $connIds, res: $res")
    }

    private var proxyRecoveryOrNull: ProxyRecoveryCoordinator? = null
    internal fun proxyRecovery(): ProxyRecoveryCoordinator = synchronized(this) {
        proxyRecoveryOrNull ?: ProxyRecoveryCoordinator { Logger.e(LOG_TAG_VPN, "$TAG native proxy rollback failed", it) }.also { proxyRecoveryOrNull = it }
    }

    @Volatile private var wireguardHopControllerOrNull: GoWireguardHopController? = null
    @Volatile private var proxyRecoveryRunnerOrNull: GoProxyRecoveryRunner? = null
    @Volatile private var rpnControllerOrNull: GoRpnController? = null

    private val wireguardHopController: GoWireguardHopController
        get() = wireguardHopControllerOrNull ?: synchronized(this) {
            wireguardHopControllerOrNull ?: GoWireguardHopController(this).also { wireguardHopControllerOrNull = it }
        }

    private val proxyRecoveryRunner: GoProxyRecoveryRunner
        get() = proxyRecoveryRunnerOrNull ?: synchronized(this) {
            proxyRecoveryRunnerOrNull ?: GoProxyRecoveryRunner(this).also { proxyRecoveryRunnerOrNull = it }
        }

    private val rpnController: GoRpnController
        get() = rpnControllerOrNull ?: synchronized(this) {
            rpnControllerOrNull ?: GoRpnController(this).also { rpnControllerOrNull = it }
        }

    suspend fun refreshOrPauseOrResumeOrReAddProxies( isMobileActive: Boolean, ssid: String, isWifiActive: Boolean = ssid.isNotEmpty(), ) = proxyRecoveryRunner.refreshOrPauseOrResumeOrReAddProxies(isMobileActive, ssid, isWifiActive)

    internal suspend fun recoverRpnRoot(token: Long, mobile: Boolean, wifi: Boolean, ssid: String) = proxyRecoveryRunner.recoverRpnRoot(token, mobile, wifi, ssid)

    internal suspend fun proxyReconcileStep(id: String, action: suspend () -> Unit) = proxyRecoveryRunner.proxyReconcileStep(id, action)

    internal fun wgRecoveryPolicy(id: Int): ProxyNetworkPolicy? = proxyRecoveryRunner.wgRecoveryPolicy(id)

    internal suspend fun wgStillWanted(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String, defer: () -> Unit = {}): Boolean = proxyRecoveryRunner.wgStillWanted(id, token, mobile, wifi, ssid, defer)

    internal suspend fun recoverDeferredWg(initial: Set<Int>, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) = proxyRecoveryRunner.recoverDeferredWg(initial, token, mobile, wifi, ssid)

    internal suspend fun reconcileWg(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String, defer: () -> Unit) = proxyRecoveryRunner.reconcileWg(id, token, mobile, wifi, ssid, defer)

    internal suspend fun applyWgPolicy(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) = proxyRecoveryRunner.applyWgPolicy(id, token, mobile, wifi, ssid)

    /** Mirrors VpnDnsQueryRouter DF selection, including the unknown-UID one-WG path. */
    internal fun wgDnsRequired(id: Int): Boolean = proxyRecoveryRunner.wgDnsRequired(id)

    internal suspend fun ensureWgDns(id: String, isCurrent: suspend () -> Boolean): Boolean = proxyRecoveryRunner.ensureWgDns(id, isCurrent)

    /** Called under the mutation owner, before a recovered/paused origin can be used unhopped. */
    internal suspend fun ensureWgHop(id: Int, token: Long, origin: Proxy): Boolean = proxyRecoveryRunner.ensureWgHop(id, token, origin)

    internal fun pauseOwnedProxy(proxy: Proxy, token: Long): Boolean = proxyRecoveryRunner.pauseOwnedProxy(proxy, token)

    internal fun nativeHopId(proxy: Proxy): String? = proxyRecoveryRunner.nativeHopId(proxy)

    internal suspend fun restoreActiveRpnHop(key: String, token: Long) = proxyRecoveryRunner.restoreActiveRpnHop(key, token)

    internal suspend fun rpnRecoveryPolicy(key: String): ProxyNetworkPolicy? = proxyRecoveryRunner.rpnRecoveryPolicy(key)

    internal suspend fun rpnStillWanted(key: String, token: Long, mobile: Boolean, wifi: Boolean, ssid: String): Boolean = proxyRecoveryRunner.rpnStillWanted(key, token, mobile, wifi, ssid)

    internal suspend fun reconcileRpn(key: String, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) = proxyRecoveryRunner.reconcileRpn(key, token, mobile, wifi, ssid)

    suspend fun getProxyStats(id: String): RouterStats? {
        return try {
            if (id == Backend.RpnWin || id.startsWith(Backend.RpnWin)) {
                val key = getWinByKey(id)
                val stats = key?.router()?.stat()
                Logger.d(LOG_TAG_VPN, "$TAG rpn-win proxy status: $stats")
                stats
            } else {
                val stats = getProxies()?.getProxy(id)?.router()?.stat()
                Logger.d(LOG_TAG_VPN, "$TAG wg proxy status: $stats")
                stats
            }
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err getting proxy stats($id): ${e.message}")
            null
        }
    }

    suspend fun getWireGuardStats(id: String): WireguardManager.WgStats? = wireguardHopController.getWireGuardStats(id)

    suspend fun getRpnStats(id: String): RpnProxyManager.RpnStats? {
        return try {
            val rpn = getWinByKey(id)
            val status = rpn?.status()

            val router = rpn?.router()
            val stat = router?.stat()
            val mtu = router?.mtu()
            val ip4 = router?.iP4()
            val ip6 = router?.iP6()
            val client = runCatching { rpn?.client() }.getOrNull()
            val clientV4 = runCatching { client?.iP4() }.getOrNull()

            RpnProxyManager.RpnStats(stat, mtu, status, ip4, ip6, clientV4)
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err getting rpn stats($id): ${e.message}")
            null
        }
    }

    suspend fun getRpnAddlInfo(id: String): RpnProxyManager.ActiveRpnAddlInfo? {
        return try {
            val rpn = if (id.isEmpty() || id.equals(AUTO_SERVER_ID, true) || id == Backend.RpnWin) {
                tunnel.proxies.rpn().win().main()
            } else {
                var re: RpnServer? = null
                val kids = tunnel.proxies.rpn().win().kids()
                if (kids.len() > 0) {
                    for (i in 0 until kids.len()) {
                        val r = kids.get(i)
                        if (r.key == id) {
                            re = r
                        }
                    }
                }
                re
            }
            if (rpn == null) {
                Logger.w(LOG_TAG_VPN, "$TAG rpn is null while fetching addl info, id: $id")
                return null
            }

            val addlInfo = RpnProxyManager.ActiveRpnAddlInfo(rpn.key, rpn.name, rpn.cc, rpn.city, rpn.addrs, rpn.pubPub, rpn.load, rpn.allowed, rpn.count, rpn.excluded, rpn.link, rpn.premium)

            Logger.vv(LOG_TAG_VPN, "$TAG rpn addl info for id: $id, info: $addlInfo")
            addlInfo
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err getting rpn addl info($id): ${e.message}")
            null
        }
    }

    suspend fun pauseWireguard(id: String): Boolean = wireguardHopController.pauseWireguard(id)

    suspend fun resumeWireguard(id: String): Boolean = wireguardHopController.resumeWireguard(id)

    suspend fun getNetStat(): NetStat? {
        return try {
            tunnel.stat()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err getting net stat: ${e.message}")
            null
        }
    }

    suspend fun getDnsStatus(id: String): Int? {
        try {
            if (id == Backend.RpnWin) {
                val status = tunnel.proxies.rpn().win().status()
                Logger.d(LOG_TAG_VPN, "$TAG rpn-win dns status: $status")
                return status
            }
            val transport = getResolver()?.get(id)
            val tid = transport?.id()
            val status = transport?.status()
            // some special transports like blockfree, preferred, alg etc are handled specially.
            // in those cases, if the transport id is not there, it will serve the default transport
            // so return null in those cases
            if (tid != id) {
                Logger.d(LOG_TAG_VPN, "$TAG dns status; not desired transport($id), return null")
                return null
            }
            Logger.d(LOG_TAG_VPN, "$TAG dns status($id): $status for tid: $tid")
            return status
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err dns status($id): ${e.message}")
        }
        return null
    }

    suspend fun getRDNS(type: RethinkBlocklistManager.RethinkBlocklistType): RDNS? {
        try {
            return if (type.isLocal() && !isPlayStoreFlavour()) {
                getRDNSResolver()?.rdnsLocal
            } else {
                getRDNSResolver()?.rdnsRemote
            }
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err getRDNS($type): ${e.message}")
        }
        return null
    }

    fun hasTunnel(): Boolean {
        return tunnel.isConnected
    }

    suspend fun refreshResolvers() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip refreshing resolvers")
            return
        }

        val id = if (appConfig.isSmartDnsEnabled()) Backend.Plus else Backend.Preferred
        val mainDnsStatus = getDnsStatus(id)
        val mainDnsOK = mainDnsStatus != null && mainDnsStatus != Backend.DEnd
        Logger.i(LOG_TAG_VPN, "preferred/plus set? ${mainDnsOK}, if not set it again")

        if (!mainDnsOK) {
            addTransport()
        }

        Logger.i(LOG_TAG_VPN, "$TAG refresh resolvers")
        try {
            getResolver()?.refresh()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err refreshing resolvers: ${e.message}", e)
        }
    }

    suspend fun closeTun() = pcapMutex.withLock {
        smartDnsControllerOrNull?.close()
        persistentState.releaseSmartDnsStatus(this)
        proxyRecovery().close { closeTunLocked() }
    }

    private fun closeTunLocked() {
        captureBackendIdentity = Any()
        nativeProbes.close()
        try {
            if (tunnel.isConnected) {
                // this is not the only place where tunnel is disconnected
                // netstack can also close the tunnel on errors
                try { tunnel.setPcap("") } finally { tunnel.disconnect() }
                logEvent(
                    Severity.MEDIUM,
                    "tunnel disconnected",
                    "VPN tunnel disconnected successfully"
                )
            } else {
                Logger.i(LOG_TAG_VPN, "$TAG tunnel already disconnected")
                logEvent(
                    Severity.LOW,
                    "tunnel already disconnected",
                    "VPN tunnel was already disconnected"
                )
            }
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err disconnect tunnel: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "tunnel disconnect failure",
                "Error disconnecting VPN tunnel: ${e.message}"
            )
        }
    }

    private fun newDefaultTransport(url: String): DefaultDNS? {
        val fallbackDns = getDefaultFallbackDns()
        try {
            // when the url is empty, set the default transport to 9.9.9.9, 2620:fe::fe or
            // null based on the value of SKIP_DEFAULT_DNS_ON_INIT
            if (url.isEmpty()) { // empty url denotes default dns set to none (system dns)
                if (SKIP_DEFAULT_DNS_ON_INIT && !persistentState.routeRethinkInRethink) {
                    Logger.i(LOG_TAG_VPN, "$TAG set default dns to null, as url is empty")
                    return null
                }
                Logger.i(LOG_TAG_VPN, "$TAG set default dns to $fallbackDns, as url is empty")
                return Intra.newDefaultDNS(Backend.DNS53, fallbackDns, "")
            }
            val ips: String = getIpString(context, url)
            Logger.d(LOG_TAG_VPN, "$TAG default dns url: $url ips: $ips")
            val res = if (url.contains("http")) {
                Intra.newDefaultDNS(Backend.DOH, url, ips)
            } else {
                // no need to set ips for dns53
                Intra.newDefaultDNS(Backend.DNS53, url, "")
            }
            Logger.i(LOG_TAG_VPN, "$TAG new default dns: $url, $ips, success? ${res != null}")
            return res
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err new default dns($url): ${e.message}", e)
            // most of the android devices have google dns, so add it as default transport
            showDnsFailureNotification(
                context.getString(R.string.settings_default_dns_heading),
                e.message ?: context.getString(R.string.system_dns_connection_failure)
            )
            try {
                Logger.i(LOG_TAG_VPN, "$TAG; fallback; set default dns to $fallbackDns")
                return Intra.newDefaultDNS(Backend.DNS53, fallbackDns, "")
            } catch (e: Exception) {
                Logger.crash(LOG_TAG_VPN, "$TAG err add $fallbackDns dns: ${e.message}", e)
                return null
            }
        }
    }

    private fun getDefaultFallbackDns(): String {
        return try {
            val netDns1 = System.getProperty("net.dns1")
            val netDns2 = System.getProperty("net.dns2")
            if (netDns1?.isNotEmpty() == true && netDns2?.isNotEmpty() == true) {
                "$netDns1,$netDns2"
            } else if (netDns1?.isNotEmpty() == true) {
                netDns1
            } else if (netDns2?.isNotEmpty() == true) {
                netDns2
            } else {
                FALLBACK_DNS_IF_NET_DNS_EMPTY
            }
        } catch (_: Exception) {
            FALLBACK_DNS_IF_NET_DNS_EMPTY
        }
    }

    suspend fun addDefaultTransport(url: String?): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip add default dns")
            return false
        }
        var type = Backend.DNS53
        val fallbackUrl = getDefaultFallbackDns()

        val usingSysDnsAsDefaultDns = isDefaultDnsNone()
        var usingGoos = fallbackUrl.isEmpty() // always false here, as fallbackUrl is not empty
        // make the tun to use goos as default transport if the system dns is set as none in
        // persistent state and not in rinr mode, as in that case the system dns
        if (SET_SYS_DNS_AS_DEFAULT_IFF_LOOPBACK && !persistentState.routeRethinkInRethink) {
            usingGoos = usingSysDnsAsDefaultDns
        }

        // default transport is always sent to Ipn.Exit in the go code and so dns
        // request sent to the default transport will not be looped back into the tunnel
        return try {
            // when the url is empty, set the default transport to fallbackUrl
            if (url.isNullOrEmpty()) {
                Logger.i(LOG_TAG_VPN, "$TAG url empty, set default dns to $type, $fallbackUrl, usingGoos: $usingGoos")
                if (usingGoos) {
                    Intra.addDefaultTransport(tunnel, "", "", "")
                } else {
                    Intra.addDefaultTransport(tunnel, type, fallbackUrl, "")
                }
                return true
            } else if (url.contains("http")) {
                type = Backend.DOH
            }

            val ips: String = getIpString(context, url)
            Intra.addDefaultTransport(tunnel, type, url, ips)
            logEvent(
                Severity.LOW,
                "set default dns",
                "Default DNS set to: $url with IPs: $ips"
            )
            Logger.i(LOG_TAG_VPN, "$TAG default dns set, url: $url ips: $ips, type: $type")
            true
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err new default dns($url): ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "set default dns failed, goos? $usingGoos",
                "Error: ${e.message}"
            )
            // most of the android devices have google dns, so add it as default transport
            showDnsFailureNotification(
                context.getString(R.string.settings_default_dns_heading),
                e.message ?: context.getString(R.string.system_dns_connection_failure)
            )
            return try {
                if (usingGoos) {
                    Logger.i(LOG_TAG_VPN, "$TAG; fallback; set empty default dns, usingGoos: $usingGoos")
                    Intra.addDefaultTransport(tunnel, "", "", "")
                } else {
                    Logger.i(LOG_TAG_VPN, "$TAG; fallback; set default dns to $fallbackUrl")
                    Intra.addDefaultTransport(tunnel, Backend.DNS53, fallbackUrl, "")
                }
                true
            } catch (e: Exception) {
                Logger.e(LOG_TAG_VPN, "$TAG err add $fallbackUrl transport: ${e.message}", e)
                showDnsFailureNotification(
                    context.getString(R.string.settings_default_dns_heading),
                    e.message ?: context.getString(R.string.system_dns_connection_failure)
                )
                false
            }
        }
    }

    private fun isDefaultDnsNone(): Boolean {
        // if none is set then the url will either be empty or will not be one of the default dns
        return persistentState.defaultDnsUrl.isEmpty() ||
                !Constants.DEFAULT_DNS_LIST.any { it.url == persistentState.defaultDnsUrl }
    }

    suspend fun getSystemDns(): String? {
        return try {
            val sysDns = getResolver()?.get(Backend.System)?.addr
            Logger.i(LOG_TAG_VPN, "$TAG get system dns: $sysDns")
            logEvent(
                Severity.LOW,
                "get system dns",
                "System DNS: $sysDns"
            )
            sysDns
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err get system dns: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "get system dns failed",
                "Error: ${e.message}"
            )
            ""
        }
    }

    suspend fun notifyLoopback() {
        val t = persistentState.routeRethinkInRethink
        try {
            Intra.loopback(t)
            Logger.i(LOG_TAG_VPN, "$TAG notify loopback? $t")
            logEvent(
                Severity.LOW,
                "notify loopback",
                "Loopback set to: $t"
            )
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err notify loopback? $t, ${e.message}", e)
        }
    }

    suspend fun setSystemDns(systemDns: List<String?>): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip setting system-dns")
            logEvent(
                Severity.CRITICAL,
                "set system dns failed",
                "Tunnel is not connected"
            )
            return false
        }
        // for Rethink within rethink mode, the system dns is system dns is always set to Ipn.Base
        // in go and so dns request sent to the system dns will be looped back into the tunnel
        return try {
            // convert list to comma separated string, as Intra expects as csv
            val sysDnsStr = systemDns.filter { it?.isNotEmpty() == true }.joinToString(",")
            if (sysDnsStr.isEmpty()) {
                Logger.w(LOG_TAG_VPN, "$TAG skip set system dns; none available")
                logEvent(
                    Severity.MEDIUM,
                    "set system dns skipped",
                    "No system DNS servers available"
                )
                return false
            }
            Logger.i(LOG_TAG_VPN, "$TAG set system dns: $sysDnsStr")
            // no need to send the dnsProxy.port for the below method, as it is not expecting port
            Intra.setSystemDNS(tunnel, sysDnsStr)
            logEvent(
                Severity.LOW,
                "set system dns",
                "System DNS set to: $sysDnsStr"
            )
            true
        } catch (e: Exception) { // this is not expected to happen
            Logger.e(LOG_TAG_VPN, "$TAG set system dns: could not parse: $systemDns", e)
            // remove the system dns, if it could not be set
            dnsTransports().removeResolver(Backend.System)
            logEvent(
                Severity.HIGH,
                "set system dns failed",
                "Error: ${e.message}"
            )
            false
        }
    }

    suspend fun updateLinkAndRoutes(
        tunFd: Long,
        mtu: Int,
        nwMtu: Int,
        proto: Long
    ): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG updateLink: tunnel disconnected, returning")
            logEvent(
                Severity.CRITICAL,
                "update link failed",
                "Tunnel is not connected"
            )
            return false
        }

        Logger.i(LOG_TAG_VPN, "$TAG updateLink with fd(${tunFd}) mtu: $mtu, nwMtu: $nwMtu, proto: $proto")
        return try {
            tunnel.setLinkAndRoutes2(tunFd, mtu.toLong(), nwMtu.toLong(), proto)
            logEvent(
                Severity.LOW,
                "update link",
                "Link and routes updated successfully"
            )
            true
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err update tun: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "update link failed",
                "Error: ${e.message}"
            )
            false
        }
    }

    suspend fun restartTunnel(tunFd: Long, mtu: Int, nwMtu: Int, proto: Long): Boolean = pcapMutex.withLock {
        proxyRecovery().mutate { restartTunnelLocked(tunFd, mtu, nwMtu, proto) }
    }

    private fun restartTunnelLocked(tunFd: Long, mtu: Int, nwMtu: Int, proto: Long): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG restartTunnel: tunnel is not connected, returning")
            logEvent(
                Severity.CRITICAL,
                "restart tunnel failed",
                "Tunnel is not connected"
            )
            return false
        }

        Logger.i(LOG_TAG_VPN, "$TAG restarting tunnel with fd(${tunFd}) mtu: $mtu, nwMtu: $nwMtu, proto: $proto")
        try {
            // Restart replaces the native GTunnel and closes its previous capture sink.
            captureBackendIdentity = Any()
            // Disconnect alone does not synchronously detach the old capture writer.
            tunnel.setPcap("")
            tunnel.restart(tunFd, nwMtu.toLong(), mtu.toLong(), proto)
            logEvent(
                Severity.LOW,
                "restart tunnel",
                "Tunnel restarted successfully"
            )
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG error restarting tunnel: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "restart tunnel failed",
                "Error: ${e.message}"
            )
            return false
        }
    }

    suspend fun setLinkMtu(nwMtu: Int): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG setLinkMtu: tunnel is not connected, returning")
            logEvent(
                Severity.CRITICAL,
                "set link mtu failed",
                "Tunnel is not connected"
            )
            return false
        }

        Logger.i(LOG_TAG_VPN, "$TAG setting link mtu: $nwMtu")
        return try {
            val ok = tunnel.setLinkMtu(nwMtu.toLong())
            if (ok) {
                logEvent(Severity.LOW, "set link mtu", "Link MTU set to: $nwMtu")
            } else {
                Logger.vv(LOG_TAG_VPN, "$TAG set link mtu returned false")
            }
            true
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG error setting link mtu: ${e.message}", e)
            logEvent(
                Severity.CRITICAL,
                "set link mtu failed",
                "Error: ${e.message}"
            )
            false
        }
    }

    /**
     * Updates the DOH server URL for the VPN. If Go-DoH is enabled, DNS queries will be handled in
     * Go, and will not use the Java DoH implementation. If Go-DoH is not enabled, this method has
     * no effect.
     */
    suspend fun updateTun(tunnelOptions: TunnelOptions): Boolean {
        // changes made in connectTunnel()
        if (!tunnel.isConnected) {
            // Adapter is closed.
            Logger.e(LOG_TAG_VPN, "$TAG updateTun: tunnel is not connected, returning")
            logEvent(
                Severity.CRITICAL,
                "update tun failed",
                "Tunnel is not connected"
            )
            return false
        }

        Logger.i(LOG_TAG_VPN, "$TAG received update tun with opts: $tunnelOptions")
        // ok to init again, as updateTun is called to handle edge cases
        initResolverProxiesPcap(tunnelOptions)
        return tunnel.isConnected
    }

    suspend fun setDnsAlg() {
        // set translate to false for dns mode (regardless of setting in dns screen),
        // since apps cannot understand alg ips
        if (appConfig.getBraveMode().isDnsMode()) {
            Logger.i(LOG_TAG_VPN, "$TAG dns mode, set translate to false")
            getRDNSResolver()?.translate(false, false)
            logEvent(
                Severity.LOW,
                "set dns alg",
                "DNS ALG set to: false (dns mode)"
            )
            return
        }

        Logger.i(LOG_TAG_VPN, "$TAG set dns alg: ${persistentState.enableDnsAlg}, split dns: ${persistentState.splitDns}")
        getRDNSResolver()?.translate(persistentState.enableDnsAlg, persistentState.splitDns)
        logEvent(
            Severity.LOW,
            "set dns alg",
            "DNS ALG set to: ${persistentState.enableDnsAlg}, split-dns set to ${persistentState.splitDns}"
        )
    }

    suspend fun setRDNSStamp() {
        try {
            val rl = getRDNS(RethinkBlocklistManager.RethinkBlocklistType.LOCAL)
            if (rl != null) {
                Logger.i(
                    LOG_TAG_VPN,
                    "$TAG set local stamp: ${persistentState.localBlocklistStamp}"
                )
                rl.stamp = persistentState.localBlocklistStamp
            } else {
                Logger.w(LOG_TAG_VPN, "$TAG mode is not local, this should not happen")
            }
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG could not set local stamp: ${e.message}", e)
            resetLocalBlocklistStampFromTunnel()
        }
    }

    private suspend fun resetLocalBlocklistStampFromTunnel() {
        if (isPlayStoreFlavour()) return

        try {
            val rl = getRDNS(RethinkBlocklistManager.RethinkBlocklistType.LOCAL)
            if (rl == null) {
                Logger.i(LOG_TAG_VPN, "$TAG mode is not local, no need to reset local stamp")
                return
            }

            persistentState.localBlocklistStamp =
                rl.stamp ?: "" // throws exception if stamp is invalid
            Logger.i(LOG_TAG_VPN, "$TAG reset local stamp: ${persistentState.localBlocklistStamp}")
        } catch (e: Exception) {
            persistentState.localBlocklistStamp = ""
            Logger.e(LOG_TAG_VPN, "$TAG could not reset local stamp: ${e.message}", e)
        }
    }

    private suspend fun setRDNSLocal() {
        try {
            val stamp: String = persistentState.localBlocklistStamp
            val rdns = getRDNSResolver()
            Logger.i(LOG_TAG_VPN, "$TAG local blocklist stamp: $stamp, rdns? ${rdns != null}")

            val path: String =
                Utilities.blocklistDownloadBasePath(
                    context,
                    Constants.LOCAL_BLOCKLIST_DOWNLOAD_FOLDER_NAME,
                    persistentState.localBlocklistTimestamp
                )
            rdns?.setRdnsLocal(
                path + Constants.ONDEVICE_BLOCKLIST_FILE_TD,
                path + Constants.ONDEVICE_BLOCKLIST_FILE_RD,
                path + Constants.ONDEVICE_BLOCKLIST_FILE_BASIC_CONFIG,
                path + ONDEVICE_BLOCKLIST_FILE_TAG
            )
            rdns?.rdnsLocal?.stamp = stamp
            Logger.i(LOG_TAG_VPN, "$TAG local brave dns object is set with stamp: $stamp")
        } catch (ex: Exception) {
            // Set local blocklist enabled to false and reset the timestamp
            // if there is a failure creating bravedns
            persistentState.blocklistEnabled = false
            // Set local blocklist enabled to false and reset the timestamp to make sure
            // user is prompted to download blocklists again on the next try
            persistentState.localBlocklistTimestamp = Constants.INIT_TIME_MS
            Logger.e(LOG_TAG_VPN, "$TAG could not set local-brave dns: ${ex.message}", ex)
        }
    }

    companion object {

        private const val TAG = "TunAdapter;"

        // if the default dns is set to none then no need to set the system dns as default,
        // set it as empty or null, which was the behaviour before v055a
        private const val SKIP_DEFAULT_DNS_ON_INIT = true

        // on system dns changes, set the system dns if default dns is none and loopback is true
        private const val SET_SYS_DNS_AS_DEFAULT_IFF_LOOPBACK = true

        fun getIpString(context: Context?, url: String?): String {
            if (url.isNullOrEmpty()) return ""

            val res: Resources? = context?.resources
            val urls: Array<out String>? = res?.getStringArray(R.array.urls)
            val ips: Array<out String>? = res?.getStringArray(R.array.ips)
            if (urls == null) return ""
            for (i in urls.indices) {
                // either the url is a substring of urls[i] or urls[i] is a substring of url
                if ((url.contains(urls[i])) || (urls[i].contains(url))) {
                    if (ips != null) return ips[i]
                }
            }
            return ""
        }

        fun setLogLevel(l1: Int, l2: Int = Logger.uiLogLevel.toInt(), includeFileTrace: Boolean) {
            // 0 - very verbose, 1 - verbose, 2 - debug, 3 - info, 4 - warn, 5 - error, 6 - stacktrace, 7 - user, 8 - none
            // from UI, if none is selected, set the log level to 7 (user), usr will send only
            // user notifications
            // there is no user level shown in UI, so if the user selects none, set the log level
            // to 8 (none)
            val goLogLevel = if (l1 == 7) 8 else l1
            val consoleLogLevel = if (l2 == 7) 8 else l2
            // depth to include the file trace, 9 - max, 0 - min
            val depth = if (includeFileTrace) 9 else 0
            Intra.logLevel(goLogLevel, consoleLogLevel, depth)
            Logger.i(LOG_TAG_VPN, "$TAG set go-log level: $l1, $l2, $depth")
        }

        suspend fun printStack(): String {
            // where=0: stdout, where=1: console (no bytes returned by Go),
            // any other value: returns goroutine stacks as bytes.
            val where = 2
            return withContext(Dispatchers.IO) {
                try {
                    val bytes = Intra.printStack(where)
                    if (bytes == null || bytes.isEmpty()) {
                        Logger.w(LOG_TAG_VPN, "$TAG print stack: null or empty")
                        return@withContext ""
                    }
                    // The buffer may be zero-padded at the tail; trim trailing null bytes.
                    val end = bytes.indexOfLast { it != 0.toByte() }
                    if (end < 0) {
                        Logger.w(LOG_TAG_VPN, "$TAG print stack: buffer entirely zero-padded")
                        return@withContext ""
                    }
                    val content = bytes.copyOfRange(0, end + 1)
                    Logger.i(LOG_TAG_VPN, "$TAG print stack: ${content.size} bytes (buffer=${bytes.size})")
                    String(content, Charsets.UTF_8)
                } catch (e: Exception) {
                    Logger.e(LOG_TAG_VPN, "$TAG err print stack: ${e.message}")
                    ""
                }
            }
        }

        fun getGoMetrics(): GoMetrics? {
            return try {
                val stat = Intra.goMet()
                Logger.i(LOG_TAG_VPN, "$TAG net stat: $stat")
                stat
            } catch (e: Exception) {
                Logger.e(LOG_TAG_VPN, "$TAG err getting net stat: ${e.message}")
                null
            }
        }
    }

    suspend fun p50(id: String): Long {
        try {
            val transport = getResolver()?.get(id)
            return transport?.p50() ?: -1L
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err p50($id): ${e.message}")
        }
        return -1L
    }

    internal suspend fun getResolver(): DNSResolver? {
        try {
            if (!tunnel.isConnected) {
                Logger.i(LOG_TAG_VPN, "$TAG no tunnel, skip get resolver")
                return null
            }
            return tunnel.resolver
        } catch (e: Exception) {
            Logger.crash(LOG_TAG_VPN, "$TAG err get resolver: ${e.message}", e)
        }
        return null
    }

    private suspend fun getRDNSResolver(): DNSResolver? {
        try {
            if (!tunnel.isConnected) {
                Logger.w(LOG_TAG_VPN, "$TAG no tunnel, skip get resolver")
                return null
            }
            return tunnel.resolver
        } catch (e: Exception) {
            Logger.crash(LOG_TAG_VPN, "$TAG err get resolver: ${e.message}", e)
        }
        return null
    }

    internal suspend fun getProxies(): Proxies? {
        try {
            if (!tunnel.isConnected) {
                Logger.w(LOG_TAG_VPN, "$TAG no tunnel, skip get proxies")
                return null
            }
            val px = tunnel.proxies
            return px
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err get proxies: ${e.message}", e)
        }
        return null
    }

    suspend fun getSupportedIpVersion(proxyId: String): Pair<Boolean, Boolean> = wireguardHopController.getSupportedIpVersion(proxyId)

    suspend fun isSplitTunnelProxy(proxyId: String, pair: Pair<Boolean, Boolean>): Boolean = wireguardHopController.isSplitTunnelProxy(proxyId, pair)

    suspend fun initiateWgPing(proxyId: String) = wireguardHopController.initiateWgPing(proxyId)

    private val proxyGeneration = java.util.concurrent.atomic.AtomicLong()

    fun invalidateProxyProbes() { proxyGeneration.incrementAndGet() }
    fun isProxyProbeGenerationCurrent(generation: Long): Boolean = generation == proxyGeneration.get()

    private fun hasActiveOverlay(): Boolean = WireguardManager.isAnyWgActive() || RpnProxyManager.isRpnActive()

    suspend fun getActiveProxiesIpAndMtu(): BraveVPNService.OverlayNetworks = kotlinx.coroutines.coroutineScope {
        val generation = proxyGeneration.get()
        val active = hasActiveOverlay()
        val proxies = getProxies() ?: return@coroutineScope BraveVPNService.OverlayNetworks(failOpen = !active, proxyGeneration = generation)
        val mtu = proxyMtu(proxies)
        if (!active) return@coroutineScope BraveVPNService.OverlayNetworks(failOpen = true, mtu = mtu, proxyGeneration = generation)
        val results = activeProxyRouters(proxies).map { (id, router) ->
            async { reachesPerFamily(generation, id, router) }
        }.map { it.await() }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        // The service discards stale generations inside its serializer and reruns the
        // conflated refresh actor, without cancelling that actor for an ordinary update.
        BraveVPNService.OverlayNetworks(results.any { it.first }, results.any { it.second },
            failOpen = false, mtu = mtu, proxyGeneration = generation)
    }

    // Native router methods declare Exception; cancellation must remain structured.
    @Suppress("TooGenericExceptionCaught")
    private fun proxyMtu(proxies: Proxies): Int = try {
        proxies.router().mtu().toInt()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w(LOG_TAG_VPN, "$TAG cannot read proxy MTU", error)
        Int.MAX_VALUE
    }

    @Suppress("TooGenericExceptionCaught") // Generated native lookup can fail with Exception.
    private suspend fun activeProxyRouters(proxies: Proxies): List<Pair<String, com.celzero.firestack.backend.Router>> {
        val routers = mutableListOf<Pair<String, com.celzero.firestack.backend.Router>>()
        WireguardManager.getActiveConfigs().forEach { config ->
            val id = ID_WG_BASE + config.getId()
            try { proxies.getProxy(id)?.router()?.let { routers.add(id to it) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { Logger.w(LOG_TAG_VPN, "$TAG missing active proxy $id", error) }
        }
        if (RpnProxyManager.isRpnActive()) {
            RpnProxyManager.getEnabledConfigs().forEach { config ->
                val key = if (config.key.contains(AUTO_SERVER_ID, true)) "" else config.key
                getWinByKey(key)?.router()?.let { routers.add("rpn:$key" to it) }
            }
        }
        return routers
    }

    private suspend fun reachesPerFamily(generation: Long, id: String,
        router: com.celzero.firestack.backend.Router): Pair<Boolean, Boolean> = kotlinx.coroutines.coroutineScope {
        val v4 = async { nativeProbes.probe("$generation:$id:4") { router.reaches(persistentState.pingv4Ips) } }
        val v6 = async { nativeProbes.probe("$generation:$id:6") { router.reaches(persistentState.pingv6Ips) } }
        Pair(v4.await(), v6.await())
    }

    suspend fun onLowMemory() {
        val limitBytes: Long = persistentState.goMaxMemory
        Intra.lowMem(limitBytes)
        logEvent(Severity.MEDIUM, "set low-mem", "set memory limit to $limitBytes")
        Logger.i(LOG_TAG_VPN, "$TAG set Intra.lowMem() limit to $limitBytes")
    }

    suspend fun setDialStrategy(
        mode: Int = persistentState.dialStrategy,
        retry: Int = persistentState.retryStrategy,
        tcpKeepAlive: Boolean = persistentState.tcpKeepAlive,
        timeoutSec: Int = persistentState.dialTimeoutSec,
        bufferSize: Int = persistentState.socketBufferSizeBytes
    ) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set dial strategy")
            logEvent(Severity.CRITICAL, "dial strategy", "cannot set dial strategy, tunnel not connected")
            return
        }
        try {
            Settings.setDialerOpts(mode, retry, bufferSize, timeoutSec, tcpKeepAlive)
            Logger.i(
                LOG_TAG_VPN,
                "$TAG set dial strategy: $mode, retry: $retry, tcpKeepAlive: $tcpKeepAlive, timeout: $timeoutSec, bufSize: $bufferSize"
            )
            logEvent(
                Severity.LOW,
                "dial strategy",
                "set dial strategy to: mode=$mode, retry=$retry, tcpKeepAlive=$tcpKeepAlive, timeout=$timeoutSec, bufSize: $bufferSize"
            )
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err set dial strategy: ${e.message}", e)
            logEvent(Severity.HIGH, "dial strategy", "error setting dial strategy: ${e.message}")
        }
    }

    suspend fun setTransparency(eim: Boolean = persistentState.endpointIndependence) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip transparency")
            logEvent(Severity.CRITICAL, "transparency", "cannot set transparency, tunnel not connected")
            return
        }
        if (!isAtleastS()) {
            Intra.transparency(false, false)
            Logger.i(LOG_TAG_VPN, "$TAG Android version is less than S, set transparency: false")
            logEvent(Severity.LOW, "transparency", "android version < S, set transparency to false")
            return
        }
        // set both endpoint independent mapping and endpoint independent filtering
        // as a single value, as for the user is concerned, it is a single setting
        Intra.transparency(eim, eim)
        Logger.i(LOG_TAG_VPN, "$TAG set transparency: $eim")
        logEvent(Severity.LOW, "transparency", "set transparency to: $eim")
    }

    suspend fun undelegatedDomains(useSystemDns: Boolean = persistentState.useSystemDnsForUndelegatedDomains) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip undelegated domains")
            logEvent(Severity.CRITICAL, "undeletegated domains", "cannot set undelegated domains, tunnel not connected")
            return
        }
        try {
            Intra.undelegatedDomains(useSystemDns)
            Logger.i(LOG_TAG_VPN, "$TAG undelegated domains: $useSystemDns")
            logEvent(Severity.LOW, "undelegated domains", "set undelegated domains to use system dns: $useSystemDns")
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err undelegated domains: ${e.message}", e)
            logEvent(Severity.HIGH, "undelegated domains", "error setting undelegated domains: ${e.message}")
        }
    }

    suspend fun getRpnProps(rpnType: RpnProxyManager.RpnType): Pair<RpnProxyManager.RpnProps?, String?> = rpnController.getRpnProps(rpnType)

    suspend fun getRpnLocations(rpnType: RpnProxyManager.RpnType): Pair<RpnServers?, String?> = rpnController.getRpnLocations(rpnType)

    suspend fun getRpnClientInfoById(id: String): Client? = rpnController.getRpnClientInfoById(id)

    suspend fun getWgClientInfoById(id: String): Client? = wireguardHopController.getWgClientInfoById(id)

    suspend fun testRpnProxy(): Boolean = rpnController.testRpnProxy()

    suspend fun getEntitlementDetails(prevBytes: ByteArray?, deviceId: String): RpnEntitlement? = rpnController.getEntitlementDetails(prevBytes, deviceId)

    suspend fun registerAndFetchWinIfNeeded(prevBytes: ByteArray? = null, deviceId: String): ByteArray? = rpnController.registerAndFetchWinIfNeeded(prevBytes, deviceId)

    suspend fun registerAndFetchWinIfNeeded(prevBytes: ByteArray?, stateBytes: ByteArray?, deviceId: String): ByteArray? = rpnController.registerAndFetchWinIfNeeded(prevBytes, stateBytes, deviceId)

    internal fun constructRpnOps(): RpnOps = rpnController.constructRpnOps()

    suspend fun addRpnDns(id: String) = rpnController.addRpnDns(id)

    internal suspend fun addRpnProxyDns(id: String) = rpnController.addRpnProxyDns(id)

    suspend fun refreshRpnProxy(id: String): Boolean = rpnController.refreshRpnProxy(id)

    suspend fun reconnectRpnProxy(id: String): Boolean = rpnController.reconnectRpnProxy(id)

    suspend fun isWinRegistered(): Boolean = rpnController.isWinRegistered()

    /**
     * Returns the proxy ID of the current WIN proxy as reported by the tunnel
     * (i.e. tunnel.proxies.rpn().win().id()).  Callers should use this instead
     * of constructing a hardcoded "rpnw**" string so that stats / status
     * lookups always target the real, live proxy entry.
     * Returns null when the tunnel is not connected or win is not registered.
     */
    suspend fun getWinProxyId(): String? = rpnController.getWinProxyId()

    suspend fun getWinIdentifier(): String? = rpnController.getWinIdentifier()

    suspend fun getWinByKey(key: String): Proxy? = rpnController.getWinByKey(key)

    suspend fun getActiveWinKidsProxies(): Set<String> = rpnController.getActiveWinKidsProxies()

    suspend fun initiateRpnPing(id: String): Boolean = rpnController.initiateRpnPing(id)

    suspend fun getWinExpiryTs(): Long? = rpnController.getWinExpiryTs()

    suspend fun updateWin(): ByteArray? = rpnController.updateWin()

    suspend fun onRpnOptsChange() = rpnController.onRpnOptsChange()

    suspend fun stopRpnProxy(): Boolean = rpnController.stopRpnProxy()

    suspend fun addNewWinServer(key: String): Pair<Boolean, String> = rpnController.addNewWinServer(key)

    internal suspend fun addNewWinServerLocked(key: String, isCurrent: suspend () -> Boolean = { true }): Pair<Boolean, String> = rpnController.addNewWinServerLocked(key, isCurrent)

    suspend fun handleOnRpnAddedOrUpdated(id: String) = rpnController.handleOnRpnAddedOrUpdated(id)

    suspend fun handleOnProxyRemoved(id: String): Boolean {
        // for now, it's enough to remove the dns transport, the hop is automatically taken
        // care in the tunnel when the proxy is removed.
        // takes care of both rpn and wg proxies as the remove call is based on proxy id
        return removeResolver(id)
    }

    suspend fun handleRpnHop(hopId: String, configChanged: Boolean = false): Pair<Boolean, String> = rpnController.handleRpnHop(hopId, configChanged)

    internal suspend fun handleRpnHopLocked(hopId: String, configChanged: Boolean): Pair<Boolean, String> = rpnController.handleRpnHopLocked(hopId, configChanged)

    internal suspend fun addRpnHop(hopId: String): Pair<Boolean, String> = rpnController.addRpnHop(hopId)

    suspend fun removeWinServer(key: String): Pair<Boolean, String> = rpnController.removeWinServer(key)

    internal suspend fun removeWinServerLocked(key: String): Pair<Boolean, String> = rpnController.removeWinServerLocked(key)

    suspend fun getActiveEntitlement(): RpnEntitlement? = rpnController.getActiveEntitlement()

    suspend fun unregisterWin(): Boolean = rpnController.unregisterWin()

    suspend fun setRpnAutoMode(): Boolean = rpnController.setRpnAutoMode()

    suspend fun isProxyReachable(proxyId: String, csv: String): Boolean = rpnController.isProxyReachable(proxyId, csv)

    suspend fun isRpnReachable(csv: String): Boolean = rpnController.isRpnReachable(csv)

    suspend fun registerSeProxyIfNeeded() = rpnController.registerSeProxyIfNeeded()

    suspend fun setFloodWgMode() = wireguardHopController.setFloodWgMode()

    suspend fun unregisterSeProxyIfNeeded() = rpnController.unregisterSeProxyIfNeeded()

    suspend fun setExperimentalWireGuardSettings(value: Boolean = persistentState.nwEngExperimentalFeatures) = wireguardHopController.setExperimentalWireGuardSettings(value)

    suspend fun setAutoDialsParallel(value: Boolean = persistentState.autoDialsParallel) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set auto dial option")
            logEvent(
                Severity.CRITICAL,
                "Set auto dials parallel failed",
                "Failed to set auto dials parallel to $value: no tunnel"
            )
            return
        }
        try {
            Settings.setAutoDialsParallel(value)
            Logger.i(LOG_TAG_VPN, "$TAG set auto dial parallel as $value")
            logEvent(
                Severity.LOW,
                "Set auto dials parallel",
                "Set auto dials parallel to $value"
            )
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err set auto dial: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "Set auto dials parallel failed",
                "Failed to set auto dials parallel to $value: ${e.message}"
            )
        }
    }

    suspend fun setAutoMode() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set auto mode")
            logEvent(
                Severity.CRITICAL,
                "Set auto mode failed",
                "Failed to set auto mode: no tunnel"
            )
            return
        }
        try {
            val retryStrategy = RetryStrategies.fromInt(persistentState.retryStrategy)
            if (retryStrategy == null) {
                Logger.w(LOG_TAG_VPN, "$TAG invalid retry strategy: ${persistentState.retryStrategy}, no-op set auto mode")
                return
            }
            val dialStrategy = DialStrategies.fromInt(persistentState.dialStrategy)
            if (dialStrategy == null) {
                Logger.w(LOG_TAG_VPN, "$TAG invalid dial strategy: ${persistentState.dialStrategy}, no-op set auto mode")
                return
            }

            // proxy + none -> remote
            // proxy + other retry -> hybrid
            // all other dial strategies -> local
            var modeName = "Settings.AutoModeLocal"
            val mode = if (dialStrategy == DialStrategies.TCP_PROXY) {
                if (retryStrategy == RetryStrategies.RETRY_NEVER) {
                    modeName = "Settings.AutoModeRemote"
                    Settings.AutoModeRemote
                } else {
                    modeName = "Settings.AutoModeHybrid"
                    Settings.AutoModeHybrid
                }
            } else {
                Settings.AutoModeLocal
            }

            Settings.setAutoMode(mode)
            Logger.i(LOG_TAG_VPN, "$TAG set auto mode: $mode")
            logEvent(
                Severity.LOW,
                "Set auto mode",
                "Set auto mode to $modeName (dial: ${dialStrategy.name}, retry: ${retryStrategy.name})"
            )
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err set auto mode: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "Set auto mode failed",
                "Failed to set auto mode: ${e.message}"
            )
        }
    }

    suspend fun createHop(origin: String, hop: String): Pair<Boolean, String> = wireguardHopController.createHop(origin, hop)

    internal suspend fun createHopLocked(origin: String, hop: String): Pair<Boolean, String> = wireguardHopController.createHopLocked(origin, hop)

    suspend fun addMultipleDnsAsPlus() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG; smart-dns; no tunnel, skip set multi dns as plus")
            return
        }

        applySmartDnsProfile()
        Logger.vv(LOG_TAG_VPN, "$TAG smart-dns; add multiple doh & dots")
        // DoH endpoints
        val dohList = appConfig.getAllDefaultDoHEndpoints()
        dohList.forEach { doh ->
            try {
                var url: String? = null
                url = doh.dohURL
                // default transport-id(Plus), append index & individual id with this
                val id = Backend.Plus + DOH_INDEX + doh.id

                val ips = com.bernaferrari.bravedns.data.DnsBootstrapAddresses.parse(doh.bootstrapIps)
                    ?.ifEmpty { getIpString(context, url) }
                    ?: throw IllegalArgumentException("Invalid DNS bootstrap IP addresses")
                if (ips.isEmpty()) {
                    Logger.i(LOG_TAG_VPN, "$TAG smart-dns; ips empty for $url, skip adding to plus doh")
                    return@forEach
                }
                // change the url from https to http if the isSecure is false
                if (!doh.isSecure) {
                    Logger.d(LOG_TAG_VPN, "$TAG smart-dns; changing url from https to http for $url")
                }
                url = dohTransportUrl(url, doh.isSecure)
                // add replaces the existing transport with the same id if successful
                // so no need to remove the transport before adding
                Intra.addDoHTransport(tunnel, id, url, ips)
                Logger.i(
                    LOG_TAG_VPN, "$TAG smart-dns; new doh: $id (${doh.dohName}), url: $url, ips: $ips"
                )
            } catch (e: Exception) {
                Logger.e(LOG_TAG_VPN, "$TAG smart-dns; err add DoH: ${e.message}", e)
                logEvent(Severity.CRITICAL, "Smart DNS transports added", "Error adding DoH transports to Plus: ${e.message}")
            }
        }

        // DoT endpoints
        val dots = appConfig.getAllDefaultDoTEndpoints()
        dots.forEach { dot ->
            // default transport-id(Plus), append index & individual id with this
            val id = Backend.Plus + DOT_INDEX + dot.id
            var url: String? = null
            try {
                url = dot.url
                // skip mullvad dots
                if (url.contains("mullvad.net") || url.contains("mullvad.org")) {
                    return@forEach
                }
                // if tls is present, remove it and pass it to getIpString
                val ips: String = getIpString(context, dotLookupHost(url))
                if (ips.isEmpty()) {
                    Logger.i(LOG_TAG_VPN, "$TAG smart-dns; ips empty for $url, skip adding")
                    return@forEach
                }
                if (dot.isSecure && !url.startsWith("tls")) {
                    Logger.d(LOG_TAG_VPN, "$TAG smart-dns; adding tls to url for $url")
                }
                url = dotTransportUrl(url, dot.isSecure)
                // add replaces the existing transport with the same id if successful
                // so no need to remove the transport before adding
                Intra.addDoTTransport(tunnel, id, url, ips)
                Logger.i(LOG_TAG_VPN, "$TAG smart-dns; new dot: $id (${dot.name}), url: $url, ips: $ips")
            } catch (e: Exception) {
                Logger.e(LOG_TAG_VPN, "$TAG smart-dns; dot failure, url: $url", e)
                logEvent(Severity.CRITICAL, "Smart DNS transports added", "Error adding DoT transports to Plus: ${e.message}")
            }
        }
        logEvent(
            Severity.LOW,
            "Smart DNS transports added",
            "Added ${dohList.size} DoH and ${dots.size} DoT transports to Plus"
        )
        Logger.v(LOG_TAG_VPN, "$TAG smart-dns; done")
    }

    suspend fun getPlusResolvers(): List<String> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_VPN, "$TAG no tunnel, skip get plus resolvers")
            return emptyList()
        }
        return try {
            val plusResolvers = tunnel.resolver.getMult(Backend.Plus)
            val resolvers = plusResolvers.liveTransports()?.split(",")?.map { it.trim() }
            Logger.i(LOG_TAG_VPN, "$TAG plus resolvers: $resolvers")
            resolvers ?: emptyList()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err get plus resolvers: ${e.message}")
            emptyList()
        }
    }

    suspend fun getPlusTransportById(id: String): DNSTransport? {
        if (!tunnel.isConnected) {
            Logger.w(LOG_TAG_VPN, "$TAG no tunnel, skip get plus transport by id")
            return null
        }
        return try {
            val transport = tunnel.resolver.getMult(Backend.Plus).get(id)
            Logger.d(LOG_TAG_VPN, "$TAG get plus transport by id($id): ${transport.addr}")
            transport
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG err get plus transport by id($id): ${e.message}")
            null
        }
    }

    fun performConnectivityCheck(controller: Controller, id: String, addrPort: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip connectivity check")
            return false
        }
        try {
            val dummyAddrPort = "10.111.222.10:53"
            val router = Intra.controlledRouter(controller, id, dummyAddrPort)
            val res = router.reaches(addrPort)
            Logger.i(LOG_TAG_VPN, "$TAG connectivity check, id($id) for addrPort($addrPort): $res")
            return res
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err; connectivity check: ${e.message}", e)
        }
        return false
    }

    fun performAutoConnectivityCheck(controller: Controller, id: String, mode: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip auto connectivity check")
            return false
        }
        try {
            val dummyAddrPort = "10.111.222.11:53"
            val router = Intra.controlledRouter(controller, id, dummyAddrPort)
            val res = router.reaches(mode)
            Logger.i(LOG_TAG_VPN, "$TAG auto connectivity check, id($id) for mode($mode): $res")
            return res
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err; auto connectivity check: ${e.message}")
        }
        return false
    }

    private var smartDnsControllerOrNull: SmartDnsProfileController? = null
    private fun smartDnsController(): SmartDnsProfileController = synchronized(this) {
        smartDnsControllerOrNull ?: run {
            persistentState.claimSmartDnsStatus(this)
            SmartDnsProfileController(
            scope = externalScope,
            desired = { SmartDnsProfile.fromValue(persistentState.smartDnsProfile) },
            smartEnabled = appConfig::isSmartDnsEnabled,
            ownsSession = { tunnel.isConnected },
            install = { SmartDnsStrategy.apply(it.value) },
            refresh = { checkNotNull(getResolver()) { "DNS resolver unavailable" }.refresh() },
            publish = { persistentState.publishSmartDnsStatus(this, it) },
            failure = { Logger.e(LOG_TAG_VPN, "$TAG cannot apply Smart DNS profile", it) },
        ).also { smartDnsControllerOrNull = it }
        }
    }

    suspend fun applySmartDnsProfile() = smartDnsController().apply()

    fun tunMtu(): Int {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip tun mtu")
            return 0
        }
        return try {
            val mtu = tunnel.mtu()
            Logger.i(LOG_TAG_VPN, "$TAG tun mtu: $mtu")
            mtu
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err tun mtu: ${e.message}", e)
            0
        }
    }

    fun crashTun(type: Long) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip crash tun")
            return
        }
        try {
            // 0: default, 1: don't panic
            // 0: will crash, gowtf
            // 1: won't crash, send it to console
            // 2: will crash, send it to console
            val afterMs = 1000L
            Intra.crash(type, afterMs)
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG err crash tun: ${e.message}", e)
        }
    }

    internal fun logEvent(severity: Severity, msg: String, details: String) {
        eventLogger.log(EventType.TUN_UPDATE, severity, msg, EventSource.VPN, false, details)
    }

    internal fun ui(f: suspend () -> Unit) {
        externalScope.launch(Dispatchers.Main) { f() }
    }
}
