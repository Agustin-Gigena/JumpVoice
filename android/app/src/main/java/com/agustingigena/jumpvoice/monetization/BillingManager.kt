package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface PremiumMessage {
    data object PurchaseSucceeded : PremiumMessage
    data object Restored : PremiumMessage
    data object NothingToRestore : PremiumMessage
    data object Cancelled : PremiumMessage
    data object PurchasePending : PremiumMessage
    data class Error(val responseCode: Int) : PremiumMessage
}

class BillingManager(context: Context) : PurchasesUpdatedListener {
    private val client = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build(),
        )
        .build()

    private val purchasesParams = QueryPurchasesParams.newBuilder()
        .setProductType(BillingClient.ProductType.INAPP)
        .build()

    private val _premium = MutableStateFlow<Boolean?>(null)
    val premium: StateFlow<Boolean?> = _premium.asStateFlow()
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()
    private val _priceLabel = MutableStateFlow<String?>(null)
    val priceLabel: StateFlow<String?> = _priceLabel.asStateFlow()
    private val _message = MutableStateFlow<PremiumMessage?>(null)
    val message: StateFlow<PremiumMessage?> = _message.asStateFlow()

    private var productDetails: ProductDetails? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _available.value = true
                    queryProduct()
                    queryEntitlement(announce = false, restored = false)
                } else {
                    _available.value = false
                }
            }

            override fun onBillingServiceDisconnected() {
                _available.value = false
                started = false
            }
        })
    }

    fun refreshEntitlement() {
        if (!client.isReady) {
            start()
            return
        }
        queryEntitlement(announce = false, restored = false)
    }

    fun restore() {
        if (!client.isReady) {
            start()
            return
        }
        queryEntitlement(announce = true, restored = true)
    }

    fun buy(activity: Activity) {
        val details = productDetails
        if (!client.isReady || details == null) {
            _message.value = PremiumMessage.Error(BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE)
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build(),
                ),
            )
            .build()
        val result = client.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _message.value = PremiumMessage.Error(result.responseCode)
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun close() {
        client.endConnection()
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when {
            result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null -> {
                purchases.forEach { handlePurchase(it, announce = true, restored = false) }
            }
            result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED -> {
                _message.value = PremiumMessage.Cancelled
            }
            else -> _message.value = PremiumMessage.Error(result.responseCode)
        }
    }

    private fun queryProduct() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PREMIUM_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { result, queryResult ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                productDetails = queryResult.productDetailsList.firstOrNull { it.productId == PREMIUM_PRODUCT_ID }
                _priceLabel.value = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
            }
        }
    }

    private fun queryEntitlement(announce: Boolean, restored: Boolean) {
        if (!client.isReady) {
            start()
            return
        }
        client.queryPurchasesAsync(purchasesParams) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (announce) {
                    _message.value = PremiumMessage.Error(result.responseCode)
                }
                return@queryPurchasesAsync
            }
            val purchase = purchases.firstOrNull { candidate ->
                candidate.products.contains(PREMIUM_PRODUCT_ID) &&
                    candidate.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (purchase == null) {
                _premium.value = false
                if (announce) {
                    _message.value = PremiumMessage.NothingToRestore
                }
            } else {
                handlePurchase(purchase, announce = announce, restored = restored)
            }
        }
    }

    private fun handlePurchase(purchase: Purchase, announce: Boolean, restored: Boolean) {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = purchase.products,
            isPurchased = purchase.purchaseState == Purchase.PurchaseState.PURCHASED,
            isAcknowledged = purchase.isAcknowledged,
        )
        when (decidePremiumPurchase(snapshot)) {
            PremiumPurchaseAction.IGNORE -> {
                if (announce && purchase.purchaseState == Purchase.PurchaseState.PENDING) {
                    _message.value = PremiumMessage.PurchasePending
                }
            }
            PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT -> {
                val params = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()
                client.acknowledgePurchase(params) { acknowledgement ->
                    if (acknowledgement.responseCode == BillingClient.BillingResponseCode.OK) {
                        grant(announce = announce, restored = restored)
                    } else {
                        _message.value = PremiumMessage.Error(acknowledgement.responseCode)
                    }
                }
            }
            PremiumPurchaseAction.GRANT -> grant(announce = announce, restored = restored)
        }
    }

    private fun grant(announce: Boolean, restored: Boolean) {
        _premium.value = true
        if (announce) {
            _message.value = if (restored) {
                PremiumMessage.Restored
            } else {
                PremiumMessage.PurchaseSucceeded
            }
        }
    }
}
