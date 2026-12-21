package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val LOCAL_TRANSPORT_ORDER = listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)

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
    private val audioCue: SessionAudioCue = SessionAudioCue {},
    private val trace: (String) -> Unit = {},
    private val pairingSignalClient: PairingSignalClient = NoopPairingSignalClient,
) : SessionController {
    private val machine = SessionStateMachine()
    private val mutex = Mutex()
    private val _status = MutableStateFlow(SessionStatus())
    override val status: StateFlow<SessionStatus> = _status.asStateFlow()
    private var activeCore: SessionCore? = null
    private var activeGroupId: String? = null
    private var announcementJob: Job? = null
    private var participantPollJob: Job? = null
    private var transportFallbackJob: Job? = null
    private var localAnnouncementPending = false
    private val queuedAnnouncements = ArrayDeque<() -> Unit>()
    private val announcedParticipants = mutableSetOf<String>()
    private val participantGraceJobs = mutableMapOf<String, Job>()
    private val adapters = mutableListOf<TransportAdapter>()
    private val transportStates = mutableMapOf<LinkKind, TransportState>()
    private var bleFallbackStarted = false
    private var internetFallbackTriggered = false
    private var connectedTransports: Set<ConnectionTransport> = emptySet()
    private var internetPairing: InternetPairing? = null

    init {
        audioRoute.start { scope.launch { onScoLost() } }
    }

    override suspend fun onAppVisible() = mutex.withLock {
        val storedArmed = triggerRepository.getHandsFreeArmed()
        val serviceRunning = serviceControl.running
        trace("app visible storedArmed=$storedArmed serviceRunning=$serviceRunning")
        applyLocked(SessionEvent.AppVisible(storedArmed, serviceRunning))
        trace("app visible phase=${machine.state.phase} armed=${machine.state.armed}")
    }

    override suspend fun armHandsFree(): ArmResult = mutex.withLock {
        diag("arm requested")
        val missing = runtimePermissions.missingForArming()
        if (missing.isNotEmpty()) {
            trace("arm blocked missingPermissions=${missing.size}")
            return@withLock ArmResult.MissingPermissions(missing)
        }
        applyLocked(SessionEvent.ArmHandsFreeRequested)
        diag("armed")
        ArmResult.Armed
    }

    override suspend fun disarm() = mutex.withLock {
        diag("disarm requested")
        applyLocked(SessionEvent.DisarmRequested)
    }

    override suspend fun onTriggerConnected(address: String) = mutex.withLock {
        val trigger = triggerRepository.findEnabled(address)
        trace(
            "trigger event address=$address found=${trigger != null} " +
                "mode=${trigger?.autoStartMode?.name} armed=${machine.state.armed} active=${machine.state.active}",
        )
        if (trigger == null) return@withLock
        diag("trigger connected mode=${trigger.autoStartMode.name} armed=${machine.state.armed}")
        applyLocked(SessionEvent.TriggerConnected(trigger))
        trace("trigger applied phase=${machine.state.phase} active=${machine.state.active}")
    }

    override suspend fun onTriggerDisconnected(address: String) = mutex.withLock {
        diag("trigger disconnected")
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
        DiagnosticLog.record("manual start requested")
        if (!runtimePermissions.isGranted(Capability.AUDIO_CAPTURE)) {
            DiagnosticLog.record("manual start blocked: microphone permission")
            return@withLock false
        }
        if (withContext(ioDispatcher) { groupProvider.currentGroup() } == null) {
            DiagnosticLog.record("manual start blocked: no group")
            return@withLock false
        }
        applyLocked(SessionEvent.StartRequested)
        true
    }

    override suspend fun stopSession() = mutex.withLock {
        DiagnosticLog.record("stop requested")
        applyLocked(SessionEvent.StopRequested)
    }

    override suspend fun setMuted(muted: Boolean) = mutex.withLock {
        DiagnosticLog.record("mute=$muted")
        applyLocked(SessionEvent.MuteChanged(muted))
    }

    override suspend fun toggleMute() = mutex.withLock {
        if (machine.state.active) {
            val muted = !machine.state.muted
            DiagnosticLog.record("mute=$muted")
            applyLocked(SessionEvent.MuteChanged(muted))
        }
    }

    override suspend fun onScoLost() = mutex.withLock {
        DiagnosticLog.record("SCO route lost")
        applyLocked(SessionEvent.ScoLost)
    }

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

    private fun diag(event: String) {
        DiagnosticLog.record(event)
        trace(event)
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
            is SessionEffect.PostSessionStopped -> {
                diag("session stopped reason=${effect.reason.name}")
                notifications.postSessionStopped(effect.reason)
            }
        }
    }

    private suspend fun startSessionLocked(triggerAddress: String?) {
        announcementJob?.cancel()
        diag("start begin trigger=${triggerAddress != null}")
        val trigger = triggerAddress?.let { triggerRepository.findEnabled(it) }
        if (triggerAddress != null && trigger == null) {
            diag("start failed: trigger unavailable")
            failStartLocked(triggerAddress)
            return
        }
        val action = trigger?.action ?: TriggerAction.JOIN_LAST_GROUP
        trace(
            "start trigger name=${trigger?.deviceName} action=${action.name} " +
                "targetGroup=${trigger?.targetGroupId}",
        )
        var joinTarget: SavedGroup? = null
        if (action == TriggerAction.JOIN_LAST_GROUP) {
            val current = withContext(ioDispatcher) { groupProvider.currentGroup() }
            trace("start currentGroup=${current?.groupId} targetGroup=${trigger?.targetGroupId}")
            if (current == null || (trigger?.targetGroupId != null && trigger.targetGroupId != current.groupId)) {
                diag("start failed: saved group setup needed")
                trigger?.let(notifications::postSetupNeeded)
                failStartLocked(triggerAddress)
                return
            }
            joinTarget = current
        }
        val scoWaitMs = if (triggerAddress != null) TRIGGER_SCO_WAIT_MS else 0L
        val scoReady = audioRoute.acquireBluetoothSco(scoWaitMs)
        diag("audio route sco=$scoReady trigger=${triggerAddress != null} waitMs=$scoWaitMs")
        if (!scoReady && triggerAddress != null) {
            diag("start failed: Bluetooth SCO unavailable")
            notifications.postSessionFailure(
                SessionEndReason.START_FAILED,
                SessionFailure(
                    category = "session_start_failed",
                    message = "Bluetooth SCO audio route unavailable",
                    details = failureDetails(triggerAddress, mapOf("sco_ready" to "false")),
                ),
            )
            failStartLocked(triggerAddress)
            return
        }
        val group = joinTarget ?: try {
            withContext(ioDispatcher) { groupProvider.createGroup() }
        } catch (error: Exception) {
            diag("start failed: group creation error=${error.javaClass.name}")
            audioRoute.release()
            notifications.postSessionFailure(
                SessionEndReason.START_FAILED,
                error.toSessionFailure(
                    category = "session_start_failed",
                    context = "group creation failed",
                    details = failureDetails(triggerAddress, mapOf("sco_ready" to scoReady.toString())),
                ),
            )
            failStartLocked(triggerAddress)
            return
        }
        val preferences = withContext(ioDispatcher) { settingsSource.current() }
        diag(
            "start config preset=${preferences.preset.name} buffer_ms=${preferences.bufferMs}",
        )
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
        } catch (error: Exception) {
            diag("start failed: core open error=${error.javaClass.name}")
            audioRoute.release()
            notifications.postSessionFailure(
                SessionEndReason.START_FAILED,
                error.toSessionFailure(
                    category = "session_start_failed",
                    context = "core open failed",
                    details = failureDetails(
                        triggerAddress,
                        mapOf(
                            "sco_ready" to scoReady.toString(),
                            "preset" to preferences.preset.name,
                            "buffer_ms" to preferences.bufferMs.toString(),
                        ),
                    ),
                ),
            )
            failStartLocked(triggerAddress)
            return
        }
        runCatching { core.updateAudioSettings(preferences.audioSettings) }
        activeCore = core
        activeGroupId = group.groupId
        transportStates.clear()
        startTransportsLocked(core)
        diag(
            "session active transports=" +
                transportStates.entries.joinToString(",") { "${it.key.name}:${it.value.name}" },
        )
        serviceControl.showActive(handsFree = machine.state.armed)
        startParticipantPollingLocked()
        scheduleConnectionCue(
            group,
            preferences.audioSettings.connectionAnnounceDelaySeconds.coerceIn(
                0,
                MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS,
            ),
        )
    }

    private fun startParticipantPollingLocked() {
        participantPollJob?.cancel()
        participantPollJob = scope.launch {
            while (true) {
                val core = mutex.withLock { activeCore } ?: return@launch
                val current = withContext(ioDispatcher) {
                    runCatching { core.participants() }.getOrDefault(emptyList())
                }
                mutex.withLock {
                    if (activeCore !== core) return@withLock
                    val remoteIds = current.filterNot { it.isLocal }.map { it.nodeId }.toSet()
                    announcedParticipants.retainAll(remoteIds)
                    participantGraceJobs.keys.filterNot { it in remoteIds }.forEach { id ->
                        participantGraceJobs.remove(id)?.cancel()
                    }
                    for (participant in current.filterNot { it.isLocal }) {
                        if (participant.nodeId in announcedParticipants) continue
                        if (participant.nodeId in participantGraceJobs) continue
                        participantGraceJobs[participant.nodeId] = scope.launch {
                            delay(PARTICIPANT_NAME_GRACE_MS)
                            mutex.withLock {
                                val latest = _status.value.participants.firstOrNull {
                                    it.nodeId == participant.nodeId && !it.isLocal
                                } ?: return@withLock
                                if (participant.nodeId in announcedParticipants) return@withLock
                                announcedParticipants += participant.nodeId
                                val alias = latest.displayName.ifBlank { fallbackAlias(latest.nodeId) }
                                announceLocked { audioCue.playParticipantJoined(alias) }
                            }
                        }
                    }
                    _status.value = _status.value.copy(participants = current)
                }
                delay(PARTICIPANT_POLL_MS)
            }
        }
    }

    private fun fallbackAlias(nodeId: String): String =
        "Node ${nodeId.take(4).uppercase()}"

    private fun announceLocked(action: () -> Unit) {
        if (localAnnouncementPending) queuedAnnouncements.addLast(action) else action()
    }

    private fun scheduleConnectionCue(group: SavedGroup, delaySeconds: Int) {
        announcementJob?.cancel()
        localAnnouncementPending = true
        val groupName = group.groupName.orEmpty()
        val groupId = group.groupId
        announcementJob = scope.launch {
            if (delaySeconds > 0) delay(delaySeconds * 1_000L)
            mutex.withLock {
                if (machine.state.active && activeGroupId == groupId) {
                    localAnnouncementPending = false
                    audioCue.playConnected(groupName)
                    while (queuedAnnouncements.isNotEmpty()) {
                        queuedAnnouncements.removeFirst()()
                    }
                }
            }
        }
    }

    private fun failureDetails(
        triggerAddress: String?,
        extra: Map<String, String>,
    ): Map<String, String> = buildMap {
        put("trigger_configured", (triggerAddress != null).toString())
        put("hands_free_armed", machine.state.armed.toString())
        put("pending_confirmation", (machine.state.pendingConfirmationAddress != null).toString())
        putAll(extra)
    }

    private fun Throwable.toSessionFailure(
        category: String,
        context: String,
        details: Map<String, String>,
    ): SessionFailure = SessionFailure(
        category = category,
        message = "$context: ${javaClass.name}: ${message ?: "(no message)"}",
        stackTrace = stackTraceToString(),
        details = details,
    )

    private suspend fun failStartLocked(triggerAddress: String?) {
        applyLocked(SessionEvent.SessionStartFailed(triggerAddress))
    }

    private fun startTransportsLocked(core: SessionCore) {
        transportStates.clear()
        connectedTransports = emptySet()
        bleFallbackStarted = false
        internetFallbackTriggered = false
        internetPairing?.close()
        internetPairing = null
        startLocalTransportLocked(core, LinkKind.WIFI_DIRECT)
        transportFallbackJob?.cancel()
        transportFallbackJob = scope.launch { runTransportFallback(core) }
    }

    private fun startLocalTransportLocked(core: SessionCore, kind: LinkKind): Boolean {
        val capability = if (kind == LinkKind.WIFI_DIRECT) Capability.WIFI_DIRECT else Capability.BLE_L2CAP
        if (!runtimePermissions.isGranted(capability)) {
            transportStates[kind] = TransportState.PERMISSION_DENIED
            return false
        }
        val adapter = transportFactory.create(kind)
        if (adapter == null) {
            transportStates[kind] = TransportState.UNAVAILABLE
            return false
        }
        transportStates[kind] = TransportState.STARTING
        adapters += adapter
        return try {
            adapter.start(core) { state ->
                scope.launch {
                    mutex.withLock {
                        transportStates[kind] = state
                        if (state == TransportState.UNAVAILABLE || state == TransportState.PERMISSION_DENIED) {
                            maybeStartBleFallbackLocked(core)
                        }
                        publish()
                    }
                }
            }
            true
        } catch (error: Exception) {
            diag("transport ${kind.name} start error=${error.javaClass.name}")
            transportStates[kind] = TransportState.UNAVAILABLE
            false
        }
    }

    private suspend fun runTransportFallback(core: SessionCore) {
        var elapsed = 0L
        while (true) {
            val connected = withContext(ioDispatcher) {
                runCatching { core.connectedLinkKinds() }.getOrDefault(emptySet())
            }
            val internetState = withContext(ioDispatcher) {
                runCatching { core.internetState() }.getOrDefault("none")
            }
            val internetConnected = internetState == "connected"
            val internetActive = internetState != "none"
            val connectedSnapshot = buildSet {
                if (LinkKind.WIFI_DIRECT in connected) add(ConnectionTransport.WIFI_DIRECT)
                if (LinkKind.BLE_L2CAP in connected) add(ConnectionTransport.BLE_L2CAP)
                if (internetConnected) add(ConnectionTransport.INTERNET)
            }
            val localConnected = connected.any { it == LinkKind.WIFI_DIRECT || it == LinkKind.BLE_L2CAP }
            var startInternet = false
            mutex.withLock {
                if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
                if (connectedTransports != connectedSnapshot) {
                    connectedTransports = connectedSnapshot
                    publish()
                }
                if (localConnected && _status.value.transportFallback != null) {
                    _status.value = _status.value.copy(
                        transportFallback = null,
                        internetFallbackOffer = null,
                    )
                    publish()
                }
                if (internetConnected && internetPairing != null) {
                    internetPairing?.close()
                    internetPairing = null
                }
                if (!localConnected) {
                    val wifiState = transportStates[LinkKind.WIFI_DIRECT]
                    maybeStartBleFallbackLocked(
                        core,
                        force = wifiState == TransportState.PERMISSION_DENIED ||
                            wifiState == TransportState.UNAVAILABLE ||
                            elapsed >= LOCAL_BLE_GRACE_MS,
                    )
                    if (
                        elapsed >= LOCAL_INTERNET_FALLBACK_MS &&
                        !internetFallbackTriggered &&
                        !internetActive
                    ) {
                        internetFallbackTriggered = true
                        startInternet = true
                    }
                }
            }
            if (startInternet) {
                startInternetFallback(core)
            }
            delay(FALLBACK_POLL_MS)
            elapsed += FALLBACK_POLL_MS
        }
    }

    private fun maybeStartBleFallbackLocked(core: SessionCore, force: Boolean = true) {
        if (bleFallbackStarted || activeCore !== core) return
        if (!force) return
        bleFallbackStarted = true
        val started = startLocalTransportLocked(core, LinkKind.BLE_L2CAP)
        if (started) {
            _status.value = _status.value.copy(transportFallback = TransportFallback.TO_BLUETOOTH)
            announceLocked { audioCue.playTransportFallback(TransportFallback.TO_BLUETOOTH) }
        }
        publish()
    }

    private suspend fun startInternetFallback(core: SessionCore) {
        val code = withContext(ioDispatcher) {
            runCatching {
                if (core.internetState() != "none") return@runCatching null
                core.startInternetOffer()
            }.getOrNull()
        } ?: return
        mutex.withLock {
            if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
            _status.value = _status.value.copy(
                transportFallback = TransportFallback.TO_INTERNET,
                internetFallbackOffer = code,
            )
            announceLocked { audioCue.playTransportFallback(TransportFallback.TO_INTERNET) }
            internetPairing?.close()
            internetPairing = InternetPairing(
                core = core,
                signalClient = pairingSignalClient,
                initialOfferCode = code,
            ).also { it.start() }
        }
    }

    private companion object {
        const val TRIGGER_SCO_WAIT_MS = 8_000L
        const val PARTICIPANT_POLL_MS = 100L
        const val PARTICIPANT_NAME_GRACE_MS = 2_000L
        const val FALLBACK_POLL_MS = 250L
        const val LOCAL_BLE_GRACE_MS = 8_000L
        const val LOCAL_INTERNET_FALLBACK_MS = 15_000L
    }

    private fun stopSessionLocked() {
        announcementJob?.cancel()
        announcementJob = null
        transportFallbackJob?.cancel()
        transportFallbackJob = null
        participantPollJob?.cancel()
        participantPollJob = null
        participantGraceJobs.values.forEach { it.cancel() }
        participantGraceJobs.clear()
        announcedParticipants.clear()
        queuedAnnouncements.clear()
        localAnnouncementPending = false
        bleFallbackStarted = false
        internetFallbackTriggered = false
        connectedTransports = emptySet()
        internetPairing?.close()
        internetPairing = null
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
        val active = machineState.phase == SessionPhase.ACTIVE
        _status.value = SessionStatus(
            phase = machineState.phase,
            activeTriggerAddress = machineState.activeTriggerAddress,
            activeGroupId = activeGroupId,
            muted = machineState.muted,
            pendingConfirmationAddress = machineState.pendingConfirmationAddress,
            transportStates = transportStates.toMap(),
            participants = if (active) _status.value.participants else emptyList(),
            transportFallback = if (active) _status.value.transportFallback else null,
            internetFallbackOffer = if (active) _status.value.internetFallbackOffer else null,
            connectedTransports = if (active) connectedTransports else emptySet(),
        )
    }
}
