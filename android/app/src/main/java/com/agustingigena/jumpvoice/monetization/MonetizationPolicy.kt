package com.agustingigena.jumpvoice.monetization

data class AdScreenState(
    val homeVisible: Boolean,
    val onboardingVisible: Boolean,
    val permissionsVisible: Boolean,
    val sessionActive: Boolean,
    val premium: Boolean,
    val adsAllowedByConsent: Boolean,
    val adsConsentDenied: Boolean = false,
)

fun shouldShowHomeBanner(state: AdScreenState): Boolean =
    state.homeVisible &&
        !state.onboardingVisible &&
        !state.permissionsVisible &&
        !state.sessionActive &&
        !state.premium &&
        state.adsAllowedByConsent

fun shouldRequestAdConsent(state: AdScreenState): Boolean =
    state.homeVisible &&
        !state.onboardingVisible &&
        !state.permissionsVisible &&
        !state.sessionActive &&
        !state.premium &&
        !state.adsAllowedByConsent &&
        !state.adsConsentDenied

fun adRetryDelayMs(failedAttempts: Int): Long = when {
    failedAttempts <= 0 -> 15_000L
    failedAttempts == 1 -> 30_000L
    failedAttempts == 2 -> 60_000L
    failedAttempts == 3 -> 120_000L
    else -> 300_000L
}
