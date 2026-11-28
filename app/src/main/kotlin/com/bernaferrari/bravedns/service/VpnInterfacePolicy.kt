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
import android.app.KeyguardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock.elapsedRealtime
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.util.BackgroundAccessibilityService
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS
import com.bernaferrari.bravedns.util.IPUtil
import com.bernaferrari.bravedns.util.InternetProtocol
import com.bernaferrari.bravedns.util.KnownPorts
import com.bernaferrari.bravedns.util.Utilities
import com.bernaferrari.bravedns.util.Utilities.isAtleastR
import com.bernaferrari.bravedns.util.Utilities.isUnspecifiedIp
import inet.ipaddr.HostName
import inet.ipaddr.IPAddressString
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random




internal fun isCustomLanDnsAddress(ip: String, ipv4: String, ipv6: String, internetProtocolType: Int): Boolean {
    val ipv4Matches = ipv4.isNotEmpty() && ip == ipv4
    val ipv6Matches = ipv6.isNotEmpty() && ip == ipv6
    return when (internetProtocolType) {
        InternetProtocol.IPv4.id -> ipv4Matches
        InternetProtocol.IPv6.id -> ipv6Matches
        InternetProtocol.IPv46.id, InternetProtocol.ALWAYSv46.id -> ipv4Matches || ipv6Matches
        else -> ipv4Matches
    }
}

internal fun refreshUnderlyingNetworkStateIfStale(
    curnet: ConnectionMonitor.UnderlyingNetworks,
    cm: ConnectivityManager,
    now: Long = elapsedRealtime()
) {
    if (abs(now - curnet.lastUpdated) <= Constants.ACTIVE_NETWORK_CHECK_THRESHOLD_MS) return
    curnet.lastUpdated = now
    curnet.isActiveNetworkMetered = cm.isActiveNetworkMetered
    val cap = cm.getNetworkCapabilities(cm.activeNetwork)
    curnet.isActiveNetworkCellular = cap?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
}

/** Focused collaborator extracted from BraveVPNService. */
@Suppress("TooManyFunctions")
internal class VpnInterfacePolicy(private val host: BraveVPNService) {

    private fun logd(msg: String) = host.logd(msg)

    private val persistentState: PersistentState
        get() = host.persistentState

    private val underlyingNetworks: ConnectionMonitor.UnderlyingNetworks?
        get() = host.underlyingNetworks

    private val cm: ConnectivityManager
        get() = host.cm

    private val vpnTunRoutes: VpnTunRoutes
        get() = host.vpnTunRoutes

    private val vpnNotificationManager: VpnNotificationManager
        get() = host.vpnNotificationManager

    private var keyguardManager: KeyguardManager?
        get() = host.keyguardManager
        set(value) { host.keyguardManager = value }

    private var accessibilityHearbeatTimestamp: Long
        get() = host.accessibilityHearbeatTimestamp
        set(value) { host.accessibilityHearbeatTimestamp = value }

    private var isAccessibilityServiceFunctional: Boolean
        get() = host.isAccessibilityServiceFunctional
        set(value) { host.isAccessibilityServiceFunctional = value }

    private val rand: Random
        get() = host.rand

    private val baseWaitMs = TimeUnit.MILLISECONDS.toMillis(50)

    private fun isLockdown(): Boolean = host.isLockdown()

    private fun getSystemService(name: String): Any? = host.getSystemService(name)


    @Suppress("CyclomaticComplexMethod")
    fun isVpnDns(ip: String): Boolean {
        val isCustomLanIp = persistentState.customLanIpMode
        if (isCustomLanIp) {
            val customDnsIp4 = persistentState.customLanDnsIpv4
            val customDnsIp6 = persistentState.customLanDnsIpv6
            val ipv4Parts = customDnsIp4.split("/").firstOrNull() ?: ""
            val ipv6Parts = customDnsIp6.split("/").firstOrNull() ?: ""
            val ipv4 = HostName(ipv4Parts).toString()
            val ipv6 = HostName(ipv6Parts).toString()
            return isCustomLanDnsAddress(ip, ipv4, ipv6, persistentState.internetProtocolType)
        } else {
            val (fakeDnsIpv4, fakeDnsIpv6) = vpnTunRoutes.dnsLanIps()
            return when (persistentState.internetProtocolType) {
                InternetProtocol.IPv4.id -> {
                    ip == fakeDnsIpv4
                }

                InternetProtocol.IPv6.id -> {
                    ip == fakeDnsIpv6
                }

                InternetProtocol.IPv46.id -> {
                    ip == fakeDnsIpv4 || ip == fakeDnsIpv6
                }

                InternetProtocol.ALWAYSv46.id -> {
                    ip == fakeDnsIpv4 || ip == fakeDnsIpv6
                }

                else -> {
                    ip == fakeDnsIpv4
                }
            }
        }
    }

    fun isDns(port: Int): Boolean {
        return KnownPorts.isDns(port)
    }

    fun isPrivateDns(port: Int): Boolean {
        return KnownPorts.isDoT(port)
    }

    fun isConnectionMetered(dst: String): Boolean {
        val curnet = underlyingNetworks
        // assume active network until underlying networks are set by ConnectionMonitor
        // do not use persistentState.useMultipleNetworks
        val useActive = curnet == null || curnet.useActive
        val treatMobileAsMetered = persistentState.treatOnlyMobileNetworkAsMetered
        if (!useActive || isLockdown()) {
            return if (treatMobileAsMetered) {
                // Note: should this check be a combination of cellular & metered?
                isIfaceCellular(dst)
            } else {
                isIfaceMetered(dst)
            }
        }
        return if (treatMobileAsMetered) {
            isActiveIfaceCellular()
        } else {
            isActiveIfaceMetered()
        }
    }

    fun isIfaceCellular(dst: String): Boolean {
        val dest = IPAddressString(dst)
        if (dest.isEmpty) {
            Logger.e(LOG_TAG_VPN, "invalid destination IP: $dst")
            return isActiveIfaceCellular()
        }

        val curnet = underlyingNetworks
        val cap =
            if (dest.isZero || dest.isIPv6) { // wildcard addrs(::80, ::443, etc.) are bound to ipv6
                // if there are no network to be bound, fallback to active network
                if (curnet?.ipv6Net?.isEmpty() == true) {
                    return isActiveIfaceCellular()
                }
                curnet?.ipv6Net?.firstOrNull()?.capabilities
            } else {
                // if there are no network to be bound, fallback to active network
                if (curnet?.ipv4Net?.isEmpty() == true) {
                    return isActiveIfaceCellular()
                }
                curnet?.ipv4Net?.firstOrNull()?.capabilities
            }
        // if there are no network to be bound given a destination IP, fallback to active network
        if (cap == null) {
            Logger.e(LOG_TAG_VPN, "no network to be bound for $dst, use active network")
            return isActiveIfaceCellular()
        }
        return cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    fun isCachedIfaceWifi(dst: String? = null): Boolean =
        underlyingNetworks.isKnownWifi(dst?.let { ':' in it || it == "0.0.0.0" })

    fun isIfaceMetered(dst: String): Boolean {
        val dest = IPAddressString(dst)
        if (dest.isEmpty) {
            Logger.e(LOG_TAG_VPN, "invalid destination IP: $dst")
            return isActiveIfaceMetered()
        }

        // Note: check for all networks instead of just the first one
        val curnet = underlyingNetworks
        val cap =
            if (dest.isZero || dest.isIPv6) { // wildcard addrs(::80, ::443, etc.) are bound to ipv6
                // if there are no network to be bound, fallback to active network
                if (curnet?.ipv6Net?.isEmpty() == true) {
                    return isActiveIfaceMetered()
                }
                curnet?.ipv6Net?.firstOrNull()?.capabilities
            } else {
                // if there are no network to be bound, fallback to active network
                if (curnet?.ipv4Net?.isEmpty() == true) {
                    return isActiveIfaceMetered()
                }
                curnet?.ipv4Net?.firstOrNull()?.capabilities
            }

        // if there are no network to be bound given a destination IP, fallback to active network
        if (cap == null) {
            Logger.e(LOG_TAG_VPN, "no network to be bound for $dst, use active network")
            return isActiveIfaceMetered()
        }
        return !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun refreshActiveNetworkStateIfStale(curnet: ConnectionMonitor.UnderlyingNetworks) {
        refreshUnderlyingNetworkStateIfStale(curnet, cm)
    }

    fun isActiveIfaceMetered(): Boolean {
        val curnet = underlyingNetworks ?: return false // assume unmetered
        refreshActiveNetworkStateIfStale(curnet)
        return curnet.isActiveNetworkMetered
    }

    fun isActiveIfaceCellular(): Boolean {
        val curnet = underlyingNetworks ?: return false // assume unmetered
        refreshActiveNetworkStateIfStale(curnet)
        return curnet.isActiveNetworkCellular
    }

    fun is4in6FilterRequired(): Boolean {
        return persistentState.filterIpv4inIpv6
    }

    fun getDomainRule(domain: String?, uid: Int): Pair<DomainRulesManager.Status, String?> {
        if (domain.isNullOrEmpty()) {
            return Pair(DomainRulesManager.Status.NONE, "")
        }

        val domains = if (isAtleastR()) {
            // on Android R and above, go will give the first domain as accurate domain so
            // no need to check further domains
            val d = domain.lowercase(Locale.ROOT).split(",").firstOrNull()
            if (d.isNullOrEmpty()) return Pair(DomainRulesManager.Status.NONE, "")
            listOf(d)
        } else {
            domain.lowercase(Locale.ROOT).split(",")
        }

        if (domains.isEmpty()) {
            return Pair(DomainRulesManager.Status.NONE, "")
        }
        for (d in domains) {
            val status = DomainRulesManager.status(d, uid)
            if (status != DomainRulesManager.Status.NONE) {
                return Pair(status, d)
            }
        }

        return Pair(DomainRulesManager.Status.NONE, domains.firstOrNull())
    }

    fun ipStatus(uid: Int, destIp: String, destPort: Int): IpRulesManager.IpRuleStatus {
        if (destIp.isEmpty() || isUnspecifiedIp(destIp)) {
            return IpRulesManager.IpRuleStatus.NONE
        }
        // is ip:port or ip:* blocked / trusted?
        val statusIpPort = IpRulesManager.hasRule(uid, destIp, destPort)
        if (statusIpPort != IpRulesManager.IpRuleStatus.NONE) {
            return statusIpPort // trusted or blocked or bypassed-universal
        }
        // is ipv4 addr as ipv6 blocked / trusted?
        if (is4in6FilterRequired()) {
            val addr = try {
                IPAddressString(destIp).address
            } catch (_: inet.ipaddr.AddressStringException) {
                return IpRulesManager.IpRuleStatus.NONE
            } catch (_: inet.ipaddr.IncompatibleAddressException) {
                return IpRulesManager.IpRuleStatus.NONE
            }

            val ip4in6 = IPUtil.ip4in6(addr) ?: return IpRulesManager.IpRuleStatus.NONE
            val ip4str = ip4in6.toNormalizedString()
            val statusIpPort4in6 = IpRulesManager.hasRule(uid, ip4str, destPort)
            if (statusIpPort4in6 != IpRulesManager.IpRuleStatus.NONE) {
                return statusIpPort4in6 // trusted or blocked or bypassed-universal
            }
        }
        return statusIpPort
    }

    suspend fun blockBackgroundData(uid: Int): Boolean {
        if (!persistentState.getBlockAppWhenBackground()) return false

        if (!accessibilityServiceFunctional()) {
            Logger.w(LOG_TAG_VPN, "accessibility service not functional, disable bg-block")
            handleAccessibilityFailure()
            return false
        }
        if (keyguardManager == null) {
            keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        }
        // if keyguard is locked, then the app is in background
        val allowed = testWithBackoff { FirewallManager.isAppForeground(uid, keyguardManager) }

        return !allowed
    }

    fun handleAccessibilityFailure() {
        // Disable app not in use behaviour when the accessibility failure is detected.
        persistentState.setBlockAppWhenBackground(false)
        vpnNotificationManager.showAccessibilityStoppedNotification()
    }

    fun accessibilityServiceFunctional(): Boolean {
        val now = elapsedRealtime()
        // Added the INIT_TIME_MS check, encountered a bug during phone restart
        // isAccessibilityServiceRunning default value(false) is passed instead of
        // checking it from accessibility service for the first time.
        if (
            accessibilityHearbeatTimestamp == INIT_TIME_MS ||
            abs(now - accessibilityHearbeatTimestamp) >
            Constants.ACCESSIBILITY_SERVICE_HEARTBEAT_THRESHOLD_MS
        ) {
            accessibilityHearbeatTimestamp = now

            isAccessibilityServiceFunctional =
                Utilities.isAccessibilityServiceEnabled(
                    host,
                    BackgroundAccessibilityService::class.java
                ) &&
                        Utilities.isAccessibilityServiceEnabledViaSettingsSecure(
                            host,
                            BackgroundAccessibilityService::class.java
                        )
        }
        return isAccessibilityServiceFunctional
    }

    suspend fun exponentialBackoff(remainingWaitMs: Long, attempt: Int): Long {
        var tempRemainingWaitMs = remainingWaitMs
        val exponent = exp(attempt)
        val randomValue = rand.nextLong(exponent - baseWaitMs + 1) + baseWaitMs
        val waitTimeMs = min(randomValue, remainingWaitMs)

        tempRemainingWaitMs -= waitTimeMs

        delay(waitTimeMs)

        return tempRemainingWaitMs
    }

    fun exp(pow: Int): Long {
        return if (pow == 0) {
            baseWaitMs
        } else {
            (1 shl pow) * baseWaitMs
        }
    }

    suspend fun testWithBackoff(
        stallSec: Long = 20,
        durationSec: Long = 10,
        test: suspend () -> Boolean
    ): Boolean {
        val minWaitMs = TimeUnit.SECONDS.toMillis(stallSec)
        var remainingWaitMs = TimeUnit.SECONDS.toMillis(durationSec)
        var attempt = 0
        while (remainingWaitMs > 0) {
            if (test()) return true

            remainingWaitMs = exponentialBackoff(remainingWaitMs, attempt)
            attempt += 1
        }

        delay(minWaitMs + remainingWaitMs)

        return false
    }
}
