package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.data.SettingsStore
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
    val consentRequested: Boolean = false,
    val message: PremiumMessage? = null,
)

class MonetizationViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val consentManager = AdsConsentManager(application)
    private val billing = BillingManager(application)
    private val _state = MutableStateFlow(MonetizationState())
    val state: StateFlow<MonetizationState> = _state.asStateFlow()
    private var playPremium: Boolean? = null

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
        if (_state.value.consentRequested) return
        _state.update { it.copy(consentRequested = true) }
        viewModelScope.launch {
            val allowed = consentManager.requestConsent(activity)
            _state.update { it.copy(adsAllowed = allowed) }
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
        billing.close()
        super.onCleared()
    }
}
