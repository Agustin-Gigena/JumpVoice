package com.agustingigena.jumpvoice.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.core.generateInvite
import com.agustingigena.jumpvoice.core.parseInvite
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.ChainSettings
import com.agustingigena.jumpvoice.data.MAX_EXTRA_LATENCY_MS
import com.agustingigena.jumpvoice.data.SettingsStore
import com.agustingigena.jumpvoice.data.TransportPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val error: String? = null,
    val notice: String? = null,
    val audioSettings: AudioSettings = AudioSettings(),
    val transportPreference: TransportPreference = TransportPreference.WIFI_DIRECT,
)

class JumpVoiceViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    init {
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
                        audioSettings = stored.audioSettings,
                        transportPreference = stored.transportPreference,
                    )
                }
            }
        }
    }

    fun completeOnboarding(name: String, preset: AudioPreset) {
        val trimmedName = name.trim()
        viewModelScope.launch {
            store.saveOnboarding(trimmedName, preset)
            _state.update {
                it.copy(onboarded = true, displayName = trimmedName, preset = preset)
            }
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

    fun setTransportPreference(preference: TransportPreference) {
        viewModelScope.launch {
            store.setTransportPreference(preference)
            _state.update { it.copy(transportPreference = preference) }
        }
    }

    fun setExtraLatencyMs(extraLatencyMs: Int) {
        updateAudioSettings {
            it.copy(extraLatencyMs = extraLatencyMs.coerceIn(0, MAX_EXTRA_LATENCY_MS))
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

    fun clearMessages() {
        _state.update { it.copy(error = null, notice = null) }
    }

    fun createGroup() {
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            try {
                val info = withContext(Dispatchers.IO) { generateInvite() }
                store.saveGroup(info.code, info.groupId)
                _state.update {
                    it.copy(
                        groupId = info.groupId,
                        inviteCode = info.code,
                        notice = getApplication<Application>().getString(R.string.group_created),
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
                val info = withContext(Dispatchers.IO) { parseInvite(code) }
                store.saveGroup(info.code, info.groupId)
                _state.update {
                    it.copy(groupId = info.groupId, inviteCode = info.code)
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        error = getApplication<Application>().getString(R.string.error_invalid_invite),
                    )
                }
            }
        }
    }

    fun leaveGroup() {
        viewModelScope.launch {
            store.clearGroup()
            _state.update { it.copy(groupId = null, inviteCode = null, error = null, notice = null) }
        }
    }
}
