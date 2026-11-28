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
package com.bernaferrari.bravedns.customdownloader

import Logger
import Logger.LOG_TAG_DOWNLOAD
import Logger.LOG_TAG_VPN
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.database.IpInfo
import com.bernaferrari.bravedns.database.IpInfoRepository
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.util.JsonHelper
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import inet.ipaddr.AddressStringException
import inet.ipaddr.IPAddressString
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import com.bernaferrari.bravedns.network.IpInfoApi
import java.io.IOException

object IpInfoDownloader: KoinComponent {

    private val persistentState by inject<PersistentState>()
    private val db by inject<IpInfoRepository>()

    private const val TAG = "IpInfoDownloader"
    private val backoffLock = Any()
    private var retryAfterTimestamp = 0L
    private var retryAttemptCount = 0
    private const val HTTP_TOO_MANY_REQUEST_CODE = 429
    private const val COOL_DOWN_PERIOD_MILLIS: Long = 1 * 60 * 60 * 1000 // 1 hour
    internal const val MAX_COOLDOWN_MILLIS: Long = 24 * 60 * 60 * 1000L

    internal fun computeRateLimitCooldownMs(attempt: Int): Long {
        if (attempt >= 5) return MAX_COOLDOWN_MILLIS
        val multiplier = 1L shl attempt.coerceAtLeast(0)
        return (COOL_DOWN_PERIOD_MILLIS * multiplier).coerceAtMost(MAX_COOLDOWN_MILLIS)
    }

    suspend fun fetchIpInfoIfRequired(ipToLookup: String) {
        if (!persistentState.downloadIpInfo) {
            return
        }

        val isLanIp = isLanIp(ipToLookup)
        if (isLanIp == null || isLanIp) {
            // if the ip is LAN IPv4 or IPv6, skip download
            Logger.vv(LOG_TAG_DOWNLOAD, "$TAG; lan-ip ($ipToLookup), skip download")
            return
        }

        // check in database whether the ip info is already downloaded
        val ipInfo = db.getIpInfo(ipToLookup)
        if (ipInfo != null) {
            Logger.vv(LOG_TAG_DOWNLOAD, "$TAG; already available, skip download")
            return
        }

        Logger.vv(LOG_TAG_DOWNLOAD, "$TAG; not present, proceed download...")
        val downloadSuccessful = performIpInfoDownload(ipToLookup)
        Logger.d(LOG_TAG_DOWNLOAD, "$TAG; download complete, success? $downloadSuccessful")
    }

    internal fun isLanIp(ipAddress: String): Boolean? {
        try {
            val ip = IPAddressString(ipAddress).address ?: return null

            return ip.isLoopback || ip.isLocal || ip.isAnyLocal || ip.isZero
        } catch (e: AddressStringException) {
            Logger.e(LOG_TAG_VPN, "err in isLanIp ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            Logger.e(LOG_TAG_VPN, "err in isLanIp ${e.message}", e)
        }
        return null
    }


    private suspend fun performIpInfoDownload(ipToLookup: String): Boolean {
        val now = System.currentTimeMillis()
        val retryAfter = synchronized(backoffLock) { retryAfterTimestamp }
        if (now < retryAfter) {
            val remainingTime = retryAfter - now
            Logger.i(LOG_TAG_DOWNLOAD, "$TAG; too many req, no attempt to download for $remainingTime")
            return false
        }

        return try {
            val downloadResponse =
                IpInfoApi.downloadIpInfo(persistentState.routeRethinkInRethink, ipToLookup)
            // in case if the response error is 429 do not send requests for next 5 minutes
            // if the response is 429 for second time, then exponentially increase the break time
            if (downloadResponse == null) {
                Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download failed: response is null")
                return false
            }

            if (downloadResponse.isSuccessful) {
                val jsonResponse = downloadResponse.body
                if (jsonResponse == null) {
                    Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download failed: response body is null")
                    return false
                }
                val ipInfo = parseIpInfoFromJson(jsonResponse)
                if (ipInfo == null) {
                    Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download failed: ip is null")
                    return false
                }
                db.insertAsync(ipInfo)
                synchronized(backoffLock) {
                    retryAttemptCount = 0
                    retryAfterTimestamp = 0L
                }
                Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download successful: $jsonResponse")
                true
            } else {
                if (downloadResponse.code == HTTP_TOO_MANY_REQUEST_CODE) {
                    Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download failed: ${downloadResponse.code} ${downloadResponse.message}")
                    synchronized(backoffLock) {
                        val coolDownPeriodMillis = computeRateLimitCooldownMs(retryAttemptCount)
                        retryAfterTimestamp = System.currentTimeMillis() + coolDownPeriodMillis
                        retryAttemptCount++
                    }
                }

                Logger.i(LOG_TAG_DOWNLOAD, "$TAG; download failed: ${downloadResponse.code} ${downloadResponse.message}")
                false
            }
        } catch (e: IOException) {
            Logger.i(LOG_TAG_DOWNLOAD, "$TAG; err while download: ${e.localizedMessage}")
            false
        } catch (e: IllegalStateException) {
            Logger.i(LOG_TAG_DOWNLOAD, "$TAG; err while download: ${e.localizedMessage}")
            false
        }
    }

    private fun parseIpInfoFromJson(ipInfoJson: JsonObject): IpInfo? {
        try {
            val ipInfo = JsonHelper.json.decodeFromJsonElement(IpInfo.serializer(), ipInfoJson)
            ipInfo.createdTs = System.currentTimeMillis()
            return ipInfo
        } catch (e: SerializationException) {
            Logger.w(LOG_TAG_DOWNLOAD, "$TAG; err parsing ip info: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            Logger.w(LOG_TAG_DOWNLOAD, "$TAG; err parsing ip info: ${e.message}", e)
        }
        return null
    }
}
