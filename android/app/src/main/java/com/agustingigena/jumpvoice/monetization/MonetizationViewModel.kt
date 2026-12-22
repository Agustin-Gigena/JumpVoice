package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.data.SettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MonetizationState(
    val premium: Boolean = false,
    val billingAvailable: Boolean = false,
    val priceLabel: String? = null,
    val adsAllowed: Boolean = false,
    val adsConsentDenied: Boolean = false,
    val consentRetryToken: Int = 0,
    val message: PremiumMessage? = null,
)

class MonetizationViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val consentManager = AdsConsentManager(application)
    private val billing = BillingManager(application)
    private val _state = MutableStateFlow(MonetizationState())
    val state: StateFlow<MonetizationState> = _state.asStateFlow()
    private var playPremium: Boolean? = null
    private var consentRequestInFlight = false
    private var consentFailures = 0
    private var pendingConsentRetry: Job? = null

    init {
        viewModelScope.launch {
            store.settings.collect { stored ->
                _state.update { it.copy(premium = playPremium ?: stored.premiumOwned) }
            }
        }
        viewModelScope.launch {
            billing.premium.filterNotNull().collect { premium ->
                playPremium = premium
                _state.update { it.copy(premium = premium) }
                store.setPremiumOwned(premium)
            }
        }
        viewModelScope.launch {
            billing.available.collect { available ->
                _state.update { it.copy(billingAvailable = available) }
            }
        }
        viewModelScope.launch {
            billing.priceLabel.collect { priceLabel ->
                _state.update { it.copy(priceLabel = priceLabel) }
            }
        }
        viewModelScope.launch {
            billing.message.collect { message ->
                _state.update { it.copy(message = message) }
            }
        }
        billing.start()
    }

    fun requestConsent(activity: Activity) {
        val current = _state.value
        if (current.adsAllowed || current.adsConsentDenied || consentRequestInFlight) return
        consentRequestInFlight = true
        viewModelScope.launch {
            val result = consentManager.requestConsent(activity)
            consentRequestInFlight = false
            when (result) {
                AdConsentResult.ALLOWED -> {
                    consentFailures = 0
                    _state.update { it.copy(adsAllowed = true, adsConsentDenied = false) }
                }
                AdConsentResult.DENIED -> {
                    consentFailures = 0
                    _state.update { it.copy(adsAllowed = false, adsConsentDenied = true) }
                }
                AdConsentResult.ERROR -> {
                    _state.update { it.copy(adsAllowed = false) }
                    val retryDelayMs = adRetryDelayMs(consentFailures)
                    consentFailures += 1
                    pendingConsentRetry?.cancel()
                    pendingConsentRetry = viewModelScope.launch {
                        delay(retryDelayMs)
                        _state.update { it.copy(consentRetryToken = it.consentRetryToken + 1) }
                    }
                }
            }
        }
    }

    fun refreshEntitlement() {
        billing.refreshEntitlement()
    }

    fun buyPremium(activity: Activity) {
        billing.buy(activity)
    }

    fun restorePremium() {
        billing.restore()
    }

    fun clearMessage() {
        billing.clearMessage()
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        pendingConsentRetry?.cancel()
        billing.close()
        super.onCleared()
    }
}
