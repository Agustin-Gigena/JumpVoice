package com.agustingigena.jumpvoice.ui.monetization

import android.util.Log
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.agustingigena.jumpvoice.monetization.adRetryDelayMs
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError

private class RetryRunnableHolder {
    var runnable: Runnable? = null
}

@Composable
fun HomeAdBanner(adUnitId: String, modifier: Modifier = Modifier) {
    val retryHolder = remember { RetryRunnableHolder() }
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            AdView(context).apply {
                setAdSize(AdSize.BANNER)
                this.adUnitId = adUnitId
                var failedAttempts = 0
                val retry = Runnable {
                    if (isAttachedToWindow) {
                        loadAd(AdRequest.Builder().build())
                    }
                }
                retryHolder.runnable = retry
                adListener = object : AdListener() {
                    override fun onAdLoaded() {
                        failedAttempts = 0
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        val delayMs = adRetryDelayMs(failedAttempts)
                        failedAttempts += 1
                        Log.w(TAG, "Banner load failed: ${adError.message}; retry in ${delayMs}ms")
                        removeCallbacks(retry)
                        postDelayed(retry, delayMs)
                    }
                }
                loadAd(AdRequest.Builder().build())
            }
        },
        onRelease = { adView ->
            retryHolder.runnable?.let { adView.removeCallbacks(it) }
            adView.destroy()
        },
    )
}

private const val TAG = "JumpVoiceAds"
