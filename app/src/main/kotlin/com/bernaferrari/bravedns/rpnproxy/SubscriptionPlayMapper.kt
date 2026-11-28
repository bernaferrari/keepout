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

import com.bernaferrari.bravedns.database.SubscriptionStatus
import com.bernaferrari.bravedns.iab.BillingProductType
import com.bernaferrari.bravedns.iab.BillingPurchaseRecord
import com.bernaferrari.bravedns.iab.BillingPurchaseState
import com.bernaferrari.bravedns.iab.InAppBillingHandler
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_2YRS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_5YRS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_PRODUCT_ID
import com.bernaferrari.bravedns.iab.InAppBillingHandler.ONE_TIME_TEST_PRODUCT_ID
import com.bernaferrari.bravedns.iab.InAppBillingHandler.REVOKE_WINDOW_ONE_TIME_2YRS_DAYS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.REVOKE_WINDOW_ONE_TIME_5YRS_DAYS
import com.bernaferrari.bravedns.iab.InAppBillingHandler.REVOKE_WINDOW_SUBS_MONTHLY_DAYS
import com.bernaferrari.bravedns.iab.PurchaseDetail
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Utilities

internal fun resolveRevokeWindowDays(productId: String, enrichedPlanId: String): Int = when {
    productId == ONE_TIME_PRODUCT_2YRS -> REVOKE_WINDOW_ONE_TIME_2YRS_DAYS
    productId == ONE_TIME_PRODUCT_5YRS -> REVOKE_WINDOW_ONE_TIME_5YRS_DAYS
    productId == ONE_TIME_PRODUCT_ID -> REVOKE_WINDOW_ONE_TIME_2YRS_DAYS
    productId == ONE_TIME_TEST_PRODUCT_ID -> REVOKE_WINDOW_SUBS_MONTHLY_DAYS
    enrichedPlanId.contains("yearly", ignoreCase = true) -> InAppBillingHandler.REVOKE_WINDOW_SUBS_YEARLY_DAYS
    enrichedPlanId.contains("annual", ignoreCase = true) -> InAppBillingHandler.REVOKE_WINDOW_SUBS_YEARLY_DAYS
    enrichedPlanId == InAppBillingHandler.SUBS_PRODUCT_YEARLY -> InAppBillingHandler.REVOKE_WINDOW_SUBS_YEARLY_DAYS
    else -> REVOKE_WINDOW_SUBS_MONTHLY_DAYS
}

/**
 * Derive the target [SubscriptionStateMachineV2.SubscriptionState] purely from Play data.
 *
 * ### Subscription vs one-time (INAPP) expiry semantics
 *
 * **SUBS**: Google Play is the *only* authority. If Play returns a purchase with
 * `purchaseState == PURCHASED` the user has an active subscription; we must
 * never mark it `Expired` based on our locally-computed billing-period estimate
 * because Play may have already silently renewed the subscription without us
 * receiving the callback yet.  Expiry is stored for *display* only.
 *
 * **INAPP**: The access window is fixed at purchase time (e.g. 2 years for
 * `proxy-yearly-2`).  Play does not track per-entitlement expiry for one-time
 * purchases, so our local `expiryTime` IS the authoritative access gate.
 *
 * ### No Unknown state
 * [BillingPurchaseState.UNSPECIFIED_STATE] maps to [PurchasePending] so the
 * machine always has a valid next state.  The `else` branch is also [PurchasePending]
 * as a safe default.
 */
internal fun deriveStateFromPlay(detail: PurchaseDetail, purchase: BillingPurchaseRecord): SubscriptionStateMachineV2.SubscriptionState {
    // PENDING: Google Play is still processing the payment.
    if (purchase.purchaseState == BillingPurchaseState.PENDING) {
        return SubscriptionStateMachineV2.SubscriptionState.PurchasePending
    }

    // PURCHASED: payment confirmed by Google Play.
    if (purchase.purchaseState == BillingPurchaseState.PURCHASED) {
        if (!purchase.isAcknowledged) {
            return SubscriptionStateMachineV2.SubscriptionState.PurchasePending
        }

        val isInApp = detail.productType == BillingProductType.INAPP ||
            SubscriptionStateMachineV2.isInAppProduct(detail.productId)
        if (isInApp) {
            val now = System.currentTimeMillis()
            val hasRealExpiry = detail.expiryTime > 0L && detail.expiryTime != Long.MAX_VALUE
            val isExpired = hasRealExpiry && detail.expiryTime < now
            if (isExpired) return SubscriptionStateMachineV2.SubscriptionState.Expired
            // One-time purchases do not auto-renew - Canceled would be misleading.
            return SubscriptionStateMachineV2.SubscriptionState.Active
        }

        // autoRenewing=false means the user canceled but is still in the paid period.
        return if (!purchase.isAutoRenewing) SubscriptionStateMachineV2.SubscriptionState.Cancelled
               else SubscriptionStateMachineV2.SubscriptionState.Active
    }

    // UNSPECIFIED_STATE or any future Play state: treat as Pending so the machine
    // always has a valid next state (never reaches Unknown).
    return SubscriptionStateMachineV2.SubscriptionState.PurchasePending
}

/**
 * Convert a raw Play [BillingPurchaseRecord] to a [PurchaseDetail].
 * [playExpiry] is the sole source of expiry from [InAppBillingHandler.calculateExpiryTime].
 */
internal fun BillingPurchaseRecord.toPurchaseDetail(
    enrichedProductTitle: String = "",
    enrichedPlanId: String = "",
    playExpiry: Long = Long.MAX_VALUE,
    existingDeviceId: String = ""
): PurchaseDetail? {
    val productId = products.firstOrNull() ?: return null
    val payloadStr = developerPayload.ifBlank { originalJson }

    val productType = if (SubscriptionStateMachineV2.isInAppProduct(productId))
        BillingProductType.INAPP else BillingProductType.SUBS

    val status = if (isAcknowledged)
        SubscriptionStatus.SubscriptionState.STATE_PURCHASED.id
    else
        SubscriptionStatus.SubscriptionState.STATE_ACK_PENDING.id

    val windowDays = resolveRevokeWindowDays(productId, enrichedPlanId)

    return PurchaseDetail(
        productId = productId,
        planId = enrichedPlanId.ifBlank { productId },
        productTitle = enrichedProductTitle.ifBlank { productId },
        state = purchaseState,
        planTitle = enrichedProductTitle.ifBlank { productId },
        purchaseToken = purchaseToken,
        productType = productType,
        purchaseTime = Utilities.convertLongToTime(purchaseTime, Constants.TIME_FORMAT_4),
        purchaseTimeMillis = purchaseTime,
        isAutoRenewing = isAutoRenewing,
        accountId = obfuscatedAccountId,
        deviceId = existingDeviceId,
        payload = payloadStr,
        expiryTime = playExpiry,
        status = status,
        windowDays = windowDays,
        orderId = orderId.orEmpty()
    )
}
