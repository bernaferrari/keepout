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
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService.NOTIFICATION_SERVICE
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.ProxyEndpoint
import com.bernaferrari.bravedns.database.Severity
import com.bernaferrari.bravedns.service.BraveVPNService.Companion.NW_ENGINE_NOTIFICATION_ID
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.ProxyManager
import com.bernaferrari.bravedns.service.ProxyManager.ID_WG_BASE
import com.bernaferrari.bravedns.service.WireguardManager
import com.bernaferrari.bravedns.ui.HomeScreenActivity
import com.bernaferrari.bravedns.util.Constants.Companion.UNSPECIFIED_IP_IPV4
import com.bernaferrari.bravedns.util.Constants.Companion.UNSPECIFIED_IP_IPV6
import com.bernaferrari.bravedns.util.UIUtils.getAccentColor
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.isAtleastO
import com.bernaferrari.bravedns.util.Utilities.showToastUiCentered
import com.bernaferrari.bravedns.wireguard.Config
import com.bernaferrari.bravedns.wireguard.WgHopManager
import com.celzero.firestack.backend.Client
import com.celzero.firestack.backend.Proxies
import com.celzero.firestack.backend.Proxy
import com.celzero.firestack.intra.Intra
import com.celzero.firestack.intra.Tunnel
import java.net.URI
import java.net.URLEncoder



/**
 * Focused WireguardHopController collaborator extracted from GoVpnAdapter.
 */
private fun rethrowIfCancellation(error: Exception) {
    if (error is kotlinx.coroutines.CancellationException) throw error
}

internal fun redactProxyUrlCredentials(rawUrl: String): String {
    val schemeEnd = rawUrl.indexOf("://")
    if (schemeEnd < 0) return rawUrl
    val authorityStart = schemeEnd + 3
    val authorityEnd = rawUrl.indexOf('/', authorityStart).takeIf { it >= 0 } ?: rawUrl.length
    val authority = rawUrl.substring(authorityStart, authorityEnd)
    if ('@' !in authority) return rawUrl
    return rawUrl.replaceRange(authorityStart, authorityEnd, authority.substringAfterLast('@'))
}

@Suppress("TooManyFunctions", "TooGenericExceptionCaught", "LargeClass")
internal class GoWireguardHopController(private val host: GoVpnAdapter) {
    companion object {
        private const val TAG = "TunAdapter;"
    }

    private val tunnel: Tunnel
        get() = host.tunnel

    private fun proxyRecovery(): ProxyRecoveryCoordinator = host.proxyRecovery()

    private fun logEvent(severity: Severity, msg: String, details: String) = host.logEvent(severity, msg, details)

    private val context: Context
        get() = host.context

    private val persistentState: PersistentState
        get() = host.persistentState

    private val appConfig: AppConfig
        get() = host.appConfig

    private val installProxyDns: (Tunnel, Proxy) -> Unit
        get() = host.installProxyDns

    private suspend fun getProxies(): Proxies? = host.getProxies()

    private suspend fun removeResolver(id: String): Boolean = host.removeResolver(id)

    private fun showDnsFailureToast(url: String) = host.showDnsFailureToast(url)

    private fun showDnsFailureNotification(dnsType: String, message: String) = host.showDnsFailureNotification(dnsType, message)

    private fun ui(f: suspend () -> Unit) = host.ui(f)

    private fun wgRecoveryPolicy(id: Int): ProxyNetworkPolicy? = host.wgRecoveryPolicy(id)


    suspend fun setSocks5Proxy(
        tunProxyMode: AppConfig.TunProxyMode,
        userName: String?,
        password: String?,
        ipAddress: String?,
        port: Int
    ) {
        try {
            val url = constructSocks5ProxyUrl(userName, password, ipAddress, port)
            if (url.isEmpty()) {
                Logger.e(LOG_TAG_VPN, "$TAG connect-tunnel: err empty socks5 url")
                return
            }
            val id =
                if (tunProxyMode.isTunProxyOrbot()) {
                    ProxyManager.ID_ORBOT_BASE
                } else {
                    ProxyManager.ID_S5_BASE
                }
            val res = getProxies()?.addProxy(id, url)
            Logger.i(LOG_TAG_VPN, "$TAG socks5 set ($id): $ipAddress:$port, auth=${!userName.isNullOrEmpty()}, success? ${res != null}")
            logEvent(
                Severity.LOW,
                "set socks5 proxy",
                "set socks5 proxy $userName@$ipAddress:$port"
            )
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(
                LOG_TAG_VPN,
                "$TAG connect-tunnel: err start proxy $userName@$ipAddress:$port",
                e
            )
            logEvent(
                Severity.HIGH,
                "set socks5 proxy error",
                "error setting socks5 proxy $userName@$ipAddress:$port, reason: ${e.message}"
            )
        }
    }

    fun constructSocks5ProxyUrl(
        userName: String?,
        password: String?,
        ipAddress: String?,
        port: Int
    ): String {
        try {
            // socks5://<username>:<password>@<ip>:<port>
            // convert string to url
            val proxyUrl = StringBuilder()
            proxyUrl.append("socks5://")
            if (!userName.isNullOrEmpty()) {
                val encUser = URLEncoder.encode(userName, Charsets.UTF_8.name()).replace("+", "%20")
                proxyUrl.append(encUser)
                if (!password.isNullOrEmpty()) {
                    val encPass = URLEncoder.encode(password, Charsets.UTF_8.name()).replace("+", "%20")
                    proxyUrl.append(":")
                    proxyUrl.append(encPass)
                }
                proxyUrl.append("@")
            }
            proxyUrl.append(ipAddress?.let(::bracketIpv6Host))
            proxyUrl.append(":")
            proxyUrl.append(port)
            return URI.create(proxyUrl.toString()).toASCIIString()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err construct sock5 url: ${e.message}")
        }
        return ""
    }

    fun showWireguardFailureToast(message: String) {
        ui { showToastUiCentered(context.applicationContext, message, Toast.LENGTH_LONG) }
    }

    suspend fun setWireguardTunnelModeIfNeeded(tunProxyMode: AppConfig.TunProxyMode) {
        if (!tunProxyMode.isTunProxyWireguard()) return

        val wgConfigs: List<Config> = WireguardManager.getActiveConfigs()
        if (wgConfigs.isEmpty()) {
            Logger.i(LOG_TAG_VPN, "$TAG no active wg-configs found")
            return
        }
        // re-order the configs so that hops are added first
        val hops = WgHopManager.getAllHop()
        Logger.d(LOG_TAG_VPN, "$TAG total active proxies: ${wgConfigs.size}")
        // separate the id, hop has WG1 where id is 1
        val hopIds = hops.map { it.removePrefix(ID_WG_BASE).toIntOrNull() }
        val hopConfigs = wgConfigs.filter { it.getId() in hopIds }
        val nonHopConfigs = wgConfigs.filter { it.getId() !in hopIds }
        Logger.i(LOG_TAG_VPN, "$TAG added wireguards with hops: ${hopConfigs.size}")
        // add hop wireguard first
        hopConfigs.forEach {
            val id = ID_WG_BASE + it.getId()
            addWgProxy(id)
        }
        Logger.i(LOG_TAG_VPN, "$TAG added wireguards without hops: ${nonHopConfigs.size}")
        nonHopConfigs.forEach {
            val id = ID_WG_BASE + it.getId()
            addWgProxy(id)
        }
    }

    suspend fun addHopIfAny(origin: String) {
        // assumption: by this time the add call should have happened
        val hop = WgHopManager.getHop(origin)
        if (hop.isEmpty()) {
            Logger.i(LOG_TAG_VPN, "$TAG no hop found for $origin")
            return
        }
        try {
            tunnel.proxies.hop(hop, origin)
            logEvent(Severity.LOW, "set hop", "set hop for $origin -> $hop")
            Logger.i(LOG_TAG_VPN, "$TAG new hop for $origin -> $hop")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err setting hop for $origin -> $hop; ${e.message}")
            showHopFailureNotification(origin, hop, err = e.message)
            logEvent(Severity.HIGH, "set hop error", "error setting hop for $origin -> $hop, reason: ${e.message}")
        }
    }

    suspend fun hopStatus(src: String, hop: String): Pair<Int?, String> {
        return try {
            val status = tunnel.proxies.getProxy(src).router().via().status()
            Logger.v(LOG_TAG_VPN, "$TAG hop $src -> $hop; status: $status")
            Pair(status, "")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_VPN, "$TAG hop failing for $src -> $hop; ${e.message}")
            Pair(null, e.message ?: "failure")
        }
    }

    suspend fun removeHop(src: String): Pair<Boolean, String> = proxyRecovery().mutate { removeHopLocked(src) }

    suspend fun removeHopLocked(src: String): Pair<Boolean, String> {
        var err = ""
        try {
            tunnel.proxies.hop("", src)
            Logger.i(LOG_TAG_VPN, "$TAG removed hop for $src -> empty")
            logEvent(Severity.LOW, "remove hop", "removed hop for $src")
            return Pair(true, context.getString(R.string.config_add_success_toast))
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err removing hop: $src -> empty; ${e.message}")
            err = e.message ?: "err removing hop"
            logEvent(Severity.HIGH, "remove hop error", "error removing hop for $src, reason: $err")
        }
        return Pair(false, err)
    }

    suspend fun testHop(src: String, hop: String): Pair<Boolean, String?> {
        // returns empty on success, err msg on failure
        val s = tunnel.proxies.testHop(hop, src)
        val res = s.isNullOrEmpty()
        val err = s
        if (!res) {
            Logger.w(LOG_TAG_VPN, "$TAG err testing hop: $src -> $hop; $s")
        } else {
            Logger.i(LOG_TAG_VPN, "$TAG test hop success: $src -> $hop")
        }
        return Pair(res, err)
    }

    fun showHopFailureNotification(src: String, hop: String, err: String? = "") {
        val notifChannelId = "hop_failure_channel"
        ui {
            val notificationManager =
                context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager

            if (isAtleastO()) {
                val channelName = context.getString(R.string.hop_failure_notification_title)
                val importance = NotificationManager.IMPORTANCE_DEFAULT
                val channel = NotificationChannel(notifChannelId, channelName, importance)
                notificationManager.createNotificationChannel(channel)
            }
            val msg = context.getString(
                R.string.hop_failure_toast,
                src,
                hop
            ) + if (!err.isNullOrEmpty()) " ($err)" else ""
            showToastUiCentered(context.applicationContext, msg, Toast.LENGTH_LONG)
            val pendingIntent =
                Utilities.getActivityPendingIntent(
                    context,
                    Intent(context, HomeScreenActivity::class.java).setAction("${context.packageName}.notification.hop_failure"),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    mutable = false
                )
            val builder =
                NotificationCompat.Builder(context, notifChannelId)
                    .setSmallIcon(R.drawable.ic_notification_icon)
                    .setContentTitle(msg)
                    .setContentIntent(pendingIntent)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
            builder.color = ContextCompat.getColor(context, getAccentColor(persistentState.theme))
            notificationManager.notify(NW_ENGINE_NOTIFICATION_ID, builder.build())
        }
    }

    suspend fun setWireGuardDns(id: String): Boolean {
        try {
            val p = getProxies()?.getProxy(id)
            if (p == null) {
                Logger.w(LOG_TAG_VPN, "$TAG wireguard proxy not found for id: $id")
                return false
            }
            installProxyDns(tunnel, p) // dns transport has same id as the proxy (p)
            logEvent(Severity.LOW, "set wireguard dns", "set wireguard dns for id: $id")
            return true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG wireguard dns failure($id)", e)
            removeResolver(id)
            showDnsFailureToast(id)
            logEvent(Severity.HIGH, "set wireguard dns error", "wireguard dns failure for id: $id, reason: ${e.message}" )
            return false
        }
    }

    suspend fun setCustomProxy(tunProxyMode: AppConfig.TunProxyMode) {
        setSocks5TunnelModeIfNeeded(tunProxyMode)
        setHttpProxyIfNeeded(tunProxyMode)
    }

    suspend fun setSocks5TunnelModeIfNeeded(tunProxyMode: AppConfig.TunProxyMode) {
        val socksEnabled = AppConfig.ProxyType.of(appConfig.getProxyType()).isSocks5Enabled()
        if (!socksEnabled) return

        val socks5: ProxyEndpoint? =
            if (tunProxyMode.isTunProxyOrbot()) {
                appConfig.getConnectedOrbotProxy()
            } else {
                appConfig.getSocks5ProxyDetails()
            }
        if (socks5 == null) {
            Logger.w(
                LOG_TAG_VPN,
                "$TAG could not fetch socks5 details for proxyMode: $tunProxyMode"
            )
            return
        }
        setSocks5Proxy(
            tunProxyMode,
            socks5.userName,
            socks5.password,
            socks5.proxyIP,
            socks5.proxyPort
        )
        Logger.i(LOG_TAG_VPN, "$TAG Socks5 mode set: " + socks5.proxyIP + "," + socks5.proxyPort)
    }

    suspend fun setHttpProxyIfNeeded(tunProxyMode: AppConfig.TunProxyMode) {
        if (!AppConfig.ProxyType.of(appConfig.getProxyType()).isProxyTypeHasHttp()) return

        try {
            val endpoint: ProxyEndpoint
            val id =
                if (tunProxyMode.isTunProxyOrbot()) {
                    val orbotEndpoint = appConfig.getOrbotHttpEndpoint()
                    if (orbotEndpoint == null) {
                        Logger.e(LOG_TAG_VPN, "$TAG could not fetch Orbot HTTP endpoint for proxyMode: $tunProxyMode")
                        return
                    }
                    endpoint = orbotEndpoint
                    ProxyManager.ID_ORBOT_BASE
                } else {
                    val httpEndpoint = appConfig.getHttpProxyDetails()
                    if (httpEndpoint == null) {
                        Logger.e(LOG_TAG_VPN, "$TAG could not fetch http proxy details for proxyMode: $tunProxyMode")
                        return
                    }
                    endpoint = httpEndpoint
                    ProxyManager.ID_HTTP_BASE
                }
            val httpProxyUrl = endpoint.proxyIP ?: return

            val p = getProxies()?.addProxy(id, httpProxyUrl)
            val redactedProxyUrl = redactProxyUrlCredentials(httpProxyUrl)
            logEvent(Severity.LOW, "set http proxy", "set http proxy with id: $id, url: $redactedProxyUrl")
            Logger.i(LOG_TAG_VPN, "$TAG http proxy set, url: $redactedProxyUrl, success? ${p != null}")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            if (tunProxyMode.isTunProxyOrbot()) {
                appConfig.removeProxy(AppConfig.ProxyType.HTTP, AppConfig.ProxyProvider.ORBOT)
            } else {
                appConfig.removeProxy(AppConfig.ProxyType.HTTP, AppConfig.ProxyProvider.CUSTOM)
            }
            logEvent(Severity.HIGH, "set http proxy error", "error setting http proxy, reason: ${e.message}")
            Logger.e(LOG_TAG_VPN, "$TAG error setting http proxy: ${e.message}", e)
        }
    }

    suspend fun removeWgProxy(id: Int) = proxyRecovery().mutate {
        if (!WireguardManager.isConfigActive(ID_WG_BASE + id)) removeWgProxyLocked(id)
    }

    suspend fun removeWgProxyLocked(id: Int) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip remove wg")
            logEvent(Severity.CRITICAL, "remove wg proxy", "removeWgProxy called with no tunnel")
            return
        }
        try {
            val wgId = ID_WG_BASE + id
            getProxies()?.removeProxy(wgId)
            removeResolver(wgId)
            logEvent(Severity.LOW, "remove wg proxy", "removed wg proxy with id: $wgId")
            Logger.i(LOG_TAG_VPN, "$TAG remove wireguard proxy with id: $id")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err removing wireguard proxy: ${e.message}", e)
            logEvent(Severity.HIGH, "remove wg proxy error", "err removing wg proxy with id: $id, reason: ${e.message}" )
        }
    }

    suspend fun addWgProxy(id: String, force: Boolean = false) {
        val numericId = id.removePrefix(ID_WG_BASE).toIntOrNull() ?: return
        val mapping = WireguardManager.getConfigFilesById(numericId) ?: return
        if (!mapping.isActive) return
        if (!mapping.oneWireGuard) checkAndAddProxyForHopIfNeeded(id)
        proxyRecovery().mutate {
            if (wgRecoveryPolicy(numericId) != null) addWgProxyLocked(id, force)
        }
    }

    suspend fun addWgProxyLocked(id: String, force: Boolean) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip add wg")
            logEvent(Severity.CRITICAL, "add wg proxy", "addWgProxy called with no tunnel")
            return
        }
        try {
            val proxyId: Int? = id.removePrefix(ID_WG_BASE).toIntOrNull()
            if (proxyId == null) {
                Logger.e(LOG_TAG_VPN, "$TAG invalid wg proxy id: $id")
                return
            }
            try {
                if (!force && getProxies()?.getProxy(id) != null) {
                    Logger.i(LOG_TAG_VPN, "$TAG wg proxy already exists in tunnel $id")
                    return
                }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.i(LOG_TAG_VPN, "$TAG wg proxy not found in tunnel $id, proceed adding")
            }

            val wgConfig = WireguardManager.getConfigById(proxyId)
            val isOneWg = WireguardManager.getOneWireGuardProxyId() == proxyId
            val skipListenPort = !isOneWg && persistentState.randomizeListenPort
            val wgUserSpaceString = wgConfig?.toWgUserspaceString(skipListenPort)
            val p = getProxies()?.addProxy(id, wgUserSpaceString)
            Logger.i(LOG_TAG_VPN, "$TAG added wireguard proxy with $id; success? ${p != null}")
            logEvent(Severity.LOW, "add wg proxy", "added wg proxy with id: $id, oneWg? $isOneWg")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err adding wireguard proxy: ${e.message}", e)
            // do not auto remove failed wg proxy, let the user decide hop UI
            showWireguardFailureToast(
                e.message ?: context.getString(R.string.wireguard_connection_error)
            )
            logEvent(Severity.HIGH, "add wg proxy error", "err adding wg proxy with id: $id, reason: ${e.message}" )
        }
    }

    suspend fun handleOnWgAdded(id: String) {
        setWireGuardDns(id)
        // initiate a ping request to the wg proxy
        initiateWgPing(id)
        addHopIfAny(id)
    }

    @Suppress("TooGenericExceptionCaught") // JNI and database activation boundary.
    suspend fun checkAndAddProxyForHopIfNeeded(id: String) {
        // see if there is hop for this proxy, start the hop-wg if not started
        try {
            val hop = WgHopManager.getHop(id)
            if (hop.isEmpty()) return
            val hopId = hop.removePrefix(ID_WG_BASE).toIntOrNull() ?: return
            val config = WireguardManager.getConfigFilesById(hopId)
            if (config == null) {
                Logger.w(LOG_TAG_VPN, "$TAG no wg config found for id: $id, but hop: $hop")
                return
            }
            Logger.i(LOG_TAG_VPN, "$TAG start hop config: $hop")
            // this will enable the config and initiate the add proxy to the tunnel
            WireguardManager.enableConfig(config)
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            Logger.w(LOG_TAG_VPN, "$TAG could not activate WireGuard hop", error)
        }
    }

    suspend fun createHop(origin: String, hop: String): Pair<Boolean, String> = proxyRecovery().mutate { createHopLocked(origin, hop) }

    suspend fun createHopLocked(origin: String, hop: String): Pair<Boolean, String> {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG createHop; no tunnel, skip create hop")
            logEvent(
                Severity.CRITICAL,
                "Hop creation failed",
                "Failed to create hop from $origin to $hop: no tunnel"
            )
            return Pair(false, "no tunnel")
        }
        // to remove hop there is a separate method, so no need to check for empty
        if (hop.isEmpty()) {
            Logger.i(LOG_TAG_VPN, "$TAG createHop; hop is empty, returning")
            logEvent(
                Severity.MEDIUM,
                "Hop creation failed",
                "Failed to create hop from $origin to $hop: hop is empty"
            )
            return Pair(false, "hop is empty")
        }
        return try {
            Logger.i(LOG_TAG_VPN, "$TAG create hop: $origin, hop: $hop")
            tunnel.proxies.hop(hop, origin)
            logEvent(
                Severity.LOW,
                "Hop created",
                "Created hop from $origin to $hop"
            )
            Pair(true, context.getString(R.string.config_add_success_toast))
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err create hop: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "Hop creation failed",
                "Failed to create hop from $origin to $hop: ${e.message}"
            )
            Pair(false, e.message ?: "Hop creation failed")
        }
    }

    suspend fun getWgClientInfoById(id: String): Client? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip fetching wg client by id")
            return null
        }

        return try {
            tunnel.proxies.getProxy(id).client()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get wg client info by id($id): ${e.message}")
            null
        }
    }

    suspend fun initiateWgPing(proxyId: String) {
        try {
            val res = getProxies()?.getProxy(proxyId)?.ping()
            Logger.i(LOG_TAG_VPN, "$TAG initiateWgPing($proxyId): $res")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err initiateWgPing($proxyId): ${e.message}")
        }
    }

    suspend fun setFloodWgMode() {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set flood wg mode")
            return
        }
        try {
            Intra.floodWireGuard(persistentState.floodWireGuard)
            Logger.i(LOG_TAG_VPN, "$TAG set flood wg mode: ${persistentState.floodWireGuard}")
            logEvent(
                Severity.LOW,
                "tun: set flood wg mode",
                "Set flood wg mode to ${persistentState.floodWireGuard}"
            )
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err set flood wg mode: ${e.message}", e)
        }
    }

    suspend fun setExperimentalWireGuardSettings(value: Boolean = persistentState.nwEngExperimentalFeatures) {
        if (!tunnel.isConnected) {
            Logger.e(LOG_TAG_VPN, "$TAG no tunnel, skip set experimental settings")
            return
        }
        try {
            // modified from overall experimental settings to only wireguard experimental settings
            Intra.experimentalWireGuard(value)
            Logger.i(LOG_TAG_VPN, "$TAG set experimental settings: $value")
            logEvent(
                Severity.LOW,
                "Set experimental settings",
                "Set experimental settings to $value"
            )
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err set experimental settings: ${e.message}", e)
            logEvent(
                Severity.HIGH,
                "Set experimental settings failed",
                "Failed to set experimental settings to $value: ${e.message}"
            )
        }
    }

    suspend fun pauseWireguard(id: String): Boolean {
        return try {
            val res = getProxies()?.getProxy(id)?.pause()
            Logger.i(LOG_TAG_VPN, "$TAG paused wg proxy: $id, res: $res")
            logEvent(
                Severity.LOW,
                "wireguard proxy paused",
                "Wireguard proxy with id $id paused successfully"
            )
            res ?: false
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err pausing wg proxy($id): ${e.message}", e)
            logEvent(
                Severity.MEDIUM,
                "wireguard proxy pause failure",
                "Wireguard proxy with id $id failed to pause: ${e.message}"
            )
            false
        }
    }

    suspend fun resumeWireguard(id: String): Boolean {
        return try {
            val res = getProxies()?.getProxy(id)?.resume()
            Logger.i(LOG_TAG_VPN, "$TAG resumed wg proxy: $id, res: $res")
            res ?: false
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err resuming wg proxy($id): ${e.message}", e)
            false
        }
    }

    suspend fun getWireGuardStats(id: String): WireguardManager.WgStats? {
        return try {
            val proxy = getProxies()?.getProxy(id)
            val status = proxy?.status()

            val router = proxy?.router()
            val stat = router?.stat()
            val mtu = router?.mtu()
            val ip4 = router?.iP4()
            val ip6 = router?.iP6()

            WireguardManager.WgStats(stat, mtu, status, ip4, ip6, null, null)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.util.concurrent.TimeoutException) {
            Logger.w(LOG_TAG_VPN, "$TAG timeout getting wg stats($id)")
            null
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_VPN, "$TAG err getting wg stats($id): ${e.message}")
            null
        }
    }

    suspend fun getSupportedIpVersion(proxyId: String): Pair<Boolean, Boolean> {
        try {
            val router =
                getProxies()?.getProxy(proxyId)?.router() ?: return Pair(false, false)
            val has4 = router.iP4()
            val has6 = router.iP6()
            Logger.d(LOG_TAG_VPN, "$TAG supported ip version($proxyId): has4? $has4, has6? $has6")
            return Pair(has4, has6)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err supported ip version($proxyId): ${e.message}")
        }
        return Pair(false, false)
    }

    suspend fun isSplitTunnelProxy(proxyId: String, pair: Pair<Boolean, Boolean>): Boolean {
        proxyId.removePrefix(ID_WG_BASE).toIntOrNull()?.let { id ->
            WireguardManager.getConfigFilesById(id)?.let { return it.isSplitProxy }
        }
        return try {
            val router = getProxies()?.getProxy(proxyId)?.router() ?: return false
            // if the router contains 0.0.0.0, then it is not split tunnel for ipv4
            // if the router contains ::, then it is not split tunnel for ipv6
            val res: Boolean =
                if (pair.first && pair.second) {
                    // if the pair is true, check for both ipv4 and ipv6
                    !router.contains(UNSPECIFIED_IP_IPV4, "") || !router.contains(
                        UNSPECIFIED_IP_IPV6, ""
                    )
                } else if (pair.first) {
                    !router.contains(UNSPECIFIED_IP_IPV4, "")
                } else if (pair.second) {
                    !router.contains(UNSPECIFIED_IP_IPV6, "")
                } else {
                    false
                }

            Logger.d(
                LOG_TAG_VPN,
                "$TAG split tunnel proxy($proxyId): ipv4? ${pair.first}, ipv6? ${pair.second}, res? $res"
            )
            res
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_VPN, "$TAG err isSplitTunnelProxy($proxyId): ${e.message}")
            false
        }
    }
}
