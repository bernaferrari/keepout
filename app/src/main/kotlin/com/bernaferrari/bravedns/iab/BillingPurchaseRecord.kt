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

object BillingProductType {
    const val SUBS = "subs"
    const val INAPP = "inapp"
}

object BillingPurchaseState {
    const val UNSPECIFIED_STATE = 0
    const val PURCHASED = 1
    const val PENDING = 2
}

data class BillingPurchaseRecord(
    val purchaseToken: String = "",
    val products: List<String> = emptyList(),
    val purchaseState: Int = BillingPurchaseState.UNSPECIFIED_STATE,
    val isAcknowledged: Boolean = false,
    val isAutoRenewing: Boolean = false,
    val obfuscatedAccountId: String = "",
    val obfuscatedProfileId: String = "",
    val developerPayload: String = "",
    val originalJson: String = "",
    val purchaseTime: Long = 0L,
    val orderId: String? = null,
    val quantity: Int = 1,
    val signature: String = "",
)
