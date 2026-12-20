package com.agustingigena.jumpvoice.device

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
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
class DeviceLabSoakTest {
    @Test
    fun wifiDirectTransportSoak() {
        DeviceLabSupport.requireDeviceLab()
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val core = EchoCore("%032d".format(DeviceLabSupport.nodeIndex() + 1), DeviceLabSupport.invite())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val adapter = WifiDirectTransport(
            facade = AndroidWifiP2pFacade(app),
            socketFactory = AndroidP2pSocketFactory,
            scope = scope,
            locationEnabled = { true },
        )
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + DeviceLabSupport.soakSeconds() * 1000L
        try {
            adapter.start(core) {}
            var nextHeartbeat = startedAt
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextHeartbeat) {
                    core.sendToAll("soak:${now - startedAt}".toByteArray())
                    nextHeartbeat = now + 5_000
                }
                Thread.sleep(250)
            }
            assertTrue("soak expected at least one attached link", core.attached.get() >= 1)
            assertTrue("soak expected received bytes", core.receivedChunks.get() > 0)
        } finally {
            adapter.stop()
            core.stop()
            scope.cancel()
        }
    }
}
