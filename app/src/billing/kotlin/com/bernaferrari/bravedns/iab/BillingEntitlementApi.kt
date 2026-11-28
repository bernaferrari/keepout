/*
 * Copyright 2026 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.iab

import Logger
import Logger.LOG_IAB
import android.os.Build
import com.android.billingclient.api.BillingClient.ProductType
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.service.PersistentState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant

/**
 * Register / entitlement / ack (and sibling write) calls against the billing backend.
 * Request shapes live in [BillingRequestCodec]; the Ktor transport is [BillingApiFactory].
 */
internal class BillingEntitlementApi(
    private val persistentState: PersistentState,
    private val apiFactory: BillingApiFactory,
) {

    companion object {
        private const val TAG = "BillingBackendClient"
        private val ACK_RETRY_DELAYS = longArrayOf(4_000L, 11_000L)
    }

    private fun currentEnv(): SecureIdentityStore.Env =
        if (persistentState.appTestMode) SecureIdentityStore.Env.TEST
        else SecureIdentityStore.Env.PROD

    suspend fun createOrRegisterCid(
        existingCid: String = "",
        env: SecureIdentityStore.Env = currentEnv(),
    ): CidResult = withContext(Dispatchers.IO) {
        val mname = "createOrRegisterCid"
        try {
            val meta = buildCustomerMeta()
            val cidHeader = existingCid.takeIf { it.isNotBlank() }
            val vcode = persistentState.appVersion.toString()
            Logger.v(LOG_IAB, "$TAG $mname [${env.label}]: calling /d/acc, cidHeader=${if (cidHeader != null) "present(len=${cidHeader.length})" else "absent"}")
            val test = env == SecureIdentityStore.Env.TEST
            val spec = BillingRequestCodec.registerCustomer(
                accountId = cidHeader,
                deviceId = "",
                vcode = vcode,
                meta = meta,
                test = if (test) "" else null,
            )
            val response = apiFactory.execute(spec, BillingApiFactory.BillingEnv(test))
            ServerApiErrorMapper.mapCidResponse(response, env.label, mname)
        } catch (e: UnknownHostException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: no internet (${e.javaClass.simpleName})")
            CidResult.EMPTY
        } catch (e: ConnectException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: connection failed (${e.javaClass.simpleName})")
            CidResult.EMPTY
        } catch (e: SocketTimeoutException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: timeout (${e.javaClass.simpleName})")
            CidResult.EMPTY
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname [${env.label}]: unexpected error; ${e.javaClass.simpleName}")
            CidResult.EMPTY
        }
    }

    suspend fun createOrRegisterDid(
        accountId: String,
        existingDeviceId: String = "",
        env: SecureIdentityStore.Env = currentEnv(),
    ): DidResult = withContext(Dispatchers.IO) {
        val mname = "createOrRegisterDid"
        if (accountId.isBlank()) {
            Logger.e(LOG_IAB, "$TAG $mname [${env.label}]: blank accountId; cannot register device without account")
            return@withContext DidResult.error(-1)
        }
        try {
            val meta = buildCustomerMeta()
            val didHeader = existingDeviceId.takeIf { it.isNotBlank() }
            val vcode = persistentState.appVersion.toString()
            Logger.v(LOG_IAB, "$TAG $mname [${env.label}]: calling /d/reg, cidLen=${accountId.length}, didHeader=${if (didHeader != null) "present(len=${didHeader.length})" else "absent"}")
            val test = env == SecureIdentityStore.Env.TEST
            val spec = BillingRequestCodec.registerDevice(
                accountId = accountId,
                deviceId = didHeader,
                vcode = vcode,
                meta = meta,
                test = if (test) "" else null,
            )
            val response = apiFactory.execute(spec, BillingApiFactory.BillingEnv(test))
            ServerApiErrorMapper.mapDidResponse(response, env.label, mname)
        } catch (e: UnknownHostException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: no internet (${e.javaClass.simpleName})")
            DidResult.EMPTY
        } catch (e: ConnectException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: connection failed (${e.javaClass.simpleName})")
            DidResult.EMPTY
        } catch (e: SocketTimeoutException) {
            Logger.w(LOG_IAB, "$TAG $mname [${env.label}]: timeout (${e.javaClass.simpleName})")
            DidResult.EMPTY
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname [${env.label}]: unexpected error; ${e.javaClass.simpleName}")
            DidResult.EMPTY
        }
    }

    suspend fun registerDevice(
        accountId: String,
        deviceId: String,
        m: JsonObject? = null
    ): RegisterDeviceResult = withContext(Dispatchers.IO) {
        val mname = "registerDevice"
        if (accountId.isBlank() || deviceId.isBlank()) {
            Logger.e(LOG_IAB, "$TAG $mname: blank accountId or deviceId skipping")
            return@withContext RegisterDeviceResult.Failure(-1, "blank accountId or deviceId")
        }
        val meta = m ?: buildCustomerMeta()
        try {
            val env = apiFactory.resolveEnv()
            val spec = BillingRequestCodec.registerDevice(
                accountId = accountId,
                deviceId = deviceId,
                vcode = persistentState.appVersion.toString(),
                meta = meta,
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            ServerApiErrorMapper.mapRegisterDeviceResponse(
                response, env.envLabel, mname, accountId, deviceId
            ) {
                persistentState.deviceRegistrationTimestamp = System.currentTimeMillis()
            }
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: exception; ${e.javaClass.simpleName}")
            RegisterDeviceResult.Failure(-1, e.javaClass.simpleName)
        }
    }

    suspend fun registerDeviceWithDeviceMeta(
        accountId: String,
        deviceId: String
    ): RegisterDeviceResult = registerDevice(accountId, deviceId, buildDeviceMeta())

    suspend fun acknowledgePurchase(
        accountId: String,
        deviceId: String,
        purchaseToken: String,
        productType: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val mname = "acknowledgePurchase"
        Logger.d(LOG_IAB, "$TAG $mname [${currentEnv().label}]: accLen=${accountId.length}, type=$productType")
        val sku = skuForType(productType)
        executeAckWithRetry(mname) { env ->
            val spec = BillingRequestCodec.acknowledge(
                accountId = accountId,
                deviceId = deviceId,
                sku = sku,
                purchaseToken = purchaseToken,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            apiFactory.execute(spec, env)
        }
    }

    private suspend fun executeAckWithRetry(
        caller: String,
        attempt: suspend (BillingApiFactory.BillingEnv) -> BillingHttpResponse,
    ): Pair<Boolean, String> {
        val env = apiFactory.resolveEnv()
        val delaysMs = ACK_RETRY_DELAYS
        val maxAttempts = delaysMs.size + 1
        var lastFailureMsg = "No response from server"

        for (attemptIndex in 0 until maxAttempts) {
            if (attemptIndex > 0) {
                val waitMs = delaysMs[attemptIndex - 1]
                Logger.i(LOG_IAB, "$TAG $caller [${env.envLabel}]: retry #$attemptIndex, waiting ${waitMs}ms")
                delay(waitMs)
            }
            try {
                val response = attempt(env)
                val httpCode = response.code
                val errorBody = response.errorBody
                Logger.d(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1}, code: $httpCode, hasErrorBody=${!errorBody.isNullOrBlank()}")
                when {
                    httpCode == 401 -> {
                        Logger.e(LOG_IAB, "$TAG $caller [${env.envLabel}]: 401 unauthorized, not retrying")
                        return Pair(false, "Unauthorized: 401")
                    }
                    httpCode == 409 -> {
                        Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: 409 conflict, not retrying")
                        return Pair(false, "Conflict: 409")
                    }
                    httpCode == 429 -> {
                        Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: 429 too many req, retrying with timeout")
                        continue
                    }
                    httpCode in 400..499 -> {
                        Logger.e(LOG_IAB, "$TAG $caller [${env.envLabel}]: permanent client error $httpCode not retrying")
                        return Pair(false, "Client error: $httpCode")
                    }
                    httpCode >= 500 -> {
                        lastFailureMsg = "Server error: $httpCode"
                        Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1} server error $httpCode, will retry")
                        continue
                    }
                }
                val bodyStr = response.body?.toString()
                val rawForParsing = bodyStr?.takeIf { it.isNotBlank() } ?: errorBody
                if (DEBUG) Logger.d(LOG_IAB, "$TAG $caller [${env.envLabel}]: hasBody=${!rawForParsing.isNullOrBlank()}")
                return when (val result = RpnPurchaseAckServerResponse.from(rawForParsing, httpCode)) {
                    is RpnPurchaseAckServerResponse.Ok -> {
                        Logger.d(LOG_IAB, "$TAG $caller [${env.envLabel}]: ack ok, hasEntitlement=${result.payload.hasEntitlement}")
                        Pair(true, result.payload.developerPayload.orEmpty())
                    }
                    is RpnPurchaseAckServerResponse.Err -> {
                        Logger.e(LOG_IAB, "$TAG $caller [${env.envLabel}]: server business error")
                        Pair(false, "Server error: ${result.payload}")
                    }
                }
            } catch (e: UnknownHostException) {
                lastFailureMsg = "No internet"
                Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1}; no internet (${e.javaClass.simpleName}), will retry")
            } catch (e: ConnectException) {
                lastFailureMsg = "Connection failed"
                Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1}; connect error (${e.javaClass.simpleName}), will retry")
            } catch (e: SocketTimeoutException) {
                lastFailureMsg = "Timeout"
                Logger.w(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1}; timeout (${e.javaClass.simpleName}), will retry")
            } catch (e: IOException) {
                lastFailureMsg = "Err: ${e.javaClass.simpleName}"
                Logger.e(LOG_IAB, "$TAG $caller [${env.envLabel}]: attempt ${attemptIndex + 1}; unexpected ${e.javaClass.simpleName}, will retry")
            }
        }
        Logger.e(LOG_IAB, "$TAG $caller [${env.envLabel}]: all $maxAttempts attempts exhausted; $lastFailureMsg")
        return Pair(false, lastFailureMsg)
    }

    suspend fun queryEntitlement(
        accountId: String,
        deviceId: String,
        purchase: PurchaseDetail,
        purchaseToken: String
    ): QueryEntitlementResult = withContext(Dispatchers.IO) {
        val mname = "queryEntitlement"
        if (accountId.isEmpty()) {
            Logger.e(LOG_IAB, "$TAG $mname: empty accountId skipping")
            return@withContext QueryEntitlementResult.Transient(purchase)
        }
        try {
            val sku = skuForType(purchase.productType)
            val env = apiFactory.resolveEnv()
            val spec = BillingRequestCodec.queryEntitlement(
                accountId = accountId,
                deviceId = deviceId,
                sku = sku,
                purchaseToken = purchaseToken,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            val bodyStr = response.body?.toString() ?: response.errorBody
            Logger.d(LOG_IAB, "$TAG $mname [${env.envLabel}]: code=${response.code}, hasBody=${response.body != null}")
            if (response.code == 401) {
                Logger.e(LOG_IAB, "$TAG $mname [${env.envLabel}]: 401 unauthorized; accLen=${accountId.length}, devLen=${deviceId.length}")
                return@withContext QueryEntitlementResult.Unauthorized(accountId, deviceId)
            }
            if (response.code == 409) {
                Logger.w(LOG_IAB, "$TAG $mname [${env.envLabel}]: 409 conflict")
                return@withContext QueryEntitlementResult.Conflict
            }
            if (isTransientEntitlementResponse(response)) {
                Logger.w(LOG_IAB, "$TAG $mname [${env.envLabel}]: transient HTTP/body state ${response.code}; preserving purchase")
                return@withContext QueryEntitlementResult.Transient(purchase)
            }
            mapEntitlementResponse(bodyStr, response.code, env.envLabel, purchase)
        } catch (e: UnknownHostException) {
            Logger.w(LOG_IAB, "$TAG $mname: no internet (${e.javaClass.simpleName}); transient failure")
            QueryEntitlementResult.Transient(purchase)
        } catch (e: ConnectException) {
            Logger.w(LOG_IAB, "$TAG $mname: connection failed (${e.javaClass.simpleName}); transient failure")
            QueryEntitlementResult.Transient(purchase)
        } catch (e: SocketTimeoutException) {
            Logger.w(LOG_IAB, "$TAG $mname: timeout (${e.javaClass.simpleName}); transient failure")
            QueryEntitlementResult.Transient(purchase)
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: unexpected error (${e.javaClass.simpleName}); transient failure")
            QueryEntitlementResult.Transient(purchase)
        }
    }

    suspend fun cancelPurchase(
        accountId: String,
        deviceId: String,
        sku: String,
        purchaseToken: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val mname = "cancelPurchase"
        try {
            val env = apiFactory.resolveEnv()
            Logger.d(LOG_IAB, "$TAG $mname [${env.envLabel}]: accLen=${accountId.length}, devLen=${deviceId.length}, sku=$sku")
            val spec = BillingRequestCodec.cancel(
                accountId = accountId,
                deviceId = deviceId,
                sku = sku,
                purchaseToken = purchaseToken,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            ServerApiErrorMapper.mapCancelResponse(response, env.envLabel, mname, accountId, sku)
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: err ${e.javaClass.simpleName}")
            Pair(false, "Exception: ${e.javaClass.simpleName}")
        }
    }

    suspend fun revokePurchase(
        accountId: String,
        deviceId: String,
        sku: String,
        purchaseToken: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val mname = "revokePurchase"
        try {
            val env = apiFactory.resolveEnv()
            val spec = BillingRequestCodec.revoke(
                accountId = accountId,
                deviceId = deviceId,
                sku = sku,
                purchaseToken = purchaseToken,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            ServerApiErrorMapper.mapRevokeResponse(response, env.envLabel, mname, accountId, sku)
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: err ${e.javaClass.simpleName}")
            Pair(false, "err: ${e.javaClass.simpleName}")
        }
    }

    suspend fun fetchPurchaseHistory(
        accountId: String,
        deviceId: String,
        purchaseToken: String,
        total: Int,
    ): FetchOrdersRawResult = withContext(Dispatchers.IO) {
        val mname = "fetchPurchaseHistory"
        if (accountId.isBlank() || purchaseToken.isBlank()) {
            Logger.w(LOG_IAB, "$TAG $mname: accountId or purchaseToken blank")
            return@withContext FetchOrdersRawResult.NoCredentials
        }
        try {
            val env = apiFactory.resolveEnv()
            val spec = BillingRequestCodec.purchaseHistory(
                accountId = accountId,
                deviceId = deviceId,
                purchaseToken = purchaseToken,
                total = total,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            PurchaseHistoryParser.mapHttpResponse(response, env.envLabel, mname)
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: exception: ${e.javaClass.simpleName}")
            FetchOrdersRawResult.Error("Network error")
        }
    }

    suspend fun consumePurchase(
        accountId: String,
        deviceId: String,
        sku: String,
        purchaseToken: String
    ): Boolean = withContext(Dispatchers.IO) {
        val mname = "consumePurchase"
        if (accountId.isBlank()) {
            Logger.e(LOG_IAB, "$TAG $mname: blank accountId skipping")
            return@withContext false
        }
        try {
            val env = apiFactory.resolveEnv()
            val spec = BillingRequestCodec.consume(
                accountId = accountId,
                deviceId = deviceId,
                sku = sku,
                purchaseToken = purchaseToken,
                vcode = persistentState.appVersion.toString(),
                test = if (env.test) "" else null,
            )
            val response = apiFactory.execute(spec, env)
            val bodyStr = response.body?.toString() ?: response.errorBody
            when {
                response.isSuccessful -> {
                    Logger.i(LOG_IAB, "$TAG $mname [${env.envLabel}]: consumed sku=$sku, hasBody=${!bodyStr.isNullOrBlank()}")
                    true
                }
                response.code == 409 && bodyStr?.contains("already consumed", ignoreCase = true) == true -> {
                    Logger.i(LOG_IAB, "$TAG $mname [${env.envLabel}]: idempotent already consumed sku=$sku")
                    true
                }
                response.code == 409 -> {
                    Logger.w(LOG_IAB, "$TAG $mname [${env.envLabel}]: 409 conflict sku=$sku, hasBody=${!bodyStr.isNullOrBlank()}")
                    false
                }
                response.code in 400..499 -> {
                    Logger.e(LOG_IAB, "$TAG $mname [${env.envLabel}]: permanent client error ${response.code} sku=$sku, hasBody=${!bodyStr.isNullOrBlank()}")
                    false
                }
                else -> {
                    Logger.w(LOG_IAB, "$TAG $mname [${env.envLabel}]: transient server error ${response.code} sku=$sku")
                    false
                }
            }
        } catch (e: IOException) {
            Logger.e(LOG_IAB, "$TAG $mname: err ${e.javaClass.simpleName}")
            false
        }
    }

    fun buildDeviceMeta(prodId: String = ""): JsonObject =
        BillingApiJson.deviceMeta(
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = persistentState.appVersion,
            purchasedProdId = prodId,
        )

    fun buildCustomerMeta(): JsonObject =
        BillingApiJson.customerMeta(
            model = Build.MANUFACTURER + " " + Build.MODEL,
            appVersion = persistentState.appVersion,
        )



    private fun mapEntitlementResponse(
        bodyStr: String?,
        code: Int,
        envLabel: String,
        purchase: PurchaseDetail,
    ): QueryEntitlementResult {
        val mname = "queryEntitlement"
        return when (val result = RpnPurchaseAckServerResponse.from(bodyStr, code)) {
            is RpnPurchaseAckServerResponse.Ok -> {
                Logger.d(LOG_IAB, "$TAG $mname [$envLabel]: ok, hasEntitlement=${result.payload.hasEntitlement}")
                QueryEntitlementResult.Success(
                    purchase.copy(
                        payload = result.payload.developerPayload.orEmpty(),
                        expiryTime = parseIsoToEpochMillis(result.payload.expiry),
                        windowDays = result.payload.windowDays ?: 0
                    )
                )
            }
            is RpnPurchaseAckServerResponse.Err -> {
                Logger.e(LOG_IAB, "$TAG $mname [$envLabel]: server business error")
                if (result.payload.isSubscriptionExpired) {
                    Logger.w(LOG_IAB, "$TAG $mname [$envLabel]: subscription definitively expired on server " +
                        "(state=${result.payload.state}); returning Expired to caller")
                    QueryEntitlementResult.Expired(purchase)
                } else {
                    QueryEntitlementResult.Failure(
                        purchase = purchase,
                        linkedPurchaseId = result.payload.linkedPurchaseId,
                    )
                }
            }
        }
    }

    private fun isTransientEntitlementResponse(response: BillingHttpResponse): Boolean = when {
        response.code in 500..599 -> true
        response.code in setOf(408, 425, 429) -> true
        response.code in 300..399 -> true
        response.isSuccessful && response.body == null -> true
        else -> false
    }

    private fun skuForType(productType: String): String =
        if (productType == ProductType.SUBS) InAppBillingHandler.STD_PRODUCT_ID
        else InAppBillingHandler.ONE_TIME_PRODUCT_ID

    private fun parseIsoToEpochMillis(timeIso: String?): Long {
        if (timeIso.isNullOrEmpty()) return 0L
        return try {
            Instant.parse(timeIso).toEpochMilli()
        } catch (_: java.time.format.DateTimeParseException) {
            Logger.w(LOG_IAB, "unparseable server timestamp")
            0L
        }
    }
}
