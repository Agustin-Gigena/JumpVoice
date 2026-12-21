package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.ConnectionTransport
import com.agustingigena.jumpvoice.session.SessionPhase

@Composable
fun SessionControls(
    state: AppState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onToggleMute: () -> Unit,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    var showExplanation by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(
                    when (state.session.phase) {
                        SessionPhase.DISARMED -> R.string.session_phase_disarmed
                        SessionPhase.ARMED -> R.string.session_phase_armed
                        SessionPhase.ACTIVE -> R.string.session_phase_active
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            state.session.activeGroupId?.let { groupId ->
                Text(
                    text = stringResource(R.string.active_group, groupId.take(8)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.session.phase == SessionPhase.ACTIVE) {
                Text(
                    text = connectionStatusText(state.session.connectedTransports),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (state.session.phase == SessionPhase.ACTIVE) {
                ParticipantAvatars(
                    participants = state.session.participants,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (state.session.phase == SessionPhase.ACTIVE) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onToggleMute) {
                        Text(stringResource(if (state.session.muted) R.string.unmute_microphone else R.string.mute_microphone))
                    }
                    Button(onClick = onStop) {
                        Text(stringResource(R.string.stop_session))
                    }
                }
            } else if (state.session.phase == SessionPhase.DISARMED && state.inviteCode != null) {
                Button(onClick = onStart, enabled = state.audioCaptureEnabled) {
                    Text(stringResource(R.string.start_session))
                }
            }
            state.transportNotice?.let { notice ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.transport_wifi_direct_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.hands_free_arm_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.hands_free_arm_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.handsFreeArmed,
                    onCheckedChange = { checked ->
                        if (!checked) {
                            onDisarm()
                        } else if (state.armMissingPermissions.isNotEmpty()) {
                            onRequestPermissions(state.armMissingPermissions)
                        } else {
                            showExplanation = true
                        }
                    },
                )
            }
            if (state.armMissingPermissions.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.arm_missing_permissions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    if (showExplanation) {
        AlertDialog(
            onDismissRequest = { showExplanation = false },
            title = { Text(stringResource(R.string.hands_free_explain_title)) },
            text = { Text(stringResource(R.string.hands_free_explain_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showExplanation = false
                    onArm()
                }) {
                    Text(stringResource(R.string.continue_label))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExplanation = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun connectionStatusText(transports: Set<ConnectionTransport>): String {
    val labels = mapOf(
        ConnectionTransport.WIFI_DIRECT to stringResource(R.string.transport_wifi_direct),
        ConnectionTransport.BLE_L2CAP to stringResource(R.string.transport_bluetooth),
        ConnectionTransport.INTERNET to stringResource(R.string.transport_internet),
    )
    val names = ConnectionTransport.entries.filter { it in transports }.map { labels.getValue(it) }
    return if (names.isEmpty()) {
        stringResource(R.string.connection_status_connecting)
    } else {
        stringResource(R.string.connection_status_connected, names.joinToString(" + "))
    }
}
