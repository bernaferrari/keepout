/*
 * Copyright 2019 Jigsaw Operations LLC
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
package com.bernaferrari.bravedns.service

import Logger
import Logger.LOG_TAG_VPN
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.data.ConnTrackerMetaData
import com.celzero.firestack.intra.Mark



/** Focused collaborator extracted from BraveVPNService. */
internal class VpnProxyRouter(private val host: BraveVPNService) {

    private fun logd(msg: String) = host.logd(msg)

    private val persistentState: PersistentState
        get() = host.persistentState

    private val appConfig: AppConfig
        get() = host.appConfig

    private val rethinkUid: Int
        get() = host.rethinkUid

    private suspend fun getUnderlyingSsid(): String? = host.getUnderlyingSsid()

    private fun isIfaceCellular(dst: String): Boolean = host.isIfaceCellular(dst)

    private fun isCachedIfaceWifi(dst: String? = null): Boolean = host.isCachedIfaceWifi(dst)

    private fun persistAndConstructFlowResponse(cm: ConnTrackerMetaData?, proxyIds: String, connId: String, uid: Int): Mark =
        host.persistAndConstructFlowResponse(cm, proxyIds, connId, uid)


    suspend fun buildProxyRoutingSnapshot(uid: Int): ProxyRoutingSnapshot {
        val packageName = FirewallManager.getPackageNameByUid(uid)
        val isOrbotProxyEnabled = appConfig.isOrbotProxyEnabled()
        val isCustomSocks5Enabled = appConfig.isCustomSocks5Enabled()
        val isCustomHttpProxyEnabled = appConfig.isCustomHttpProxyEnabled()
        val isDnsProxyActive = appConfig.isDnsProxyActive()

        val orbotProxyAppName =
            if (isOrbotProxyEnabled) {
                appConfig.getConnectedOrbotProxy()?.proxyAppName
            } else {
                null
            }
        val socks5ProxyAppName =
            if (isCustomSocks5Enabled) {
                appConfig.getSocks5ProxyDetails()?.proxyAppName
            } else {
                null
            }
        val httpProxyAppName =
            if (isCustomHttpProxyEnabled) {
                appConfig.getHttpProxyDetails()?.proxyAppName
            } else {
                null
            }
        val dnsProxyAppName =
            if (isDnsProxyActive) {
                appConfig.getSelectedDnsProxyDetails()?.proxyAppName
            } else {
                null
            }

        if (isCustomSocks5Enabled && socks5ProxyAppName == null) {
            Logger.e(LOG_TAG_VPN, "flow: socks5 proxy enabled but endpoint is null")
        }
        if (isCustomHttpProxyEnabled && httpProxyAppName == null) {
            Logger.e(LOG_TAG_VPN, "flow: http proxy enabled but endpoint is null")
        }
        if (isCustomSocks5Enabled) {
            logd("flow/inflow: socks5 proxy is enabled, $packageName, $socks5ProxyAppName")
        }

        return ProxyRoutingSnapshot(
            uid = uid,
            packageName = packageName,
            appExcludedFromProxy = FirewallManager.isAppExcludedFromProxy(uid),
            isDnsFirewallMode = appConfig.getBraveMode().isDnsFirewallMode(),
            isProxyEnabled = appConfig.isProxyEnabled(),
            isOrbotProxyEnabled = isOrbotProxyEnabled,
            isCustomSocks5Enabled = isCustomSocks5Enabled,
            isCustomHttpProxyEnabled = isCustomHttpProxyEnabled,
            isDnsProxyActive = isDnsProxyActive,
            orbotProxyAppName = orbotProxyAppName,
            socks5ProxyAppName = socks5ProxyAppName,
            httpProxyAppName = httpProxyAppName,
            dnsProxyAppName = dnsProxyAppName,
            orbotProxyAssignedToApp =
                if (isOrbotProxyEnabled) {
                    ProxyManager.getProxyIdForApp(uid).contains(ProxyManager.ID_ORBOT_BASE)
                } else {
                    false
                }
        )
    }

    fun isSpecialApp(snapshot: ProxyRoutingSnapshot): Boolean {

        val request =
            ProxyRoutingEngine.SpecialAppRequest(
                isDnsFirewallMode = snapshot.isDnsFirewallMode,
                isOrbotProxyEnabled = snapshot.isOrbotProxyEnabled,
                isCustomSocks5Enabled = snapshot.isCustomSocks5Enabled,
                isCustomHttpProxyEnabled = snapshot.isCustomHttpProxyEnabled,
                isDnsProxyActive = snapshot.isDnsProxyActive,
                packageName = snapshot.packageName,
                orbotProxyAppName = snapshot.orbotProxyAppName,
                socks5ProxyAppName = snapshot.socks5ProxyAppName,
                httpProxyAppName = snapshot.httpProxyAppName,
                dnsProxyAppName = snapshot.dnsProxyAppName
            )

        val isSpecialApp = ProxyRoutingEngine.isSpecialApp(request)
        if (isSpecialApp) {
            logd("flow/inflow: special app matched for proxy routing, ${snapshot.uid}, ${snapshot.packageName}")
        }
        return isSpecialApp
    }

    @Suppress("CyclomaticComplexMethod")
    suspend fun determineProxyDetails(
        connTracker: ConnTrackerMetaData,
        doubleLoopback: Boolean,
        rinr: Boolean,
        proxySnapshot: ProxyRoutingSnapshot
    ): Mark {
        val connId = connTracker.connId
        val uid = connTracker.uid
        val baseOrExit =
            ProxyRoutingEngine.resolveBaseOrExitProxyId(
                doubleLoopback = doubleLoopback,
                blockedByRule = connTracker.blockedByRule,
                rinr = rinr,
                uid = uid,
                rethinkUid = rethinkUid,
                autoProxyEnabled = persistentState.autoProxyEnabled
            )

        // Add baseOrExit in the end of the list if needed (not true for lockdown).
        val ssid = getUnderlyingSsid().orEmpty()
        val wireguardProxyIds =
            WireguardManager.getAllPossibleConfigIdsForApp(
                uid,
                connTracker.destIP,
                connTracker.destPort,
                connTracker.query ?: "",
                isIfaceCellular(connTracker.destIP),
                ssid,
                baseOrExit,
                isWifiActive = isCachedIfaceWifi(connTracker.destIP),
            )

        val decision =
            ProxyRoutingEngine.determineRoute(
                ProxyRoutingEngine.RoutingRequest(
                    uid = uid,
                    rethinkUid = rethinkUid,
                    rinr = rinr,
                    autoProxyEnabled = persistentState.autoProxyEnabled,
                    blockedByRule = connTracker.blockedByRule,
                    appExcludedFromProxy = proxySnapshot.appExcludedFromProxy,
                    baseOrExitProxyId = baseOrExit,
                    wireguardProxyIds = wireguardProxyIds,
                    isProxyEnabled = proxySnapshot.isProxyEnabled,
                    isDnsProxyActive = proxySnapshot.isDnsProxyActive,
                    isOrbotProxyEnabled = proxySnapshot.isOrbotProxyEnabled,
                    isCustomSocks5Enabled = proxySnapshot.isCustomSocks5Enabled,
                    isCustomHttpProxyEnabled = proxySnapshot.isCustomHttpProxyEnabled,
                    packageName = proxySnapshot.packageName,
                    orbotProxyAppName = proxySnapshot.orbotProxyAppName,
                    orbotProxyAssignedToApp = proxySnapshot.orbotProxyAssignedToApp,
                    socks5ProxyAppName = proxySnapshot.socks5ProxyAppName,
                    httpProxyAppName = proxySnapshot.httpProxyAppName,
                    dnsProxyAppName = proxySnapshot.dnsProxyAppName
                )
            )

        if (decision.markBlocked) {
            connTracker.isBlocked = true
        }
        decision.blockedByRuleOverride?.let {
            connTracker.blockedByRule = it
        }
        if (decision.orbotProxyEnabledButAppNotIncluded) {
            Logger.e(LOG_TAG_VPN, "flow/inflow: orbot proxy is enabled but app is not included")
        }

        when (decision.reason) {
            ProxyRoutingEngine.Reason.RETHINK_DIRECT ->
                logd("flow/inflow: ${decision.proxyIds} for rethink, $uid, $connId")
            ProxyRoutingEngine.Reason.EXCLUDED_APP ->
                logd("flow/inflow: app is excluded from proxy, returning ${decision.proxyIds}, $connId, $uid")
            ProxyRoutingEngine.Reason.WIREGUARD ->
                logd("flow/inflow: wg route selected, ${decision.proxyIds}, $connId, $uid")
            ProxyRoutingEngine.Reason.NO_PROXY_ACTIVE ->
                logd("flow/inflow: no proxy/dnsproxy enabled, returning ${decision.proxyIds}, $connId, $uid")
            ProxyRoutingEngine.Reason.ORBOT_DIRECT_APP ->
                logd("flow/inflow: orbot ${decision.proxyIds} for ${proxySnapshot.packageName}, $connId, $uid")
            ProxyRoutingEngine.Reason.ORBOT_PROXY ->
                logd("flow/inflow: orbot proxy for $uid, $connId")
            ProxyRoutingEngine.Reason.SOCKS5_DIRECT_APP ->
                logd("flow/inflow: socks5 ${decision.proxyIds} for ${proxySnapshot.packageName}, $connId, $uid")
            ProxyRoutingEngine.Reason.SOCKS5_PROXY ->
                logd("flow/inflow: socks5 proxy for $connId, $uid")
            ProxyRoutingEngine.Reason.HTTP_DIRECT_APP ->
                logd("flow/inflow: http ${decision.proxyIds} for ${proxySnapshot.packageName}, $connId, $uid")
            ProxyRoutingEngine.Reason.HTTP_PROXY ->
                logd("flow/inflow: http proxy for $connId, $uid")
            ProxyRoutingEngine.Reason.DNS_PROXY_DIRECT_APP ->
                logd("flow/inflow: dns proxy enabled for ${proxySnapshot.packageName}, return ${decision.proxyIds}, $connId, $uid")
            ProxyRoutingEngine.Reason.FALLBACK_BASE_OR_EXIT ->
                logd("flow/inflow: no proxies, ${decision.proxyIds}, $connId, $uid")
        }
        return persistAndConstructFlowResponse(connTracker, decision.proxyIds, connId, uid)
    }
}

internal data class ProxyRoutingSnapshot(
    val uid: Int,
    val packageName: String?,
    val appExcludedFromProxy: Boolean,
    val isDnsFirewallMode: Boolean,
    val isProxyEnabled: Boolean,
    val isOrbotProxyEnabled: Boolean,
    val isCustomSocks5Enabled: Boolean,
    val isCustomHttpProxyEnabled: Boolean,
    val isDnsProxyActive: Boolean,
    val orbotProxyAppName: String?,
    val socks5ProxyAppName: String?,
    val httpProxyAppName: String?,
    val dnsProxyAppName: String?,
    val orbotProxyAssignedToApp: Boolean
)
