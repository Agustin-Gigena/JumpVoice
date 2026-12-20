package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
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
        context.jumpVoiceDataStore.edit { it[Keys.BUFFER_MS] = bufferMs }
    }

    suspend fun saveGroup(inviteCode: String, groupId: String) {
        val encryptedInvite = cipher.encrypt(inviteCode)
        context.jumpVoiceDataStore.edit { preferences ->
            preferences[Keys.INVITE] = encryptedInvite
            preferences[Keys.GROUP_ID] = groupId
        }
    }

    suspend fun clearGroup() {
        context.jumpVoiceDataStore.edit { preferences ->
            preferences.remove(Keys.INVITE)
            preferences.remove(Keys.GROUP_ID)
        }
    }

    private object Keys {
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val PRESET = stringPreferencesKey("audio_preset")
        val BUFFER_MS = intPreferencesKey("buffer_ms")
        val INVITE = stringPreferencesKey("invite_encrypted")
        val GROUP_ID = stringPreferencesKey("group_id")
    }

    private companion object {
        const val DEFAULT_BUFFER_MS = 20
    }
}
