package com.agustingigena.jumpvoice.session

data class SessionMachineState(
    val armed: Boolean = false,
    val active: Boolean = false,
    val activeTriggerAddress: String? = null,
    val muted: Boolean = false,
    val pendingConfirmationAddress: String? = null,
) {
    val phase: SessionPhase
        get() = when {
            active -> SessionPhase.ACTIVE
            armed -> SessionPhase.ARMED
            else -> SessionPhase.DISARMED
        }
}

sealed interface SessionEvent {
    data class AppVisible(val storedArmed: Boolean, val serviceRunning: Boolean) : SessionEvent
    data object ArmHandsFreeRequested : SessionEvent
    data object DisarmRequested : SessionEvent
    data class TriggerConnected(val trigger: BluetoothTrigger) : SessionEvent
    data class TriggerDisconnected(val deviceAddress: String) : SessionEvent
    data class ConfirmationAccepted(val trigger: BluetoothTrigger) : SessionEvent
    data object StartRequested : SessionEvent
    data object StopRequested : SessionEvent
    data class MuteChanged(val muted: Boolean) : SessionEvent
    data object ScoLost : SessionEvent
    data class SessionStartFailed(val triggerAddress: String?) : SessionEvent
}

sealed interface SessionEffect {
    data object PersistArmedTrue : SessionEffect
    data object PersistArmedFalse : SessionEffect
    data object StartArmedForeground : SessionEffect
    data object StopForeground : SessionEffect
    data class PostConfirmation(val trigger: BluetoothTrigger) : SessionEffect
    data class CancelConfirmation(val deviceAddress: String) : SessionEffect
    data class StartSession(val triggerAddress: String?) : SessionEffect
    data class StopSession(val reason: SessionEndReason) : SessionEffect
    data class ApplyMute(val muted: Boolean) : SessionEffect
    data object ReleaseAudioRoute : SessionEffect
    data class PostSessionStopped(val reason: SessionEndReason) : SessionEffect
}

class SessionStateMachine(initial: SessionMachineState = SessionMachineState()) {
    var state: SessionMachineState = initial
        private set

    fun onEvent(event: SessionEvent): List<SessionEffect> {
        val effects = mutableListOf<SessionEffect>()
        when (event) {
            is SessionEvent.AppVisible -> {
                state = if (event.storedArmed) {
                    if (!event.serviceRunning) effects += SessionEffect.StartArmedForeground
                    state.copy(armed = true)
                } else {
                    state.copy(armed = false)
                }
            }

            SessionEvent.ArmHandsFreeRequested -> {
                state = state.copy(armed = true)
                effects += SessionEffect.PersistArmedTrue
                effects += SessionEffect.StartArmedForeground
            }

            SessionEvent.DisarmRequested -> {
                effects += stopActiveEffects(SessionEndReason.USER_LEFT)
                state.pendingConfirmationAddress?.let { address ->
                    effects += SessionEffect.CancelConfirmation(address)
                    state = state.copy(pendingConfirmationAddress = null)
                }
                if (state.armed) {
                    state = state.copy(armed = false)
                    effects += SessionEffect.PersistArmedFalse
                    effects += SessionEffect.StopForeground
                }
            }

            is SessionEvent.TriggerConnected -> {
                val trigger = event.trigger
                if (!trigger.enabled || state.active) return emptyList()
                if (trigger.autoStartMode == AutoStartMode.HANDS_FREE && state.armed) {
                    state.pendingConfirmationAddress?.let {
                        effects += SessionEffect.CancelConfirmation(it)
                    }
                    state = state.copy(
                        active = true,
                        activeTriggerAddress = trigger.deviceAddress,
                        muted = false,
                        pendingConfirmationAddress = null,
                    )
                    effects += SessionEffect.StartSession(trigger.deviceAddress)
                } else {
                    state.pendingConfirmationAddress?.let { previous ->
                        if (!previous.equals(trigger.deviceAddress, ignoreCase = true)) {
                            effects += SessionEffect.CancelConfirmation(previous)
                        }
                    }
                    state = state.copy(pendingConfirmationAddress = trigger.deviceAddress)
                    effects += SessionEffect.PostConfirmation(trigger)
                }
            }

            is SessionEvent.TriggerDisconnected -> {
                state.pendingConfirmationAddress?.let { pending ->
                    if (pending.equals(event.deviceAddress, ignoreCase = true)) {
                        state = state.copy(pendingConfirmationAddress = null)
                        effects += SessionEffect.CancelConfirmation(pending)
                    }
                }
                val activeAddress = state.activeTriggerAddress
                if (state.active && activeAddress != null &&
                    activeAddress.equals(event.deviceAddress, ignoreCase = true)
                ) {
                    effects += stopActiveEffects(SessionEndReason.TRIGGER_DISCONNECTED)
                }
            }

            is SessionEvent.ConfirmationAccepted -> {
                val trigger = event.trigger
                if (!trigger.enabled || state.active) return emptyList()
                state.pendingConfirmationAddress?.let { pending ->
                    if (!pending.equals(trigger.deviceAddress, ignoreCase = true)) {
                        effects += SessionEffect.CancelConfirmation(pending)
                    }
                }
                state = state.copy(
                    active = true,
                    activeTriggerAddress = trigger.deviceAddress,
                    muted = false,
                    pendingConfirmationAddress = null,
                )
                effects += SessionEffect.StartSession(trigger.deviceAddress)
            }

            SessionEvent.StartRequested -> {
                if (state.active) return emptyList()
                state.pendingConfirmationAddress?.let { pending ->
                    effects += SessionEffect.CancelConfirmation(pending)
                }
                state = state.copy(
                    active = true,
                    activeTriggerAddress = null,
                    muted = false,
                    pendingConfirmationAddress = null,
                )
                effects += SessionEffect.StartSession(null)
            }

            SessionEvent.StopRequested -> {
                effects += stopActiveEffects(SessionEndReason.USER_LEFT)
            }

            is SessionEvent.MuteChanged -> {
                if (!state.active) return emptyList()
                state = state.copy(muted = event.muted)
                effects += SessionEffect.ApplyMute(event.muted)
            }

            SessionEvent.ScoLost -> {
                effects += stopActiveEffects(SessionEndReason.SCO_LOST)
            }

            is SessionEvent.SessionStartFailed -> {
                if (state.active && state.activeTriggerAddress == event.triggerAddress) {
                    state = state.copy(active = false, activeTriggerAddress = null, muted = false)
                    effects += SessionEffect.ApplyMute(true)
                    effects += SessionEffect.StopSession(SessionEndReason.START_FAILED)
                    effects += SessionEffect.ReleaseAudioRoute
                }
            }
        }
        return effects
    }

    private fun stopActiveEffects(reason: SessionEndReason): List<SessionEffect> {
        if (!state.active) return emptyList()
        state = state.copy(active = false, activeTriggerAddress = null, muted = false)
        return buildList {
            add(SessionEffect.ApplyMute(true))
            add(SessionEffect.StopSession(reason))
            add(SessionEffect.ReleaseAudioRoute)
            if (reason != SessionEndReason.USER_LEFT) {
                add(SessionEffect.PostSessionStopped(reason))
            }
        }
    }
}
