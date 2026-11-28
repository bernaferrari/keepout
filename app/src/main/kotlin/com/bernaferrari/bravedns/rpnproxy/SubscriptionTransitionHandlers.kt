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
import com.bernaferrari.bravedns.iab.BillingProductType
import com.bernaferrari.bravedns.iab.PurchaseDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
internal class SubscriptionTransitionHandlers(
    private val subscriptionDb: SubscriptionStatusRepository,
    private val dbSyncService: StateMachineDatabaseSyncService,
    private val stateMachine: StateMachine<
        SubscriptionStateMachineV2.SubscriptionState,
        SubscriptionStateMachineV2.SubscriptionEvent,
        SubscriptionStateMachineV2.SubscriptionData
    >,
    private val stateLock: Mutex,
    private val scope: CoroutineScope,
    private val applyEvent: suspend (SubscriptionStateMachineV2.SubscriptionEvent) -> Unit,
    private val createPurchaseDetailFromSubscription: (SubscriptionStatus) -> PurchaseDetail,
    private val localCancelRevokeGuardMs: Long,
    private val tag: String,
) {
    internal fun handleInitialize() {
        Logger.i(LOG_IAB, "$tag: handleInitialize()")
        // Intentionally empty
        // All DB restoration and RPN activation happens in
        // handleSystemCheckAndDatabaseRestoration(), called by initializeStateMachine()
        // immediately after this event is processed.
    }

    internal suspend fun handlePurchaseCompleted(purchaseDetail: PurchaseDetail) {
        try {
            Logger.i(LOG_IAB, "$tag: handlePurchaseCompleted: ${purchaseDetail.productId}")
            val subscriptionId = dbSyncService.savePurchaseDetail(purchaseDetail)
            Logger.d(LOG_IAB, "$tag: purchase saved/updated with ID: $subscriptionId")
            if (subscriptionId > 0) {
                val subscriptionStatus = convertPurchaseDetailToSubscriptionStatus(purchaseDetail, subscriptionId)
                val subscriptionData   = SubscriptionStateMachineV2.SubscriptionData(subscriptionStatus, purchaseDetail)
                stateMachine.updateData(subscriptionData)
                // Only record ACK_PENDING history for a genuinely new pending purchase.
                // Skip if already ACTIVE (reconcile re-fire for an acknowledged purchase).
                // Skip if already ACK_PENDING (cold-start: DB had a stale pending row
                //   handleSystemCheckAndDatabaseRestoration fires PurchaseCompleted to
                //   restore the in-memory state, but the DB is already correct and writing
                //   again would create a spurious duplicate "ACK_PENDING → ACK_PENDING"
                //   history entry on every app restart).
                val existing = subscriptionDb.getByPurchaseToken(purchaseDetail.purchaseToken)
                val alreadyActive  = existing?.status == SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id
                val alreadyPending = existing?.status == SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id
                if (!alreadyActive && !alreadyPending) {
                    dbSyncService.recordHistoryOnly(
                        subscriptionId = subscriptionStatus.id,
                        fromStatusId   = existing?.status ?: SubscriptionStatus.SubscriptionState.STATE_INITIAL.id,
                        toStatusId     = SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                        reason         = "Purchase completed, awaiting acknowledgment"
                    )
                }
            } else {
                Logger.e(LOG_IAB, "$tag: handlePurchaseCompleted: failed to save purchase detail")
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handlePurchaseCompleted: ${e.message}", e)
        }
    }

    internal suspend fun convertPurchaseDetailToSubscriptionStatus(
        purchaseDetail: PurchaseDetail,
        subscriptionId: Long
    ): SubscriptionStatus {
        val rawExpiry  = purchaseDetail.expiryTime
        val playExpiry = if (rawExpiry > 0L && rawExpiry != Long.MAX_VALUE) rawExpiry else 0L
        return SubscriptionStatus().also { s ->
            s.id = subscriptionId.toInt()
            s.accountId = purchaseDetail.accountId
            // Store the indicator never the raw device ID so the DB never holds a
            // sensitive plain-text credential.  The real value lives in SecureIdentityStore.
            s.deviceId = if (purchaseDetail.deviceId.isNotBlank()) SubscriptionStatus.DEVICE_ID_INDICATOR else ""
            s.purchaseToken = purchaseDetail.purchaseToken
            s.orderId = purchaseDetail.orderId
            s.productId = purchaseDetail.productId
            s.planId = purchaseDetail.planId.ifBlank { purchaseDetail.productId }
            s.productTitle = purchaseDetail.productTitle.ifBlank { purchaseDetail.productId }
            s.state = purchaseDetail.state
            s.purchaseTime = purchaseDetail.purchaseTimeMillis
            s.billingExpiry = playExpiry
            s.accountExpiry = playExpiry
            s.sessionToken = RpnProxyManager.getSessionTokenFromPayload(purchaseDetail.payload)
            s.developerPayload = purchaseDetail.payload
            s.status = purchaseDetail.status
            s.lastUpdatedTs = System.currentTimeMillis()
        }
    }

    internal suspend fun handlePurchaseFailed(error: String, billingResultCode: Int?) {
        try {
            Logger.e(LOG_IAB, "$tag: handlePurchaseFailed: $error")
            dbSyncService.savePurchaseFailureHistory(error, billingResultCode)
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handlePurchaseFailed error: ${e.message}", e)
        }
    }

    /**
     * The primary writer of [SubscriptionStatus] for purchase-success paths.
     *
     * ### No-duplicate-writes guarantee
     * This is the primary place that calls [subscriptionDb.upsert] for a live purchase.
     * Other lifecycle writers (cancel, expire, revoke, restore) update status-only fields
     * and are serialized via [stateLock] through [processEventSafely].
     * [saveStateTransition] in [StateMachineDatabaseSyncService] records history only and
     * never touches the subscription row independently, preventing double-writes and
     * status overwrite races (e.g. CANCELLED overwritten back to ACTIVE).
     *
     * @param purchaseDetail   The purchase data from Play.
     * @param updateMachineData If true (default), updates the state machine's in-memory data pointer.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ComplexCondition")
    internal suspend fun handlePaymentSuccessful(
        purchaseDetail: PurchaseDetail,
        updateMachineData: Boolean = true
    ) {
        try {
            Logger.i(LOG_IAB, "$tag: handlePaymentSuccessful: ${purchaseDetail.productId}, tokenLen=${purchaseDetail.purchaseToken.length}, updateData=$updateMachineData")

            val existingByToken = subscriptionDb.getByPurchaseToken(purchaseDetail.purchaseToken)
            val existingLatest  = if (existingByToken == null) subscriptionDb.getCurrentSubscription() else null
            val existing        = existingByToken ?: existingLatest

            val billingExpiry = purchaseDetail.expiryTime
            val sessionToken = RpnProxyManager.getSessionTokenFromPayload(purchaseDetail.payload)

            val existingBillingExpiry = existing?.billingExpiry ?: 0L
            val newBillingExpiry = if (billingExpiry == Long.MAX_VALUE) 0L else billingExpiry
            // Direct comparison: 0L matches 0L, Long.MAX_VALUE matches Long.MAX_VALUE.
            val expiryAlreadyCurrent = existingBillingExpiry == billingExpiry

            val currentPayloadHasWs = RpnProxyManager.extractWsObject(existing?.developerPayload ?: "") != null
            val newPayloadHasWs = RpnProxyManager.extractWsObject(purchaseDetail.payload) != null
            // same as in reconcile: don't downgrade payload
            val payloadUnchanged = if (currentPayloadHasWs && !newPayloadHasWs) true
                                 else existing?.developerPayload == purchaseDetail.payload

            val targetStatus = if (purchaseDetail.isAutoRenewing || SubscriptionStateMachineV2.isInAppProduct(purchaseDetail.productId)) {
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id
            } else {
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
            }

            val existingIsCurrent = existing != null &&
                existing.purchaseToken == purchaseDetail.purchaseToken &&
                existing.status == targetStatus &&
                expiryAlreadyCurrent &&
                existing.productId == purchaseDetail.productId &&
                existing.planId == purchaseDetail.planId &&
                existing.productTitle == purchaseDetail.productTitle &&
                payloadUnchanged

            if (existingIsCurrent) {
                val statusName = SubscriptionStatus.SubscriptionState.fromId(existing.status).name
                Logger.i(LOG_IAB, "$tag: handlePaymentSuccessful: no-op, all fields current (status=$statusName)")

                if (updateMachineData) {
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, purchaseDetail))
                }

                // Always ensure RPN is active when the dedup path fires.
                // Previously this only ran for CANCELLED, which left a gap:
                // if the processor (e.g. already-acknowledged INAPP) called
                // paymentSuccessful but handlePaymentSuccessful returned without
                // activating RPN, the VPN would not start.
                scope.launch {
                    try { RpnProxyManager.processRpnPurchase(purchaseDetail, existing) }
                    catch (e: Exception) {
                        Logger.e(LOG_IAB, "$tag: RPN ensure-active (dedup) failed: ${e.message}", e)
                    }
                }
                return
            }

            // After localCancelRevokeGuardMs, Play is expected to have propagated:
            //  CANCELLED → Play returns isAutoRenewing=false → updateCancelledStatusInDb
            //  REVOKED → Play removes the token → expireOrphanedSubsFromDb / expireStaleSubsFromDb
            //
            // NOTE: the old condition also included `&& !purchaseDetail.isAutoRenewing` to
            // "bypass the guard on genuine resubscription". That condition was wrong:
            //  - After a server-side REVOKE, Play still returns the purchase with
            //    isAutoRenewing=true until the cancellation/revoke propagates (typically
            //    seconds to minutes). Because !true == false the guard was defeated entirely
            //    for revocations, causing handlePaymentSuccessful to overwrite STATE_REVOKED
            //    back to STATE_ACTIVE and re-enable RPN.
            //  - A genuine resubscription ALWAYS gets a NEW purchaseToken from Play. The
            //    `existing.purchaseToken == purchaseDetail.purchaseToken` equality check
            //    above already ensures this guard never fires for a true resubscription
            //    (different token → falls through to normal payment handling).
            // After localCancelRevokeGuardMs, Play is expected to have propagated:
            //  CANCELLED -> Play returns isAutoRenewing=false -> updateCancelledStatusInDb
            //  REVOKED   -> Play removes the token    -> expireOrphanedSubsFromDb / expireStaleSubsFromDb
            //
            // Do NOT gate on !purchaseDetail.isAutoRenewing: after a server-side REVOKE,
            // Play may still return isAutoRenewing=true for minutes until the revocation
            // propagates.  The token-equality check above ensures genuine resubscriptions
            // (which always carry a NEW token) are never blocked by this guard.
            if (existing != null &&
                existing.purchaseToken == purchaseDetail.purchaseToken &&
                (existing.status == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id ||
                 existing.status == SubscriptionStatus.SubscriptionState.STATE_REVOKED.id) &&
                (System.currentTimeMillis() - existing.lastUpdatedTs) < localCancelRevokeGuardMs
            ) {
                Logger.i(LOG_IAB, "$tag: handlePaymentSuccessful: preserving local " +
                    "${SubscriptionStatus.SubscriptionState.fromId(existing.status).name} status " +
                    "for tokenLen=${purchaseDetail.purchaseToken.length}, Play propagation pending " +
                    "(guard=${localCancelRevokeGuardMs / 60_000}min)")
                if (updateMachineData) {
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, purchaseDetail))
                }
                return
            }

            val preExistingStatus = existing?.status

            val isPlanChange = existing != null &&
                    existing.purchaseToken.isNotEmpty() &&
                    existing.purchaseToken != purchaseDetail.purchaseToken &&
                    existing.status == SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id

            val prevProductId = existing?.productId ?: ""

            // For INAPP-to-INAPP transitions (e.g. buying a second one-time plan while the first
            // is still active), preserve the old row so both access windows coexist in the DB.
            // The new purchase becomes the primary (latest lastUpdatedTs) and will be returned by
            // getCurrentValidSubscription(). The old INAPP row is expired naturally by
            // expireStaleInAppFromDb() once its billingExpiry passes.
            val isInApp = purchaseDetail.productType == BillingProductType.INAPP ||
                    SubscriptionStateMachineV2.isInAppProduct(purchaseDetail.productId)
            val existingIsInApp = existing?.productId?.let { SubscriptionStateMachineV2.isInAppProduct(it) } ?: false

            // Only expire the old row if BOTH are SUBS. INAPP purchases always coexist
            // with other INAPPs and with SUBS.
            val shouldExpirePrev = isPlanChange && !isInApp && !existingIsInApp

            if (shouldExpirePrev) {
                // SUBS plan change: expire the old row.
                val prev = existing
                Logger.i(LOG_IAB, "$tag: plan change (SUBS): ${prev?.productId}/${prev?.purchaseToken?.length} → ${purchaseDetail.productId}/${purchaseDetail.purchaseToken.length}")
                prev?.status  = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                prev?.lastUpdatedTs = System.currentTimeMillis()
                prev?.let { subscriptionDb.upsert(it) }
                dbSyncService.recordHistoryOnly(
                    subscriptionId = prev?.id ?: 0,
                    fromStatusId = SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                    toStatusId = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id,
                    reason = "Superseded by new SUBS purchase: tokenLen=${purchaseDetail.purchaseToken.length}, product=${purchaseDetail.productId}"
                )
            } else if (isPlanChange) {
                // INAPP extension or cross-type purchase: log but keep the old row active.
                Logger.i(LOG_IAB, "$tag: purchase coexists with old row: " +
                    "${existing?.productId}/${existing?.purchaseToken?.length}, " +
                    "new: ${purchaseDetail.productId}/${purchaseDetail.purchaseToken.length}")
            }

            val rowToSave: SubscriptionStatus = existingByToken?.also { s ->
                syncAllFields(s, purchaseDetail, billingExpiry, sessionToken)
                s.status = targetStatus
            } ?: SubscriptionStatus().also { s ->
                    syncAllFields(s, purchaseDetail, billingExpiry, sessionToken)
                    s.status = targetStatus
                    if (shouldExpirePrev) {
                        s.previousProductId = existing?.productId ?: ""
                        s.previousPurchaseToken = existing?.purchaseToken ?: ""
                        s.replacedAt = System.currentTimeMillis()
                    }
                }

            val upsertId = subscriptionDb.upsert(rowToSave)
            if (upsertId <= 0L) {
                Logger.e(LOG_IAB, "$tag: handlePaymentSuccessful: DB upsert failed")
                return
            }
            if (rowToSave.id == 0) rowToSave.id = upsertId.toInt()

            val currentState = stateMachine.getCurrentState()
            if (updateMachineData) {
                val subscriptionData = SubscriptionStateMachineV2.SubscriptionData(rowToSave, purchaseDetail)
                stateMachine.updateData(subscriptionData)
            }

            // Record history for:
            //  - any status change       (prevStatusId != newStatusId)
            //  - plan changes            (isPlanChange)
            //  - renewals: Active→Active with a new billingExpiry the most common
            //    meaningful same-state event. Without this, every subscription renewal
            //    was silently dropped from the history log.
            //
            // Special case: when Play reports autoRenewing=false for a SUBS whose DB status is
            // already CANCELLED, the reconcile path fires PaymentSuccessful (to update expiry +
            // activate RPN) and then immediately calls updateCancelledStatusInDb which writes
            // status back to CANCELLED.  Recording CANCELLED→ACTIVE here would create a noisy
            // paired entry (CANCELLED→ACTIVE then ACTIVE→CANCELLED within the same reconcile).
            // Skip it; the single ACTIVE→CANCELLED entry from updateCancelledStatusInDb is the
            // meaningful one.
            val isReconcileOfExistingCancelled = !purchaseDetail.isAutoRenewing &&
                    !isInApp &&
                    preExistingStatus == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id

            val prevStatusId  = preExistingStatus ?: SubscriptionStatus.SubscriptionState.STATE_INITIAL.id
            val newStatusId   = targetStatus
            val expiryChanged = existingBillingExpiry > 0L &&
                    newBillingExpiry > 0L &&
                    existingBillingExpiry != newBillingExpiry
            if (!isReconcileOfExistingCancelled &&
                (prevStatusId != newStatusId || (shouldExpirePrev) || expiryChanged)) {
                val historyReason = when {
                    isPlanChange && (isInApp || existingIsInApp) -> "Purchase coexists: new tokenLen=${purchaseDetail.purchaseToken.length}, product=${purchaseDetail.productId}"
                    shouldExpirePrev -> "Plan changed from $prevProductId to ${purchaseDetail.productId}"
                    expiryChanged -> "Subscription renewed from ${currentState.name}: billingExpiry $existingBillingExpiry → $newBillingExpiry"
                    else          -> "Payment successful from ${currentState.name}"
                }
                dbSyncService.recordHistoryOnly(
                    subscriptionId = rowToSave.id,
                    fromStatusId   = prevStatusId,
                    toStatusId     = newStatusId,
                    reason         = historyReason
                )
            }

            scope.launch {
                try {
                    val res = RpnProxyManager.processRpnPurchase(purchaseDetail, rowToSave)
                    Logger.d(LOG_IAB, "$tag: RPN activated? $res for ${purchaseDetail.productId}")
                } catch (e: Exception) {
                    Logger.e(LOG_IAB, "$tag: RPN activation failed: ${e.message}", e)
                }
            }

            Logger.i(LOG_IAB, "$tag: handlePaymentSuccessful complete. state→Active, planChange=$isPlanChange, billingExpiry=${rowToSave.billingExpiry}, product=${purchaseDetail.productId}")
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handlePaymentSuccessful error: ${e.message}", e)
        }
    }

    /**
     * Sync **every** field of [s] from [d] (Play data), EXCEPT the status column.
     *
     * Expiry invariant: only overwrites billingExpiry/accountExpiry when the incoming
     * value is a real positive epoch-millis (not 0 or MAX_VALUE sentinel).
     */
    internal fun syncAllFields(
        s: SubscriptionStatus,
        d: PurchaseDetail,
        billingExpiry: Long,
        sessionToken: String
    ) {
        s.purchaseToken = d.purchaseToken
        s.orderId = d.orderId.ifBlank { s.orderId }
        s.accountId = d.accountId.ifBlank { s.accountId }
        // Store only the sentinel indicator, so the DB never
        // holds a sensitive plain-text credential.  If the incoming PurchaseDetail carries
        // a non-blank deviceId (sentinel set after resolving via getObfuscatedDeviceId()), mark that
        // the ID is present in SecureIdentityStore.  If blank (e.g. reconcile path), leave
        // the existing indicator/empty value untouched.
        if (d.deviceId.isNotBlank()) s.deviceId = SubscriptionStatus.DEVICE_ID_INDICATOR
        s.productId = d.productId
        s.planId = d.planId.ifBlank { d.productId }
        s.productTitle = d.productTitle.ifBlank { s.productTitle.ifBlank { d.productId } }
        s.state = d.state
        s.purchaseTime = if (d.purchaseTimeMillis > 0L) d.purchaseTimeMillis else s.purchaseTime
        if (billingExpiry > 0L && billingExpiry != Long.MAX_VALUE) {
            s.billingExpiry = billingExpiry
            s.accountExpiry = billingExpiry
        }

        val newPayloadHasWs = RpnProxyManager.extractWsObject(d.payload) != null
        val oldPayloadHasWs = RpnProxyManager.extractWsObject(s.developerPayload) != null

        if (newPayloadHasWs || !oldPayloadHasWs) {
            s.developerPayload = d.payload.ifBlank { s.developerPayload }
            s.sessionToken = sessionToken.ifBlank { s.sessionToken }
        }

        s.lastUpdatedTs  = System.currentTimeMillis()
        s.windowDays = d.windowDays
    }

    internal suspend fun handleUserCancelled(data: SubscriptionStateMachineV2.SubscriptionData?) {
        try {
            Logger.i(LOG_IAB, "$tag: handleUserCancelled")
            // Prefer state machine data; fall back to DB when data is absent
            // (e.g. cold-start where the machine was not yet populated).
            // Mirrors the pattern used by handleSubscriptionRevoked /
            // handleSubscriptionExpiredWithData.
            val sub = data?.subscriptionStatus
                ?: subscriptionDb.getCurrentSubscription()
                ?: run {
                    Logger.w(LOG_IAB, "$tag: handleUserCancelled: no subscription data or DB row found")
                    return
                }
            val prevStatus = sub.status

            // If the DB row is already marked CANCELLED, skip the upsert entirely.
            // Cold-start restoration may reach this path; an unnecessary upsert
            // is avoided but the guard window no longer exists to block expiry.
            if (prevStatus == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id) {
                Logger.d(LOG_IAB, "$tag: handleUserCancelled: already CANCELLED, restoring machine data only, no DB write")
                stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, data?.purchaseDetail))
                return
            }

            sub.status        = SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
            sub.lastUpdatedTs = System.currentTimeMillis()
            val updateResult = subscriptionDb.upsert(sub)
            if (updateResult > 0) {
                stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, data?.purchaseDetail))
                dbSyncService.recordHistoryOnly(
                    subscriptionId = sub.id,
                    fromStatusId = prevStatus,
                    toStatusId = SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id,
                    reason = "User cancelled subscription"
                )
            } else {
                Logger.e(LOG_IAB, "$tag: handleUserCancelled: DB update failed")
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleUserCancelled error: ${e.message}", e)
        }
    }

    internal suspend fun handleUserCancelledFromPurchase(data: SubscriptionStateMachineV2.SubscriptionData?) {
        try {
            Logger.i(LOG_IAB, "$tag: handleUserCancelledFromPurchase")
            if (data != null) {
                // Use the actual current subscription status as fromState instead of the
                // hardcoded STATE_ACK_PENDING.  This transition can be reached from either:
                //   PurchaseInitiated → UserCancelled  (status could be anything prior)
                //   PurchasePending   → UserCancelled  (status is STATE_ACK_PENDING)
                // Recording the real status avoids a misleading "Pending → Initial" entry
                // when the user cancelled before the Google Play dialog even appeared.
                dbSyncService.recordHistoryOnly(
                    subscriptionId = data.subscriptionStatus.id,
                    fromStatusId   = data.subscriptionStatus.status,
                    toStatusId     = SubscriptionStatus.SubscriptionState.STATE_INITIAL.id,
                    reason         = "User cancelled purchase flow"
                )
            } else {
                dbSyncService.saveUserCancelledPurchaseHistory("User cancelled purchase flow")
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleUserCancelledFromPurchase error: ${e.message}", e)
        }
    }

    /**
     * Handles SubscriptionExpired event carrying a [SubscriptionStateMachineV2.SubscriptionData] payload.
     *
     * This is only called when the event is fired WITH data (i.e. from DB restoration
     * in [handleSystemCheckAndDatabaseRestoration]).  When fired from
     * [reconcileWithPlayBilling] (no data payload), the machine still transitions to
     * [Expired] but the action receives null - the DB was already updated by
     * [handlePaymentSuccessful] or is already in the correct state.
     *
     * Either way we use the current DB row to update status and deactivate RPN.
     */
    internal suspend fun handleSubscriptionExpiredWithData(data: SubscriptionStateMachineV2.SubscriptionData?) {
        try {
            Logger.w(LOG_IAB, "$tag: handleSubscriptionExpiredWithData")
            // Prefer the data passed in; fall back to whatever is in DB for this token.
            val sub = data?.subscriptionStatus
                ?: subscriptionDb.getCurrentSubscription()
                ?: run {
                    Logger.w(LOG_IAB, "$tag: handleSubscriptionExpiredWithData: no subscription found in DB")
                    return
                }

            val prevStatus = sub.status
            // Only write if not already marked expired - avoid spurious duplicate history.
            if (sub.status != SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id) {
                sub.status        = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
                sub.lastUpdatedTs = System.currentTimeMillis()
                val updateResult = subscriptionDb.upsert(sub)
                if (updateResult > 0) {
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, data?.purchaseDetail))
                    dbSyncService.recordHistoryOnly(
                        subscriptionId = sub.id,
                        fromStatusId   = prevStatus,
                        toStatusId     = SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id,
                        reason         = "Subscription expired (billingExpiry=${sub.billingExpiry})"
                    )
                } else {
                    Logger.e(LOG_IAB, "$tag: handleSubscriptionExpiredWithData: DB update failed")
                }
            } else {
                Logger.d(LOG_IAB, "$tag: handleSubscriptionExpiredWithData: already EXPIRED in DB, no-op")
            }

            scope.launch {
                try { RpnProxyManager.deactivateRpn("expired") }
                catch (e: Exception) { Logger.e(LOG_IAB, "$tag: deactivate RPN error: ${e.message}", e) }
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleSubscriptionExpiredWithData error: ${e.message}", e)
        }
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ComplexCondition")
    internal suspend fun handleSubscriptionRestored(purchaseDetail: PurchaseDetail) {
        try {
            Logger.i(LOG_IAB, "$tag: handleSubscriptionRestored: ${purchaseDetail.productId}")
            val existing = subscriptionDb.getByPurchaseToken(purchaseDetail.purchaseToken)
                ?: subscriptionDb.getCurrentSubscription()

            if (existing != null) {
                val prevStatus = existing.status

                // Dedup: if already ACTIVE or CANCELLED with same token+product+expiry+payload → no write, no history.
                //
                // ACTIVE: common cold-start path; DB is already correct, just restore memory.
                //
                // CANCELLED: cold-start restore for a subscription that was cancelled but whose
                //   billingExpiry has not yet passed.  The in-memory state machine becomes Active
                //   so the user retains access, but the DB status MUST stay CANCELLED, do NOT
                //   overwrite it to ACTIVE here.  If we did, every restart would generate a
                //   spurious "Cancelled → Active" history entry that never corresponds to a real
                //   payment event.  Play reconcile will write the authoritative status seconds
                //   after startup via updateCancelledStatusInDb / handlePaymentSuccessful.
                val billingExpiry = purchaseDetail.expiryTime
                val sessionToken  = RpnProxyManager.getSessionTokenFromPayload(purchaseDetail.payload)

                val newBillingExpiry = if (billingExpiry == Long.MAX_VALUE) 0L else billingExpiry
                // Direct comparison so both 0L and Long.MAX_VALUE are treated as "unchanged".
                // Previously we compared against newBillingExpiry (converted Long.MAX_VALUE→0L)
                // and required > 0L, which caused the dedup to always fail for rows whose
                // billingExpiry was 0 or Long.MAX_VALUE, writing lastUpdatedTs on every cold
                // start. That timestamp update defeated expireStaleSubsFromDb's guard window,
                // blocking legitimate expiry.
                val expiryUnchanged = existing.billingExpiry == billingExpiry

                val currentPayloadHasWs = RpnProxyManager.extractWsObject(existing.developerPayload) != null
                val newPayloadHasWs = RpnProxyManager.extractWsObject(purchaseDetail.payload) != null
                // same logic: don't downgrade
                val payloadUnchanged = if (currentPayloadHasWs && !newPayloadHasWs) true
                                     else existing.developerPayload == purchaseDetail.payload

                if (expiryUnchanged && payloadUnchanged &&
                    (prevStatus == SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id ||
                     prevStatus == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id) &&
                    existing.purchaseToken == purchaseDetail.purchaseToken &&
                    existing.productId     == purchaseDetail.productId
                ) {
                    Logger.d(LOG_IAB, "$tag: handleSubscriptionRestored: already ${SubscriptionStatus.SubscriptionState.fromId(prevStatus).name} with current data, memory-only restore")
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, purchaseDetail))
                    return
                }

                syncAllFields(existing, purchaseDetail, billingExpiry, sessionToken)
                val updateResult = subscriptionDb.upsert(existing)
                if (updateResult > 0) {
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(existing, purchaseDetail))
                    if (prevStatus != SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id) {
                        dbSyncService.recordHistoryOnly(
                            subscriptionId = existing.id,
                            fromStatusId = prevStatus,
                            toStatusId = SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                            reason = "Subscription restored"
                        )
                    }
                    scope.launch {
                        try { RpnProxyManager.activateRpn(purchaseDetail) }
                        catch (e: Exception) { Logger.e(LOG_IAB, "$tag: RPN activate error: ${e.message}", e) }
                    }
                } else {
                    Logger.e(LOG_IAB, "$tag: handleSubscriptionRestored: DB update failed")
                }
            } else {
                // No existing row; treat as a fresh payment.
                handlePaymentSuccessful(purchaseDetail)
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleSubscriptionRestored error: ${e.message}", e)
        }
    }

    internal suspend fun handleSubscriptionRevoked(data: SubscriptionStateMachineV2.SubscriptionData?) {
        try {
            Logger.w(LOG_IAB, "$tag: handleSubscriptionRevoked")
            val sub = data?.subscriptionStatus
                ?: subscriptionDb.getCurrentSubscription()
                ?: run {
                    Logger.w(LOG_IAB, "$tag: handleSubscriptionRevoked: no subscription found")
                    return
                }

            val prevStatus = sub.status
            if (sub.status != SubscriptionStatus.SubscriptionState.STATE_REVOKED.id) {
                val now = System.currentTimeMillis()
                sub.status        = SubscriptionStatus.SubscriptionState.STATE_REVOKED.id
                sub.lastUpdatedTs = now
                // Revocation = immediate loss of access.  Clamp billingExpiry/accountExpiry
                // to now so that:
                //   1. isExpired() returns true immediately after revoke.
                //   2. The UI never shows a misleading future "Expires: <date>" for a
                //      purchase that is already revoked and inaccessible.
                //   3. A zero / Long.MAX_VALUE billingExpiry won't resurrect the row
                //      to Active on the next cold start.
                if (sub.billingExpiry > now || sub.billingExpiry <= 0L ||
                    sub.billingExpiry == Long.MAX_VALUE) {
                    sub.billingExpiry = now
                    sub.accountExpiry = now
                }
                val updateResult = subscriptionDb.upsert(sub)
                if (updateResult > 0) {
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, data?.purchaseDetail))
                    dbSyncService.recordHistoryOnly(
                        subscriptionId = sub.id,
                        fromStatusId = prevStatus,
                        toStatusId = SubscriptionStatus.SubscriptionState.STATE_REVOKED.id,
                        reason = "Subscription revoked by system"
                    )
                } else {
                    Logger.e(LOG_IAB, "$tag: handleSubscriptionRevoked: DB update failed")
                }
            } else {
                Logger.d(LOG_IAB, "$tag: handleSubscriptionRevoked: already REVOKED, no-op")
            }

            scope.launch {
                try { RpnProxyManager.deactivateRpn("revoked") }
                catch (e: Exception) { Logger.e(LOG_IAB, "$tag: deactivate RPN error: ${e.message}", e) }
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleSubscriptionRevoked error: ${e.message}", e)
        }
    }

    /**
     * On app start: load the DB row, compute the effective state from stored fields
     * (billingExpiry, status) and transition the in-memory machine to match.
     *
     * ### Key design rule
     * This is a **memory-only restoration** - it must NOT write to the DB or insert
     * history entries.  Doing so creates spurious "Unknown→Active" entries every cold
     * start, which is exactly what we want to avoid.
     *
     * The only writer of history is [handlePaymentSuccessful] (on real Play events).
     * [reconcileWithPlayBilling] will overwrite any discrepancy within seconds.
     *
     */
    @Suppress("CyclomaticComplexMethod")
    internal suspend fun handleSystemCheckAndDatabaseRestoration() {
        stateLock.withLock {
        try {
            Logger.i(LOG_IAB, "$tag: handleSystemCheckAndDatabaseRestoration")
            val dbStateInfo = dbSyncService.loadStateFromDatabase() ?: run {
                Logger.d(LOG_IAB, "$tag: no DB state to restore")
                return
            }

            val sub = dbStateInfo.currentSubscription
            Logger.i(LOG_IAB, "$tag: DB state: ${dbStateInfo.recommendedState.name}, billingExpiry=${sub.billingExpiry}")

            val now = System.currentTimeMillis()

            // The DB row's status comes from a previous session's reconcile or expiry.
            // If the row is already Expired, respect that — do NOT resurrect to Active
            // because billingExpiry happens to be 0 (unset / default). Play reconcile
            // will correct any discrepancy within seconds. Treating Expired+0 as Active
            // on every cold start blocks the machine from ever converging to Expired
            // when the subscription ended while billingExpiry was 0.
            val effectiveState: SubscriptionStateMachineV2.SubscriptionState = dbStateInfo.recommendedState

            // Restore in-memory data first (no DB write)
            stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub))

            // Restore in-memory state using light-weight events that do NOT trigger
            // handlePaymentSuccessful / DB writes / history inserts.
            // SubscriptionRestored is used for Active/Cancelled so it calls
            // handleSubscriptionRestored (which only writes if status actually changed).
            // For Expired/Revoked/Pending we set the machine state directly without
            // firing events that have DB-write side effects; Play reconcile will
            // authoritatively correct any discrepancy within seconds of app start.
            val pd = createPurchaseDetailFromSubscription(sub)
            when (effectiveState) {
                SubscriptionStateMachineV2.SubscriptionState.Active -> {
                    // Restore in memory; fire SubscriptionRestored which is idempotent
                    // (skips DB write if prevStatus already ACTIVE).
                    applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionRestored(pd))
                    stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, pd))
                }
                SubscriptionStateMachineV2.SubscriptionState.Cancelled -> {
                    val billingExpiryKnown = sub.billingExpiry > 0L && sub.billingExpiry != Long.MAX_VALUE
                    if (sub.billingExpiry > now || !billingExpiryKnown) {
                        applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionRestored(pd))
                        Logger.i(LOG_IAB, "$tag: restore Cancelled → Active in memory (still valid)")
                        stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(sub, pd))
                    } else {
                        applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionExpired)
                        Logger.i(LOG_IAB, "$tag: restore Cancelled → Expired (billing period ended: billingExpiry=${sub.billingExpiry} < now=$now)")
                    }
                }
                SubscriptionStateMachineV2.SubscriptionState.Expired ->
                    applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionExpired)
                SubscriptionStateMachineV2.SubscriptionState.Revoked ->
                    applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionRevoked)
                SubscriptionStateMachineV2.SubscriptionState.PurchasePending -> {
                    applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.PurchaseCompleted(pd))
                }
                SubscriptionStateMachineV2.SubscriptionState.PurchaseInitiated ->
                    applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.Initialize)
                SubscriptionStateMachineV2.SubscriptionState.Initial ->
                    Logger.i(LOG_IAB, "$tag: DB state Initial, no transition needed")
                else ->
                    Logger.w(LOG_IAB, "$tag: unhandled DB state: ${effectiveState.name}")
            }
            Logger.i(LOG_IAB, "$tag: DB restoration complete, effective=${effectiveState.name}, machine=${stateMachine.getCurrentState().name}")
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleSystemCheckAndDatabaseRestoration error: ${e.message}", e)
        }
        } // stateLock.withLock
    }

    internal suspend fun handleSystemCheck() {
        // Run the DB-level system check.  This:
        //  1. Expires INAPP rows whose local billingExpiry has passed (SQL bulk update).
        //  2. Records history for every row that was just expired.
        //  3. Returns a SystemCheckResult so we know whether any rows were expired.
        //
        // SUBS expiry is NOT performed here - Google Play is the sole authority for SUBS.
        // reconcileWithPlayBilling() handles SUBS expiry and is called every time Play
        // returns a fresh snapshot. handleSystemCheck() is triggered by SystemCheck events
        // (e.g. onBillingServiceDisconnected) and therefore runs without a Play connection,
        // so we must not touch SUBS rows here.
        Logger.i(LOG_IAB, "$tag: handleSystemCheck, running INAPP local-expiry check")
        try {
            val result = dbSyncService.performSystemCheck()
            if (result == null) {
                Logger.w(LOG_IAB, "$tag: handleSystemCheck, performSystemCheck returned null, skipping state transition")
                return
            }
            Logger.i(LOG_IAB, "$tag: handleSystemCheck, expiredCount=${result.expiredSubscriptionsUpdated}, currentValid=${result.currentSubscriptionValid}")
            if (result.expiredSubscriptionsUpdated > 0 && !result.currentSubscriptionValid) {
                applyEvent(SubscriptionStateMachineV2.SubscriptionEvent.SubscriptionExpired)
                Logger.i(LOG_IAB, "$tag: handleSystemCheck, state machine transitioned to Expired (INAPP local expiry)")
            }
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleSystemCheck error: ${e.message}", e)
        }
    }

    internal suspend fun handleErrorRecovery() {
        try {
            Logger.i(LOG_IAB, "$tag: handleErrorRecovery")
            val dbStateInfo = dbSyncService.loadStateFromDatabase() ?: return
            val pd = createPurchaseDetailFromSubscription(dbStateInfo.currentSubscription)
            stateMachine.updateData(SubscriptionStateMachineV2.SubscriptionData(dbStateInfo.currentSubscription, pd))
            Logger.i(LOG_IAB, "$tag: handleErrorRecovery: state restored from DB")
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$tag: handleErrorRecovery error: ${e.message}", e)
        }
    }

    internal fun handleBillingError(error: String, billingResultCode: Int) {
        // Billing errors are transient infrastructure failures (e.g. network, Play API).
        // We do NOT write a history entry here because:
        //  1. The SubscriptionStatus row is NOT updated when a billing error occurs.
        //  2. Writing toState=STATE_PURCHASE_FAILED without updating the row's `status`
        //     field creates a mismatch: history says "went to PURCHASE_FAILED" but the
        //     current DB row still shows the previous state (e.g. ACTIVE).
        //  3. Billing errors are recoverable; the machine goes to Error state and returns
        //     to Initial on ErrorRecovered, no lasting subscription change occurred.
        //
        // Real purchase failures (user attempted payment and it was declined) are recorded
        // separately in handlePurchaseFailed → savePurchaseFailureHistory, which *does*
        // have a matching SubscriptionStatus update.
        Logger.e(LOG_IAB, "$tag: handleBillingError: $error (code=$billingResultCode)")
    }

    internal fun handleDatabaseError(error: String) {
        Logger.e(LOG_IAB, "$tag: handleDatabaseError: $error")
    }
}
