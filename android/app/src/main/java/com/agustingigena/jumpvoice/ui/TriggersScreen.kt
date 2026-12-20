@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.TriggerAction

@Composable
fun TriggersScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    val bluetoothState = state.permissions.firstOrNull { it.capability == Capability.BLUETOOTH_TRIGGERS }
    LaunchedEffect(Unit) { viewModel.refreshBondedDevices() }
    LaunchedEffect(bluetoothState?.enabled) { viewModel.refreshBondedDevices() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JumpVoiceTopBar(
                title = stringResource(R.string.triggers_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.triggers_explanation),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.triggers_autosave),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.bondedDevices.isEmpty()) {
                if (bluetoothState != null && !bluetoothState.enabled) {
                    Text(
                        text = stringResource(R.string.triggers_permission_needed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = { onRequestPermissions(bluetoothState.missing) }) {
                        Text(stringResource(R.string.grant_permission))
                    }
                } else {
                    Text(
                        text = stringResource(R.string.triggers_no_paired_devices),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }) {
                            Text(stringResource(R.string.triggers_open_bluetooth_settings))
                        }
                        OutlinedButton(onClick = { viewModel.refreshBondedDevices() }) {
                            Text(stringResource(R.string.triggers_refresh))
                        }
                    }
                }
            }
            state.bondedDevices.forEach { (address, name) ->
                val existing = state.triggers.firstOrNull { it.deviceAddress.equals(address, ignoreCase = true) }
                TriggerEditor(
                    address = address,
                    name = name,
                    initial = existing,
                    currentGroupId = state.groupId,
                    onSave = { trigger -> viewModel.upsertTrigger(trigger) },
                    onRemove = { viewModel.removeTrigger(address) },
                )
            }
        }
    }
}

@Composable
private fun TriggerEditor(
    address: String,
    name: String,
    initial: BluetoothTrigger?,
    currentGroupId: String?,
    onSave: (BluetoothTrigger) -> Unit,
    onRemove: () -> Unit,
) {
    var enabled by rememberSaveable(address) { mutableStateOf(initial?.enabled ?: false) }
    var action by rememberSaveable(address) { mutableStateOf(initial?.action ?: TriggerAction.JOIN_LAST_GROUP) }
    var mode by rememberSaveable(address) { mutableStateOf(initial?.autoStartMode ?: AutoStartMode.NOTIFICATION_CONFIRMATION) }
    LaunchedEffect(initial) {
        initial?.let {
            enabled = it.enabled
            action = it.action
            mode = it.autoStartMode
        }
    }
    fun save(newEnabled: Boolean = enabled, newAction: TriggerAction = action, newMode: AutoStartMode = mode) {
        onSave(
            BluetoothTrigger(
                deviceAddress = address,
                deviceName = name,
                enabled = newEnabled,
                action = newAction,
                targetGroupId = currentGroupId,
                autoStartMode = newMode,
            ),
        )
    }
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.trigger_enabled), modifier = Modifier.weight(1f))
                Switch(
                    checked = enabled,
                    onCheckedChange = { value ->
                        enabled = value
                        save(newEnabled = value)
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = action == TriggerAction.JOIN_LAST_GROUP,
                    onClick = {
                        action = TriggerAction.JOIN_LAST_GROUP
                        save(newAction = TriggerAction.JOIN_LAST_GROUP)
                    },
                )
                Text(stringResource(R.string.trigger_action_join))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = action == TriggerAction.CREATE_NEW_GROUP,
                    onClick = {
                        action = TriggerAction.CREATE_NEW_GROUP
                        save(newAction = TriggerAction.CREATE_NEW_GROUP)
                    },
                )
                Text(stringResource(R.string.trigger_action_create))
            }
            if (action == TriggerAction.JOIN_LAST_GROUP) {
                Text(
                    text = if (currentGroupId != null) {
                        stringResource(R.string.trigger_join_group_current, currentGroupId.take(8))
                    } else {
                        stringResource(R.string.trigger_join_needs_group)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = mode == AutoStartMode.NOTIFICATION_CONFIRMATION,
                    onClick = {
                        mode = AutoStartMode.NOTIFICATION_CONFIRMATION
                        save(newMode = AutoStartMode.NOTIFICATION_CONFIRMATION)
                    },
                )
                Text(stringResource(R.string.trigger_mode_notification))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = mode == AutoStartMode.HANDS_FREE,
                    onClick = {
                        enabled = true
                        mode = AutoStartMode.HANDS_FREE
                        save(newEnabled = true, newMode = AutoStartMode.HANDS_FREE)
                    },
                )
                Text(stringResource(R.string.trigger_mode_hands_free))
            }
            if (initial != null) {
                Row {
                    TextButton(onClick = onRemove) { Text(stringResource(R.string.trigger_remove)) }
                }
            }
        }
    }
}
