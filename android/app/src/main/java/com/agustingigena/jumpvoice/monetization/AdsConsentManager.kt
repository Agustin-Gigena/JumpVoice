package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.content.Context
import android.util.Log
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

enum class AdConsentResult { ALLOWED, DENIED, ERROR }

class AdsConsentManager(private val context: Context) {
    private val consentInformation = UserMessagingPlatform.getConsentInformation(context)

    suspend fun requestConsent(activity: Activity): AdConsentResult =
        withTimeoutOrNull(CONSENT_REQUEST_TIMEOUT_MS) {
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
                                continuation.resume(
                                    if (allowed) AdConsentResult.ALLOWED else AdConsentResult.DENIED,
                                )
                            }
                        }
                    },
                    {
                        Log.w(TAG, "Consent info update failed; will retry")
                        if (continuation.isActive) {
                            continuation.resume(AdConsentResult.ERROR)
                        }
                    },
                )
            }
        } ?: AdConsentResult.ERROR.also {
            Log.w(TAG, "Consent request timed out; will retry")
        }

    private companion object {
        const val TAG = "JumpVoiceAds"
        const val CONSENT_REQUEST_TIMEOUT_MS = 15_000L
    }
}
