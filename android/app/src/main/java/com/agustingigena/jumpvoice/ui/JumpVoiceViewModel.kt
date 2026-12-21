package com.agustingigena.jumpvoice.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.BuildConfig
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.ChainSettings
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.GroupInviteCodec
import com.agustingigena.jumpvoice.data.MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.MAX_EXTRA_LATENCY_MS
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.SessionPhase
import com.agustingigena.jumpvoice.session.SessionStatus
import com.agustingigena.jumpvoice.session.TransportFallback
import com.agustingigena.jumpvoice.updater.AvailableUpdate
import com.agustingigena.jumpvoice.updater.InstallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppState(
    val loading: Boolean = true,
    val onboarded: Boolean = false,
    val displayName: String = "",
    val preset: AudioPreset = AudioPreset.BALANCED,
    val bufferMs: Int = 20,
    val groupId: String? = null,
    val inviteCode: String? = null,
    val groupName: String? = null,
    val groupHistory: List<SavedGroup> = emptyList(),
    val error: String? = null,
    val errorReportConsent: ErrorReportConsent = ErrorReportConsent.UNSET,
    val errorConsentPromptPending: Boolean = false,
    val notice: String? = null,
    val transportNotice: String? = null,
    val openInternetP2p: Boolean = false,
    val audioSettings: AudioSettings = AudioSettings(),
    val session: SessionStatus = SessionStatus(),
    val triggers: List<BluetoothTrigger> = emptyList(),
    val bondedDevices: List<Pair<String, String>> = emptyList(),
    val permissions: List<CapabilityState> = emptyList(),
    val armMissingPermissions: List<String> = emptyList(),
    val audioCaptureEnabled: Boolean = false,
    val handsFreeArmed: Boolean = false,
    val tapConfirmationAddress: String? = null,
    val internetOfferCode: String? = null,
    val lastFallbackOfferCode: String? = null,
    val internetAnswerCode: String? = null,
    val internetState: String = "none",
    val internetBusy: Boolean = false,
    val updaterEnabled: Boolean = true,
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val updateChecking: Boolean = false,
    val availableUpdate: AvailableUpdate? = null,
    val updateDownloading: Boolean = false,
    val updateReady: Boolean = false,
    val updateError: String? = null,
    val updateMessage: String? = null,
)

class JumpVoiceViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JumpVoiceApplication).container
    private val store = container.settingsStore
    private val consentStore = container.errorReportConsentStore
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()
    private var downloadedUpdateFile: java.io.File? = null

    init {
        _state.update {
            it.copy(
                errorReportConsent = consentStore.consent,
                errorConsentPromptPending = consentStore.hasPendingPrompt(),
            )
        }
        viewModelScope.launch {
            store.settings.collect { stored ->
                _state.update {
                    it.copy(
                        loading = false,
                        onboarded = stored.onboarded,
                        displayName = stored.displayName,
                        preset = stored.preset,
                        bufferMs = stored.bufferMs,
                        groupId = stored.groupId,
                        inviteCode = stored.inviteCode,
                        groupName = stored.groupName ?: if (stored.inviteCode != null) {
                            getApplication<Application>().getString(R.string.default_group_name)
                        } else {
                            null
                        },
                        groupHistory = stored.groupHistory,
                        audioSettings = stored.audioSettings,
                    )
                }
            }
        }
        viewModelScope.launch {
            container.sessionController.status.collect { status ->
                val app = getApplication<Application>()
                val fallbackNotice = when (status.transportFallback) {
                    TransportFallback.TO_BLUETOOTH -> app.getString(R.string.fallback_to_bluetooth)
                    TransportFallback.TO_INTERNET -> app.getString(R.string.fallback_to_internet)
                    null -> null
                }
                _state.update { current ->
                    if (status.phase == SessionPhase.ACTIVE) {
                        val enteredGroup = current.session.phase != SessionPhase.ACTIVE
                        val groupName = current.groupName
                            ?: app.getString(R.string.default_group_name)
                        val fallbackOffer = status.internetFallbackOffer
                        val newFallbackOffer = fallbackOffer != null && fallbackOffer != current.lastFallbackOfferCode
                        current.copy(
                            session = status,
                            notice = if (enteredGroup) {
                                app.getString(R.string.group_entered, groupName)
                            } else {
                                current.notice
                            },
                            transportNotice = fallbackNotice,
                            lastFallbackOfferCode = if (newFallbackOffer) {
                                fallbackOffer
                            } else {
                                current.lastFallbackOfferCode
                            },
                            internetOfferCode = if (newFallbackOffer) fallbackOffer else current.internetOfferCode,
                            openInternetP2p = newFallbackOffer || current.openInternetP2p,
                        )
                    } else {
                        current.copy(
                            session = status,
                            transportNotice = null,
                            openInternetP2p = false,
                            lastFallbackOfferCode = null,
                            internetOfferCode = null,
                            internetAnswerCode = null,
                            internetState = "none",
                            internetBusy = false,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            container.triggerRepository.triggers.collect { triggers -> _state.update { it.copy(triggers = triggers) } }
        }
        viewModelScope.launch {
            container.triggerRepository.handsFreeArmed.collect { armed -> _state.update { it.copy(handsFreeArmed = armed) } }
        }
        viewModelScope.launch {
            container.intentBus.pendingConfirmation.collect { address ->
                _state.update { it.copy(tapConfirmationAddress = address) }
            }
        }
        val updater = container.appUpdater
        _state.update {
            it.copy(
                updaterEnabled = updater.enabled,
                currentVersion = updater.currentVersion,
            )
        }
        if (updater.enabled) checkForUpdates(manual = false)
        refreshPermissions()
    }

    fun checkForUpdates(manual: Boolean = false) {
        val updater = container.appUpdater
        if (!updater.enabled) return
        if (_state.value.updateChecking || _state.value.updateDownloading) return
        viewModelScope.launch {
            _state.update { it.copy(updateChecking = true, updateError = null, updateMessage = null) }
            try {
                val update = updater.checkForUpdate()
                downloadedUpdateFile = null
                _state.update {
                    it.copy(
                        updateChecking = false,
                        availableUpdate = update,
                        updateReady = false,
                        updateMessage = if (update == null && manual) {
                            getApplication<Application>().getString(R.string.update_up_to_date)
                        } else {
                            null
                        },
                    )
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        updateChecking = false,
                        updateError = if (manual) {
                            getApplication<Application>().getString(R.string.update_error)
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val update = _state.value.availableUpdate ?: return
        if (_state.value.updateDownloading) return
        viewModelScope.launch {
            _state.update { it.copy(updateDownloading = true, updateError = null, updateMessage = null) }
            try {
                val file = container.appUpdater.download(update)
                downloadedUpdateFile = file
                _state.update { it.copy(updateDownloading = false, updateReady = true) }
                installDownloadedUpdate()
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        updateDownloading = false,
                        updateError = getApplication<Application>().getString(R.string.update_error),
                    )
                }
            }
        }
    }

    fun installDownloadedUpdate() {
        val file = downloadedUpdateFile ?: return
        _state.update { it.copy(updateError = null) }
        when (container.appUpdater.install(file)) {
            InstallResult.STARTED -> _state.update { it.copy(updateMessage = null) }
            InstallResult.PERMISSION_REQUIRED -> _state.update {
                it.copy(updateError = getApplication<Application>().getString(R.string.update_permission_needed))
            }
            InstallResult.FAILED -> _state.update {
                it.copy(updateError = getApplication<Application>().getString(R.string.update_error))
            }
        }
    }

    fun completeOnboarding(name: String, preset: AudioPreset) {
        val trimmedName = name.trim()
        viewModelScope.launch {
            store.saveOnboarding(trimmedName, preset)
            _state.update { it.copy(onboarded = true, displayName = trimmedName, preset = preset) }
        }
    }

    fun setPreset(preset: AudioPreset) {
        viewModelScope.launch {
            store.setPreset(preset)
            _state.update { it.copy(preset = preset) }
        }
    }

    fun setBufferMs(bufferMs: Int) {
        viewModelScope.launch {
            store.setBufferMs(bufferMs)
            _state.update { it.copy(bufferMs = bufferMs) }
        }
    }

    fun setExtraLatencyMs(extraLatencyMs: Int) {
        updateAudioSettings {
            it.copy(extraLatencyMs = extraLatencyMs.coerceIn(0, MAX_EXTRA_LATENCY_MS))
        }
    }

    fun setConnectionAnnounceDelaySeconds(seconds: Int) {
        updateAudioSettings {
            it.copy(
                connectionAnnounceDelaySeconds =
                    seconds.coerceIn(0, MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS),
            )
        }
    }

    fun setMicChain(chain: ChainSettings) {
        updateAudioSettings { it.copy(micChain = chain) }
    }

    fun setPlaybackChain(chain: ChainSettings) {
        updateAudioSettings { it.copy(playbackChain = chain) }
    }

    fun resetAudioSettings() {
        updateAudioSettings { AudioSettings() }
    }

    private fun updateAudioSettings(transform: (AudioSettings) -> AudioSettings) {
        viewModelScope.launch {
            val updated = transform(_state.value.audioSettings)
            store.setAudioSettings(updated)
            _state.update { it.copy(audioSettings = updated) }
        }
    }

     fun clearMessages() = _state.update { it.copy(error = null, notice = null) }

    fun setErrorReportConsent(consent: ErrorReportConsent) {
        consentStore.set(consent)
        _state.update {
            it.copy(
                errorReportConsent = consent,
                errorConsentPromptPending = false,
            )
        }
    }

    fun refreshErrorConsentPrompt() {
        _state.update {
            it.copy(
                errorReportConsent = consentStore.consent,
                errorConsentPromptPending = consentStore.hasPendingPrompt(),
            )
        }
    }

    fun refreshPermissions() {
        val states = Capability.entries.map { container.runtimePermissions.state(it) }
        _state.update {
            it.copy(
                permissions = states,
                armMissingPermissions = container.runtimePermissions.missingForArming(),
                audioCaptureEnabled = states.firstOrNull { state -> state.capability == Capability.AUDIO_CAPTURE }?.enabled == true,
            )
        }
    }

    fun refreshBondedDevices() {
        viewModelScope.launch {
            val devices = withContext(Dispatchers.IO) { container.pairedDeviceSource.bondedDevices() }
            _state.update { it.copy(bondedDevices = devices) }
        }
    }

    fun armHandsFree() {
        viewModelScope.launch { armHandsFreeAndStart() }
    }

    private suspend fun armHandsFreeAndStart() {
        when (val result = container.sessionController.armHandsFree()) {
            ArmResult.Armed -> {
                refreshPermissions()
                startConnectedHandsFreeTrigger()
            }
            is ArmResult.MissingPermissions -> {
                refreshPermissions()
                _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_arm_permissions)) }
            }
        }
    }

    private suspend fun startConnectedHandsFreeTrigger() {
        val connected = container.triggerRepository.triggers.first().firstOrNull { trigger ->
            trigger.enabled &&
                trigger.autoStartMode == AutoStartMode.HANDS_FREE &&
                container.pairedDeviceSource.isConnected(trigger.deviceAddress)
        } ?: return
        container.sessionController.onTriggerConnected(connected.deviceAddress)
    }

    fun disarm() {
        viewModelScope.launch { container.sessionController.disarm() }
    }

    fun startSession() {
        viewModelScope.launch {
            if (!container.sessionController.startManualSession()) {
                _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_session_start)) }
            }
        }
    }

    fun stopSession() {
        viewModelScope.launch { container.sessionController.stopSession() }
    }

    fun toggleMute() {
        viewModelScope.launch { container.sessionController.toggleMute() }
    }

    fun refreshInternetState() {
        viewModelScope.launch {
            val state = runCatching { container.sessionController.internetState() }.getOrDefault("none")
            _state.update { it.copy(internetState = state) }
        }
    }

    fun startInternetOffer() {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    internetBusy = true,
                    internetOfferCode = null,
                    internetAnswerCode = null,
                    error = null,
                )
            }
            try {
                val code = container.sessionController.startInternetOffer()
                _state.update { it.copy(internetBusy = false, internetOfferCode = code) }
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        internetBusy = false,
                        error = getApplication<Application>().getString(R.string.error_internet),
                    )
                }
            }
        }
    }

    fun acceptInternetOffer(offerCode: String) {
        val trimmed = offerCode.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    internetBusy = true,
                    internetOfferCode = null,
                    internetAnswerCode = null,
                    error = null,
                )
            }
            try {
                val code = container.sessionController.acceptInternetOffer(trimmed)
                _state.update { it.copy(internetBusy = false, internetAnswerCode = code) }
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        internetBusy = false,
                        error = getApplication<Application>().getString(R.string.error_internet),
                    )
                }
            }
        }
    }

    fun acceptInternetAnswer(answerCode: String) {
        val trimmed = answerCode.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(internetBusy = true, error = null) }
            try {
                container.sessionController.acceptInternetAnswer(trimmed)
                _state.update { it.copy(internetBusy = false) }
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        internetBusy = false,
                        error = getApplication<Application>().getString(R.string.error_internet),
                    )
                }
            }
        }
    }

    fun clearInternetCodes() {
        _state.update {
            it.copy(internetOfferCode = null, internetAnswerCode = null, error = null)
        }
    }

    fun consumeInternetFallbackOpen() {
        _state.update { it.copy(openInternetP2p = false) }
    }

    fun acceptPendingConfirmation() {
        val address = _state.value.tapConfirmationAddress ?: return
        if (!_state.value.audioCaptureEnabled) return
        viewModelScope.launch {
            when (container.sessionController.confirmTrigger(address)) {
                ConfirmResult.STARTED -> container.intentBus.consumeConfirmation()
                ConfirmResult.MISSING_MICROPHONE -> refreshPermissions()
                ConfirmResult.TRIGGER_UNAVAILABLE -> {
                    container.intentBus.consumeConfirmation()
                    _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_trigger_unavailable)) }
                }
            }
        }
    }

    fun upsertTrigger(trigger: BluetoothTrigger) {
        viewModelScope.launch {
            container.triggerRepository.upsert(trigger)
            if (trigger.enabled && trigger.autoStartMode == AutoStartMode.HANDS_FREE) {
                armHandsFreeAndStart()
            }
        }
    }

    fun removeTrigger(address: String) {
        viewModelScope.launch { container.triggerRepository.remove(address) }
    }

    fun createGroup(name: String) {
        viewModelScope.launch {
            val groupName = name.trim().ifBlank {
                getApplication<Application>().getString(R.string.default_group_name)
            }
            _state.update { it.copy(error = null, notice = null) }
            try {
                val info = withContext(Dispatchers.IO) { com.agustingigena.jumpvoice.core.generateInvite() }
                store.saveGroup(info.code, info.groupId, groupName)
                _state.update {
                    it.copy(
                        groupId = info.groupId,
                        inviteCode = info.code,
                        groupName = groupName,
                        notice = getApplication<Application>().getString(R.string.group_entered, groupName),
                    )
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(error = getApplication<Application>().getString(R.string.error_random))
                }
            }
        }
    }

    fun joinGroup(code: String) {
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            try {
                val (inviteCode, sharedName) = GroupInviteCodec.decode(code)
                val info = withContext(Dispatchers.IO) { com.agustingigena.jumpvoice.core.parseInvite(inviteCode) }
                val groupName = sharedName ?: getApplication<Application>().getString(R.string.default_group_name)
                store.saveGroup(info.code, info.groupId, groupName)
                _state.update {
                    it.copy(
                        groupId = info.groupId,
                        inviteCode = info.code,
                        groupName = groupName,
                        notice = getApplication<Application>().getString(R.string.group_entered, groupName),
                    )
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(error = getApplication<Application>().getString(R.string.error_invalid_invite))
                }
            }
        }
    }

    fun leaveGroup() {
        viewModelScope.launch {
            store.clearGroup()
            _state.update { it.copy(groupId = null, inviteCode = null, groupName = null, error = null, notice = null) }
        }
    }

    fun selectHistoryGroup(groupId: String) {
        if (_state.value.session.phase == SessionPhase.ACTIVE) {
            _state.update {
                it.copy(
                    error = getApplication<Application>().getString(R.string.group_history_blocked),
                )
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            val selected = store.selectGroup(groupId)
            if (selected == null) {
                _state.update {
                    it.copy(
                        error = getApplication<Application>().getString(R.string.group_history_error),
                    )
                }
                return@launch
            }
            val name = selected.groupName?.takeIf { it.isNotBlank() }
                ?: getApplication<Application>().getString(R.string.default_group_name)
            _state.update {
                it.copy(
                    groupId = selected.groupId,
                    inviteCode = selected.inviteCode,
                    groupName = name,
                    notice = getApplication<Application>().getString(R.string.group_entered, name),
                )
            }
        }
    }

    fun removeHistoryGroup(groupId: String) {
        if (_state.value.session.phase == SessionPhase.ACTIVE && groupId == _state.value.groupId) {
            _state.update {
                it.copy(
                    error = getApplication<Application>().getString(R.string.group_history_blocked),
                )
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            store.removeGroup(groupId)
        }
    }
}
