package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.jumpVoiceDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jumpvoice_settings",
)

data class StoredSettings(
    val onboarded: Boolean,
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
    val groupId: String?,
    val inviteCode: String?,
    val groupName: String? = null,
    val audioSettings: AudioSettings,
    val premiumOwned: Boolean = false,
    val groupHistory: List<SavedGroup> = emptyList(),
    val audioTestDone: Boolean = false,
    val calibratedDevices: Set<String> = emptySet(),
    val pendingAudioTestDevice: String? = null,
)

class SettingsStore(
    private val context: Context,
    private val cipher: GroupCipher = GroupCipher(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    val settings: Flow<StoredSettings> = context.jumpVoiceDataStore.data.map { preferences ->
        val inviteCode = preferences[Keys.INVITE]?.let(cipher::decrypt)
        val groupId = if (inviteCode != null) preferences[Keys.GROUP_ID] else null
        val groupName = if (inviteCode != null) preferences[Keys.GROUP_NAME] else null
        val currentGroup = if (groupId != null && inviteCode != null) {
            SavedGroup(groupId, inviteCode, groupName)
        } else {
            null
        }
        val history = GroupHistoryCodec.withCurrent(
            GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt),
            currentGroup,
        )
        StoredSettings(
            onboarded = preferences[Keys.ONBOARDED] ?: false,
            displayName = preferences[Keys.DISPLAY_NAME].orEmpty(),
            preset = AudioPreset.fromStorage(preferences[Keys.PRESET]),
            bufferMs = preferences[Keys.BUFFER_MS] ?: DEFAULT_BUFFER_MS,
            groupId = groupId,
            inviteCode = inviteCode,
            groupName = groupName,
            audioSettings = preferences.readAudioSettings(null),
            premiumOwned = preferences[Keys.PREMIUM_OWNED] ?: false,
            groupHistory = history,
            audioTestDone = preferences[Keys.AUDIO_TEST_DONE] ?: false,
            calibratedDevices = preferences[Keys.AUDIO_TESTED_DEVICES] ?: emptySet(),
            pendingAudioTestDevice = preferences[Keys.PENDING_AUDIO_TEST_DEVICE],
        )
    }

    suspend fun saveOnboarding(name: String, preset: AudioPreset) {
        context.jumpVoiceDataStore.edit { preferences ->
            preferences[Keys.ONBOARDED] = true
            preferences[Keys.DISPLAY_NAME] = name
            preferences[Keys.PRESET] = preset.name
            if (preferences[Keys.BUFFER_MS] == null) {
                preferences[Keys.BUFFER_MS] = DEFAULT_BUFFER_MS
            }
        }
    }

    suspend fun setPreset(preset: AudioPreset) {
        context.jumpVoiceDataStore.edit { it[Keys.PRESET] = preset.name }
    }

    suspend fun setBufferMs(bufferMs: Int) {
        val clamped = bufferMs.coerceIn(MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS)
        context.jumpVoiceDataStore.edit { it[Keys.BUFFER_MS] = clamped }
    }

    suspend fun audioSettingsFor(deviceAddress: String?): AudioSettings {
        val prefix = profilePrefix(deviceAddress)
        return context.jumpVoiceDataStore.data.first().readAudioSettings(prefix)
    }

    suspend fun setAudioSettings(settings: AudioSettings, deviceAddress: String? = null) {
        val prefix = profilePrefix(deviceAddress)
        context.jumpVoiceDataStore.edit { preferences ->
            if (prefix == null) {
                preferences[Keys.EXTRA_LATENCY_MS] =
                    settings.extraLatencyMs.coerceIn(0, MAX_EXTRA_LATENCY_MS)
                preferences[Keys.CONNECTION_ANNOUNCE_DELAY_SECONDS] =
                    settings.connectionAnnounceDelaySeconds.coerceIn(
                        0,
                        MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS,
                    )
                preferences.writeChain(CHAIN_MIC, settings.micChain)
                preferences.writeChain(CHAIN_PLAYBACK, settings.playbackChain)
            } else {
                preferences[intPreferencesKey("${prefix}_extra_latency_ms")] =
                    settings.extraLatencyMs.coerceIn(0, MAX_EXTRA_LATENCY_MS)
                preferences[intPreferencesKey("${prefix}_connection_announce_delay_seconds")] =
                    settings.connectionAnnounceDelaySeconds.coerceIn(
                        0,
                        MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS,
                    )
                preferences.writeChain("${prefix}_mic", settings.micChain)
                preferences.writeChain("${prefix}_playback", settings.playbackChain)
            }
        }
    }

    suspend fun setPremiumOwned(owned: Boolean) {
        context.jumpVoiceDataStore.edit { it[Keys.PREMIUM_OWNED] = owned }
    }

    suspend fun markPendingAudioTestDevice(address: String) {
        val key = address.trim().uppercase()
        if (key.isEmpty()) return
        context.jumpVoiceDataStore.edit { preferences ->
            val tested = preferences[Keys.AUDIO_TESTED_DEVICES] ?: emptySet()
            if (key !in tested) preferences[Keys.PENDING_AUDIO_TEST_DEVICE] = key
        }
    }

    suspend fun markAudioTestDone(deviceAddress: String? = null) {
        val key = deviceAddress?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        context.jumpVoiceDataStore.edit { preferences ->
            preferences[Keys.AUDIO_TEST_DONE] = true
            if (key != null) {
                val tested = preferences[Keys.AUDIO_TESTED_DEVICES] ?: emptySet()
                preferences[Keys.AUDIO_TESTED_DEVICES] = tested + key
            }
            val pending = preferences[Keys.PENDING_AUDIO_TEST_DEVICE]?.uppercase()
            if (key == null || pending == key) {
                preferences.remove(Keys.PENDING_AUDIO_TEST_DEVICE)
            }
        }
    }

    suspend fun saveGroup(inviteCode: String, groupId: String, groupName: String? = null) {
        val encryptedInvite = cipher.encrypt(inviteCode)
        context.jumpVoiceDataStore.edit { preferences ->
            val previousInvite = preferences[Keys.INVITE]?.let(cipher::decrypt)
            val previousId = preferences[Keys.GROUP_ID]
            val previousName = preferences[Keys.GROUP_NAME]
            val previousCurrent = if (previousId != null && previousInvite != null) {
                SavedGroup(previousId, previousInvite, previousName)
            } else {
                null
            }
            val history = GroupHistoryCodec.withCurrent(
                GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt),
                previousCurrent,
            )
            val updatedHistory = GroupHistoryCodec.upsert(
                history,
                SavedGroup(groupId, inviteCode, groupName, now()),
            )
            preferences[Keys.INVITE] = encryptedInvite
            preferences[Keys.GROUP_ID] = groupId
            if (groupName != null) {
                preferences[Keys.GROUP_NAME] = groupName
            } else {
                preferences.remove(Keys.GROUP_NAME)
            }
            preferences[Keys.GROUP_HISTORY] = GroupHistoryCodec.encode(
                updatedHistory,
                cipher::encrypt,
            )
        }
    }

    suspend fun clearGroup() {
        context.jumpVoiceDataStore.edit { preferences ->
            val inviteCode = preferences[Keys.INVITE]?.let(cipher::decrypt)
            val groupId = preferences[Keys.GROUP_ID]
            val groupName = preferences[Keys.GROUP_NAME]
            if (groupId != null && inviteCode != null) {
                val current = SavedGroup(groupId, inviteCode, groupName)
                val history = GroupHistoryCodec.withCurrent(
                    GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt),
                    current,
                )
                val updated = GroupHistoryCodec.upsert(
                    history,
                    current.copy(lastUsedAt = now()),
                )
                preferences[Keys.GROUP_HISTORY] = GroupHistoryCodec.encode(
                    updated,
                    cipher::encrypt,
                )
            }
            preferences.remove(Keys.INVITE)
            preferences.remove(Keys.GROUP_ID)
            preferences.remove(Keys.GROUP_NAME)
        }
    }

    suspend fun selectGroup(groupId: String): SavedGroup? {
        var selected: SavedGroup? = null
        context.jumpVoiceDataStore.edit { preferences ->
            val history = GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt)
            val entry = history.firstOrNull { it.groupId == groupId } ?: return@edit
            val updated = entry.copy(lastUsedAt = now())
            selected = updated
            preferences[Keys.INVITE] = cipher.encrypt(updated.inviteCode)
            preferences[Keys.GROUP_ID] = updated.groupId
            if (!updated.groupName.isNullOrBlank()) {
                preferences[Keys.GROUP_NAME] = updated.groupName
            } else {
                preferences.remove(Keys.GROUP_NAME)
            }
            preferences[Keys.GROUP_HISTORY] = GroupHistoryCodec.encode(
                GroupHistoryCodec.upsert(history, updated),
                cipher::encrypt,
            )
        }
        return selected
    }

    suspend fun removeGroup(groupId: String) {
        context.jumpVoiceDataStore.edit { preferences ->
            val history = GroupHistoryCodec.decode(preferences[Keys.GROUP_HISTORY], cipher::decrypt)
            preferences[Keys.GROUP_HISTORY] = GroupHistoryCodec.encode(
                history.filterNot { it.groupId == groupId },
                cipher::encrypt,
            )
            if (preferences[Keys.GROUP_ID] == groupId) {
                preferences.remove(Keys.INVITE)
                preferences.remove(Keys.GROUP_ID)
                preferences.remove(Keys.GROUP_NAME)
            }
        }
    }

    private fun Preferences.readAudioSettings(prefix: String?): AudioSettings {
        val extraLatencyKey = if (prefix == null) {
            Keys.EXTRA_LATENCY_MS
        } else {
            intPreferencesKey("${prefix}_extra_latency_ms")
        }
        val announceKey = if (prefix == null) {
            Keys.CONNECTION_ANNOUNCE_DELAY_SECONDS
        } else {
            intPreferencesKey("${prefix}_connection_announce_delay_seconds")
        }
        val micPrefix = if (prefix == null) CHAIN_MIC else "${prefix}_mic"
        val playbackPrefix = if (prefix == null) CHAIN_PLAYBACK else "${prefix}_playback"
        return AudioSettings(
            extraLatencyMs = (this[extraLatencyKey] ?: 0)
                .coerceIn(0, MAX_EXTRA_LATENCY_MS),
            connectionAnnounceDelaySeconds = (
                this[announceKey] ?: DEFAULT_CONNECTION_ANNOUNCE_DELAY_SECONDS
                ).coerceIn(0, MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS),
            micChain = readChain(micPrefix),
            playbackChain = readChain(playbackPrefix),
        )
    }

    private fun profilePrefix(deviceAddress: String?): String? {
        val normalized = deviceAddress
            ?.trim()
            ?.uppercase()
            ?.replace(':', '_')
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return "audio_dev_$normalized"
    }

    private fun Preferences.readChain(prefix: String): ChainSettings {
        val bandCount = (this[intPreferencesKey("${prefix}_eq_band_count")] ?: 3)
            .coerceIn(1, MAX_EQ_BANDS)
        val defaults = defaultEqBands()
        val bands = (0 until bandCount).map { index ->
            val fallback = defaults.getOrNull(index) ?: EqBand()
            EqBand(
                frequencyHz = this[floatPreferencesKey("${prefix}_eq_${index}_frequency_hz")]
                    ?: fallback.frequencyHz,
                q = this[floatPreferencesKey("${prefix}_eq_${index}_q")] ?: fallback.q,
                gainDb = this[floatPreferencesKey("${prefix}_eq_${index}_gain_db")]
                    ?: fallback.gainDb,
            )
        }
        return ChainSettings(
            gainDb = this[floatPreferencesKey("${prefix}_gain_db")] ?: 0f,
            noiseSuppressionEnabled = this[
                booleanPreferencesKey("${prefix}_noise_suppression")
            ] ?: false,
            gateEnabled = this[booleanPreferencesKey("${prefix}_gate_enabled")] ?: false,
            gateThresholdDb = this[floatPreferencesKey("${prefix}_gate_threshold_db")]
                ?: -45f,
            gateAttackMs = this[floatPreferencesKey("${prefix}_gate_attack_ms")] ?: 2f,
            gateReleaseMs = this[floatPreferencesKey("${prefix}_gate_release_ms")] ?: 100f,
            eqEnabled = this[booleanPreferencesKey("${prefix}_eq_enabled")] ?: true,
            eqBands = bands,
            compressorEnabled = this[booleanPreferencesKey("${prefix}_compressor_enabled")]
                ?: false,
            compressorThresholdDb = this[
                floatPreferencesKey("${prefix}_compressor_threshold_db")
            ] ?: -18f,
            compressorRatio = this[floatPreferencesKey("${prefix}_compressor_ratio")] ?: 3f,
            compressorAttackMs = this[floatPreferencesKey("${prefix}_compressor_attack_ms")]
                ?: 10f,
            compressorReleaseMs = this[floatPreferencesKey("${prefix}_compressor_release_ms")]
                ?: 120f,
            compressorMakeupDb = this[floatPreferencesKey("${prefix}_compressor_makeup_db")]
                ?: 0f,
            limiterEnabled = this[booleanPreferencesKey("${prefix}_limiter_enabled")] ?: true,
            limiterCeilingDb = this[floatPreferencesKey("${prefix}_limiter_ceiling_db")]
                ?: -1f,
            limiterReleaseMs = this[floatPreferencesKey("${prefix}_limiter_release_ms")]
                ?: 50f,
        )
    }

    private fun MutablePreferences.writeChain(prefix: String, chain: ChainSettings) {
        this[floatPreferencesKey("${prefix}_gain_db")] = chain.gainDb
        this[booleanPreferencesKey("${prefix}_noise_suppression")] =
            chain.noiseSuppressionEnabled
        this[booleanPreferencesKey("${prefix}_gate_enabled")] = chain.gateEnabled
        this[floatPreferencesKey("${prefix}_gate_threshold_db")] = chain.gateThresholdDb
        this[floatPreferencesKey("${prefix}_gate_attack_ms")] = chain.gateAttackMs
        this[floatPreferencesKey("${prefix}_gate_release_ms")] = chain.gateReleaseMs
        this[booleanPreferencesKey("${prefix}_eq_enabled")] = chain.eqEnabled
        val bands = chain.eqBands.take(MAX_EQ_BANDS)
        this[intPreferencesKey("${prefix}_eq_band_count")] = bands.size
        bands.forEachIndexed { index, band ->
            this[floatPreferencesKey("${prefix}_eq_${index}_frequency_hz")] =
                band.frequencyHz
            this[floatPreferencesKey("${prefix}_eq_${index}_q")] = band.q
            this[floatPreferencesKey("${prefix}_eq_${index}_gain_db")] = band.gainDb
        }
        this[booleanPreferencesKey("${prefix}_compressor_enabled")] =
            chain.compressorEnabled
        this[floatPreferencesKey("${prefix}_compressor_threshold_db")] =
            chain.compressorThresholdDb
        this[floatPreferencesKey("${prefix}_compressor_ratio")] = chain.compressorRatio
        this[floatPreferencesKey("${prefix}_compressor_attack_ms")] =
            chain.compressorAttackMs
        this[floatPreferencesKey("${prefix}_compressor_release_ms")] =
            chain.compressorReleaseMs
        this[floatPreferencesKey("${prefix}_compressor_makeup_db")] =
            chain.compressorMakeupDb
        this[booleanPreferencesKey("${prefix}_limiter_enabled")] = chain.limiterEnabled
        this[floatPreferencesKey("${prefix}_limiter_ceiling_db")] = chain.limiterCeilingDb
        this[floatPreferencesKey("${prefix}_limiter_release_ms")] = chain.limiterReleaseMs
    }

    private object Keys {
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val PRESET = stringPreferencesKey("audio_preset")
        val BUFFER_MS = intPreferencesKey("buffer_ms")
        val INVITE = stringPreferencesKey("invite_encrypted")
        val GROUP_ID = stringPreferencesKey("group_id")
        val GROUP_NAME = stringPreferencesKey("group_name")
        val GROUP_HISTORY = stringPreferencesKey("group_history")
        val EXTRA_LATENCY_MS = intPreferencesKey("audio_extra_latency_ms")
        val CONNECTION_ANNOUNCE_DELAY_SECONDS = intPreferencesKey("audio_connection_announce_delay_seconds")
        val PREMIUM_OWNED = booleanPreferencesKey("premium_owned")
        val AUDIO_TEST_DONE = booleanPreferencesKey("audio_test_done")
        val AUDIO_TESTED_DEVICES = stringSetPreferencesKey("audio_tested_devices")
        val PENDING_AUDIO_TEST_DEVICE = stringPreferencesKey("pending_audio_test_device")
    }

    private companion object {
        const val DEFAULT_BUFFER_MS = 20
        const val CHAIN_MIC = "audio_mic"
        const val CHAIN_PLAYBACK = "audio_playback"
    }
}
