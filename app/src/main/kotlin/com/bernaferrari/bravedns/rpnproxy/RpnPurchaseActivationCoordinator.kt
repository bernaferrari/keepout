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
package com.bernaferrari.bravedns.rpnproxy

import Logger
import Logger.LOG_IAB
import Logger.LOG_TAG_PROXY
import com.bernaferrari.bravedns.RethinkDnsApplication.Companion.DEBUG
import com.bernaferrari.bravedns.database.CountryConfig
import com.bernaferrari.bravedns.database.CountryConfigRepository
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusRepository
import com.bernaferrari.bravedns.iab.BillingBackendClient
import com.bernaferrari.bravedns.iab.InAppBillingHandler
import com.bernaferrari.bravedns.iab.PurchaseDetail
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.VpnController

private fun rethrowIfCancellation(error: Exception) {
    if (error is kotlinx.coroutines.CancellationException) throw error
}

@Suppress("TooGenericExceptionCaught")
internal class RpnPurchaseActivationCoordinator(
    private val persistentStateProvider: () -> PersistentState,
    private val subscriptionStatusRepositoryProvider: () -> SubscriptionStatusRepository,
    private val subscriptionStateMachineProvider: () -> SubscriptionStateMachineV2,
    private val billingBackendClientProvider: () -> BillingBackendClient,
    private val registrationCoordinatorProvider: () -> WinRegistrationCoordinator,
    private val countryConfigRepoProvider: () -> CountryConfigRepository,
    private val winServerControllerProvider: () -> RpnWinServerController,
    private val storeWinEntitlement: suspend (String) -> Unit,
    private val fetchAndConstructWinLocations: suspend () -> Pair<Set<CountryConfig>, List<String>>,
    private val syncWinServers: suspend (Set<CountryConfig>) -> Unit,
    private val extractWsObject: (String) -> ByteArray?,
    private val getIsTestEntitlement: suspend () -> Boolean,
    private val rpnMode: () -> RpnProxyManager.RpnMode,
    private val tag: String,
) {
    private val persistentState: PersistentState get() = persistentStateProvider()
    private val subscriptionStatusRepository: SubscriptionStatusRepository get() = subscriptionStatusRepositoryProvider()
    private val subscriptionStateMachine: SubscriptionStateMachineV2 get() = subscriptionStateMachineProvider()
    private val billingBackendClient: BillingBackendClient get() = billingBackendClientProvider()
    private val registrationCoordinator: WinRegistrationCoordinator get() = registrationCoordinatorProvider()
    private val countryConfigRepo: CountryConfigRepository get() = countryConfigRepoProvider()
    private val winServerController: RpnWinServerController get() = winServerControllerProvider()

    /**
     * Activates the RPN proxy for the given [purchase].
     *
     * @param purchase    Purchase from Play Billing that carries the developer payload.
     * @param newPayload  Optional override payload (e.g. from a fresh server entitlement query).
     */
    internal suspend fun activateRpn(purchase: PurchaseDetail, newPayload: String? = null) {

        val alreadyEnabled = persistentState.rpnState == RpnProxyManager.RpnState.ENABLED.id

        // Priority: explicit newPayload > purchase.payload > DB developerPayload
        val candidatePayload = when {
            !newPayload.isNullOrEmpty() -> {
                Logger.i(LOG_TAG_PROXY, "$tag; activateRpn: using explicit newPayload")
                newPayload
            }
            purchase.payload.isNotEmpty() -> {
                Logger.i(LOG_TAG_PROXY, "$tag; activateRpn: using purchase.payload")
                purchase.payload
            }
            else -> {
                // Last resort: pull from DB developerPayload stored by the state machine
                Logger.w(LOG_TAG_PROXY, "$tag; activateRpn: purchase.payload is empty, trying DB developerPayload")
                try {
                    subscriptionStatusRepository.getCurrentSubscription()?.developerPayload.orEmpty()
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    Logger.e(LOG_TAG_PROXY, "$tag; activateRpn: failed to read DB developerPayload: ${e.message}", e)
                    ""
                }
            }
        }

        // Even if rpnState is already ENABLED, the entitlement file or in-memory
        // winConfig may be absent (app restart, storage cleared, first login on new device).
        // storeWinEntitlement is idempotent; calling it again with the same data is safe.
        if (candidatePayload.isNotEmpty()) {
            try {
                storeWinEntitlement(candidatePayload)
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.e(LOG_TAG_PROXY, "$tag; activateRpn: storeWinEntitlement threw: ${e.message}", e)
                // Non-fatal: continue activation; registerProxy will use getWinEntitlement as fallback
            }
        } else {
            Logger.w(LOG_TAG_PROXY, "$tag; activateRpn: no payload available, entitlement file will NOT be updated")
        }

        if (alreadyEnabled) {
            // RPN is already enabled; entitlement refresh was the only needed action.
            Logger.i(LOG_TAG_PROXY, "$tag; activateRpn: rpn already activated, entitlement refreshed, skipping state change")
            return
        }

        // Check if current state allows RPN activation
        if (!subscriptionStateMachine.hasValidSubscription()) {
            val currentState = subscriptionStateMachine.getCurrentState()
            Logger.w(LOG_TAG_PROXY, "$tag; activateRpn: cannot activate RPN - no valid subscription, current state: ${currentState.name}")
            return
        }

        // Additional validation, ensure purchase has required fields
        if (purchase.productId.isEmpty()) {
            Logger.e(LOG_TAG_PROXY, "$tag; activateRpn: cannot activate RPN - purchase has empty productId")
            return
        }

        try {
            persistentState.rpnState = RpnProxyManager.RpnState.ENABLED.id
            VpnController.handleRpnProxies()
            Logger.i(
                LOG_TAG_PROXY,
                "$tag; activateRpn: rpn activated, mode: ${rpnMode()}, product: ${purchase.productId}"
            )
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; activateRpn: error activating RPN: ${e.message}", e)
            persistentState.rpnState = RpnProxyManager.RpnState.DISABLED.id
            throw e
        }
    }

    internal suspend fun consumePurchaseIfTest() {
        val mname = "consumePurchaseInTest"
        val purchase = subscriptionStateMachine.getSubscriptionData()?.purchaseDetail
        if (purchase == null) {
            Logger.w(LOG_IAB, "$tag $mname: no purchase to consume")
            return
        }
        Logger.i(LOG_IAB, "$tag $mname: consuming purchase tokenLen=${purchase.purchaseToken.length}")
        if (!getIsTestEntitlement()) {
            Logger.i(LOG_IAB, "$tag; $mname: not test entitlement - skipping")
            return
        }

        callConsumeApi(purchase)
    }

    internal suspend fun callConsumeApi(purchase: PurchaseDetail) {
        val mname = "callConsumeApi"
        if (purchase.accountId.isBlank()) {
            Logger.e(LOG_IAB, "$tag; $mname: accountId blank for tokenLen=${purchase.purchaseToken.length}, skipping")
            return
        }
        val sku = purchase.productId
        Logger.i(LOG_IAB, "$tag; $mname: delegating to BillingServerRepository for " +
                "tokenLen=${purchase.purchaseToken.length}, sku=$sku, accLen=${purchase.accountId.length}")
        // purchase.deviceId holds only the sentinel indicator, always fetch the real ID from SecureIdentityStore.
        val deviceId = billingBackendClient.getDeviceId()
        val success = billingBackendClient.consumePurchase(purchase.accountId, deviceId, sku, purchase.purchaseToken)
        if (success) {
            Logger.i(LOG_IAB, "$tag; $mname: consume succeeded for tokenLen=${purchase.purchaseToken.length}")
        } else {
            Logger.w(LOG_IAB, "$tag; $mname: consume failed for tokenLen=${purchase.purchaseToken.length} (will retry next cycle)")
        }
    }

    /**
     * Performs a full RPN reset:
     *  1. Fetches and verifies a fresh entitlement from the server.
     *  2. Unregisters the old registration only after verification succeeds.
     *  3. Stores the new entitlement (replacing the old one).
     *  4. Re-registers WIN in the tunnel with the fresh entitlement.
     *  5. Force-fetches the server list and syncs it to DB/cache.
     *
     * Returns [RpnProxyManager.ResetResult.Success] when all steps complete, or
     * [RpnProxyManager.ResetResult.Failure] with a reason string if a fatal step fails.
     */
    internal suspend fun resetAndRefetchRpn(): RpnProxyManager.ResetResult {
        // Obtain verified replacement material before touching the current registration.
        if (!registrationCoordinator.register(forceRefresh = true)) {
            return RpnProxyManager.ResetResult.Failure("Could not verify and register a fresh entitlement")
        }

        // Clear all user-specific server state (selections, favourites, selection counts)
        // before syncing so the rebuilt cache starts from a clean slate.
        try {
            countryConfigRepo.resetUserSelections()
            // Mirror the DB reset into the in-memory cache immediately so nothing races
            // between the DB write and the cache rebuild inside syncWinServers().
            winServerController.clearUserSelectionsInCache()
            Logger.i(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: user selections cleared from DB and cache")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: resetUserSelections failed (non-fatal): ${e.message}")
        }

        // Restore configuration persistent-state values to their defaults.
        persistentState.rpnDnsTunTypes = RpnProxyManager.DnsMode.DEFAULT.tunType
        persistentState.rpnConfigHandlingManual = false
        persistentState.rpnAlwaysChangeIdentity = false
        persistentState.rpnPort = 0
        Logger.i(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: persistent-state config restored to defaults")

        val (servers, _) = fetchAndConstructWinLocations()

        if (servers.isNotEmpty()) {
            syncWinServers(servers)
            Logger.i(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: synced ${servers.size} servers")
        } else {
            Logger.w(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: no servers returned after reset")
        }

        Logger.i(LOG_TAG_PROXY, "$tag; resetAndRefetchRpn: complete, servers=${servers.size}")
        return RpnProxyManager.ResetResult.Success
    }

    /**
     * Update both billingExpiry and accountExpiry for the current active subscription.
     *
     * Use this after a successful acknowledgement from the server that returns updated
     * expiry values for the billing period and the account-access period.
     *
     * @param newBillingExpiry  New billing-period expiry epoch-millis (0 = no change).
     * @param newAccountExpiry  New account-access expiry epoch-millis (0 = no change).
     * @return `true` if all requested updates succeeded.
     */
    internal suspend fun updateBillingAndAccountExpiry(newBillingExpiry: Long, newAccountExpiry: Long): Boolean {
        if (newBillingExpiry <= 0L && newAccountExpiry <= 0L) {
            Logger.w(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: both values are 0, skipping")
            return false
        }
        return try {
            val current = subscriptionStatusRepository.getCurrentSubscription()
            if (current == null) {
                Logger.w(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: no active subscription found")
                return false
            }
            val now = System.currentTimeMillis()
            var ok = true
            if (newBillingExpiry > 0L) {
                val r = subscriptionStatusRepository.updateBillingExpiry(current.id, newBillingExpiry, now)
                if (r <= 0) {
                    Logger.e(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: billingExpiry update failed for id=${current.id}")
                    ok = false
                }
            }
            if (newAccountExpiry > 0L) {
                val r = subscriptionStatusRepository.updateAccountExpiry(current.id, newAccountExpiry, now)
                if (r <= 0) {
                    Logger.e(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: accountExpiry update failed for id=${current.id}")
                    ok = false
                }
            }
            if (ok) Logger.i(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: billing=$newBillingExpiry, account=$newAccountExpiry for id=${current.id}")
            ok
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; updateBillingAndAccountExpiry: error: ${e.message}", e)
            false
        }
    }

    /**
     * Called when a purchase revocation error from the server includes a [linkedToken]
     * (the Google Play purchase token of an older, superseded purchase).
     *
     * This method:
     * 1. Looks up [linkedToken] in the local DB.
     * 2. Issues a `/g/ack` query for [linkedToken].
     * 3. If the server confirms the linked purchase is valid, reactivates it by driving
     *    [paymentSuccessful] in the state machine and re-enabling RPN access.
     *
     * The caller's original purchase remains unchanged regardless of the outcome; this
     * operation only acts on the linked purchase row.
     *
     * @return `true` if the linked purchase was found and successfully reactivated.
     */
    internal suspend fun tryReactivateLinkedPurchase(
        accountId: String,
        deviceId: String,
        linkedToken: String,
    ): Boolean {
        val mname = "tryReactivateLinkedPurchase"
        if (linkedToken.isBlank() || accountId.isBlank()) {
            Logger.w(LOG_TAG_PROXY, "$tag; $mname: blank accountId or linkedToken, skipping")
            return false
        }

        // 1. Look up the linked purchase token in the local DB.
        val linkedSub = try {
            subscriptionStatusRepository.getByPurchaseToken(linkedToken)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; $mname: DB lookup failed for linkedTokenLen=${linkedToken.length}: ${e.message}", e)
            return false
        }

        if (linkedSub == null) {
            Logger.w(LOG_TAG_PROXY, "$tag; $mname: linkedTokenLen=${linkedToken.length} not found in DB, cannot reactivate")
            return false
        }

        // 2. Build a PurchaseDetail from the DB row and query /g/ack for the linked token.
        val linkedPurchaseDetail = subscriptionStateMachine.createPurchaseDetailFromSubscription(linkedSub)
        val result = try {
            billingBackendClient.queryEntitlement(accountId, deviceId, linkedPurchaseDetail, linkedToken)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; $mname: entitlement query failed for linkedTokenLen=${linkedToken.length}: ${e.message}", e)
            return false
        }

        // 3. If the server confirms the linked purchase, reactivate it.
        return when (result) {
            is com.bernaferrari.bravedns.iab.QueryEntitlementResult.Success -> {
                val updatedPurchase = result.purchase
                Logger.i(LOG_TAG_PROXY, "$tag; $mname: linkedTokenLen=${linkedToken.length} confirmed valid by server; reactivating")
                try {
                    subscriptionStateMachine.paymentSuccessful(updatedPurchase)
                    activateRpn(updatedPurchase)
                    Logger.i(LOG_TAG_PROXY, "$tag; $mname: reactivation complete for linkedTokenLen=${linkedToken.length}, product=${updatedPurchase.productId}")
                    true
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    Logger.e(LOG_TAG_PROXY, "$tag; $mname: reactivation state update failed for linkedTokenLen=${linkedToken.length}: ${e.message}", e)
                    false
                }
            }
            is com.bernaferrari.bravedns.iab.QueryEntitlementResult.Failure -> {
                Logger.w(LOG_TAG_PROXY, "$tag; $mname: linkedTokenLen=${linkedToken.length} also invalid per server (no linkedPurchaseId in response)")
                false
            }
            is com.bernaferrari.bravedns.iab.QueryEntitlementResult.Transient -> {
                Logger.w(LOG_TAG_PROXY, "$tag; $mname: transient failure querying linkedTokenLen=${linkedToken.length}, not reactivating (fail-safe)")
                false
            }
            is com.bernaferrari.bravedns.iab.QueryEntitlementResult.Unauthorized -> {
                Logger.e(LOG_TAG_PROXY, "$tag; $mname: 401 unauthorized for linkedTokenLen=${linkedToken.length}")
                false
            }
            is com.bernaferrari.bravedns.iab.QueryEntitlementResult.Conflict -> {
                Logger.w(LOG_TAG_PROXY, "$tag; $mname: 409 conflict for linkedTokenLen=${linkedToken.length}")
                false
            }
            else -> {
                Logger.w(LOG_TAG_PROXY, "$tag; $mname: unhandled result type for linkedTokenLen=${linkedToken.length}")
                false
            }
        }
    }

    /**
     * Called from [SubscriptionStateMachineV2.handlePaymentSuccessful] after the DB row is
     * written and the state machine has been updated.
     *
     * Responsibilities:
     *  1. Ensure a valid developer payload (entitlement token) is stored on disk so that
     *     [registerProxy] can find it even on subsequent app launches.
     *  2. If the purchase payload is absent or stale, query a fresh one from the server.
     *  3. Always call [activateRpn] to persist the entitlement file and set rpnState.
     */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    internal suspend fun processRpnPurchase(purchase: PurchaseDetail?, existingSubs: SubscriptionStatus): Boolean {
        if (purchase == null) {
            Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: no purchase to process")
            try { subscriptionStateMachine.subscriptionExpired(existingSubs.purchaseToken) } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.e(LOG_TAG_PROXY, "$tag; processRpnPurchase: error notifying state machine: ${e.message}", e)
            }
            return false
        }

        if (purchase.productId.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: productId empty")
            try { subscriptionStateMachine.purchaseFailed("Empty product ID", null) } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.e(LOG_TAG_PROXY, "$tag; processRpnPurchase: error notifying state machine: ${e.message}", e)
            }
            return false
        }

        val accExpiry     = existingSubs.accountExpiry
        val billingExpiry = existingSubs.billingExpiry

        Logger.d(LOG_TAG_PROXY, "$tag; processRpnPurchase: billingExpiry=$billingExpiry, accExpiry=$accExpiry, " +
                "payload?=${purchase.payload.isNotEmpty()}, dbPayload?=${existingSubs.developerPayload.isNotEmpty()}")

        // A valid payload must parse to a JSON object containing a non-empty "sessiontoken"
        // inside the "ws" block.  Empty / unparseable payloads must trigger a server query.
        val existingPayloadValid = isPayloadUsable(purchase.payload)
        val dbPayloadValid       = isPayloadUsable(existingSubs.developerPayload)

        val tenDaysMs = 10L * 24 * 60 * 60 * 1000   // 10 days in ms

        // We need a fresh server entitlement when:
        //   (a) purchase payload is not usable (empty or no sessiontoken), AND
        //   (b) DB developerPayload is also not usable, OR accountExpiry hasn't been confirmed
        //       from the server yet (0 = never queried, or lags > 10 days behind billingExpiry).
        val needsFreshEntitlement = !existingPayloadValid && !dbPayloadValid
                || (accExpiry == 0L && billingExpiry > 0L)
                || (billingExpiry > 0L && billingExpiry != Long.MAX_VALUE && accExpiry < billingExpiry - tenDaysMs)

        var effectivePurchase = purchase

        if (needsFreshEntitlement) {
            Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: needs fresh entitlement " +
                    "(existingPayloadValid=$existingPayloadValid, dbPayloadValid=$dbPayloadValid, " +
                    "accExpiry=$accExpiry, billingExpiry=$billingExpiry)")

            val accountId = purchase.accountId.ifEmpty { existingSubs.accountId }
            // purchase.deviceId holds only the sentinel indicator (or is empty)
            // Always resolve the actual device ID from SecureIdentityStore via billingBackendClient.
            val deviceId = billingBackendClient.getDeviceId()
            if (accountId.isEmpty()) {
                Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: accountId empty, cannot query server, using best available payload")
                // Fall through to activateRpn with whatever we have (may also check DB below)
            } else {
                try {
                    val updatedPurchase = InAppBillingHandler.queryEntitlementFromServer(accountId, deviceId, purchase)
                    val serverPayloadValid = isPayloadUsable(updatedPurchase.payload)

                    if (serverPayloadValid) {
                        Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: server entitlement received for ${updatedPurchase.productId}")
                        effectivePurchase = updatedPurchase

                        // Persist the server-returned expiry
                        val serverExpiry = updatedPurchase.expiryTime
                        if (serverExpiry > 0L && serverExpiry != Long.MAX_VALUE && serverExpiry != accExpiry) {
                            Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: persisting server expiry=$serverExpiry (was accExpiry=$accExpiry)")
                            updateBillingAndAccountExpiry(
                                newBillingExpiry = serverExpiry,
                                newAccountExpiry = serverExpiry
                            )
                        }

                        // Update state machine and DB with fresh payload
                        val subsData = subscriptionStateMachine.getSubscriptionData()
                        if (subsData != null) {
                            subsData.subscriptionStatus.developerPayload = updatedPurchase.payload
                            val updatedSubsData = subsData.copy(purchaseDetail = updatedPurchase)
                            subscriptionStateMachine.stateMachine.updateData(updatedSubsData)
                            subscriptionStatusRepository.updateDeveloperPayload(
                                subsData.subscriptionStatus.id,
                                updatedPurchase.payload,
                                System.currentTimeMillis()
                            )
                        } else {
                            Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: subscription data is null, cannot update payload in state machine")
                        }
                    } else {
                        Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: server entitlement returned but payload unusable, using DB payload as fallback")
                        // Construct a purchase with the DB payload so activateRpn has something to store
                        if (dbPayloadValid) {
                            effectivePurchase = purchase.copy(payload = existingSubs.developerPayload)
                        }
                    }
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    Logger.w(LOG_TAG_PROXY, "$tag; processRpnPurchase: server entitlement query failed: ${e.message}")
                    // Fall through, use DB payload if available
                    if (dbPayloadValid && !existingPayloadValid) {
                        Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: falling back to DB developerPayload")
                        effectivePurchase = purchase.copy(payload = existingSubs.developerPayload)
                    }
                }
            }
        } else if (!existingPayloadValid && dbPayloadValid) {
            // purchase.payload is empty but DB has a valid payload from a previous session
            Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: purchase.payload empty, using DB developerPayload")
            effectivePurchase = purchase.copy(payload = existingSubs.developerPayload)
        }

        // This is the single point that writes the entitlement file and sets rpnState.
        // Calling it even when already-enabled ensures the file is present after app restart.
        activateRpn(effectivePurchase)

        val storedOk = effectivePurchase.payload.isNotEmpty()
        Logger.i(LOG_TAG_PROXY, "$tag; processRpnPurchase: complete, payloadStored=$storedOk, product=${purchase.productId}")
        return storedOk
    }

    /**
     * Returns `true` if [payload] contains a valid `ws.sessiontoken` that can be passed to
     * the tunnel for WIN registration.
     *
     * An empty string, a payload that fails JSON parsing, or one that lacks a non-empty
     * `sessiontoken` inside the `ws` block is considered unusable, the caller must obtain
     * a fresh entitlement from the server before proceeding.
     */
    internal suspend fun isPayloadUsable(payload: String): Boolean {
        if (payload.isEmpty()) return false
        return try {
            val ws = extractWsObject(payload) ?: return false
            val ent = VpnController.getEntitlementDetails(ws, billingBackendClient.getDeviceId())
            Logger.i(LOG_TAG_PROXY, "$tag; isPayloadUsable: extracted entitlement from payload, checking session token usability")
            val sessionToken = ent?.token() ?: ""
            val isUsable = sessionToken.isNotEmpty()
            if (!isUsable) Logger.d(LOG_TAG_PROXY, "$tag; isPayloadUsable: ws found but sessiontoken is empty")
            isUsable
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$tag; isPayloadUsable: failed to parse payload: ${e.message}")
            false
        }
    }
}
