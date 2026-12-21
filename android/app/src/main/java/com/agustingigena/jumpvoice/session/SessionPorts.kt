package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.TransportPreference
import kotlinx.coroutines.flow.StateFlow

sealed interface ArmResult {
    data object Armed : ArmResult
    data class MissingPermissions(val permissions: List<String>) : ArmResult
}

enum class ConfirmResult { STARTED, MISSING_MICROPHONE, TRIGGER_UNAVAILABLE }

interface SessionController {
    val status: StateFlow<SessionStatus>
    suspend fun onAppVisible()
    suspend fun armHandsFree(): ArmResult
    suspend fun disarm()
    suspend fun onTriggerConnected(address: String)
    suspend fun onTriggerDisconnected(address: String)
    suspend fun confirmTrigger(address: String): ConfirmResult
    suspend fun startManualSession(): Boolean
    suspend fun stopSession()
    suspend fun setMuted(muted: Boolean)
    suspend fun toggleMute()
    suspend fun onScoLost()
    suspend fun onBootCompleted()
    suspend fun startInternetOffer(): String = error("Internet links are not supported")
    suspend fun acceptInternetOffer(offerCode: String): String = error("Internet links are not supported")
    suspend fun acceptInternetAnswer(answerCode: String) = Unit
    suspend fun internetState(): String = "none"
}

interface ServiceControl {
    val running: Boolean
    fun showArmed()
    fun showActive(handsFree: Boolean)
    fun stop()
}

fun interface SessionAudioCue {
    fun playConnected(groupName: String)
    fun playParticipantJoined(alias: String) {}
}

interface NotificationSink {
    fun postConfirmation(trigger: BluetoothTrigger)
    fun cancelConfirmation(address: String)
    fun postSetupNeeded(trigger: BluetoothTrigger)
    fun postSessionStopped(reason: SessionEndReason)
    fun postSessionFailure(reason: SessionEndReason, failure: SessionFailure) {
        postSessionStopped(reason)
    }
    fun postBootReminder()
}

data class SessionPreferences(
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
    val audioSettings: AudioSettings = AudioSettings(),
    val transportPreference: TransportPreference = TransportPreference.WIFI_DIRECT,
)

interface SessionSettingsSource {
    suspend fun current(): SessionPreferences
}

interface TransportAdapter {
    val kind: LinkKind
    fun start(core: SessionCore, onState: (TransportState) -> Unit)
    fun stop()
}

interface TransportFactory {
    fun create(kind: LinkKind): TransportAdapter?
}
