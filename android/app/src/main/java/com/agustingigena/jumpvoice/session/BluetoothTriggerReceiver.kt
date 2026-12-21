package com.agustingigena.jumpvoice.session

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.launch

class BluetoothTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED && action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        Log.i(TAG, "broadcast action=$action")
        val app = context.applicationContext as JumpVoiceApplication
        val container = app.container
        if (!container.runtimePermissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) {
            Log.i(TAG, "ignored: Bluetooth trigger permission missing")
            return
        }
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val address = try { device.address } catch (_: SecurityException) { return } ?: return
        val name = runCatching { device.name }.getOrNull()
        Log.i(TAG, "device address=$address name=$name")
        val pending = goAsync()
        container.scope.launch {
            try {
                if (action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                    if (container.triggerRepository.findEnabled(address) != null) {
                        container.settingsStore.markPendingAudioTestDevice(address)
                    }
                    container.sessionController.onTriggerConnected(address)
                } else {
                    container.sessionController.onTriggerDisconnected(address)
                }
            } finally {
                pending?.finish()
            }
        }
    }

    private companion object {
        const val TAG = "JumpVoiceTrigger"
    }
}
