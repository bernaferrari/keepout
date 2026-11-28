package com.bernaferrari.bravedns.iab

import android.app.Activity
import androidx.lifecycle.MutableLiveData
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.bernaferrari.bravedns.rpnproxy.SubscriptionStateMachineV2
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PurchaseFlowControllerTest {
    @Test
    fun launchFailureNotifiesStateMachineAndPostsBillingResult() = runTest {
        val productId = "subs-product"
        val planId = "monthly"
        val responseCode = BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE
        val productDetails = mockk<ProductDetails>(relaxed = true)
        every { productDetails.title } returns "Subscription"
        every { productDetails.productId } returns productId
        every { productDetails.productType } returns BillingClient.ProductType.SUBS
        every { productDetails.oneTimePurchaseOfferDetailsList } returns null

        val detail = ProductDetail(
            productId = productId,
            planId = planId,
            productTitle = "Subscription",
            productType = BillingClient.ProductType.SUBS,
            pricingDetails = emptyList()
        )
        val storeProductDetails = CopyOnWriteArrayList(
            listOf(QueryProductDetail(detail, productDetails, null, null))
        )
        val machine = mockk<SubscriptionStateMachineV2>()
        every { machine.canMakePurchase() } returns true
        coEvery { machine.startPurchase() } returns Unit
        coEvery { machine.purchaseFailed(any(), any()) } returns Unit

        val billingResult = BillingResult.newBuilder().setResponseCode(responseCode).build()
        val client = mockk<BillingClient>()
        every { client.isReady } returns true
        every { client.launchBillingFlow(any(), any()) } returns billingResult
        val transactionErrorLiveData = MutableLiveData<BillingResult?>()
        val controller = PurchaseFlowController(
            storeProductDetails = storeProductDetails,
            subscriptionStateMachine = machine,
            billingListener = { null },
            transactionErrorLiveData = transactionErrorLiveData,
            billingClient = { client },
            queryProductDetails = { error("product cache should already be populated") },
            fetchOrEnsureCustomerIds = { "account-id" to "device-id" }
        )

        controller.purchaseSubs(mockk<Activity>(), productId, planId)
        ShadowLooper.idleMainLooper()

        coVerify { machine.startPurchase() }
        coVerify {
            machine.purchaseFailed(
                "Billing flow failed: $responseCode",
                responseCode
            )
        }
        assertEquals(responseCode, transactionErrorLiveData.value?.responseCode)
    }
}
