package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.TriggerAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.triggerDataStore: DataStore<Preferences> by preferencesDataStore(name = "jumpvoice_triggers")

object TriggerCodec {
    fun encode(triggers: List<BluetoothTrigger>): String {
        val array = JSONArray()
        for (trigger in triggers) {
            array.put(
                JSONObject()
                    .put("deviceAddress", trigger.deviceAddress)
                    .put("deviceName", trigger.deviceName)
                    .put("enabled", trigger.enabled)
                    .put("action", trigger.action.name)
                    .put("targetGroupId", trigger.targetGroupId ?: JSONObject.NULL)
                    .put("autoStartMode", trigger.autoStartMode.name),
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<BluetoothTrigger> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val address = item.optString("deviceAddress")
                    if (address.isBlank()) continue
                    val action = runCatching { TriggerAction.valueOf(item.optString("action")) }
                        .getOrDefault(TriggerAction.JOIN_LAST_GROUP)
                    val mode = runCatching { AutoStartMode.valueOf(item.optString("autoStartMode")) }
                        .getOrDefault(AutoStartMode.NOTIFICATION_CONFIRMATION)
                    val targetGroupId = if (item.isNull("targetGroupId")) {
                        null
                    } else {
                        item.optString("targetGroupId").takeIf { it.isNotBlank() }
                    }
                    add(
                        BluetoothTrigger(
                            deviceAddress = address,
                            deviceName = item.optString("deviceName", address),
                            enabled = item.optBoolean("enabled", true),
                            action = action,
                            targetGroupId = targetGroupId,
                            autoStartMode = mode,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

interface TriggerRepository {
    val triggers: Flow<List<BluetoothTrigger>>
    val handsFreeArmed: Flow<Boolean>
    suspend fun findEnabled(address: String): BluetoothTrigger?
    suspend fun upsert(trigger: BluetoothTrigger)
    suspend fun remove(address: String)
    suspend fun setHandsFreeArmed(armed: Boolean)
    suspend fun getHandsFreeArmed(): Boolean
}

class DataStoreTriggerRepository(
    private val dataStore: DataStore<Preferences>,
) : TriggerRepository {
    override val triggers: Flow<List<BluetoothTrigger>> =
        dataStore.data.map { TriggerCodec.decode(it[Keys.TRIGGERS]) }

    override val handsFreeArmed: Flow<Boolean> =
        dataStore.data.map { it[Keys.HANDS_FREE_ARMED] ?: false }

    override suspend fun findEnabled(address: String): BluetoothTrigger? =
        triggers.first().firstOrNull {
            it.deviceAddress.equals(address, ignoreCase = true) && it.enabled
        }

    override suspend fun upsert(trigger: BluetoothTrigger) {
        dataStore.edit { preferences ->
            val current = TriggerCodec.decode(preferences[Keys.TRIGGERS])
                .filterNot { it.deviceAddress.equals(trigger.deviceAddress, ignoreCase = true) }
            preferences[Keys.TRIGGERS] = TriggerCodec.encode(current + trigger)
        }
    }

    override suspend fun remove(address: String) {
        dataStore.edit { preferences ->
            val current = TriggerCodec.decode(preferences[Keys.TRIGGERS])
                .filterNot { it.deviceAddress.equals(address, ignoreCase = true) }
            preferences[Keys.TRIGGERS] = TriggerCodec.encode(current)
        }
    }

    override suspend fun setHandsFreeArmed(armed: Boolean) {
        dataStore.edit { it[Keys.HANDS_FREE_ARMED] = armed }
    }

    override suspend fun getHandsFreeArmed(): Boolean = handsFreeArmed.first()

    private object Keys {
        val TRIGGERS = stringPreferencesKey("triggers_json")
        val HANDS_FREE_ARMED = booleanPreferencesKey("hands_free_armed")
    }

    companion object {
        fun create(context: Context): DataStoreTriggerRepository =
            DataStoreTriggerRepository(context.triggerDataStore)
    }
}
