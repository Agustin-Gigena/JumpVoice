package com.agustingigena.jumpvoice.monetization

import org.junit.Assert.assertEquals
import org.junit.Test

class PremiumPurchasePolicyTest {
    @Test
    fun ignoresMissingPurchase() {
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(null))
    }

    @Test
    fun ignoresOtherProducts() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf("other_product"),
            isPurchased = true,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(snapshot))
    }

    @Test
    fun ignoresPendingPurchase() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = false,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(snapshot))
    }

    @Test
    fun acknowledgesUnacknowledgedPremiumPurchaseAndGrantsIt() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = true,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT, decidePremiumPurchase(snapshot))
    }

    @Test
    fun grantsAlreadyAcknowledgedPremiumPurchase() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = true,
            isAcknowledged = true,
        )
        assertEquals(PremiumPurchaseAction.GRANT, decidePremiumPurchase(snapshot))
    }
}
