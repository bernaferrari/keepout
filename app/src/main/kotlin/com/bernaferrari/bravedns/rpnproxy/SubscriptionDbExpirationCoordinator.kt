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
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusRepository
import com.bernaferrari.bravedns.iab.PurchaseDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Suppress("TooGenericExceptionCaught")
internal class SubscriptionDbExpirationCoordinator(
    private val subscriptionDb: SubscriptionStatusRepository,
    private val dbSyncService: StateMachineDatabaseSyncService,
    private val stateMachine: StateMachine<
        SubscriptionStateMachineV2.SubscriptionState,
        SubscriptionStateMachineV2.SubscriptionEvent,
        SubscriptionStateMachineV2.SubscriptionData
    >,
    private val stateLock: Mutex,
    private val scope: CoroutineScope,
    private val tag: String,
    private val processEventSafely: suspend (SubscriptionStateMachineV2.SubscriptionEvent) -> Unit,
    private val subscriptionExpired: suspend (String?) -> Unit,
    private val createPurchaseDetailFromSubscription: (SubscriptionStatus) -> PurchaseDetail,
) {
    /**
     * Called after [reconcileWithPlayBilling] fires [PaymentSuccessful] for a purchase
     * where [BillingPurchaseRecord.isAutoRenewing] = false (cancelled but not yet expired).
     *
     * Updates only the `status` column in the DB row that was already written by
     * [handlePaymentSuccessful] no second full upsert.  Records history only if
     * the status actually changed.
     */
    internal suspend fun updateCancelledStatusInDb(detail: PurchaseDetail) {
        try {
            val existing = subscriptionDb.getByPurchaseToken(detail.purchaseToken)
                ?: subscriptionDb.getCurrentSubscription()
                ?: return

            if (existing.status == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id) {
                Logger.d(LOG_IAB, "$tag: updateCancelledStatusInDb: already CANCELLED, no-op (DB)")
                val currentInMemoryStatus =
                    stateMachine.getCurrentData()?.subscriptionStatus?.status
                if (currentInMemoryStatus != SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id) {
                    Logger.d(LOG_IAB, "$tag: updateCancelledStatusInDb: correcting in-memory status " +
                        "from ${SubscriptionStatus.SubscriptionState.fromId(currentInMemoryStatus ?: -1).name} " +
                        "to CANCELLED for tokenLen=${detail.purchaseToken.length}")
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, detail))
                }
                return
            }

            val prevStatus = existing.status
            existing.status       = SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
            existing.lastUpdatedTs = System.currentTimeMillis()
            subscriptionDb.upsert(existing)

            stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, detail))

            dbSyncService.recordHistoryOnly(
                subscriptionId = existing.id,
                fromStatusId   = prevStatus,
                toStatusId     = SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                reason         = "Play: autoRenewing=false (cancelled, access until billingExpiry=${existing.billingExpiry})"
            )
            Logger.i(LOG_IAB, "$tag: updateCancelledStatusInDb: status updated to CANCELLED for tokenLen=${detail.purchaseToken.length}, billingExpiry=${existing.billingExpiry}")
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: updateCancelledStatusInDb: ${e.message}", e)
        }
    }

    /**
     * Called when Google Play returns an empty subscription list for the SUBS product type.
     *
     * This is the authoritative signal that the user has no active subscription:
     * - Subscription was cancelled and the billing period has fully lapsed.
     * - Subscription was revoked by Google (refund / policy violation).
     * - Account changed or subscription was transferred.
     *
     * For each SUBS row that is currently active/cancelled in the DB we:
     * 1. Update its `status` to [SubscriptionStatus.SubscriptionState.STATE_EXPIRED].
     * 2. Record a history entry (fromState → Expired, reason = "Play returned empty snapshot").
     * 3. Fire [SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionExpired] on the state machine once so the
     *    in-memory state transitions to [SubscriptionState.Expired].
     *
     * INAPP rows are intentionally skipped - their expiry is governed by the local clock.
     */
    @Suppress("NestedBlockDepth")
    internal suspend fun expireStaleSubsFromDb() {
        try {
            // Active and Cancelled states are "still alive" from the local perspective.
            // Legacy Play-managed DB statuses (grace / on-hold / paused) are also expired
            // when Play returns nothing.
            val activeStatuses = listOf(
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                SubscriptionStatus.SubscriptionState.STATE_GRACE.id,
                SubscriptionStatus.SubscriptionState.STATE_ON_HOLD.id,
                SubscriptionStatus.SubscriptionState.STATE_PAUSED.id,
                SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id
            )

            val staleRows = subscriptionDb.getSubscriptionsByStates(activeStatuses)

            val subsRows = staleRows.filter { sub -> !SubscriptionStateMachineV2.isInAppProduct(sub.productId) }

            if (subsRows.isEmpty()) {
                Logger.d(LOG_IAB, "$tag: expireStaleSubsFromDb: no stale SUBS rows to expire")
                return
            }

            val now = System.currentTimeMillis()

            Logger.w(LOG_IAB, "$tag: expireStaleSubsFromDb: expiring up to ${subsRows.size} stale SUBS row(s)")

            var expiredCount = 0
            subsRows.forEach { sub ->
                try {
                    // The 3-empty-query threshold already guards against transient Play
                    // misses. When Play has consistently returned empty across multiple
                    // queries, the local state must yield — Play is the authority.
                    // No per-row recently-active guard: if Play says empty, we expire.

                    val prevStatus = sub.status
                    sub.status        = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                    sub.lastUpdatedTs = now
                    // Always clamp billingExpiry to now when expiring, so the DB never
                    // stores STATE_EXPIRED with billingExpiry=0 or a future estimate.
                    // A zero expiry would cause handleSystemCheckAndDatabaseRestoration
                    // to resurrect the subscription to Active on the next cold start.
                    if (sub.billingExpiry > now || sub.billingExpiry <= 0L ||
                        sub.billingExpiry == Long.MAX_VALUE) {
                        sub.billingExpiry = now
                        sub.accountExpiry = now
                    }
                    subscriptionDb.upsert(sub)
                    expiredCount++

                    dbSyncService.recordHistoryOnly(
                        subscriptionId = sub.id,
                        fromStatusId   = prevStatus,
                        toStatusId     = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id,
                        reason         = "Play returned empty SUBS snapshot; subscription no longer active on Play"
                    )
                    Logger.i(LOG_IAB, "$tag: expireStaleSubsFromDb: expired row id=${sub.id}, productId=${sub.productId}, tokenLen=${sub.purchaseToken.length}")
                } catch (e: Exception) {
                    Logger.e(LOG_IAB, "$tag: expireStaleSubsFromDb: error expiring row id=${sub.id}: ${e.message}", e)
                }
            }

            if (expiredCount > 0) {
                // Before firing the event, seed the machine data with the last-expired
                // SUBS row so handleSubscriptionExpiredWithData uses it instead of
                // falling back to getCurrentSubscription(), which could return a
                // co-existing INAPP row that should NOT be expired.
                val lastExpired = subsRows.lastOrNull {
                    it.status == SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                }
                if (lastExpired != null) subscriptionExpired(lastExpired.purchaseToken)
                Logger.i(LOG_IAB, "$tag: expireStaleSubsFromDb: expired $expiredCount row(s), state machine transitioned to Expired")
            } else {
                Logger.d(LOG_IAB, "$tag: expireStaleSubsFromDb: all rows within guard window, no rows expired")
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: expireStaleSubsFromDb: ${e.message}", e)
        }
    }

    /**
     * Called during a non-empty Play SUBS reconcile to expire DB rows whose purchaseToken
     * is absent from the authoritative Play snapshot.
     *
     * These are orphaned tokens - the subscription was:
     * - Upgraded / downgraded (Play issues a new token, old token disappears).
     * - Transferred to a different account.
     * - Refunded and re-purchased (new token).
     * - Fully expired and Play has pruned it from the active list.
     *
     * [playTokens] is the complete set of tokens returned by the current Play query.
     * Any active/canceled SUBS row NOT in this set is expired in the DB + history,
     * but the in-memory state is NOT fired (the active token's event already set
     * the correct state in Phase 2).
     */
    @Suppress("NestedBlockDepth")
    internal suspend fun expireOrphanedSubsFromDb(playTokens: Set<String>) {
        try {
            val activeStatuses = listOf(
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                SubscriptionStatus.SubscriptionState.STATE_GRACE.id,
                SubscriptionStatus.SubscriptionState.STATE_ON_HOLD.id,
                SubscriptionStatus.SubscriptionState.STATE_PAUSED.id,
                SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id
            )

            val rows = subscriptionDb.getSubscriptionsByStates(activeStatuses)

            val orphaned = rows.filter { sub ->
                !SubscriptionStateMachineV2.isInAppProduct(sub.productId) &&
                sub.purchaseToken !in playTokens
            }

            if (orphaned.isEmpty()) {
                Logger.d(LOG_IAB, "$tag: expireOrphanedSubsFromDb: no orphaned SUBS rows")
                return
            }

            Logger.w(LOG_IAB, "$tag: expireOrphanedSubsFromDb: expiring ${orphaned.size} orphaned SUBS row(s) absent from Play snapshot")
            val now = System.currentTimeMillis()
            orphaned.forEach { sub ->
                try {
                    val prevStatus = sub.status
                    sub.status        = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                    sub.lastUpdatedTs = now
                    // Clamp billingExpiry: an orphaned token is absent from Play's
                    // authoritative snapshot (refunded, superseded, or transferred).
                    // Access ended when Play removed the token, not at the end of the
                    // locally-estimated billing period which may still be in the future.
                    // Always clamp: billingExpiry=0 or a future estimate both cause
                    // handleSystemCheckAndDatabaseRestoration to resurrect Expired → Active.
                    if (sub.billingExpiry > now || sub.billingExpiry <= 0L ||
                        sub.billingExpiry == Long.MAX_VALUE) {
                        sub.billingExpiry = now
                        sub.accountExpiry = now
                    }
                    subscriptionDb.upsert(sub)
                    dbSyncService.recordHistoryOnly(
                        subscriptionId = sub.id,
                        fromStatusId = prevStatus,
                        toStatusId = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id,
                        reason = "Token absent from Play SUBS snapshot (revoked, refunded, or superseded)"
                    )
                    Logger.i(LOG_IAB, "$tag: expireOrphanedSubsFromDb: expired id=${sub.id}, tokenLen=${sub.purchaseToken.length}")
                } catch (e: Exception) {
                    Logger.e(LOG_IAB, "$tag: expireOrphanedSubsFromDb: error expiring id=${sub.id}: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: expireOrphanedSubsFromDb: ${e.message}", e)
        }
    }

    /**
     * Expire stale one-time (INAPP) purchase rows in the local DB.
     *
     * Called from [InAppBillingHandler] after processing the INAPP purchase list from Play.
     *
     * ### Why this is needed
     * Google Play permanently retains a record of one-time purchases and will keep
     * returning them with `purchaseState = PURCHASED` even after the
     * fixed access window (e.g. 2 years) has passed. Play has no concept of per-
     * entitlement expiry for INAPP products. The **local expiry calculation** (based on
     * `purchaseTime + plan duration`) is therefore the **only authority** for whether an
     * INAPP purchase is still valid.
     *
     * ### What is expired
     * For each active INAPP DB row:
     * 1. If `billingExpiry > 0` and `billingExpiry < now` → locally expired, mark Expired.
     * 2. If the row's `purchaseToken` is **not** in [playTokens] (and [playTokens] is
     *    non-empty) → absent from Play (refunded / never purchased), mark Expired.
     * 3. If [playTokens] is empty → Play returned no INAPP purchases at all, expire all
     *    active INAPP rows.
     *
     * SUBS rows are intentionally skipped, they are handled by [expireStaleSubsFromDb].
     *
     * @param playTokens The set of purchaseTokens returned by the current Play INAPP query.
     *                   Pass an empty set when Play returned an empty INAPP list.
     */
    @Suppress("CyclomaticComplexMethod", "ComplexCondition")
    internal suspend fun expireStaleInAppFromDb(playTokens: Set<String>) {
        // Track whether all INAPP rows were expired so we can fire
        // SubscriptionExpired OUTSIDE the stateLock (processEventSafely
        // acquires stateLock internally and would deadlock if called here).
        var shouldTransitionToExpired = false

        stateLock.withLock {
            try {
            val activeStatuses = listOf(
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id
            )

            val rows = subscriptionDb.getSubscriptionsByStates(activeStatuses)

            val inAppRows = rows.filter { sub -> SubscriptionStateMachineV2.isInAppProduct(sub.productId) }

            if (inAppRows.isEmpty()) {
                Logger.d(LOG_IAB, "$tag: expireStaleInAppFromDb: no active INAPP rows")
                return
            }

            val now = System.currentTimeMillis()
            var expiredCount = 0
            // Collect tokens that are expired in this pass so we can detect a stale state-machine
            // pointer in the remainingValid > 0 block below.
            val expiredTokens = mutableSetOf<String>()

            inAppRows.forEach { sub ->
                try {
                    val locallyExpired = sub.billingExpiry > 0L &&
                            sub.billingExpiry != Long.MAX_VALUE &&
                            sub.billingExpiry < now

                    val absentFromPlay = playTokens.isNotEmpty() &&
                            sub.purchaseToken !in playTokens

                    val noPlayRecord = playTokens.isEmpty()

                    if (!locallyExpired && !absentFromPlay && !noPlayRecord) {
                        // Still valid
                        return@forEach
                    }

                    val reason = when {
                        locallyExpired -> "INAPP access window expired: billingExpiry=${sub.billingExpiry}, now=$now"
                        absentFromPlay -> "INAPP token absent from Play snapshot (refunded or superseded)"
                        noPlayRecord -> "Play returned empty INAPP snapshot (not purchased or refunded)"
                        else -> "INAPP expired"
                    }

                    val prevStatus = sub.status
                    sub.status        = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                    sub.lastUpdatedTs = now
                    // Always clamp: billingExpiry=0 or a future estimate both cause
                    // handleSystemCheckAndDatabaseRestoration to resurrect Expired → Active.
                    if ((absentFromPlay || noPlayRecord) &&
                        (sub.billingExpiry > now || sub.billingExpiry <= 0L ||
                         sub.billingExpiry == Long.MAX_VALUE)) {
                        sub.billingExpiry = now
                        sub.accountExpiry = now
                    }
                    subscriptionDb.upsert(sub)

                    dbSyncService.recordHistoryOnly(
                        subscriptionId = sub.id,
                        fromStatusId = prevStatus,
                        toStatusId = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id,
                        reason = reason
                    )
                    Logger.i(LOG_IAB, "$tag: expireStaleInAppFromDb: expired id=${sub.id}, " +
                        "productId=${sub.productId}, tokenLen=${sub.purchaseToken.length}, reason=$reason")
                    expiredCount++
                    expiredTokens.add(sub.purchaseToken)
                } catch (e: Exception) {
                    Logger.e(LOG_IAB, "$tag: expireStaleInAppFromDb: error expiring id=${sub.id}: ${e.message}", e)
                }
            }

            if (expiredCount > 0) {
                val remainingValid = inAppRows.size - expiredCount
                if (remainingValid > 0) {
                    Logger.i(LOG_IAB, "$tag: expireStaleInAppFromDb: expired $expiredCount INAPP " +
                        "row(s) but $remainingValid still active — DB cleaned, state unchanged")

                    val currentToken =
                        stateMachine.getCurrentData()?.subscriptionStatus?.purchaseToken.orEmpty()
                    if (currentToken.isNotEmpty() && currentToken in expiredTokens) {
                        val validSub = inAppRows.firstOrNull { it.purchaseToken !in expiredTokens }
                        if (validSub != null) {
                            val validPd = createPurchaseDetailFromSubscription(validSub)
                            stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(validSub, validPd))
                            Logger.i(
                                LOG_IAB,
                                "$tag: expireStaleInAppFromDb: state machine re-pointed to " +
                                "still-valid sub id=${validSub.id}, " +
                                "tokenLen=${validSub.purchaseToken.length}"
                            )
                            // activate RPN with the elected valid subscription
                            scope.launch {
                                try { RpnProxyManager.activateRpn(validPd) }
                                catch (e: Exception) { Logger.e(LOG_IAB, "$tag: RPN activate error: ${e.message}", e) }
                            }
                        } else {
                            Logger.w(
                                LOG_IAB,
                                "$tag: expireStaleInAppFromDb: no valid sub found to redirect " +
                                "state machine (unexpected; remainingValid=$remainingValid)"
                            )
                        }
                    }
                } else {
                    shouldTransitionToExpired = true
                    // Seed machine data with the last expired INAPP row so
                    // handleSubscriptionExpiredWithData targets the correct row.
                    val lastInAppExpired = inAppRows.lastOrNull {
                        it.status == SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                    }
                    if (lastInAppExpired != null) {
                        val expiredPd = createPurchaseDetailFromSubscription(lastInAppExpired)
                        stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(lastInAppExpired, expiredPd))
                    }
                }
            } else {
                Logger.d(LOG_IAB, "$tag: expireStaleInAppFromDb: all INAPP rows still valid")
            }
            } catch (e: Exception) {
                Logger.e(LOG_IAB, "$tag: expireStaleInAppFromDb: ${e.message}", e)
            }
        } // stateLock.withLock

        // Fire the state-machine transition OUTSIDE the lock to avoid deadlock
        // (processEventSafely internally acquires stateLock).
        if (shouldTransitionToExpired) {
            processEventSafely(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionExpired)
            Logger.i(LOG_IAB, "$tag: expireStaleInAppFromDb: state → Expired")
        }
    }

    /**
     * Returns all active INAPP (one-time) [SubscriptionStatus] rows from the database.
     *
     * Uses the same active-state set and product-ID filter as [expireStaleInAppFromDb] so the
     * caller always works on exactly the same rows that would otherwise be expired.
     *
     * Returns an empty list on any active in-app subscriptions
     */
    internal suspend fun getActiveInAppPurchase(): List<SubscriptionStatus> {
        return try {
            val activeStatuses = listOf(
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id
            )
            val rows = subscriptionDb.getSubscriptionsByStates(activeStatuses)

            val inAppRows = rows.filter { sub -> SubscriptionStateMachineV2.isInAppProduct(sub.productId) }
            // Deduplicate by purchase token (safety guard for multiple INAPP rows)
            inAppRows.distinctBy { it.purchaseToken }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: getActiveInAppPurchase: ${e.message}", e)
            emptyList()
        }
    }
}
