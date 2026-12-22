package com.agustingigena.jumpvoice.monetization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetizationPolicyTest {
    private val eligibleIdleHome = AdScreenState(
        homeVisible = true,
        onboardingVisible = false,
        permissionsVisible = false,
        sessionActive = false,
        premium = false,
        adsAllowedByConsent = true,
    )

    @Test
    fun showsBannerOnlyOnIdleFreeHomeWithConsent() {
        assertTrue(shouldShowHomeBanner(eligibleIdleHome))
    }

    @Test
    fun hidesBannerOutsideHome() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(homeVisible = false)))
    }

    @Test
    fun hidesBannerDuringOnboarding() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(onboardingVisible = true)))
    }

    @Test
    fun hidesBannerDuringPermissionsFlow() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(permissionsVisible = true)))
    }

    @Test
    fun hidesBannerDuringActiveSession() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(sessionActive = true)))
    }

    @Test
    fun hidesBannerForPremiumUsers() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(premium = true)))
    }

    @Test
    fun hidesBannerWithoutAdConsent() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(adsAllowedByConsent = false)))
    }

    @Test
    fun requestsConsentOnlyOnIdleFreeHomeWithoutConsent() {
        assertTrue(shouldRequestAdConsent(eligibleIdleHome.copy(adsAllowedByConsent = false)))
        assertFalse(shouldRequestAdConsent(eligibleIdleHome))
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, onboardingVisible = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, permissionsVisible = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, sessionActive = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, premium = true),
            ),
        )
    }

    @Test
    fun doesNotRequestConsentAgainWhenUserDeniedIt() {
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, adsConsentDenied = true),
            ),
        )
    }

    @Test
    fun retriesTransientAdFailuresWithBackoff() {
        org.junit.Assert.assertEquals(15_000L, adRetryDelayMs(0))
        org.junit.Assert.assertEquals(30_000L, adRetryDelayMs(1))
        org.junit.Assert.assertEquals(60_000L, adRetryDelayMs(2))
        org.junit.Assert.assertEquals(120_000L, adRetryDelayMs(3))
        org.junit.Assert.assertEquals(300_000L, adRetryDelayMs(10))
    }
}
