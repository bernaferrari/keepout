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
import com.bernaferrari.bravedns.iab.BillingProductType
import com.bernaferrari.bravedns.iab.BillingPurchaseRecord
import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.database.SubscriptionStatusRepository
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_2YRS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_5YRS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_ID
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_TEST_PRODUCT_ID
import com.bernaferrari.bravedns.iab.PurchaseDetail
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Utilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Subscription State Machine V2.
 *
 * 1. **Google Play is the single source of truth.** Every field in [SubscriptionStatus]
 *    must reflect what Play returned. The local DB is only used to restore the in-memory
 *    state between app launches; it is always reconciled against Play on connect.
 * 2. **Expiry comes exclusively from Play** via [InAppBillingHandler.calculateExpiryTime].
 */
class SubscriptionStateMachineV2(
    private val subscriptionDb: SubscriptionStatusRepository,
    private val dbSyncService: StateMachineDatabaseSyncService,
    // Test seam: an UnconfinedTestDispatcher scope makes init coroutines complete in-constructor.
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    // Lock ordering (must always be acquired in this order to prevent deadlocks)
    // 1. InAppBillingHandler.connectionMutex(outermost protects billing API calls)
    // 2. stateLock(protects state machine transitions)
    // 3. SubscriptionStatusRepository.mutex(innermost protects DB writes)
    // Never acquire a higher-numbered lock while holding a lower-numbered one.
    // fixme: see if these locks can be removed/made into single transaction
    private val stateLock = Mutex()
    var stateMachine: StateMachine<SubscriptionState, SubscriptionEvent, SubscriptionData> =
        createStateMachine(
            initialState = SubscriptionState.Uninitialized,
            tag = TAG
        ) { }

    companion object {
        private const val TAG = "SubscriptionStateMachineV2"
        private const val EMPTY_QUERY_THRESHOLD = 3

        fun isInAppProduct(productId: String): Boolean =
            productId == ONE_TIME_PRODUCT_ID ||
            productId == ONE_TIME_PRODUCT_2YRS ||
            productId == ONE_TIME_PRODUCT_5YRS ||
            productId == ONE_TIME_TEST_PRODUCT_ID ||
            productId.contains("onetime", ignoreCase = true) ||
            productId.contains("inapp",   ignoreCase = true)

        /**
         * Guard window after a local server-driven cancel/revoke during which a Play
         * reconcile will NOT overwrite the locally-set CANCELLED/REVOKED status.
         *
         * When the user cancels or revokes via our server, we immediately update the
         * state machine and DB. A concurrent or shortly-following Play reconcile may
         * still return the purchase with `purchaseState=PURCHASED` / `isAutoRenewing=true`
         * because Google Play hasn't yet propagated the server-side change.
         *
         * Without this guard `handlePaymentSuccessful` would overwrite CANCELLED/REVOKED
         * back to ACTIVE. After this window, Play is expected to have caught up and
         * reconcile is allowed to take over.
         *
         * 5 minutes is enough to cover normal Play propagation delays while still
         * converging on the correct state in any edge case.
         */
        private const val LOCAL_CANCEL_REVOKE_GUARD_MS = 5 * 60 * 1000L // 5 minutes

        /**
         * Returns `true` when the state machine's [SubscriptionData] indicates the
         * subscription was recently cancelled or revoked locally (within
         * [LOCAL_CANCEL_REVOKE_GUARD_MS]) and the Play-propagated [PaymentSuccessful]
         * event carries the same purchase token.
         *
         * Used by transition guards to prevent a stale Play reconcile from overwriting
         * a locally-set CANCELLED / REVOKED status back to ACTIVE. A genuine
         * resubscription always has a different token and is never blocked.
         */
        fun isWithinLocalCancelRevokeGuard(
            data: SubscriptionData?,
            event: SubscriptionEvent
        ): Boolean {
            if (data == null) return false
            val sub = data.subscriptionStatus
            if (sub.status != SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id &&
                sub.status != SubscriptionStatus.SubscriptionState.STATE_REVOKED.id) {
                return false
            }
            if (event is SubscriptionEvent.PaymentSuccessful) {
                if (event.purchaseDetail.purchaseToken != sub.purchaseToken) {
                    return false
                }
            }
            return (System.currentTimeMillis() - sub.lastUpdatedTs) < LOCAL_CANCEL_REVOKE_GUARD_MS
        }
    }

    /**
     * Entitlement model.
     *
     * ```
     * Uninitialized
     *      │ initialize
     *      ▼
     * NotEntitled ──purchase──► Pending ──payment──► Entitled
     *      ▲                       │                    │
     *      └──── expire/revoke ────┴────────────────────┘
     * ```
     *
     * Leaf names ([Active], [Cancelled], [Expired], …) stay so
     * [com.bernaferrari.bravedns.iab.InAppBillingHandler] `is` checks compile.
     */
    sealed class SubscriptionState : State {
        abstract val isActive: Boolean
        abstract val canMakePurchase: Boolean
        abstract val hasValidSubscription: Boolean

        sealed class Entitled : SubscriptionState() {
            override val hasValidSubscription get() = true
            override val canMakePurchase get() = false
            override val isActive get() = this is Active
        }

        sealed class NotEntitled : SubscriptionState() {
            override val hasValidSubscription get() = false
            override val canMakePurchase get() = true
            override val isActive get() = false
        }

        sealed class Pending : SubscriptionState() {
            override val hasValidSubscription get() = false
            override val canMakePurchase get() = true
            override val isActive get() = false
        }

        object Uninitialized : SubscriptionState() {
            override val hasValidSubscription get() = false
            override val canMakePurchase get() = false
            override val isActive get() = false
        }

        object Active : Entitled()
        object Cancelled : Entitled()

        object Initial : NotEntitled()
        object Expired : NotEntitled()
        object Revoked : NotEntitled()
        object Error : NotEntitled()

        object PurchaseInitiated : Pending()
        object PurchasePending : Pending()

        val isCancelled: Boolean get() = this is Cancelled
        val isExpired: Boolean   get() = this is Expired
        val isRevoked: Boolean   get() = this is Revoked

        fun state(): SubscriptionState = when (this) {
            is Uninitialized -> Initial
            else             -> this
        }
    }

    sealed class SubscriptionEvent : Event {
        object Initialize : SubscriptionEvent()
        object PurchaseInitiated : SubscriptionEvent()
        data class PurchaseCompleted(val purchaseDetail: PurchaseDetail) : SubscriptionEvent()
        data class PurchaseFailed(val error: String, val billingResultCode: Int? = null) : SubscriptionEvent()
        data class PaymentSuccessful(val purchaseDetail: PurchaseDetail) : SubscriptionEvent()
        object UserCancelled : SubscriptionEvent()
        object SubscriptionExpired : SubscriptionEvent()
        object SubscriptionRevoked : SubscriptionEvent()
        data class SubscriptionRestored(val purchaseDetail: PurchaseDetail) : SubscriptionEvent()
        object SystemCheck : SubscriptionEvent()
        data class BillingError(val error: String, val billingResultCode: Int = -1) : SubscriptionEvent()
        data class DatabaseError(val error: String) : SubscriptionEvent()
        object ErrorRecovered : SubscriptionEvent()
    }

    data class SubscriptionData(
        val subscriptionStatus: SubscriptionStatus,
        val purchaseDetail: PurchaseDetail? = null,
        val lastUpdated: Long = System.currentTimeMillis()
    ) {
        val expiryTime: Long get() = subscriptionStatus.billingExpiry
        val productId: String get() = subscriptionStatus.productId
        val purchaseToken: String get() = subscriptionStatus.purchaseToken
        val cancellationPending: Boolean
            get() = subscriptionStatus.status == SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
        val autoRenewing: Boolean
            get() = if (cancellationPending) false
                else purchaseDetail?.isAutoRenewing
                    ?: !isInAppProduct(subscriptionStatus.productId)
    }

    val currentState: StateFlow<SubscriptionState> = stateMachine.currentState

    private var consecutiveEmptySubsQueries = 0

    private val dbExpirationCoordinator by lazy {
        SubscriptionDbExpirationCoordinator(
            subscriptionDb = subscriptionDb,
            dbSyncService = dbSyncService,
            stateMachine = stateMachine,
            stateLock = stateLock,
            scope = scope,
            tag = TAG,
            processEventSafely = ::processEventSafely,
            subscriptionExpired = { token -> subscriptionExpired(token) },
            createPurchaseDetailFromSubscription = ::createPurchaseDetailFromSubscription
        )
    }

    private val transitionHandlers by lazy {
        SubscriptionTransitionHandlers(
            subscriptionDb = subscriptionDb,
            dbSyncService = dbSyncService,
            stateMachine = stateMachine,
            stateLock = stateLock,
            scope = scope,
            applyEvent = ::applyEvent,
            createPurchaseDetailFromSubscription = ::createPurchaseDetailFromSubscription,
            localCancelRevokeGuardMs = LOCAL_CANCEL_REVOKE_GUARD_MS,
            tag = TAG
        )
    }

    init {
        Logger.i(LOG_IAB, "$TAG: Initializing SubscriptionStateMachineV2")
        initializeStateMachine()
        Logger.i(LOG_IAB, "$TAG: SubscriptionStateMachineV2 initialized")
    }

    private suspend fun processEventSafely(event: SubscriptionEvent) {
        stateLock.withLock { applyEvent(event) }
    }

    private fun reduce(
        state: SubscriptionState,
        event: SubscriptionEvent,
        data: SubscriptionData?
    ): SubscriptionState? {
        return when (event) {
            SubscriptionEvent.Initialize -> when (state) {
                SubscriptionState.Uninitialized, SubscriptionState.Initial -> SubscriptionState.Initial
                else -> state
            }
            SubscriptionEvent.PurchaseInitiated -> when (state) {
                is SubscriptionState.NotEntitled -> SubscriptionState.PurchaseInitiated
                is SubscriptionState.Cancelled -> SubscriptionState.PurchaseInitiated
                else -> null
            }
            is SubscriptionEvent.PurchaseCompleted -> when (state) {
                SubscriptionState.Initial,
                is SubscriptionState.Pending,
                SubscriptionState.Error -> SubscriptionState.PurchasePending
                else -> null
            }
            is SubscriptionEvent.PurchaseFailed -> when (state) {
                is SubscriptionState.Pending -> SubscriptionState.Error
                else -> null
            }
            is SubscriptionEvent.PaymentSuccessful -> {
                val blocked = isWithinLocalCancelRevokeGuard(data, event) &&
                    (state is SubscriptionState.Cancelled || state is SubscriptionState.Revoked)
                when {
                    blocked -> null
                    state is SubscriptionState.Uninitialized -> null
                    else -> SubscriptionState.Active
                }
            }
            SubscriptionEvent.UserCancelled -> when (state) {
                is SubscriptionState.Pending -> SubscriptionState.Initial
                SubscriptionState.Initial,
                is SubscriptionState.Entitled -> SubscriptionState.Cancelled
                else -> null
            }
            SubscriptionEvent.SubscriptionExpired -> when (state) {
                SubscriptionState.Uninitialized,
                is SubscriptionState.Pending,
                SubscriptionState.Error,
                SubscriptionState.Revoked -> null
                else -> SubscriptionState.Expired
            }
            SubscriptionEvent.SubscriptionRevoked -> when (state) {
                SubscriptionState.Uninitialized,
                is SubscriptionState.Pending,
                SubscriptionState.Error,
                SubscriptionState.Expired -> null
                else -> SubscriptionState.Revoked
            }
            is SubscriptionEvent.SubscriptionRestored -> when (state) {
                SubscriptionState.Uninitialized,
                is SubscriptionState.Pending,
                SubscriptionState.Error -> null
                else -> SubscriptionState.Active
            }
            SubscriptionEvent.SystemCheck -> when (state) {
                SubscriptionState.Uninitialized -> SubscriptionState.Initial
                is SubscriptionState.Entitled -> state
                else -> state
            }
            is SubscriptionEvent.BillingError -> when (state) {
                SubscriptionState.Initial, is SubscriptionState.Pending -> SubscriptionState.Error
                else -> null
            }
            is SubscriptionEvent.DatabaseError ->
                if (state is SubscriptionState.Entitled) SubscriptionState.Error else null
            SubscriptionEvent.ErrorRecovered ->
                if (state is SubscriptionState.Error) SubscriptionState.Initial else null
        }
    }

    private suspend fun applyEvent(event: SubscriptionEvent) {
        val from = stateMachine.getCurrentState()
        val data = stateMachine.getCurrentData()
        val to = reduce(from, event, data)
        if (to == null) {
            Logger.w(LOG_IAB, "$TAG: Invalid transition from ${from.name} on ${event.name}")
            return
        }
        try {
            runAction(from, event, data)
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$TAG: Transition failed from ${from.name} on ${event.name}: ${e.message}", e)
            return
        }
        if (from != to) {
            stateMachine.directTransitionTo(to)
        }
        Logger.i(LOG_IAB, "$TAG: ${from.name} → ${to.name} on ${event.name}")
    }

    private suspend fun runAction(
        from: SubscriptionState,
        event: SubscriptionEvent,
        data: SubscriptionData?
    ) {
        when (event) {
            SubscriptionEvent.Initialize -> transitionHandlers.handleInitialize()
            is SubscriptionEvent.PurchaseCompleted -> transitionHandlers.handlePurchaseCompleted(event.purchaseDetail)
            is SubscriptionEvent.PurchaseFailed -> transitionHandlers.handlePurchaseFailed(event.error, event.billingResultCode)
            is SubscriptionEvent.PaymentSuccessful -> transitionHandlers.handlePaymentSuccessful(event.purchaseDetail)
            SubscriptionEvent.UserCancelled -> when (from) {
                is SubscriptionState.Pending -> transitionHandlers.handleUserCancelledFromPurchase(data)
                else -> transitionHandlers.handleUserCancelled(data)
            }
            SubscriptionEvent.SubscriptionExpired -> transitionHandlers.handleSubscriptionExpiredWithData(data)
            SubscriptionEvent.SubscriptionRevoked -> transitionHandlers.handleSubscriptionRevoked(data)
            is SubscriptionEvent.SubscriptionRestored -> transitionHandlers.handleSubscriptionRestored(event.purchaseDetail)
            SubscriptionEvent.SystemCheck -> transitionHandlers.handleSystemCheck()
            is SubscriptionEvent.BillingError -> transitionHandlers.handleBillingError(event.error, event.billingResultCode)
            is SubscriptionEvent.DatabaseError -> transitionHandlers.handleDatabaseError(event.error)
            SubscriptionEvent.ErrorRecovered -> transitionHandlers.handleErrorRecovery()
            SubscriptionEvent.PurchaseInitiated -> Unit
        }
    }

    private fun initializeStateMachine() {
        scope.launch {
            initialize()
            transitionHandlers.handleSystemCheckAndDatabaseRestoration()
        }
    }

    suspend fun initialize() {
        Logger.i(LOG_IAB, "$TAG: initialize()")
        processEventSafely(SubscriptionEvent.Initialize)
    }

    suspend fun startPurchase() {
        processEventSafely(SubscriptionEvent.PurchaseInitiated)
    }

    suspend fun completePurchase(purchaseDetail: PurchaseDetail) {
        processEventSafely(SubscriptionEvent.PurchaseCompleted(purchaseDetail))
    }

    suspend fun paymentSuccessful(purchaseDetail: PurchaseDetail) {
        processEventSafely(SubscriptionEvent.PaymentSuccessful(purchaseDetail))
    }

    suspend fun purchaseFailed(error: String, billingResultCode: Int? = null) {
        processEventSafely(SubscriptionEvent.PurchaseFailed(error, billingResultCode))
    }

    suspend fun userCancelled(purchaseToken: String? = null) {
        processForToken(purchaseToken, SubscriptionEvent.UserCancelled)
    }

    suspend fun subscriptionExpired(purchaseToken: String? = null) {
        processForToken(purchaseToken, SubscriptionEvent.SubscriptionExpired)
    }

    suspend fun subscriptionRevoked(purchaseToken: String? = null) {
        processForToken(purchaseToken, SubscriptionEvent.SubscriptionRevoked)
    }

    private suspend fun processForToken(token: String?, event: SubscriptionEvent) {
        stateLock.withLock {
            if (token != null && token.isBlank()) return@withLock
            if (token != null && stateMachine.getCurrentData() == null) {
                subscriptionDb.getCurrentSubscription()?.let { stateMachine.updateData(SubscriptionData(it)) }
            }
            if (token != null && stateMachine.getCurrentData()?.purchaseToken != token) {
                updateInactivePurchase(token, event)
                return@withLock
            }
            applyEvent(event)
        }
    }

    private suspend fun updateInactivePurchase(token: String, event: SubscriptionEvent) {
        val target = when (event) {
            SubscriptionEvent.UserCancelled -> SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
            SubscriptionEvent.SubscriptionExpired -> SubscriptionStatus.SubscriptionState.STATE_EXPIRED.id
            SubscriptionEvent.SubscriptionRevoked -> SubscriptionStatus.SubscriptionState.STATE_REVOKED.id
            else -> return
        }
        subscriptionDb.transitionTerminalPurchase(token, target, System.currentTimeMillis())
    }

    suspend fun restoreSubscription(purchaseDetail: PurchaseDetail) {
        processEventSafely(SubscriptionEvent.SubscriptionRestored(purchaseDetail))
    }

    suspend fun systemCheck() {
        processEventSafely(SubscriptionEvent.SystemCheck)
    }

    /**
     * Reconcile local state against the authoritative Google Play snapshot.
     *
     * - Google Play is the master: derive state purely from [BillingPurchaseRecord] fields.
     * - [BillingPurchaseState.UNSPECIFIED_STATE] → [PurchasePending] (never Unknown).
     * - [SubscriptionState.Cancelled] (autoRenewing=false, not yet expired) fires
     *   [PaymentSuccessful] so the user retains access, then [updateCancelledStatusInDb]
     *   writes CANCELLED status without changing the in-memory state.
     * - **Empty SUBS snapshot**: if Play returns 0 subscriptions and [queriedProductType]
     *   is SUBS, any active/cancelled SUBS rows in the DB are no longer known to Play
     *   (revoked, refunded, fully expired). They are marked [SubscriptionState.Expired]
     *   and the DB rows are updated accordingly.  INAPP rows are never touched here.
     *
     * @param purchases           Raw Play [BillingPurchaseRecord] objects.
     * @param productMeta         productId → Pair(planId, productTitle).
     * @param purchaseExpiryMap   purchaseToken → Play-computed expiry epoch-millis.
     * @param queriedProductType  The [BillingProductType] that was queried.
     *                            Defaults to SUBS so legacy callers are unaffected.
     */
    suspend fun reconcileWithPlayBilling(
        purchases: List<BillingPurchaseRecord>,
        productMeta: Map<String, Pair<String, String>> = emptyMap(),
        purchaseExpiryMap: Map<String, Long> = emptyMap(),
        queriedProductType: String = BillingProductType.SUBS
    ) {
        if (purchases.isEmpty()) {
            if (queriedProductType == BillingProductType.SUBS) {
                val emptyQueryCount = stateLock.withLock {
                    consecutiveEmptySubsQueries++
                    val count = consecutiveEmptySubsQueries
                    if (count >= EMPTY_QUERY_THRESHOLD) {
                        consecutiveEmptySubsQueries = 0
                    }
                    count
                }
                if (emptyQueryCount < EMPTY_QUERY_THRESHOLD) {
                    Logger.i(
                        LOG_IAB,
                        "$TAG: reconcile: empty SUBS snapshot ignored " +
                            "($emptyQueryCount/$EMPTY_QUERY_THRESHOLD)"
                    )
                    return
                }
                Logger.w(
                    LOG_IAB,
                    "$TAG: reconcile: empty SUBS threshold reached " +
                        "($emptyQueryCount/$EMPTY_QUERY_THRESHOLD), expiring local SUBS rows"
                )
                // expire outside stateLock to preserve connectionMutex -> stateLock -> repository mutex ordering
                dbExpirationCoordinator.expireStaleSubsFromDb()
            } else {
                Logger.i(LOG_IAB, "$TAG: reconcile: Play returned empty INAPP snapshot, no action (INAPP expiry is clock-based)")
            }
            return
        }

        if (queriedProductType == BillingProductType.SUBS) {
            stateLock.withLock { consecutiveEmptySubsQueries = 0 }
        }

        data class ReconcileAction(
            val detail: PurchaseDetail,
            val event: SubscriptionEvent,
            val isPlayCancelled: Boolean = false
        )

        // Phase 1 – build actions while holding the lock (read-only, no DB calls).
        val actions = stateLock.withLock {
            val currentMachineState = stateMachine.getCurrentState()
            val currentData = stateMachine.getCurrentData()
            purchases
                .distinctBy { it.purchaseToken }
                .mapNotNull { purchase ->
                    val pId = purchase.products.firstOrNull() ?: return@mapNotNull null

                    // Resolve planId + title: try productId key first (covers the productId-level
                    // fallback added by handlePurchase), then try planId keys in productMeta.
                    // This ensures planId/planTitle are always populated even when the purchase
                    // doesn't expose basePlanId directly.
                    val (enrichedPlanId, enrichedTitle) = productMeta[pId]
                        ?: productMeta.entries.firstOrNull { (_, v) -> v.first.isNotEmpty() && pId.contains(v.first, ignoreCase = true) }?.value
                        ?: Pair("", "")

                    val playExpiry = purchaseExpiryMap[purchase.purchaseToken] ?: Long.MAX_VALUE
                    // Device ID is stored only in SecureIdentityStore (never in the DB row).
                    // Pass empty here; callers that need the real device ID for API calls
                    // resolve it from BillingBackendClient.getDeviceId().
                    val detail = purchase.toPurchaseDetail(
                        enrichedProductTitle = enrichedTitle,
                        enrichedPlanId       = enrichedPlanId,
                        playExpiry           = playExpiry,
                        existingDeviceId     = ""
                    ) ?: return@mapNotNull null

                    val targetState = deriveStateFromPlay(detail, purchase)
                    Logger.d(LOG_IAB, "$TAG: reconcile tokenLen=${purchase.purchaseToken.length}, playExpiry=$playExpiry, targetState=${targetState.name}, currentState=${currentMachineState.name}")

                    val isInApp = detail.productType == BillingProductType.INAPP ||
                        isInAppProduct(detail.productId)

                    val dbStatusIsCancelled = currentData?.subscriptionStatus?.status ==
                            SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id

                    val isResubscription = !isInApp && dbStatusIsCancelled && detail.isAutoRenewing

                    val tokenUnchanged = currentData?.subscriptionStatus?.purchaseToken == detail.purchaseToken
                    val dbExpiry = currentData?.subscriptionStatus?.billingExpiry ?: 0L
                    val effectiveExpiry = when {
                        // if play says unknown, use DB
                        playExpiry == Long.MAX_VALUE -> dbExpiry
                        // if DB has a future expiry (likely from server), and play's local estimate is older, keep DB
                        dbExpiry > 0L && playExpiry <= dbExpiry -> dbExpiry
                        // otherwise use play's estimate (might be a renewal)
                        else -> playExpiry
                    }
                    val expiryUnchanged = currentData != null &&
                        currentData.subscriptionStatus.billingExpiry == effectiveExpiry

                    val currentPayloadHasWs = RpnProxyManager.extractWsObject(currentData?.subscriptionStatus?.developerPayload ?: "") != null
                    val newPayloadHasWs = RpnProxyManager.extractWsObject(detail.payload) != null
                    // If current has ws but new doesn't, we consider payload "unchanged" to avoid noisy updates
                    // that would downgrade the payload.
                    val payloadUnchanged = if (currentPayloadHasWs && !newPayloadHasWs) true
                                         else currentData?.subscriptionStatus?.developerPayload == detail.payload

                    // machine already Active, Play still says Active, token+expiry+payload unchanged.
                    val skipAlreadyActive = !isResubscription &&
                        currentMachineState == SubscriptionState.Active &&
                        targetState          == SubscriptionState.Active &&
                        tokenUnchanged && expiryUnchanged && payloadUnchanged

                    val skipAlreadyCancelledValid = !isInApp && !isResubscription &&
                        currentMachineState == SubscriptionState.Active &&
                        targetState          == SubscriptionState.Cancelled &&
                        dbStatusIsCancelled &&
                        tokenUnchanged && expiryUnchanged && payloadUnchanged

                    if (skipAlreadyActive || skipAlreadyCancelledValid) {
                        Logger.d(LOG_IAB, "$TAG: reconcile skip: machine=${currentMachineState.name}, " +
                            "target=${targetState.name}, token+expiry+payload unchanged" +
                            if (skipAlreadyCancelledValid) " (DB already CANCELLED, SUBS)" else "")
                        return@mapNotNull null
                    }

                    val reconciledDetail = detail.copy(expiryTime = effectiveExpiry)
                    if (isResubscription) {
                        Logger.i(LOG_IAB, "$TAG: reconcile: SUBS resubscription detected, DB is CANCELLED but Play isAutoRenewing=true for tokenLen=${detail.purchaseToken.length}, proceeding with PaymentSuccessful")
                    }

                    val isPlayCancelled = targetState == SubscriptionState.Cancelled

                    val event: SubscriptionEvent = when (targetState) {
                        SubscriptionState.PurchasePending,
                        SubscriptionState.PurchaseInitiated ->
                            SubscriptionEvent.PurchaseCompleted(reconciledDetail)

                        SubscriptionState.Active,
                        SubscriptionState.Cancelled ->
                            SubscriptionEvent.PaymentSuccessful(reconciledDetail)

                        SubscriptionState.Expired  -> SubscriptionEvent.SubscriptionExpired
                        SubscriptionState.Revoked  -> SubscriptionEvent.SubscriptionRevoked

                        else -> {
                            Logger.w(LOG_IAB, "$TAG: reconcile: unmapped state ${targetState.name} for tokenLen=${detail.purchaseToken.length}, skipping")
                            null
                        }
                    } ?: return@mapNotNull null

                    ReconcileAction(reconciledDetail, event, isPlayCancelled)
                }
        }

        if (actions.isEmpty()) return

        // Elect the "best" action to drive the state machine data.
        // Priority: 1. SUBS, 2. Latest Expiry.
        val bestAction = actions.sortedWith(compareByDescending<ReconcileAction> {
            it.detail.productType == BillingProductType.SUBS
        }.thenByDescending {
            it.detail.expiryTime
        }).first()

        Logger.i(LOG_IAB, "$TAG: reconcile: electing best action for state machine: " +
            "tokenLen=${bestAction.detail.purchaseToken.length}, prod=${bestAction.detail.productId}, " +
            "type=${bestAction.detail.productType}, expiry=${bestAction.detail.expiryTime}")

        actions.forEach { action ->
            try {
                // If this is the best action, it will drive handlePaymentSuccessful to update
                // the state machine data. If it's NOT the best action, we just want to ensure
                // it's synced to the DB, but NOT overwrite the machine's primary data.

                if (action == bestAction) {
                    processEventSafely(action.event)
                    // After activating, write CANCELLED status to DB if Play says so.
                    if (action.isPlayCancelled) {
                        stateLock.withLock {
                            dbExpirationCoordinator.updateCancelledStatusInDb(action.detail)
                        }
                    }
                } else {
                    // Just sync to DB if it's a PaymentSuccessful event.
                    if (action.event is SubscriptionEvent.PaymentSuccessful) {
                        transitionHandlers.handlePaymentSuccessful(action.detail, updateMachineData = false)
                    }
                }
            } catch (e: Exception) {
                Logger.e(LOG_IAB, "$TAG: reconcile: error processing action for tokenLen=${action.detail.purchaseToken.length}: ${e.message}", e)
            }
        }

        // Phase 3 – expire SUBS DB rows whose purchaseToken is absent from the Play snapshot.
        //
        // When Play returns a non-empty list it is the COMPLETE snapshot of all active
        // subscriptions for this account. Any SUBS row whose token does not appear in that
        // list is no longer known to Play - it was revoked, refunded, or superseded by a
        // new subscription token. We expire those orphaned rows here.
        if (queriedProductType == BillingProductType.SUBS) {
            val playTokens = purchases.map { it.purchaseToken }.toSet()
            dbExpirationCoordinator.expireOrphanedSubsFromDb(playTokens)
        }
    }

    suspend fun expireStaleInAppFromDb(playTokens: Set<String>) =
        dbExpirationCoordinator.expireStaleInAppFromDb(playTokens)

    suspend fun getActiveInAppPurchase(): List<SubscriptionStatus> =
        dbExpirationCoordinator.getActiveInAppPurchase()

    fun getCurrentState(): SubscriptionState = stateMachine.getCurrentState()
    fun getSubscriptionData(): SubscriptionData? = stateMachine.getCurrentData()
    fun canMakePurchase(): Boolean = stateMachine.getCurrentState().canMakePurchase
    fun hasValidSubscription(): Boolean = stateMachine.getCurrentState().hasValidSubscription
    fun isSubscriptionActive(): Boolean = stateMachine.getCurrentState().isActive
    fun getStatistics(): StateMachineStatistics = stateMachine.getStatistics()

    /**
     * Returns the effective billing expiry for the user's active INAPP (one-time) purchase(s).
     *
     * When two INAPP purchases are active simultaneously (e.g. a user extended access before
     * expiry), this returns the MAXIMUM billingExpiry across all active INAPP rows so the UI
     * always shows the latest "Expires" date and remaining-days calculation is correct.
     *
     * Returns null when no active INAPP rows exist.
     */
    suspend fun getEffectiveInAppExpiryMs(): Long? {
        return try {
            val activeStatuses = listOf(
                SubscriptionStatus.SubscriptionState.STATE_ACTIVE.id,
                SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id,
                SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id,
                SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id
            )
            val rows = subscriptionDb.getSubscriptionsByStates(activeStatuses)
            val inAppRows = rows.filter { sub -> isInAppProduct(sub.productId) }
            val maxExpiry = inAppRows
                .filter { it.billingExpiry > 0L && it.billingExpiry != Long.MAX_VALUE }
                .maxOfOrNull { it.billingExpiry }
            Logger.vv(LOG_IAB, "$TAG: getEffectiveInAppExpiryMs: maxExpiry=$maxExpiry from ${inAppRows.size} active INAPP row(s)")
            maxExpiry
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$TAG: getEffectiveInAppExpiryMs: ${e.message}", e)
            // Fall back to state machine data
            stateMachine.getCurrentData()?.subscriptionStatus?.billingExpiry
                ?.takeIf { it > 0L && it != Long.MAX_VALUE }
        }
    }

    /**
     * Returns true when [purchaseToken] is NOT yet present in the local database.
     *
     * Used by [InAppBillingHandler] to decide whether to call [registerDevice]:
     * - true  → brand-new purchase → call registerDevice once
     * - false → already persisted → skip (was registered in a prior session)
     *
     */
    suspend fun isNewPurchase(purchaseToken: String): Boolean {
        return try {
            subscriptionDb.getByPurchaseToken(purchaseToken) == null
        } catch (e: Exception) {
            Logger.e(LOG_IAB, "$TAG: isNewPurchase: DB read error: ${e.message}", e)
            false
        }
    }

    /**
     * Reconstruct a [PurchaseDetail] from a stored [SubscriptionStatus].
     *
     * Primary use: DB-restoration in [handleSystemCheckAndDatabaseRestoration].
     * Also exposed publicly so callers (e.g. [RpnProxyManager.handleStateChange]) can
     * recover a [PurchaseDetail] when [SubscriptionData.purchaseDetail] is null but
     * [SubscriptionData.subscriptionStatus] is populated (e.g. cold-start race window).
     */
    fun createPurchaseDetailFromSubscription(sub: SubscriptionStatus): PurchaseDetail {
        val productType = if (isInAppProduct(sub.productId))
            BillingProductType.INAPP else BillingProductType.SUBS

        val isAutoRenewing = productType != BillingProductType.INAPP &&
                sub.status != SubscriptionStatus.SubscriptionState.STATE_CANCELLED.id

        return PurchaseDetail(
            productId = sub.productId,
            planId = sub.planId,
            productTitle = sub.productTitle,
            state = sub.state,
            planTitle = sub.productTitle,
            purchaseToken = sub.purchaseToken,
            productType = productType,
            purchaseTime = Utilities.convertLongToTime(sub.purchaseTime, Constants.TIME_FORMAT_4),
            purchaseTimeMillis = sub.purchaseTime,
            isAutoRenewing = isAutoRenewing,
            accountId = sub.accountId,
            // sub.deviceId holds only a sentinel indicator, not the real value.
            // Callers that need the actual device ID must resolve it from
            // SecureIdentityStore / BillingBackendClient.getDeviceId().
            deviceId = "",
            payload = sub.developerPayload,
            expiryTime = sub.billingExpiry,
            status = sub.status,
            windowDays = sub.windowDays,
            orderId = sub.orderId
        )
    }


}
