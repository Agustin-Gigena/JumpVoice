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
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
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
    val transportPreference: TransportPreference,
    val premiumOwned: Boolean = false,
)

class SettingsStore(
    private val context: Context,
    private val cipher: GroupCipher = GroupCipher(),
) {
    val settings: Flow<StoredSettings> = context.jumpVoiceDataStore.data.map { preferences ->
        val inviteCode = preferences[Keys.INVITE]?.let(cipher::decrypt)
        StoredSettings(
            onboarded = preferences[Keys.ONBOARDED] ?: false,
            displayName = preferences[Keys.DISPLAY_NAME].orEmpty(),
            preset = AudioPreset.fromStorage(preferences[Keys.PRESET]),
            bufferMs = preferences[Keys.BUFFER_MS] ?: DEFAULT_BUFFER_MS,
            groupId = if (inviteCode != null) preferences[Keys.GROUP_ID] else null,
            inviteCode = inviteCode,
            groupName = if (inviteCode != null) preferences[Keys.GROUP_NAME] else null,
            audioSettings = AudioSettings(
                extraLatencyMs = preferences[Keys.EXTRA_LATENCY_MS] ?: 0,
                connectionAnnounceDelaySeconds = (
                    preferences[Keys.CONNECTION_ANNOUNCE_DELAY_SECONDS]
                        ?: DEFAULT_CONNECTION_ANNOUNCE_DELAY_SECONDS
                    ).coerceIn(0, MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS),
                micChain = preferences.readChain(CHAIN_MIC),
                playbackChain = preferences.readChain(CHAIN_PLAYBACK),
            ),
            transportPreference = TransportPreference.fromStorage(
                preferences[Keys.TRANSPORT_PREFERENCE],
            ),
            premiumOwned = preferences[Keys.PREMIUM_OWNED] ?: false,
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

    suspend fun setAudioSettings(settings: AudioSettings) {
        context.jumpVoiceDataStore.edit { preferences ->
            preferences[Keys.EXTRA_LATENCY_MS] =
                settings.extraLatencyMs.coerceIn(0, MAX_EXTRA_LATENCY_MS)
            preferences[Keys.CONNECTION_ANNOUNCE_DELAY_SECONDS] =
                settings.connectionAnnounceDelaySeconds.coerceIn(
                    0,
                    MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS,
                )
            preferences.writeChain(CHAIN_MIC, settings.micChain)
            preferences.writeChain(CHAIN_PLAYBACK, settings.playbackChain)
        }
    }

    suspend fun setTransportPreference(preference: TransportPreference) {
        context.jumpVoiceDataStore.edit { it[Keys.TRANSPORT_PREFERENCE] = preference.name }
    }

    suspend fun setPremiumOwned(owned: Boolean) {
        context.jumpVoiceDataStore.edit { it[Keys.PREMIUM_OWNED] = owned }
    }

    suspend fun saveGroup(inviteCode: String, groupId: String, groupName: String? = null) {
        val encryptedInvite = cipher.encrypt(inviteCode)
        context.jumpVoiceDataStore.edit { preferences ->
            preferences[Keys.INVITE] = encryptedInvite
            preferences[Keys.GROUP_ID] = groupId
            if (groupName != null) {
                preferences[Keys.GROUP_NAME] = groupName
            } else {
                preferences.remove(Keys.GROUP_NAME)
            }
        }
    }

    suspend fun clearGroup() {
        context.jumpVoiceDataStore.edit { preferences ->
            preferences.remove(Keys.INVITE)
            preferences.remove(Keys.GROUP_ID)
            preferences.remove(Keys.GROUP_NAME)
        }
    }

    private fun Preferences.readChain(prefix: String): ChainSettings {
        val bandCount = (this[intPreferencesKey("${prefix}_eq_band_count")] ?: 3)
            .coerceIn(1, MAX_EQ_BANDS)
        val bands = (0 until bandCount).map { index ->
            EqBand(
                frequencyHz = this[floatPreferencesKey("${prefix}_eq_${index}_frequency_hz")]
                    ?: 1_000f,
                q = this[floatPreferencesKey("${prefix}_eq_${index}_q")] ?: 1f,
                gainDb = this[floatPreferencesKey("${prefix}_eq_${index}_gain_db")] ?: 0f,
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
        val EXTRA_LATENCY_MS = intPreferencesKey("audio_extra_latency_ms")
        val CONNECTION_ANNOUNCE_DELAY_SECONDS = intPreferencesKey("audio_connection_announce_delay_seconds")
        val TRANSPORT_PREFERENCE = stringPreferencesKey("transport_preference")
        val PREMIUM_OWNED = booleanPreferencesKey("premium_owned")
    }

    private companion object {
        const val DEFAULT_BUFFER_MS = 20
        const val CHAIN_MIC = "audio_mic"
        const val CHAIN_PLAYBACK = "audio_playback"
    }
}
