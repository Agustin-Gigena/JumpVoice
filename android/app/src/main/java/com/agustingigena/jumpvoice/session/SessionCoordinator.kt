package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TransportPreference
import com.agustingigena.jumpvoice.data.TriggerRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SessionCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val triggerRepository: TriggerRepository,
    private val groupProvider: GroupProvider,
    private val settingsSource: SessionSettingsSource,
    private val coreFactory: SessionCoreFactory,
    private val audioRoute: AudioRoute,
    private val serviceControl: ServiceControl,
    private val notifications: NotificationSink,
    private val runtimePermissions: RuntimePermissions,
    private val transportFactory: TransportFactory,
) : SessionController {
    private val machine = SessionStateMachine()
    private val mutex = Mutex()
    private val _status = MutableStateFlow(SessionStatus())
    override val status: StateFlow<SessionStatus> = _status.asStateFlow()
    private var activeCore: SessionCore? = null
    private var activeGroupId: String? = null
    private val adapters = mutableListOf<TransportAdapter>()
    private val transportStates = mutableMapOf<LinkKind, TransportState>()

    init {
        audioRoute.start { scope.launch { onScoLost() } }
    }

    override suspend fun onAppVisible() = mutex.withLock {
        val storedArmed = triggerRepository.getHandsFreeArmed()
        applyLocked(SessionEvent.AppVisible(storedArmed, serviceControl.running))
    }

    override suspend fun armHandsFree(): ArmResult = mutex.withLock {
        val missing = runtimePermissions.missingForArming()
        if (missing.isNotEmpty()) return@withLock ArmResult.MissingPermissions(missing)
        applyLocked(SessionEvent.ArmHandsFreeRequested)
        ArmResult.Armed
    }

    override suspend fun disarm() = mutex.withLock { applyLocked(SessionEvent.DisarmRequested) }

    override suspend fun onTriggerConnected(address: String) = mutex.withLock {
        val trigger = triggerRepository.findEnabled(address) ?: return@withLock
        applyLocked(SessionEvent.TriggerConnected(trigger))
    }

    override suspend fun onTriggerDisconnected(address: String) = mutex.withLock {
        applyLocked(SessionEvent.TriggerDisconnected(address))
    }

    override suspend fun confirmTrigger(address: String): ConfirmResult = mutex.withLock {
        if (!runtimePermissions.isGranted(Capability.AUDIO_CAPTURE)) {
            return@withLock ConfirmResult.MISSING_MICROPHONE
        }
        val trigger = triggerRepository.findEnabled(address)
            ?: return@withLock ConfirmResult.TRIGGER_UNAVAILABLE
        applyLocked(SessionEvent.ConfirmationAccepted(trigger))
        ConfirmResult.STARTED
    }

    override suspend fun startManualSession(): Boolean = mutex.withLock {
        if (!runtimePermissions.isGranted(Capability.AUDIO_CAPTURE)) return@withLock false
        if (withContext(ioDispatcher) { groupProvider.currentGroup() } == null) return@withLock false
        applyLocked(SessionEvent.StartRequested)
        true
    }

    override suspend fun stopSession() = mutex.withLock { applyLocked(SessionEvent.StopRequested) }

    override suspend fun setMuted(muted: Boolean) = mutex.withLock { applyLocked(SessionEvent.MuteChanged(muted)) }

    override suspend fun toggleMute() = mutex.withLock {
        if (machine.state.active) applyLocked(SessionEvent.MuteChanged(!machine.state.muted))
    }

    override suspend fun onScoLost() = mutex.withLock { applyLocked(SessionEvent.ScoLost) }

    override suspend fun onBootCompleted() {
        if (triggerRepository.getHandsFreeArmed()) notifications.postBootReminder()
    }

    override suspend fun startInternetOffer(): String = withContext(ioDispatcher) {
        val core = mutex.withLock { activeCore } ?: error("no active session")
        core.startInternetOffer()
    }

    override suspend fun acceptInternetOffer(offerCode: String): String = withContext(ioDispatcher) {
        val core = mutex.withLock { activeCore } ?: error("no active session")
        core.acceptInternetOffer(offerCode)
    }

    override suspend fun acceptInternetAnswer(answerCode: String) {
        withContext(ioDispatcher) {
            val core = mutex.withLock { activeCore } ?: error("no active session")
            core.acceptInternetAnswer(answerCode)
        }
    }

    override suspend fun internetState(): String = withContext(ioDispatcher) {
        val core = mutex.withLock { activeCore } ?: return@withContext "none"
        core.internetState()
    }

    private suspend fun applyLocked(event: SessionEvent) {
        val effects = machine.onEvent(event)
        publish()
        for (effect in effects) executeLocked(effect)
        publish()
    }

    private suspend fun executeLocked(effect: SessionEffect) {
        when (effect) {
            SessionEffect.PersistArmedTrue -> triggerRepository.setHandsFreeArmed(true)
            SessionEffect.PersistArmedFalse -> triggerRepository.setHandsFreeArmed(false)
            SessionEffect.StartArmedForeground ->
                if (machine.state.active) serviceControl.showActive(handsFree = true) else serviceControl.showArmed()
            SessionEffect.StopForeground -> serviceControl.stop()
            is SessionEffect.PostConfirmation -> notifications.postConfirmation(effect.trigger)
            is SessionEffect.CancelConfirmation -> notifications.cancelConfirmation(effect.deviceAddress)
            is SessionEffect.StartSession -> startSessionLocked(effect.triggerAddress)
            is SessionEffect.StopSession -> stopSessionLocked()
            is SessionEffect.ApplyMute -> {
                activeCore?.setMuted(effect.muted)
                if (machine.state.active) serviceControl.showActive(handsFree = machine.state.armed)
            }
            SessionEffect.ReleaseAudioRoute -> audioRoute.release()
            is SessionEffect.PostSessionStopped -> notifications.postSessionStopped(effect.reason)
        }
    }

    private suspend fun startSessionLocked(triggerAddress: String?) {
        val trigger = triggerAddress?.let { triggerRepository.findEnabled(it) }
        if (triggerAddress != null && trigger == null) {
            failStartLocked(triggerAddress)
            return
        }
        val action = trigger?.action ?: TriggerAction.JOIN_LAST_GROUP
        var joinTarget: SavedGroup? = null
        if (action == TriggerAction.JOIN_LAST_GROUP) {
            val current = withContext(ioDispatcher) { groupProvider.currentGroup() }
            if (current == null || (trigger?.targetGroupId != null && trigger.targetGroupId != current.groupId)) {
                trigger?.let(notifications::postSetupNeeded)
                failStartLocked(triggerAddress)
                return
            }
            joinTarget = current
        }
        val scoReady = audioRoute.acquireBluetoothSco()
        if (!scoReady && triggerAddress != null) {
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        val group = joinTarget ?: try {
            withContext(ioDispatcher) { groupProvider.createGroup() }
        } catch (_: Exception) {
            audioRoute.release()
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        val preferences = withContext(ioDispatcher) { settingsSource.current() }
        val core = try {
            withContext(ioDispatcher) {
                coreFactory.open(
                    SessionStartConfig(
                        inviteCode = group.inviteCode,
                        displayName = preferences.displayName,
                        preset = preferences.preset,
                        bufferMs = preferences.bufferMs,
                    ),
                )
            }
        } catch (_: Exception) {
            audioRoute.release()
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        runCatching { core.updateAudioSettings(preferences.audioSettings) }
        activeCore = core
        activeGroupId = group.groupId
        transportStates.clear()
        startTransportsLocked(core, preferences.transportPreference)
        serviceControl.showActive(handsFree = machine.state.armed)
    }

    private suspend fun failStartLocked(triggerAddress: String?) {
        applyLocked(SessionEvent.SessionStartFailed(triggerAddress))
    }

    private fun startTransportsLocked(core: SessionCore, preference: TransportPreference) {
        val order = when (preference) {
            TransportPreference.WIFI_DIRECT -> listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)
            TransportPreference.BLUETOOTH -> listOf(LinkKind.BLE_L2CAP, LinkKind.WIFI_DIRECT)
            TransportPreference.INTERNET -> listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)
        }
        for (kind in order) {
            val capability = if (kind == LinkKind.WIFI_DIRECT) Capability.WIFI_DIRECT else Capability.BLE_L2CAP
            if (!runtimePermissions.isGranted(capability)) {
                transportStates[kind] = TransportState.PERMISSION_DENIED
                continue
            }
            val adapter = transportFactory.create(kind)
            if (adapter == null) {
                transportStates[kind] = TransportState.UNAVAILABLE
                continue
            }
            transportStates[kind] = TransportState.STARTING
            adapters += adapter
            adapter.start(core) { state ->
                scope.launch {
                    mutex.withLock {
                        transportStates[kind] = state
                        publish()
                    }
                }
            }
        }
    }

    private fun stopSessionLocked() {
        adapters.forEach { runCatching { it.stop() } }
        adapters.clear()
        activeCore?.let { runCatching { it.stop() } }
        activeCore = null
        activeGroupId = null
        transportStates.clear()
        if (machine.state.armed) serviceControl.showArmed() else serviceControl.stop()
    }

    private fun publish() {
        val machineState = machine.state
        _status.value = SessionStatus(
            phase = machineState.phase,
            activeTriggerAddress = machineState.activeTriggerAddress,
            activeGroupId = activeGroupId,
            muted = machineState.muted,
            pendingConfirmationAddress = machineState.pendingConfirmationAddress,
            transportStates = transportStates.toMap(),
        )
    }
}
