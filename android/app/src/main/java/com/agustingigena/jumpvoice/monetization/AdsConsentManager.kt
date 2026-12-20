package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class AdsConsentManager(private val context: Context) {
    private val consentInformation = UserMessagingPlatform.getConsentInformation(context)

    suspend fun requestConsent(activity: Activity): Boolean =
        suspendCancellableCoroutine { continuation ->
            val params = ConsentRequestParameters.Builder().build()
            consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                {
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                        val allowed = consentInformation.canRequestAds()
                        if (allowed) {
                            MobileAds.initialize(context)
                        }
                        if (continuation.isActive) {
                            continuation.resume(allowed)
                        }
                    }
                },
                {
                    if (continuation.isActive) {
                        continuation.resume(false)
                    }
                },
            )
        }
}
