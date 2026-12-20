package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState

internal fun capabilityMessage(capability: Capability): Int = when (capability) {
    Capability.AUDIO_CAPTURE -> R.string.permission_audio_disabled
    Capability.BLUETOOTH_TRIGGERS -> R.string.permission_bluetooth_triggers_disabled
    Capability.BLE_L2CAP -> R.string.permission_ble_disabled
    Capability.WIFI_DIRECT -> R.string.permission_wifi_direct_disabled
    Capability.NOTIFICATIONS -> R.string.permission_notifications_disabled
    Capability.CAMERA -> R.string.permission_camera_disabled
}

@Composable
fun PermissionsPanel(
    permissions: List<CapabilityState>,
    onRequest: (List<String>) -> Unit,
) {
    val disabled = permissions.filterNot { it.enabled }
    if (disabled.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.permissions_title), style = MaterialTheme.typography.titleMedium)
            disabled.forEach { state ->
                Text(
                    text = stringResource(capabilityMessage(state.capability)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { onRequest(state.missing.distinct()) }) {
                    Text(stringResource(R.string.grant_permission))
                }
            }
        }
    }
}
