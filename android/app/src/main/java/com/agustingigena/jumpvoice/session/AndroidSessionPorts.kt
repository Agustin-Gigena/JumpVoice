package com.agustingigena.jumpvoice.session

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.transport.ble.AndroidBleL2capFacade
import com.agustingigena.jumpvoice.transport.ble.BleL2capTransport
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class AndroidServiceControl(private val context: Context) : ServiceControl {
    override val running: Boolean get() = SessionService.running

    override fun showArmed() = send(SessionService.ACTION_SHOW_ARMED)

    override fun showActive(handsFree: Boolean) = send(SessionService.ACTION_SHOW_ACTIVE, handsFree)

    override fun stop() {
        context.stopService(Intent(context, SessionService::class.java))
    }

    private fun send(action: String, handsFree: Boolean = false) {
        val intent = Intent(context, SessionService::class.java)
            .setAction(action)
            .putExtra(SessionService.EXTRA_HANDS_FREE, handsFree)
        if (SessionService.running) context.startService(intent) else context.startForegroundService(intent)
    }
}

class AndroidNotificationSink(private val context: Context) : NotificationSink {
    private val manager = context.getSystemService(android.app.NotificationManager::class.java)

    override fun postConfirmation(trigger: BluetoothTrigger) {
        manager.notify(SessionNotifications.ID_CONFIRMATION, SessionNotifications.confirmation(context, trigger))
    }

    override fun cancelConfirmation(address: String) {
        manager.cancel(SessionNotifications.ID_CONFIRMATION)
    }

    override fun postSetupNeeded(trigger: BluetoothTrigger) {
        manager.notify(SessionNotifications.ID_SETUP, SessionNotifications.setupNeeded(context, trigger))
    }

    override fun postSessionStopped(reason: SessionEndReason) {
        manager.notify(SessionNotifications.ID_STOPPED, SessionNotifications.sessionStopped(context, reason))
    }

    override fun postBootReminder() {
        manager.notify(SessionNotifications.ID_BOOT_REMINDER, SessionNotifications.bootReminder(context))
    }
}

interface PairedDeviceSource {
    fun bondedDevices(): List<Pair<String, String>>
}

class AndroidPairedDeviceSource(
    private val context: Context,
    private val permissions: RuntimePermissions,
) : PairedDeviceSource {
    override fun bondedDevices(): List<Pair<String, String>> {
        if (!permissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) return emptyList()
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
            adapter.bondedDevices.map { it.address to (it.name ?: it.address) }.sortedBy { it.second }
        } catch (_: SecurityException) {
            emptyList()
        }
    }
}

class AndroidTransportFactory(
    private val app: Application,
    private val scope: CoroutineScope,
) : TransportFactory {
    override fun create(kind: LinkKind): TransportAdapter? = when (kind) {
        LinkKind.WIFI_DIRECT -> WifiDirectTransport(
            facade = AndroidWifiP2pFacade(app),
            socketFactory = AndroidP2pSocketFactory,
            scope = scope,
            locationEnabled = { app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true },
            ioDispatcher = Dispatchers.IO,
        )
        LinkKind.BLE_L2CAP -> BleL2capTransport(
            facade = AndroidBleL2capFacade(app),
            scope = scope,
            ioDispatcher = Dispatchers.IO,
        )
    }
}
