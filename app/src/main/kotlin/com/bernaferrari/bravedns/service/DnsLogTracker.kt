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

package com.bernaferrari.bravedns.service

import Logger
import Logger.LOG_TAG_VPN
import android.content.Context
import android.os.SystemClock
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.database.DnsLog
import com.bernaferrari.bravedns.database.DnsLogRepository
import com.bernaferrari.bravedns.net.doh.Transaction
import com.bernaferrari.bravedns.util.Constants.Companion.INVALID_UID
import com.bernaferrari.bravedns.util.ResourceRecordTypes
import com.bernaferrari.bravedns.util.Utilities.getCountryCode
import com.bernaferrari.bravedns.util.Utilities.getFlag
import com.bernaferrari.bravedns.util.Utilities.makeAddressPair
import com.bernaferrari.bravedns.util.Utilities.normalizeIp
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.DNSSummary
import java.util.Calendar
import java.util.concurrent.TimeUnit

class DnsLogTracker
internal constructor(
    private val dnsLogRepository: DnsLogRepository,
    private val context: Context
) {

    internal fun isBlockedDnsDestination(alreadyBlocked: Boolean, destination: java.net.InetAddress): Boolean =
        alreadyBlocked || destination.isAnyLocalAddress

    companion object {

        // Some apps like firefox, instagram do not respect ttls
        // add a reasonable grace period to account for that
        // for eg: https://support.mozilla.org/en-US/questions/1213045
        val DNS_TTL_GRACE_SEC = TimeUnit.MINUTES.toSeconds(5L)
        private const val RDATA_MAX_LENGTH = 100
        private const val EMPTY_RESPONSE = "--"
    }

    private val vpnStateMap = HashMap<Transaction.Status, BraveVPNService.State>()

    init {
        vpnStateMap[Transaction.Status.COMPLETE] = BraveVPNService.State.WORKING
        vpnStateMap[Transaction.Status.SEND_FAIL] = BraveVPNService.State.NO_INTERNET
        vpnStateMap[Transaction.Status.NO_RESPONSE] = BraveVPNService.State.DNS_SERVER_DOWN
        vpnStateMap[Transaction.Status.TRANSPORT_ERROR] = BraveVPNService.State.DNS_SERVER_DOWN
        vpnStateMap[Transaction.Status.BAD_QUERY] = BraveVPNService.State.DNS_ERROR
        vpnStateMap[Transaction.Status.CLIENT_ERROR] = BraveVPNService.State.DNS_ERROR
        vpnStateMap[Transaction.Status.BAD_RESPONSE] = BraveVPNService.State.DNS_ERROR
        vpnStateMap[Transaction.Status.INTERNAL_ERROR] = BraveVPNService.State.APP_ERROR
    }

    fun processOnResponse(summary: DNSSummary): Transaction {
        val latencyMs = (TimeUnit.SECONDS.toMillis(1L) * summary.latency).toLong()
        var uid = INVALID_UID

        try {
            uid = summary.uid.toInt()
        } catch (_: NumberFormatException) {
            Logger.w(LOG_TAG_VPN, "onQuery: invalid uid: ${summary.uid}, using default uid: $uid")
        }

        val transaction = Transaction()
        // remove the trailing dot from the qName if present, it causes discrepancies in the
        // stats summary page when qname is used along domain from ConnectionTracker
        transaction.qName = summary.qName.dropLastWhile { it == '.' }
        transaction.type = summary.qType
        transaction.uid = uid
        transaction.id = summary.id
        transaction.queryTime = summary.start
        transaction.transportType = Transaction.TransportType.getType(summary.type)
        transaction.response = summary.rData ?: ""
        transaction.responseCode = summary.rCode
        transaction.ttl = summary.rTtl
        transaction.latency = latencyMs
        transaction.serverName = summary.server ?: ""
        transaction.status = Transaction.Status.fromId(summary.status)
        transaction.responseCalendar = Calendar.getInstance()
        transaction.blocklist = summary.blocklists ?: ""
        transaction.relayName = summary.rpid ?: ""
        transaction.proxyId = summary.pid ?: ""
        transaction.msg = summary.fid + "; " +summary.origin + "; " + summary.msg + "; " + summary.extra
        transaction.upstreamBlock = summary.upstreamBlocks
        transaction.region = summary.region
        transaction.isCached = summary.cached
        transaction.dnssecOk = summary.`do`
        transaction.dnssecValid = summary.ad
        transaction.blockedTarget = summary.blockedTarget
        transaction.isEch = summary.ech
        return transaction
    }

    suspend fun makeDnsLogObj(transaction: Transaction): DnsLog {
        val dnsLog = DnsLog()

        dnsLog.uid = transaction.uid
        dnsLog.blockLists = transaction.blocklist
        dnsLog.resolverId = transaction.id
        dnsLog.proxyId = transaction.proxyId
        dnsLog.relayIP = transaction.relayName
        dnsLog.dnsType = transaction.transportType.ordinal
        dnsLog.latency = transaction.latency
        dnsLog.queryStr = transaction.qName
        dnsLog.responseTime = transaction.latency
        dnsLog.serverIP = transaction.serverName
        dnsLog.status = transaction.status.name
        dnsLog.time = transaction.queryTime
        dnsLog.ttl = transaction.ttl
        dnsLog.msg = transaction.msg
        dnsLog.upstreamBlock = transaction.upstreamBlock
        dnsLog.region = transaction.region
        dnsLog.isCached = transaction.isCached
        dnsLog.dnssecOk = transaction.dnssecOk
        dnsLog.dnssecValid = transaction.dnssecValid
        dnsLog.blockedTarget = transaction.blockedTarget
        dnsLog.isEch = transaction.isEch
        val typeName = ResourceRecordTypes.getTypeName(transaction.type.toInt())
        if (typeName == ResourceRecordTypes.UNKNOWN) {
            dnsLog.typeName = transaction.type.toString()
        } else {
            dnsLog.typeName = typeName.desc
        }

        dnsLog.resolver = transaction.serverName

        dnsLog.isBlocked = transaction.id == Backend.BlockAll || transaction.id == Backend.Block
        when (transaction.status) {
            Transaction.Status.COMPLETE -> recordAnswer(dnsLog, transaction)
            Transaction.Status.START -> {
                dnsLog.response = transaction.response.take(RDATA_MAX_LENGTH).ifEmpty { transaction.status.name }
                dnsLog.flag = context.getString(R.string.unicode_start_sign)
            }
            else -> {
                dnsLog.response = transaction.status.name
                dnsLog.flag = context.getString(R.string.unicode_warning_sign)
            }
        }

        val owner = trafficAppIdentity(context, transaction.uid)
        dnsLog.appName = owner.name
        dnsLog.packageName = owner.packageName
        return dnsLog
    }

    private fun recordAnswer(log: DnsLog, transaction: Transaction) {
        val response = transaction.response
        if (!ResourceRecordTypes.mayContainIP(transaction.type.toInt())) {
            log.response = response.take(RDATA_MAX_LENGTH)
            log.flag = context.getString(R.string.unicode_check_sign)
            return
        }

        val addresses = response.split(',')
        val destination = normalizeIp(addresses.first())
        if (destination == null) {
            // HTTPS/SVCB can contain text. Firestack uses "--" for an absent answer.
            log.flag = context.getString(R.string.unicode_question_sign)
            if (response.isNotEmpty()) log.response = response.take(RDATA_MAX_LENGTH)
            if (response == EMPTY_RESPONSE && (transaction.blocklist.isNotEmpty() || transaction.upstreamBlock)) {
                log.isBlocked = true
            }
            return
        }

        val country = getCountryCode(destination, context)
        log.response = makeAddressPair(country, addresses.first())
        log.responseIps = buildString {
            append(log.response)
            for (index in 1 until addresses.size) {
                val ip = addresses[index]
                append(',').append(makeAddressPair(getCountryCode(normalizeIp(ip), context), ip))
            }
        }
        log.isBlocked = isBlockedDnsDestination(log.isBlocked, destination)
        log.flag = getFlagIfPresent(country)
    }

    private fun getFlagIfPresent(hostAddress: String?): String {
        if (hostAddress == null) {
            return context.getString(R.string.unicode_warning_sign)
        }
        return getFlag(hostAddress)
    }

    suspend fun insertBatch(logs: List<*>) {
        @Suppress("UNCHECKED_CAST")
        val dnsLogs = (logs as? List<DnsLog>) ?: return
        dnsLogRepository.insertBatch(dnsLogs)
    }

    fun updateVpnConnectionState(service: BraveVPNService, transaction: Transaction?) {
        if (transaction == null) return

        // Update the connection state.  If the transaction succeeded, then the connection is
        // working.
        // If the transaction failed, then the connection is not working.
        // commented the code for reporting good or bad network.
        // Connection state will be unknown if the transaction is blocked locally in that case,
        // transaction status will be set as complete. So introduced check while
        // setting the connection state.
        if (transaction.status === Transaction.Status.COMPLETE) {
            // skip updating the connection state if the transaction was resolved locally.
            // locally resolved transaction has no server name, indicating it was blocked
            // by a local rule either a firewall rule or the local DNS blocklist.

            if (isLocallyResolved(transaction)) return

            VpnController.onRemoteDnsConnection(service, transaction.serverName, transaction.isEch)
        } else {
            val vpnState = vpnStateMap[transaction.status] ?: BraveVPNService.State.FAILING
            VpnController.onConnectionStateChanged(service, vpnState)
        }
    }

    private fun isLocallyResolved(transaction: Transaction?): Boolean {
        if (transaction == null) return false

        return transaction.serverName.isEmpty()
    }
}
