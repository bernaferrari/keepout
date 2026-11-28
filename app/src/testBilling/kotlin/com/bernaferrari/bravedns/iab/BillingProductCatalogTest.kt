package com.bernaferrari.bravedns.iab

import androidx.lifecycle.MutableLiveData
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.ProductDetails
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BillingProductCatalogTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun queryProductDetailsCompletesWhenClientThrowsIllegalStateException() = runTest {
        val client = mockk<BillingClient>()
        every { client.queryProductDetailsAsync(any(), any()) } throws IllegalStateException("disconnected")
        val catalog = catalog(client)

        val result = withTimeoutOrNull(1_000) {
            catalog.queryProductDetails()
        }

        assertNotNull(result)
    }

    @Test
    fun processProductListKeepsDifferentProductsWithSamePlanAndPostsSnapshot() {
        val productDetails = CopyOnWriteArrayList<ProductDetail>()
        val liveData = MutableLiveData<List<ProductDetail>>()
        val catalog = catalog(mockk(), productDetails = productDetails, productDetailsLiveData = liveData)

        catalog.processProductList(
            listOf(
                subscriptionProduct("product-one", "shared-plan"),
                subscriptionProduct("product-two", "shared-plan")
            )
        )
        ShadowLooper.idleMainLooper()

        assertEquals(setOf("product-one", "product-two"), productDetails.map { it.productId }.toSet())
        val posted = liveData.value
        assertNotNull(posted)
        assertEquals(2, posted?.size)
        assertFalse(posted is CopyOnWriteArrayList<*>)

        productDetails.clear()
        assertEquals(2, posted?.size)
    }

    private fun catalog(
        client: BillingClient,
        productDetails: CopyOnWriteArrayList<ProductDetail> = CopyOnWriteArrayList(),
        productDetailsLiveData: MutableLiveData<List<ProductDetail>> = MutableLiveData()
    ): BillingProductCatalog = BillingProductCatalog(
        productDetails = productDetails,
        storeProductDetails = CopyOnWriteArrayList(),
        productDetailsLiveData = productDetailsLiveData,
        billingListener = { null },
        billingClient = { client },
        queryUtils = { mockk() },
        getOneTimeBillingPeriod = { "P1M" }
    )

    private fun subscriptionProduct(productId: String, planId: String): ProductDetails {
        val phase = mockk<ProductDetails.PricingPhase>()
        every { phase.formattedPrice } returns "$5.00"
        every { phase.recurrenceMode } returns 1
        every { phase.billingCycleCount } returns 0
        every { phase.billingPeriod } returns "P1M"
        every { phase.priceCurrencyCode } returns "USD"
        every { phase.priceAmountMicros } returns 5_000_000L

        val phases = mockk<ProductDetails.PricingPhases>()
        every { phases.pricingPhaseList } returns listOf(phase)
        every { phases.toString() } returns "pricing-phases"

        val offer = mockk<ProductDetails.SubscriptionOfferDetails>()
        every { offer.basePlanId } returns planId
        every { offer.offerId } returns "offer-id"
        every { offer.pricingPhases } returns phases

        val product = mockk<ProductDetails>()
        every { product.productType } returns BillingClient.ProductType.SUBS
        every { product.productId } returns productId
        every { product.title } returns "Title $productId"
        every { product.subscriptionOfferDetails } returns listOf(offer)
        every { product.toString() } returns "product-$productId"
        return product
    }
}
