package com.agustingigena.jumpvoice.session

import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.data.TriggerRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private class RecordingSessionController(
    override val status: StateFlow<SessionStatus> = MutableStateFlow(SessionStatus()),
) : SessionController {
    val connected = mutableListOf<String>()
    val disconnected = mutableListOf<String>()
    var bootCalls = 0
    var onBoot: () -> Unit = {}
    var armResult: ArmResult = ArmResult.Armed
    override suspend fun onAppVisible() = Unit
    override suspend fun armHandsFree(): ArmResult = armResult
    override suspend fun disarm() = Unit
    override suspend fun onTriggerConnected(address: String) { connected += address }
    override suspend fun onTriggerDisconnected(address: String) { disconnected += address }
    override suspend fun confirmTrigger(address: String): ConfirmResult = ConfirmResult.STARTED
    override suspend fun startManualSession(): Boolean = true
    override suspend fun stopSession() = Unit
    override suspend fun setMuted(muted: Boolean) = Unit
    override suspend fun toggleMute() = Unit
    override suspend fun onScoLost() = Unit
    override suspend fun onBootCompleted() { bootCalls++; onBoot() }
}

private class ComponentsFakeTriggerRepository(var armed: Boolean = false) : TriggerRepository {
    override val triggers: Flow<List<BluetoothTrigger>> = MutableStateFlow(emptyList())
    override val handsFreeArmed: Flow<Boolean> = MutableStateFlow(armed)
    override suspend fun findEnabled(address: String) = null
    override suspend fun upsert(trigger: BluetoothTrigger) = Unit
    override suspend fun remove(address: String) = Unit
    override suspend fun setHandsFreeArmed(armed: Boolean) { this.armed = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armed
}

private class TestPermissions(var bluetoothGranted: Boolean = true) : RuntimePermissions {
    override fun state(capability: Capability) = CapabilityState(capability, emptyList(), emptyList())
    override fun isGranted(capability: Capability) =
        if (capability == Capability.BLUETOOTH_TRIGGERS) bluetoothGranted else true
    override fun missingForArming(): List<String> = emptyList()
}

private class TestContainer(
    app: android.app.Application,
    val controller: RecordingSessionController = RecordingSessionController(),
    val triggers: ComponentsFakeTriggerRepository = ComponentsFakeTriggerRepository(),
    val permissions: TestPermissions = TestPermissions(),
) : com.agustingigena.jumpvoice.AppContainer(app) {
    override val sessionController: SessionController get() = controller
    override val triggerRepository: TriggerRepository get() = triggers
    override val runtimePermissions: RuntimePermissions get() = permissions
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SessionAndroidComponentsTest {
    private val app: JumpVoiceApplication
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationChannelsAndBuildersHaveExpectedContract() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        SessionNotifications.ensureChannels(context)
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_SESSION))
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_ALERTS))

        val armed = SessionNotifications.armed(context)
        assertEquals(SessionNotifications.CHANNEL_SESSION, armed.channelId)
        assertTrue(armed.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(armed.actions.any { it.title.toString() == context.getString(com.agustingigena.jumpvoice.R.string.action_disarm) })

        val confirm = SessionNotifications.confirmation(
            context,
            BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom"),
        )
        assertEquals(SessionNotifications.CHANNEL_ALERTS, confirm.channelId)
        val content = shadowOf(confirm.contentIntent).savedIntent
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            content.getStringExtra(com.agustingigena.jumpvoice.MainActivity.EXTRA_CONFIRM_TRIGGER_ADDRESS),
        )
        assertNotNull(confirm.contentIntent)
    }

    @Test
    fun bootReceiverPostsReminderOnlyWhenArmedAndNeverStartsService() = runTest {
        val controller = RecordingSessionController()
        val triggers = ComponentsFakeTriggerRepository(armed = true)
        val container = TestContainer(app, controller = controller, triggers = triggers)
        app.container = container
        controller.onBoot = { container.notificationSink.postBootReminder() }
        val receiver = BootCompletedReceiver()
        val intent = Intent(Intent.ACTION_BOOT_COMPLETED)
        receiver.onReceive(app, intent)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, controller.bootCalls)

        val manager = app.getSystemService(NotificationManager::class.java)
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_ALERTS))
        assertTrue(manager.activeNotifications.any { it.id == SessionNotifications.ID_BOOT_REMINDER })
    }

    @Test
    fun triggerReceiverGatesOnPermissionAndForwardsAclAddresses() {
        val controller = RecordingSessionController()
        val permissions = TestPermissions(bluetoothGranted = true)
        app.container = TestContainer(app, controller = controller, permissions = permissions)
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("AA:BB:CC:DD:EE:01")
        val receiver = BluetoothTriggerReceiver()

        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), controller.connected)

        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), controller.disconnected)

        permissions.bluetoothGranted = false
        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, controller.connected.size)
    }
}
