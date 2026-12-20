package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SessionIntentBus {
    private val _pendingConfirmation = MutableStateFlow<String?>(null)
    val pendingConfirmation: StateFlow<String?> = _pendingConfirmation.asStateFlow()

    fun openTriggerConfirmation(deviceAddress: String) {
        _pendingConfirmation.value = deviceAddress
    }

    fun consumeConfirmation() {
        _pendingConfirmation.value = null
    }
}
