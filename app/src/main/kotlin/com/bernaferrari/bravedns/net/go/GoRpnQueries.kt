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
import com.bernaferrari.bravedns.database.Severity
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager
import com.bernaferrari.bravedns.rpnproxy.RpnProxyManager.AUTO_SERVER_ID
import com.celzero.firestack.backend.Backend
import com.celzero.firestack.backend.Client
import com.celzero.firestack.backend.Proxy
import com.celzero.firestack.backend.RpnEntitlement
import com.celzero.firestack.backend.RpnProxy
import com.celzero.firestack.backend.RpnServers
import com.celzero.firestack.intra.Tunnel


@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
internal class GoRpnQueries(private val host: GoVpnAdapter) {
    companion object {
        private const val TAG = "TunAdapter;"
    }

    private val tunnel: Tunnel
        get() = host.tunnel

    private fun logEvent(severity: Severity, msg: String, details: String) = host.logEvent(severity, msg, details)

    private fun rethrowIfCancellation(error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
    }

    suspend fun getRpnProps(rpnType: RpnProxyManager.RpnType): Pair<RpnProxyManager.RpnProps?, String?> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip fetching rpn props")
            return Pair(null, "No tun")
        }

        try {
            var errMsg: String? = ""
            val rpn: RpnProxy? = try {
                when (rpnType) {
                    RpnProxyManager.RpnType.WIN -> {
                        tunnel.proxies.rpn().win()
                    }
                    RpnProxyManager.RpnType.EXIT -> {
                        null
                    }
                }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$TAG err rpn proxy($rpnType): ${e.message}")
                errMsg = e.message
                null
            }
            if (rpn == null) { // exit is not an rpn proxy, so return null
                Logger.i(LOG_TAG_PROXY, "$TAG rpn props($rpnType) is null")
                return Pair(null, errMsg)
            }

            val id = rpn.id() ?: ""
            val status = rpn.status()
            val type = rpn.type() ?: ""
            val addr = rpn.addr ?: ""
            val created = rpn.created()
            val expires = rpn.expires()
            val locations = rpn.locations()
            val who = rpn.who() ?: ""
            val prop = RpnProxyManager.RpnProps(id, status, type, addr, created, expires, who, locations)
            return Pair(prop, errMsg)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err rpn props($rpnType): ${e.message}")
            return Pair(null, e.message)
        }
    }

    suspend fun getRpnLocations(rpnType: RpnProxyManager.RpnType): Pair<RpnServers?, String?> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip fetching rpn props")
            return Pair(null, "No tun")
        }

        try {
            var errMsg: String? = ""
            val rpn: RpnProxy? = try {
                when (rpnType) {
                    RpnProxyManager.RpnType.WIN -> {
                        tunnel.proxies.rpn().win()
                    }
                    RpnProxyManager.RpnType.EXIT -> {
                        null
                    }
                }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$TAG err rpn locations($rpnType): ${e.message}")
                errMsg = e.message
                null
            }
            if (rpn == null) { // exit is not an rpn proxy, so return null
                Logger.i(LOG_TAG_PROXY, "$TAG rpn locations($rpnType) is null")
                return Pair(null, errMsg)
            }

            val locations = rpn.locations()
            return Pair(locations, errMsg)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err rpn locations($rpnType): ${e.message}")
            return Pair(null, e.message)
        }
    }

    suspend fun getRpnClientInfoById(id: String): Client? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip fetching rpn props by id")
            return null
        }

        return try {
            // if id is empty or AUTO, resolve to the current win proxy id from the tunnel
            return if (id.isEmpty() || id.equals(AUTO_SERVER_ID, true)) {
                tunnel.proxies.rpn().win().client()
            } else {
                tunnel.proxies.rpn().win().get(id).client()
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get rpn client info by id($id): ${e.message}")
            null
        }
    }

    suspend fun testRpnProxy(): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip test rpn proxy")
            return false
        }
        try {
            val ippcsv = tunnel.proxies.rpn().testWin()
            Logger.i(LOG_TAG_PROXY, "$TAG test rpn-win proxy: $ippcsv")
            logEvent(Severity.LOW, "test rpn proxy", "test rpn-win proxy, $ippcsv")
            return !ippcsv.isNullOrEmpty()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err test rpn-win proxy: ${e.message}")
        }
        return false
    }

    suspend fun getEntitlementDetails(prevBytes: ByteArray?, deviceId: String): RpnEntitlement? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip get entitlement details")
            return null
        }

        try {
            val rpnEnt = tunnel.proxies.rpn().entitlementFrom(prevBytes,  Backend.RpnWin, deviceId)
            Logger.i(LOG_TAG_PROXY, "$TAG entitlement details: $rpnEnt")
            return rpnEnt
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get entitlement details: ${e.message}")
            return null
        }

    }

    suspend fun isWinRegistered(): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip is win(rpn) registered")
            return false
        }
        return try {
            val res = tunnel.proxies.rpn().win() != null
            Logger.i(LOG_TAG_PROXY, "$TAG is win(rpn) registered? $res")
            res
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            false
        }
    }

    suspend fun getWinProxyId(): String? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip get win proxy id")
            return null
        }
        return try {
            val id = tunnel.proxies.rpn().win().id()
            id
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get win proxy id: ${e.message}")
            null
        }
    }

    suspend fun getWinIdentifier(): String? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip get win(rpn)")
            return null
        }

        try {
            return tunnel.proxies.rpn().win().who()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get win(rpn): ${e.message}")
            return null
        }
    }

    suspend fun getWinByKey(key: String): Proxy? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip get win(rpn) by key")
            return null
        }
        if (key.isEmpty() || key.equals(AUTO_SERVER_ID, true) || key == Backend.RpnWin) {
            return try {
                tunnel.proxies.rpn().win()
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$TAG err get win(rpn): ${e.message}")
                null
            }
        }
        return try {
            val win = tunnel.proxies.rpn().win().get(key)
            Logger.i(LOG_TAG_PROXY, "$TAG win(rpn) found by key: $key")
            win
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err get win(rpn) by key($key): ${e.message}")
            null
        }
    }

    suspend fun getActiveWinKidsProxies(): Set<String> {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip get active win(rpn) proxies")
            return emptySet()
        }

        return try {
            val kids = tunnel.proxies.rpn().win().kids()
            val set: MutableSet<String> = mutableSetOf()
            if (kids.len() > 0 ) {
                for (i in 0 until kids.len()) {
                    set.add(kids.get(i).key)
                }
            }
            Logger.d(LOG_TAG_PROXY, "$TAG active win(rpn) proxies: $set")
            set
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err get active win(rpn) proxies: ${e.message}")
            emptySet()
        }
    }

    suspend fun initiateRpnPing(id: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip ping win(rpn) proxy by id")
            return false
        }
        if (id.isEmpty() || id.equals(AUTO_SERVER_ID, true) || id == Backend.RpnWin) {
            return try {
                tunnel.proxies.rpn().win().ping()
                true
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$TAG err get win(rpn): ${e.message}")
                false
            }
        }
        return try {
            tunnel.proxies.rpn().win().get(id).ping()
            true
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err ping win(rpn) proxy by id($id): ${e.message}")
            false
        }
    }

    suspend fun getWinExpiryTs(): Long? {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip fetching win(rpn) expires")
            return null
        }
        try {
            return tunnel.proxies.rpn().win().expires()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$TAG err get win(rpn) expires: ${e.message}")
            return null
        }
    }

    suspend fun getActiveEntitlement(): RpnEntitlement? = try {
        if (tunnel.isConnected) tunnel.proxies.rpn().win()?.entitlement() else null
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        rethrowIfCancellation(error)
        Logger.w(LOG_TAG_PROXY, "$TAG active entitlement unavailable", error)
        null
    }

    suspend fun isRpnReachable(csv: String): Boolean {
        if (!tunnel.isConnected) {
            Logger.i(LOG_TAG_PROXY, "$TAG no tunnel, skip ping rpn proxy")
            return false
        }
        return try {
            val res = tunnel.proxies.rpn().win().router().reaches(csv)
            Logger.i(LOG_TAG_PROXY, "$TAG ping rpn? ($csv) $res")
            res
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$TAG err ping rpn: ${e.message}")
            false
        }
    }

}
