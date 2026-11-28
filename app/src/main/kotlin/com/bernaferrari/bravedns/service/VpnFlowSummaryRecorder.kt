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
import android.os.SystemClock.elapsedRealtime
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.customdownloader.IpInfoDownloader
import com.bernaferrari.bravedns.data.ConnTrackerMetaData
import com.bernaferrari.bravedns.data.ConnectionSummary
import com.bernaferrari.bravedns.database.ConnectionTracker
import com.bernaferrari.bravedns.net.go.GoVpnAdapter
import com.bernaferrari.bravedns.service.ProxyManager.isNotLocalAndRpnProxy
import com.bernaferrari.bravedns.service.BraveVPNService.CidKey
import com.bernaferrari.bravedns.util.Utilities
import com.celzero.firestack.intra.FlowSummary
import com.celzero.firestack.intra.Mark
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.ExpiringCache



/** Focused collaborator extracted from BraveVPNService. */
@Suppress("TooManyFunctions")
internal class VpnFlowSummaryRecorder(private val host: BraveVPNService) {

    private fun logd(msg: String) = host.logd(msg)

    private val rethinkUid: Int
        get() = host.rethinkUid

    private val netLogTracker: NetLogTracker
        get() = host.netLogTracker

    private val trackedConnMetaData: ExpiringCache<String, ConnTrackerMetaData>
        get() = host.trackedConnMetaData

    private val activeCids: MutableSet<CidKey>
        get() = host.activeCids

    private val activeClosableCids: MutableSet<String>
        get() = host.activeClosableCids

    private var lastRxTrafficTime: Long
        get() = host.lastRxTrafficTime
        set(value) { host.lastRxTrafficTime = value }

    private val vpnAdapter: GoVpnAdapter?
        get() = host.vpnAdapter

    private fun isPrimaryUser(): Boolean = host.isPrimaryUser()

    private fun io(s: String, f: suspend () -> Unit) = host.io(s, f)

    private suspend fun firewall(
        metadata: ConnTrackerMetaData,
        domains: String?,
        anyRealIpBlocked: Boolean,
        isSplApp: Boolean,
        rinr: Boolean,
        isAlg: Boolean,
    ): FirewallRuleset = host.firewall(metadata, domains, anyRealIpBlocked, isSplApp, rinr, isAlg)


    // no need of go2kt here as it is called from go and just performs db operations
    // requires go2kt if there any calls to go functions
    fun recordPostflow(s: FlowSummary?) {
        if (s == null) {
            Logger.i(LOG_TAG_VPN, "received null summary for socket")
            return
        }

        if (s.id.isEmpty()) { // this should not happen, but just in case
            // in case of empty connId, insert a new entry
            val cid = "debug-" + Utilities.getRandomString(8)
            val uid = FirewallManager.appId(s.uid.toIntOrNull() ?: Constants.INVALID_UID, isPrimaryUser())
            val cm = createConnTrackerMetaData(
                    uid,
                    uid,
                    s.target,
                    0,
                    s.target,
                    0,
                    0,
                    proxyDetails = s.pid,
                    "",
                    s.target,
                    cid,
                    ConnectionTracker.ConnType.UNMETERED,
                )
            netLogTracker.writeIpLog(cm)
            return
        }

        val durationSec = (s.duration / 1000).toInt()
        val isNotLocalProxy = isNotLocalAndRpnProxy(s.pid)

        val cm = getConnTrackerMetaData(s.id)
        if (cm != null) { // if the connection metadata is already tracked, insert with summary
            var proxyRule = ""
            if (s.pid.isNotEmpty() && isNotLocalProxy) {
                proxyRule = FirewallRuleset.RULE12.id
            }

            val isRethink = cm.uid == rethinkUid
            cm.proxyDetails = s.pid
            cm.rpid = s.rpid
            cm.downloadBytes = s.rx
            cm.uploadBytes = s.tx
            cm.duration = durationSec
            cm.synack = s.rtt
            cm.message = s.msg
            cm.destIP = s.target
            cm.isBlocked = if (proxyRule.isEmpty()) true else cm.isBlocked
            cm.blockedByRule = proxyRule.ifEmpty { FirewallRuleset.RULE18.id }
            logd("onSocketClosed-flow/postflow: $s, pid: ${s.pid.isNullOrEmpty()}, cm: $cm")
            if (isRethink) {
                netLogTracker.writeRethinkLog(cm)
            } else {
                netLogTracker.writeIpLog(cm)
            }
            return // no need to proceed further as no need to update the summary
        }

        // set the flag as null, will calculate the flag based on the target
        val connectionSummary =
            ConnectionSummary(
                s.uid,
                s.pid,
                s.rpid,
                s.id,
                s.rx,
                s.tx,
                durationSec,
                s.rtt, // updated in synack var
                s.msg,
                s.target,
                null
            )
        logd("onSocketClosed: $s")

        if (s.uid.isNullOrEmpty()) {
            Logger.e(LOG_TAG_VPN, "onSocketClosed: missing uid, summary: $s")
            return
        }

        // note the last time when there is a connection update with download traffic
        // useful to detect data stalls
        if (s.rx  > 0) {
            lastRxTrafficTime = elapsedRealtime()
        }

        try {
            val key: CidKey
            if (s.uid == rethinkUid.toString()) {
                // update rethink summary
                key = CidKey(connectionSummary.connId, rethinkUid)
                netLogTracker.updateRethinkSummary(connectionSummary)
            } else {
                // other apps summary
                // convert the uid to app id
                val uid = FirewallManager.appId(s.uid.toInt(), isPrimaryUser())
                key = CidKey(connectionSummary.connId, uid)
                netLogTracker.updateIpSummary(connectionSummary)
            }
            synchronized(activeCids) {
                activeCids.remove(key)
            }
            synchronized(activeClosableCids) {
                activeClosableCids.remove(connectionSummary.connId)
            }
            io("dlIpInfo") {
                IpInfoDownloader.fetchIpInfoIfRequired(s.target)
            }
        } catch (e: NumberFormatException) {
            Logger.e(LOG_TAG_VPN, "onSocketClosed: ${e.message}", e)
        }
    }

    fun getConnTrackerMetaData(cid: String): ConnTrackerMetaData? {
        val cm = trackedConnMetaData.getIfPresent(cid)
        trackedConnMetaData.invalidate(cid)
        return cm
    }

    fun persistAndConstructFlowResponse(
        cm: ConnTrackerMetaData?,
        proxyIds: String,
        connId: String,
        uid: Int
    ): Mark {
        // override exit in case of rethink plus subscription
        // case: do not override the proxyId in case of rethink as rethink's traffic should
        // always use Exit proxy not the rpn proxy


        if (cm != null) {
            // in case of multiple proxies we do not need to write the log as we are not sure
            // which proxy is used for the connection, so wait for the postflow/onSocketClosed
            // to write the log, until that maintain the connTrackerMetaData in a set
            val containsMultipleProxy = proxyIds
                .split(",")
                .map { it.trim() }.count { it.isNotEmpty() } > 1
            if (containsMultipleProxy && !cm.isBlocked) {
                trackedConnMetaData.put(cm.connId, cm)
                if (DEBUG) logd("flow/inflow/postflow: multiple proxies for connId: $connId, proxies: $proxyIds, uid: $uid, cache-size: ${trackedConnMetaData.size()}, cm: $cm")
            } else {
                cm.proxyDetails = proxyIds // contains only one proxy id

                // set proxied rule if the proxy is ipn
                if (proxyIds.isNotEmpty() && isNotLocalAndRpnProxy(proxyIds)) {
                    cm.blockedByRule = FirewallRuleset.RULE12.id
                }

                if (uid == rethinkUid) {
                    netLogTracker.writeRethinkLog(cm)
                } else {
                    netLogTracker.writeIpLog(cm)
                }
            }
            logd("flow/inflow: connTracker: $cm, isRethink? ${cm.uid == rethinkUid}")
        }

        val mark = Mark()

        mark.pidcsv = proxyIds
        mark.cid = connId
        // no need to handle rethink
        mark.uid = uid.toString()
        if (cm == null) {
            Logger.info(LOG_TAG_VPN) {
                "flow/inflow: returning mark: $mark for connId: $connId, uid: $uid, cm: null"
            }
        } else {
            Logger.info(LOG_TAG_VPN) {
                "flow/inflow: returning mark: $mark for src(${cm.sourceIP}: ${cm.sourcePort}), dest(${cm.destIP}:${cm.destPort}, ${cm.query})"
            }
        }
        return mark
    }

    fun createConnTrackerMetaData(
        uid: Int,
        usrId: Int,
        srcIp: String,
        srcPort: Int,
        dstIp: String,
        dstPort: Int,
        protocol: Int,
        proxyDetails: String = "",
        blocklists: String = "",
        query: String? = "",
        connId: String,
        connType: ConnectionTracker.ConnType
    ): ConnTrackerMetaData {

        // Ref: ipaddress doc:
        // https://seancfoley.github.io/IPAddress/ipaddress.html#host-name-or-address-with-port-or-service-name
        logd(
            "createConnInfoObj: uid: $uid, srcIp: $srcIp, srcPort: $srcPort, dstIp: $dstIp, dstPort: $dstPort, protocol: $protocol, query: $query, connId: $connId"
        )

        return ConnTrackerMetaData(
            uid,
            usrId,
            srcIp,
            srcPort,
            dstIp,
            dstPort,
            System.currentTimeMillis(),
            false, /*blocked?*/
            "", /*rule*/
            proxyDetails,
            blocklists,
            protocol,
            query,
            connId,
            connType.value
        )
    }

    fun handleExpiredConnMetaData(cm: ConnTrackerMetaData, cause: ExpiringCache.RemovalCause) {
        if (cause != ExpiringCache.RemovalCause.EXPIRED) return

        val isRethink = cm.uid == rethinkUid
        cm.proxyDetails = ""
        cm.rpid = ""
        cm.downloadBytes = 0L
        cm.uploadBytes = 0L
        cm.duration = 0
        cm.synack = 0L
        cm.message = "no metadata"
        if (isRethink) {
            netLogTracker.writeRethinkLog(cm)
        } else {
            netLogTracker.writeIpLog(cm)
        }
        Logger.d(LOG_TAG_VPN, "expired connMetaData, close conns: $cm")
    }

    fun addCidToTrackedCidsToCloseIfNeeded(cid: String, rule: FirewallRuleset) {
        // no need to track the blocked connections, as they will be closed
        if (FirewallRuleset.ground(rule)) {
            return
        }
        // skip the connections if the rules is part of any bypass rules
        // like, app bypass, dns bypass, domain trust, ip trust
        if (FirewallRuleset.isBypassRule(rule)) {
            return
        }

        Logger.v(LOG_TAG_VPN, "firewall-rule $rule, adding to trackedCids to close, $cid")
        synchronized(activeClosableCids) {
            activeClosableCids.add(cid)
        }
    }

    // this method is called when the device is locked, so no need to check for device lock here
    fun closeTrackedConnsOnDeviceLock() {
        io("devLockCloseConns") {
            val cidsToClose: List<String> = synchronized(activeClosableCids) {
                if (activeClosableCids.isEmpty()) emptyList<String>()

                val snapshot = activeClosableCids.toList()
                activeClosableCids.clear()
                snapshot
            }
            if (cidsToClose.isNotEmpty()) {
                vpnAdapter?.closeConnections(cidsToClose, isUid = false, "dev-lock-close-conns")
            }
        }
    }

    suspend fun processFirewallRequest(
        metadata: ConnTrackerMetaData,
        domains: String?,
        anyRealIpBlocked: Boolean = false,
        blocklists: String = "",
        isSplApp: Boolean = false,
        rinr: Boolean,
        isAlg: Boolean = false,
    ) {
        val rule = firewall(metadata, domains, anyRealIpBlocked, isSplApp, rinr, isAlg)

        metadata.blockedByRule = rule.id
        metadata.blocklists = blocklists

        val blocked = FirewallRuleset.ground(rule)
        metadata.isBlocked = blocked

        addCidToTrackedCidsToCloseIfNeeded(metadata.connId, rule)

        logd("firewall-rule $rule on conn: ${metadata.connId}; $metadata")
        return
    }

    fun hasCid(connId: String, uid: Int): Boolean {
        // get app id from uid
        val uid0 = FirewallManager.appId(uid, isPrimaryUser())
        val key = CidKey(connId, uid0)
        synchronized(activeCids) {
            return activeCids.contains(key)
        }
    }
}
