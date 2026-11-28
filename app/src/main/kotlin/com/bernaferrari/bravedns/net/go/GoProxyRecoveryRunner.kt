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
import Logger.LOG_TAG_VPN
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.database.Severity
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager.AUTO_SERVER_ID
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.ProxyManager.ID_WG_BASE
import com.bernaferrari.bravedns.service.WireguardManager
import com.bernaferrari.bravedns.wireguard.WgHopManager
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.DNSResolver
import com.celzero.firestack.backend.Proxies
import com.celzero.firestack.backend.Proxy
import com.celzero.firestack.intra.Tunnel



/**
 * Focused ProxyRecoveryRunner collaborator extracted from GoVpnAdapter.
 */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
internal class GoProxyRecoveryRunner(private val host: GoVpnAdapter) {
    companion object {
        private const val TAG = "TunAdapter;"
    }

    private val tunnel: Tunnel
        get() = host.tunnel

    private fun proxyRecovery(): ProxyRecoveryCoordinator = host.proxyRecovery()

    private fun logEvent(severity: Severity, msg: String, details: String) = host.logEvent(severity, msg, details)

    private val persistentState: PersistentState
        get() = host.persistentState

    private val appConfig: AppConfig
        get() = host.appConfig

    private suspend fun getResolver(): DNSResolver? = host.getResolver()

    private suspend fun getProxies(): Proxies? = host.getProxies()

    private suspend fun removeResolver(id: String): Boolean = host.removeResolver(id)

    private suspend fun setWireGuardDns(id: String): Boolean = host.setWireGuardDns(id)

    private suspend fun getWinByKey(key: String): Proxy? = host.getWinByKey(key)

    private suspend fun addNewWinServerLocked(key: String, isCurrent: suspend () -> Boolean = { true }): Pair<Boolean, String> =
        host.addNewWinServerLocked(key, isCurrent)

    private suspend fun removeWinServerLocked(key: String): Pair<Boolean, String> = host.removeWinServerLocked(key)

    private suspend fun addRpnDns(id: String) = host.addRpnDns(id)


    suspend fun refreshOrPauseOrResumeOrReAddProxies(
        isMobileActive: Boolean,
        ssid: String,
        isWifiActive: Boolean = ssid.isNotEmpty(),
    ) {
        val coordinator = proxyRecovery()
        val token = coordinator.invalidate()
        if (!tunnel.isConnected) return
        proxyReconcileStep("refresh") { getProxies()?.refreshProxies() }
        val activeWg = WireguardManager.getActiveConfigs()
        val deferred = mutableSetOf<Int>()
        for (config in activeWg) {
            if (!coordinator.isCurrent(token)) return
            proxyReconcileStep("wg${config.getId()}") {
                reconcileWg(config.getId(), token, isMobileActive, isWifiActive, ssid) { deferred.add(config.getId()) }
            }
        }
        recoverDeferredWg(deferred, token, isMobileActive, isWifiActive, ssid)
        // A hop may have resumed later in the first pass; revisit origins without recreating anything.
        for (config in activeWg) {
            proxyReconcileStep("wg hop ${config.getId()}") { applyWgPolicy(config.getId(), token, isMobileActive, isWifiActive, ssid) }
        }
        if (!RpnProxyManager.isRpnActive()) return
        proxyReconcileStep("AUTO") { recoverRpnRoot(token, isMobileActive, isWifiActive, ssid) }
        for (config in RpnProxyManager.getEnabledConfigs()) {
            if (!coordinator.isCurrent(token)) return
            proxyReconcileStep(config.key) {
                reconcileRpn(config.key, token, isMobileActive, isWifiActive, ssid)
            }
        }
        for (config in RpnProxyManager.getEnabledConfigs().filter { it.hopEnabled }) {
            proxyReconcileStep("RPN hop ${config.key}") { restoreActiveRpnHop(config.key, token) }
        }
    }

    suspend fun recoverRpnRoot(token: Long, mobile: Boolean, wifi: Boolean, ssid: String) {
        val coordinator = proxyRecovery()
        val auto = RpnProxyManager.getCountryConfigByKey(AUTO_SERVER_ID)
        val allowed = auto != null && ProxyNetworkPolicy.forRpn(auto, auto)?.allows(mobile, wifi, ssid) == true
        if (allowed && coordinator.isCurrent(token) && getWinByKey("") == null) {
            RpnProxyManager.recoverMissingWin {
                coordinator.isCurrent(token) && tunnel.isConnected &&
                    RpnProxyManager.getCountryConfigByKey(AUTO_SERVER_ID)?.let { ProxyNetworkPolicy.forRpn(it, it) }
                        ?.allows(mobile, wifi, ssid) == true
            }
        }
    }

    suspend fun proxyReconcileStep(id: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG cannot reconcile proxy $id", e)
            logEvent(Severity.HIGH, "refresh proxy error", "Cannot reconcile $id: ${e.message}")
        }
    }

    fun wgRecoveryPolicy(id: Int): ProxyNetworkPolicy? {
        val mapping = WireguardManager.getConfigFilesById(id) ?: return null
        if (!mapping.isActive) return null
        return ProxyNetworkPolicy(mapping.useOnlyOnMetered && !mapping.oneWireGuard,
            mapping.ssidEnabled && !mapping.oneWireGuard, mapping.ssids)
    }

    suspend fun wgStillWanted(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String,
        defer: () -> Unit = {}): Boolean {
        if (!proxyRecovery().isCurrent(token) || !tunnel.isConnected || wgRecoveryPolicy(id)?.allows(mobile, wifi, ssid) != true) return false
        val hop = WgHopManager.getHop(ID_WG_BASE + id)
        if (hop.isEmpty()) return true
        val hopId = hop.removePrefix(ID_WG_BASE).toIntOrNull()
        val proxies = getProxies()
        val ready = hopId != null && wgRecoveryPolicy(hopId) != null && proxies?.hasProxy(hop) == true &&
            proxies.getProxy(hop).status() != Backend.TPU
        if (!ready) defer()
        return ready
    }

    suspend fun recoverDeferredWg(initial: Set<Int>, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) {
        var pending = initial
        while (pending.isNotEmpty() && proxyRecovery().isCurrent(token)) {
            val next = mutableSetOf<Int>()
            for (id in pending) proxyReconcileStep("deferred WG$id") {
                reconcileWg(id, token, mobile, wifi, ssid) { next.add(id) }
            }
            if (next.size >= pending.size) return // Missing/disabled hops or cycles stay unavailable.
            pending = next
        }
    }

    suspend fun reconcileWg(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String, defer: () -> Unit) {
        val nativeId = ID_WG_BASE + id
        val coordinator = proxyRecovery()
        coordinator.recover(token,
            wanted = { wgStillWanted(id, token, mobile, wifi, ssid, defer) },
            exists = { getProxies()?.hasProxy(nativeId) != false },
            install = install@{
                val config = WireguardManager.getConfigById(id) ?: return@install
                val mapping = WireguardManager.getConfigFilesById(id) ?: return@install
                val nativeConfig = config.toWgUserspaceString(!mapping.oneWireGuard && persistentState.randomizeListenPort)
                if (!wgStillWanted(id, token, mobile, wifi, ssid, defer)) return@install
                val proxy = checkNotNull(getProxies()?.addProxy(nativeId, nativeConfig))
                if (wgStillWanted(id, token, mobile, wifi, ssid)) {
                    ensureWgHop(id, token, proxy)
                    val dnsReady = setWireGuardDns(nativeId)
                    check(dnsReady || !wgDnsRequired(id)) { "Cannot restore required WireGuard DNS" }
                }
            },
            discard = { try { getProxies()?.removeProxy(nativeId) } finally { removeResolver(nativeId) } })
        applyWgPolicy(id, token, mobile, wifi, ssid)
    }

    suspend fun applyWgPolicy(id: Int, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) {
        val coordinator = proxyRecovery()
        coordinator.applyIfCurrent(token) {
            if (wgRecoveryPolicy(id) == null) return@applyIfCurrent
            val proxies = getProxies() ?: return@applyIfCurrent
            if (!proxies.hasProxy(ID_WG_BASE + id)) return@applyIfCurrent
            val proxy = proxies.getProxy(ID_WG_BASE + id)
            val status = proxy.status()
            if (!coordinator.isCurrent(token)) return@applyIfCurrent
            val policy = wgRecoveryPolicy(id) ?: return@applyIfCurrent
            if (!policy.allows(mobile, wifi, ssid)) { pauseOwnedProxy(proxy, token); return@applyIfCurrent }
            if (status == Backend.TNT) proxy.refresh()
            if (!ensureWgHop(id, token, proxy)) return@applyIfCurrent
            val dnsReady = ensureWgDns(ID_WG_BASE + id) { wgStillWanted(id, token, mobile, wifi, ssid) }
            if (!dnsReady && wgDnsRequired(id)) {
                pauseOwnedProxy(proxy, token)
                return@applyIfCurrent
            }
            if (!wgStillWanted(id, token, mobile, wifi, ssid)) return@applyIfCurrent
            if (status == Backend.TPU) proxy.resume()
        }
    }

    fun wgDnsRequired(id: Int): Boolean {
        if (!appConfig.getBraveMode().isDnsFirewallMode()) return false
        val selectedOneWg = WireguardManager.getOneWireGuardProxyId()
        if (selectedOneWg != null) return selectedOneWg == id
        if (WireguardManager.oneWireGuardEnabled()) return false
        val mapping = WireguardManager.getConfigFilesById(id) ?: return false
        if (!mapping.isActive || mapping.oneWireGuard) return false
        return persistentState.splitDns && WireguardManager.isAdvancedWgActive()
    }

    suspend fun ensureWgDns(id: String, isCurrent: suspend () -> Boolean): Boolean {
        val resolver = getResolver() ?: return false
        val exists = try {
            resolver.get(id) != null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.w(LOG_TAG_VPN, "$TAG missing WireGuard DNS alias for $id", e)
            false
        }
        return exists || (isCurrent() && setWireGuardDns(id))
    }

    suspend fun ensureWgHop(id: Int, token: Long, origin: Proxy): Boolean {
        val coordinator = proxyRecovery()
        if (!coordinator.isCurrent(token)) return false
        val hop = WgHopManager.getHop(ID_WG_BASE + id)
        if (hop.isEmpty()) return true
        return try {
            val hopId = hop.removePrefix(ID_WG_BASE).toIntOrNull() ?: return pauseOwnedProxy(origin, token)
            val proxies = getProxies() ?: return pauseOwnedProxy(origin, token)
            if (wgRecoveryPolicy(hopId) == null || !proxies.hasProxy(hop)) return pauseOwnedProxy(origin, token)
            if (proxies.getProxy(hop).status() == Backend.TPU) return pauseOwnedProxy(origin, token)
            val via = nativeHopId(origin)
            if (!coordinator.isCurrent(token) || wgRecoveryPolicy(id) == null || wgRecoveryPolicy(hopId) == null) return false
            if (via != hop) proxies.hop(hop, ID_WG_BASE + id)
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG cannot restore configured hop for WG$id", e)
            pauseOwnedProxy(origin, token)
        }
    }

    fun pauseOwnedProxy(proxy: Proxy, token: Long): Boolean {
        if (proxyRecovery().isCurrent(token) && proxy.status() != Backend.TPU) proxy.pause()
        return false
    }

    fun nativeHopId(proxy: Proxy): String? = try {
        proxy.router().via()?.id()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Logger.w(LOG_TAG_VPN, "$TAG cannot read current native hop", e)
        null
    }

    suspend fun restoreActiveRpnHop(key: String, token: Long) {
        val coordinator = proxyRecovery()
        coordinator.applyIfCurrent(token) {
            val root = getWinByKey("") ?: return@applyIfCurrent
            val hop = Backend.RpnWin + key
            if (nativeHopId(root) == hop) return@applyIfCurrent
            val config = RpnProxyManager.getEnabledConfigs().firstOrNull { it.key == key } ?: return@applyIfCurrent
            if (!config.hopEnabled || rpnRecoveryPolicy(key) == null || !coordinator.isCurrent(token)) return@applyIfCurrent
            if (tunnel.proxies.rpn().win().has(key)) tunnel.proxies.hop(hop, root.id())
        }
    }

    suspend fun rpnRecoveryPolicy(key: String): ProxyNetworkPolicy? {
        if (!RpnProxyManager.isRpnActive()) return null
        val config = RpnProxyManager.getEnabledConfigs().firstOrNull { it.key == key } ?: return null
        val auto = if (config.hopEnabled) RpnProxyManager.getCountryConfigByKey(AUTO_SERVER_ID) else null
        return ProxyNetworkPolicy.forRpn(config, auto)
    }

    suspend fun rpnStillWanted(key: String, token: Long, mobile: Boolean, wifi: Boolean, ssid: String): Boolean =
        proxyRecovery().isCurrent(token) && tunnel.isConnected && rpnRecoveryPolicy(key)?.allows(mobile, wifi, ssid) == true

    suspend fun reconcileRpn(key: String, token: Long, mobile: Boolean, wifi: Boolean, ssid: String) {
        val nativeKey = if (key.equals(AUTO_SERVER_ID, true)) "" else key
        val coordinator = proxyRecovery()
        if (nativeKey.isNotEmpty()) coordinator.recover(token,
            wanted = { rpnStillWanted(key, token, mobile, wifi, ssid) },
            exists = { tunnel.proxies.rpn().win()?.has(nativeKey) != false },
            install = {
                val result = addNewWinServerLocked(nativeKey) {
                    rpnStillWanted(key, token, mobile, wifi, ssid)
                }
                check(result.first) { result.second }
                if (rpnStillWanted(key, token, mobile, wifi, ssid)) addRpnDns(nativeKey)
            },
            discard = { removeWinServerLocked(nativeKey) })
        coordinator.applyIfCurrent(token) {
            val proxy = getWinByKey(nativeKey) ?: return@applyIfCurrent
            val policy = rpnRecoveryPolicy(key)
            if (policy == null) {
                // A relay without AUTO policy cannot become unrestricted.
                proxy.pause()
                return@applyIfCurrent
            }
            val status = proxy.status()
            if (!coordinator.isCurrent(token)) return@applyIfCurrent
            val currentPolicy = rpnRecoveryPolicy(key)
            if (currentPolicy == null) { proxy.pause(); return@applyIfCurrent }
            if (status == Backend.TNT) proxy.refresh()
            if (!currentPolicy.allows(mobile, wifi, ssid)) proxy.pause()
            else if (status == Backend.TPU) proxy.resume()
        }
    }
}
