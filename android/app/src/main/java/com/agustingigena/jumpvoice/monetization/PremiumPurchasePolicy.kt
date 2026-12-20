package com.agustingigena.jumpvoice.monetization

const val PREMIUM_PRODUCT_ID = "jumpvoice_premium"

data class PremiumPurchaseSnapshot(
    val productIds: List<String>,
    val isPurchased: Boolean,
    val isAcknowledged: Boolean,
)

enum class PremiumPurchaseAction {
    IGNORE,
    ACKNOWLEDGE_AND_GRANT,
    GRANT,
}

fun decidePremiumPurchase(snapshot: PremiumPurchaseSnapshot?): PremiumPurchaseAction = when {
    snapshot == null -> PremiumPurchaseAction.IGNORE
    PREMIUM_PRODUCT_ID !in snapshot.productIds -> PremiumPurchaseAction.IGNORE
    !snapshot.isPurchased -> PremiumPurchaseAction.IGNORE
    !snapshot.isAcknowledged -> PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT
    else -> PremiumPurchaseAction.GRANT
}
