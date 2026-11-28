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
import Logger.LOG_TAG_PROXY
import com.bernaferrari.bravedns.database.SubscriptionStatusRepository
import com.bernaferrari.bravedns.iab.PurchaseDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Suppress("TooGenericExceptionCaught")
internal class RpnSubscriptionLifecycleObserver(
    private val subscriptionStateMachineProvider: () -> SubscriptionStateMachineV2,
    private val subscriptionStatusRepositoryProvider: () -> SubscriptionStatusRepository,
    private val stateObserverScope: CoroutineScope,
    private val io: (suspend () -> Unit) -> Unit,
    private val deactivateRpn: (String) -> Unit,
    private val activateRpn: suspend (PurchaseDetail) -> Unit,
    private val debug: Boolean,
    private val tag: String,
) {
    private val subscriptionStateMachine: SubscriptionStateMachineV2 get() = subscriptionStateMachineProvider()
    private val subscriptionStatusRepository: SubscriptionStatusRepository get() = subscriptionStatusRepositoryProvider()

    /**
     * Returns the best available [PurchaseDetail] for the current subscription.
     * Returns `null` only when there is no subscription data at all.
     */
    internal fun getEffectivePurchaseDetail(): PurchaseDetail? {
        val data = subscriptionStateMachine.getSubscriptionData() ?: return null
        return data.purchaseDetail
            ?: data.subscriptionStatus
                .takeIf { it.purchaseToken.isNotEmpty() }
                ?.let {
                    Logger.i(LOG_TAG_PROXY, "$tag; getEffectivePurchaseDetail: reconstructing from subscriptionStatus (tokenLen=${it.purchaseToken.length})")
                    subscriptionStateMachine.createPurchaseDetailFromSubscription(it)
                }
    }

    internal suspend fun updateCancelledSubscription(accountId: String, purchaseToken: String): Boolean {
        if (purchaseToken.isEmpty() || accountId.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$tag; err; purchaseToken is empty")
            return false
        }
        val row = subscriptionStatusRepository.getByPurchaseToken(purchaseToken) ?: return false
        if (row.accountId != accountId) return false
        subscriptionStateMachine.userCancelled(purchaseToken)
        return true
    }

    internal suspend fun updateRevokedSubscription(accountId: String, purchaseToken: String): Boolean {
        if (purchaseToken.isEmpty() || accountId.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$tag; err; purchaseToken is empty")
            return false
        }
        val row = subscriptionStatusRepository.getByPurchaseToken(purchaseToken) ?: return false
        if (row.accountId != accountId) return false
        subscriptionStateMachine.subscriptionRevoked(purchaseToken)
        return true
    }

    internal fun startStateObserver() {
        stateObserverScope.launch {
            try {
                subscriptionStateMachine.currentState.collect { state ->
                    Logger.d(LOG_TAG_PROXY, "$tag; collect; initial subscription state: ${state.name}")
                    io { handleStateChange(state) }
                }
            } catch (e: Exception) {
                Logger.e(LOG_TAG_PROXY, "$tag; collect; error in state observer: ${e.message}", e)
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    internal suspend fun handleStateChange(state: SubscriptionStateMachineV2.SubscriptionState) {
        when (state) {
            is SubscriptionStateMachineV2.SubscriptionState.Entitled -> {
                if (state is SubscriptionStateMachineV2.SubscriptionState.Cancelled) {
                    Logger.i(LOG_TAG_PROXY, "$tag; subscription cancelled, checking if should disable RPN")
                    try {
                        val subs = subscriptionStateMachine.getSubscriptionData()
                        val status = subs?.subscriptionStatus
                        val currTs = System.currentTimeMillis()
                        if ((status != null && status.billingExpiry > currTs) || debug) {
                            Logger.i(LOG_TAG_PROXY, "$tag; subscription cancelled but still valid until ${status?.billingExpiry}, not deactivating RPN yet")
                        } else {
                            deactivateRpn("Subscription cancelled and expired")
                        }
                    } catch (e: Exception) {
                        Logger.e(LOG_TAG_PROXY, "$tag; error handling cancelled state: ${e.message}", e)
                    }
                    return
                }
                Logger.i(LOG_TAG_PROXY, "$tag; subscription activated, ensuring RPN is enabled and entitlement refreshed")
                val subs = subscriptionStateMachine.getSubscriptionData()
                // Use getEffectivePurchaseDetail() which tries in-memory purchaseDetail first,
                // then falls back to reconstructing from subscriptionStatus (DB-restored cold-start).
                val purchaseDetail = getEffectivePurchaseDetail()
                if (purchaseDetail == null) {
                    Logger.w(LOG_TAG_PROXY, "$tag; handleStateChange.Active: no purchase detail and no DB subscription, cannot ensure entitlement")
                    return
                }
                if (subs?.purchaseDetail == null) {
                    Logger.i(LOG_TAG_PROXY, "$tag; handleStateChange.Active: purchaseDetail reconstructed from subscriptionStatus (tokenLen=${purchaseDetail.purchaseToken.length})")
                }
                // Always call activateRpn here
                // Even if rpnState is already ENABLED, the entitlement file may be absent
                // after an app restart; activateRpn will re-store it from the DB payload.
                try {
                    activateRpn(purchaseDetail)
                } catch (e: Exception) {
                    Logger.e(LOG_TAG_PROXY, "$tag; handleStateChange.Active: error activating RPN: ${e.message}", e)
                }
            }
            is SubscriptionStateMachineV2.SubscriptionState.Expired -> {
                Logger.w(LOG_TAG_PROXY, "$tag; subscription expired, disabling RPN")
                try {
                    deactivateRpn("Subscription expired")
                } catch (e: Exception) {
                    Logger.e(LOG_TAG_PROXY, "$tag; error deactivating RPN on expiry: ${e.message}", e)
                }
            }
            is SubscriptionStateMachineV2.SubscriptionState.Revoked -> {
                Logger.w(LOG_TAG_PROXY, "$tag; subscription revoked, immediately disabling RPN")
                try {
                    deactivateRpn("Subscription revoked")
                } catch (e: Exception) {
                    Logger.e(LOG_TAG_PROXY, "$tag; error deactivating RPN on revocation: ${e.message}", e)
                }
            }
            is SubscriptionStateMachineV2.SubscriptionState.Error -> {
                Logger.e(LOG_TAG_PROXY, "$tag; subscription state machine in error state: ${state.name}")
            }
            else -> {
                Logger.d(LOG_TAG_PROXY, "$tag; subscription state: ${state.name}")
            }
        }
    }
}
