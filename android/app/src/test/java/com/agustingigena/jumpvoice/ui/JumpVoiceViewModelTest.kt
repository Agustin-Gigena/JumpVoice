package com.agustingigena.jumpvoice.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.AppContainer
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.ConnectionTransport
import com.agustingigena.jumpvoice.session.PairedDeviceSource
import com.agustingigena.jumpvoice.session.RuntimePermissions
import com.agustingigena.jumpvoice.session.SessionController
import com.agustingigena.jumpvoice.session.SessionPhase
import com.agustingigena.jumpvoice.session.SessionStatus
import com.agustingigena.jumpvoice.session.TransportFallback
import com.agustingigena.jumpvoice.session.TriggerAction
import com.agustingigena.jumpvoice.updater.AppUpdater
import com.agustingigena.jumpvoice.updater.AvailableUpdate
import com.agustingigena.jumpvoice.updater.InstallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

private class UiFakeController : SessionController {
    val statusFlow = MutableStateFlow(SessionStatus())
    override val status: StateFlow<SessionStatus> = statusFlow
    val calls = mutableListOf<String>()
    var armResult: ArmResult = ArmResult.Armed
    var confirmResult: ConfirmResult = ConfirmResult.STARTED
    override suspend fun onAppVisible() { calls += "visible" }
    override suspend fun armHandsFree(): ArmResult { calls += "arm"; return armResult }
    override suspend fun disarm() { calls += "disarm" }
    override suspend fun onTriggerConnected(address: String) { calls += "trigger:$address" }
    override suspend fun onTriggerDisconnected(address: String) = Unit
    override suspend fun confirmTrigger(address: String): ConfirmResult { calls += "confirm:$address"; return confirmResult }
    override suspend fun startManualSession(): Boolean = true
    override suspend fun stopSession() { calls += "stop" }
    override suspend fun startInternetOffer(): String { calls += "offer"; return "user-offer" }
    override suspend fun setMuted(muted: Boolean) = Unit
    override suspend fun toggleMute() = Unit
    override suspend fun onScoLost() = Unit
    override suspend fun onBootCompleted() = Unit
}

private class UiFakeTriggers : TriggerRepository {
    val triggersFlow = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armedFlow = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = triggersFlow
    override val handsFreeArmed: Flow<Boolean> get() = armedFlow
    override suspend fun findEnabled(address: String) = null
    override suspend fun upsert(trigger: BluetoothTrigger) {
        triggersFlow.value = triggersFlow.value.filterNot { it.deviceAddress == trigger.deviceAddress } + trigger
    }
    override suspend fun remove(address: String) {
        triggersFlow.value = triggersFlow.value.filterNot { it.deviceAddress == address }
    }
    override suspend fun setHandsFreeArmed(armed: Boolean) { armedFlow.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armedFlow.value
}

private class UiFakePermissions : RuntimePermissions {
    var missingArm = emptyList<String>()
    var audioGranted = true
    override fun state(capability: Capability): CapabilityState {
        val required = if (capability == Capability.AUDIO_CAPTURE) listOf(android.Manifest.permission.RECORD_AUDIO) else emptyList()
        val missing = if (capability == Capability.AUDIO_CAPTURE && !audioGranted) required else emptyList()
        return CapabilityState(capability, required, missing)
    }
    override fun isGranted(capability: Capability): Boolean =
        if (capability == Capability.AUDIO_CAPTURE) audioGranted else true
    override fun missingForArming(): List<String> = missingArm
}

private class UiFakePaired(var connected: Boolean = false) : PairedDeviceSource {
    override fun bondedDevices() = listOf("AA:BB:CC:DD:EE:01" to "Intercom")
    override suspend fun isConnected(address: String): Boolean = connected
}

private class UiFakeUpdater(
    override val enabled: Boolean = false,
    var nextUpdate: AvailableUpdate? = null,
) : AppUpdater {
    override val currentVersion: String = "1.0.0"
    var checks = 0
    override suspend fun checkForUpdate(): AvailableUpdate? {
        checks++
        return nextUpdate
    }
    override suspend fun download(update: AvailableUpdate): File = error("unused")
    override fun install(file: File): InstallResult = InstallResult.FAILED
}

private class UiTestContainer(
    app: Application,
    val controller: UiFakeController,
    val triggers: UiFakeTriggers,
    val permissions: UiFakePermissions,
    override val pairedDeviceSource: PairedDeviceSource = UiFakePaired(),
    override val appUpdater: AppUpdater = UiFakeUpdater(),
) : AppContainer(app) {
    override val sessionController: SessionController get() = controller
    override val triggerRepository: TriggerRepository get() = triggers
    override val runtimePermissions: RuntimePermissions get() = permissions
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class JumpVoiceViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun savingHandsFreeTriggerArmsServiceAndStoresTrigger() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        val triggers = UiFakeTriggers()
        val permissions = UiFakePermissions()
        app.container = UiTestContainer(app, controller, triggers, permissions)
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            action = TriggerAction.JOIN_LAST_GROUP,
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        viewModel.upsertTrigger(trigger)
        advanceUntilIdle()

        assertEquals(listOf("arm"), controller.calls)
        assertEquals(listOf(trigger), viewModel.state.value.triggers)
    }

    @Test
    fun savingHandsFreeTriggerStartsSessionWhenIntercomIsAlreadyConnected() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        val triggers = UiFakeTriggers()
        app.container = UiTestContainer(
            app = app,
            controller = controller,
            triggers = triggers,
            permissions = UiFakePermissions(),
            pairedDeviceSource = UiFakePaired(connected = true),
        )
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            action = TriggerAction.JOIN_LAST_GROUP,
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        viewModel.upsertTrigger(trigger)
        advanceUntilIdle()

        assertEquals(listOf("arm", "trigger:AA:BB:CC:DD:EE:01"), controller.calls)
        assertEquals(listOf(trigger), triggers.triggersFlow.value)
    }

    @Test
    fun updaterIsDisabledWithoutCheckingWhenPlayStoreInstallerIsUsed() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val updater = UiFakeUpdater(enabled = false)
        app.container = UiTestContainer(
            app = app,
            controller = UiFakeController(),
            triggers = UiFakeTriggers(),
            permissions = UiFakePermissions(),
            appUpdater = updater,
        )
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        assertEquals(0, updater.checks)
        assertFalse(viewModel.state.value.updaterEnabled)
        assertEquals(null, viewModel.state.value.availableUpdate)
    }

    @Test
    fun updaterChecksAutomaticallyAndExposesAvailableRelease() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val update = AvailableUpdate(
            tag = "v1.1.0",
            version = "1.1.0",
            apkUrl = "https://example.test/JumpVoice-1.1.0.apk",
            apkName = "JumpVoice-1.1.0.apk",
            expectedSha256 = null,
        )
        val updater = UiFakeUpdater(enabled = true, nextUpdate = update)
        app.container = UiTestContainer(
            app = app,
            controller = UiFakeController(),
            triggers = UiFakeTriggers(),
            permissions = UiFakePermissions(),
            appUpdater = updater,
        )
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        assertEquals(1, updater.checks)
        assertTrue(viewModel.state.value.updaterEnabled)
        assertEquals(update, viewModel.state.value.availableUpdate)
    }

    @Test
    fun permissionStateAndArmingMissingPermissionsAreExposed() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val permissions = UiFakePermissions().apply {
            audioGranted = false
            missingArm = listOf("android.permission.BLUETOOTH_CONNECT")
        }
        app.container = UiTestContainer(app, UiFakeController(), UiFakeTriggers(), permissions)
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        viewModel.refreshPermissions()
        advanceUntilIdle()

        assertEquals(listOf("android.permission.BLUETOOTH_CONNECT"), viewModel.state.value.armMissingPermissions)
        assertEquals(6, viewModel.state.value.permissions.size)
        assertTrue(viewModel.state.value.permissions.any { it.capability == Capability.CAMERA })
        assertTrue(viewModel.state.value.permissions.any { !it.enabled })
    }

    @Test
    fun pendingNotificationTapStartsConfirmationOnlyWhenTapAddressExists() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        val container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        app.container = container
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()
        container.intentBus.openTriggerConfirmation("AA:BB:CC:DD:EE:01")
        advanceUntilIdle()

        viewModel.acceptPendingConfirmation()
        advanceUntilIdle()

        assertEquals(listOf("confirm:AA:BB:CC:DD:EE:01"), controller.calls)
        assertEquals(null, viewModel.state.value.tapConfirmationAddress)
    }

    @Test
    fun internetFallbackShowsNoticeOpensInternetOnceAndClearsOnStop() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        app.container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        controller.statusFlow.value = SessionStatus(
            phase = SessionPhase.ACTIVE,
            transportFallback = TransportFallback.TO_INTERNET,
            internetFallbackOffer = "offer-code",
            connectedTransports = setOf(ConnectionTransport.INTERNET),
        )
        advanceUntilIdle()

        assertEquals(app.getString(R.string.fallback_to_internet), viewModel.state.value.transportNotice)
        assertTrue(viewModel.state.value.openInternetP2p)
        assertEquals("offer-code", viewModel.state.value.internetOfferCode)
        assertEquals(setOf(ConnectionTransport.INTERNET), viewModel.state.value.session.connectedTransports)
        viewModel.consumeInternetFallbackOpen()
        assertFalse(viewModel.state.value.openInternetP2p)

        controller.statusFlow.value = SessionStatus()
        advanceUntilIdle()

        assertEquals(null, viewModel.state.value.transportNotice)
        assertFalse(viewModel.state.value.openInternetP2p)
        assertEquals(null, viewModel.state.value.internetOfferCode)
    }

    @Test
    fun errorReportConsentPromptIsPersistedAndCanBeDeclined() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        app.container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        val store = app.container.errorReportConsentStore
        store.set(ErrorReportConsent.UNSET)
        store.markPromptPending()

        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.errorConsentPromptPending)

        viewModel.setErrorReportConsent(ErrorReportConsent.DENIED)
        advanceUntilIdle()
        assertEquals(ErrorReportConsent.DENIED, viewModel.state.value.errorReportConsent)
        assertFalse(viewModel.state.value.errorConsentPromptPending)
        assertEquals(ErrorReportConsent.DENIED, store.consent)

        val reopened = JumpVoiceViewModel(app)
        advanceUntilIdle()
        assertEquals(ErrorReportConsent.DENIED, reopened.state.value.errorReportConsent)
        assertFalse(reopened.state.value.errorConsentPromptPending)
    }

    @Test
    fun switchingHistoryGroupIsBlockedDuringActiveSession() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        app.container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        controller.statusFlow.value = SessionStatus(phase = SessionPhase.ACTIVE)
        advanceUntilIdle()
        viewModel.selectHistoryGroup("g1")
        advanceUntilIdle()

        assertEquals(app.getString(R.string.group_history_blocked), viewModel.state.value.error)
    }

    @Test
    fun repeatedActiveStatusDoesNotRestoreConsumedFallbackOffer() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        app.container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        val activeStatus = SessionStatus(
            phase = SessionPhase.ACTIVE,
            transportFallback = TransportFallback.TO_INTERNET,
            internetFallbackOffer = "fallback-offer",
            connectedTransports = setOf(ConnectionTransport.INTERNET),
        )
        controller.statusFlow.value = activeStatus
        advanceUntilIdle()
        viewModel.consumeInternetFallbackOpen()
        viewModel.startInternetOffer()
        advanceUntilIdle()

        assertEquals("user-offer", viewModel.state.value.internetOfferCode)
        assertFalse(viewModel.state.value.openInternetP2p)

        controller.statusFlow.value = activeStatus.copy(
            connectedTransports = setOf(ConnectionTransport.INTERNET, ConnectionTransport.WIFI_DIRECT),
        )
        advanceUntilIdle()

        assertFalse(viewModel.state.value.openInternetP2p)
        assertEquals("user-offer", viewModel.state.value.internetOfferCode)
    }
}
