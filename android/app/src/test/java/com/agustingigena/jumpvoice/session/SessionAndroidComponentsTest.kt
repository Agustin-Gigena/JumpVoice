package com.agustingigena.jumpvoice.session

import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.TriggerRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun sessionFailureNotificationIncludesRedactedDeveloperReportAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        app.container = TestContainer(app)
        app.container.errorReportConsentStore.set(ErrorReportConsent.GRANTED)
        DiagnosticLog.clear()
        DiagnosticLog.record("test diagnostic event")
        val failure = SessionFailure(
            category = "session_start_failed",
            message = "core open failed: invite jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI " +
                "mac AA:BB:CC:DD:EE:01 group 0123456789abcdef0123456789abcdef",
            stackTrace = "at FakeCore.open(FakeCore.kt:1)",
            details = mapOf("preset" to "BALANCED", "trigger_configured" to "false"),
        )
        app.container.notificationSink.postSessionFailure(SessionEndReason.START_FAILED, failure)
        val manager = app.getSystemService(NotificationManager::class.java)
        val posted = manager.activeNotifications.firstOrNull { it.id == SessionNotifications.ID_STOPPED }
        assertNotNull(posted)
        val reportAction = posted!!.notification.actions
            ?.firstOrNull { it.title.toString() == context.getString(R.string.action_report_error) }
        assertNotNull(reportAction)
        val reportIntent = shadowOf(reportAction!!.actionIntent).savedIntent
        assertEquals(Intent.ACTION_VIEW, reportIntent.action)
        val reportUrl = reportIntent.dataString ?: ""
        assertTrue(reportUrl.startsWith("https://github.com/Agustin-Gigena/JumpVoice/issues/new?"))

        val uri = Uri.parse(reportUrl)
        val body = uri.getQueryParameter("body") ?: ""
        assertTrue(body.contains("### Automatic error report"))
        assertTrue(body.contains("preset: BALANCED"))
        assertTrue(body.contains("at FakeCore.open(FakeCore.kt:1)"))
        assertTrue(body.contains("test diagnostic event"))
        assertFalse(body.contains("jv1.EREREREREREREREREREREQ"))
        assertFalse(body.contains("AA:BB:CC:DD:EE:01"))
        assertFalse(body.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(body.contains("jv1."))
    }

    @Test
    fun sessionFailurePromptsConsentAndWaitsForGrantBeforeAttachingReportAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        app.container = TestContainer(app)
        val store = app.container.errorReportConsentStore
        store.set(ErrorReportConsent.UNSET)
        val failure = SessionFailure(category = "session_start_failed", message = "core open failed")
        val manager = app.getSystemService(NotificationManager::class.java)
        val reportTitle = context.getString(R.string.action_report_error)

        app.container.notificationSink.postSessionFailure(SessionEndReason.START_FAILED, failure)
        val pending = manager.activeNotifications.firstOrNull { it.id == SessionNotifications.ID_STOPPED }
        assertNotNull(pending)
        assertTrue(pending!!.notification.actions?.none { it.title.toString() == reportTitle } != false)
        assertTrue(store.hasPendingPrompt())

        store.set(ErrorReportConsent.DENIED)
        app.container.notificationSink.postSessionFailure(SessionEndReason.START_FAILED, failure)
        val denied = manager.activeNotifications.firstOrNull { it.id == SessionNotifications.ID_STOPPED }
        assertTrue(denied!!.notification.actions?.none { it.title.toString() == reportTitle } != false)

        store.set(ErrorReportConsent.GRANTED)
        app.container.notificationSink.postSessionFailure(SessionEndReason.START_FAILED, failure)
        val granted = manager.activeNotifications.firstOrNull { it.id == SessionNotifications.ID_STOPPED }
        assertTrue(granted!!.notification.actions?.any { it.title.toString() == reportTitle } == true)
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
