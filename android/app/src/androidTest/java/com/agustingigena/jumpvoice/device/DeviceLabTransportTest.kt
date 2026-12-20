package com.agustingigena.jumpvoice.device

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.ble.AndroidBleL2capFacade
import com.agustingigena.jumpvoice.transport.ble.BleL2capTransport
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceLabTransportTest {
    @Test
    fun realRadioExchangesBytesWithMatchingInviteTag() {
        DeviceLabSupport.requireDeviceLab()
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val scenario = DeviceLabSupport.scenario()
        val permissions = app.container.runtimePermissions
        val capability = if (scenario == "ble") Capability.BLE_L2CAP else Capability.WIFI_DIRECT
        check(permissions.isGranted(capability)) { "Missing runtime permission for $scenario; grant it before running the lab" }

        val nodeId = "%032d".format(DeviceLabSupport.nodeIndex() + 1)
        val core = EchoCore(nodeId, DeviceLabSupport.invite())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val adapter = when (scenario) {
            "wi-fi-direct" -> WifiDirectTransport(
                facade = AndroidWifiP2pFacade(app),
                socketFactory = AndroidP2pSocketFactory,
                scope = scope,
                locationEnabled = { true },
            )
            "ble" -> BleL2capTransport(facade = AndroidBleL2capFacade(app), scope = scope)
            else -> error("unsupported transport scenario $scenario")
        }
        var lastState = TransportState.STOPPED
        try {
            adapter.start(core) { lastState = it }
            DeviceLabSupport.waitUntil(90_000, "peer bytes from $scenario (state=$lastState)") {
                core.receivedString().contains("jv-device-lab:")
            }
            assertTrue(core.attached.get() >= 1)
            assertTrue(core.receivedString().contains("jv-device-lab:"))
        } finally {
            adapter.stop()
            core.stop()
            scope.cancel()
        }
    }
}
