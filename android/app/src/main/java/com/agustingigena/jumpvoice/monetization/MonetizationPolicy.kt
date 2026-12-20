package com.agustingigena.jumpvoice.monetization

data class AdScreenState(
    val homeVisible: Boolean,
    val onboardingVisible: Boolean,
    val permissionsVisible: Boolean,
    val sessionActive: Boolean,
    val premium: Boolean,
    val adsAllowedByConsent: Boolean,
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
        !state.adsAllowedByConsent
