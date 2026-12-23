package com.agustingigena.jumpvoice.session

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.agustingigena.jumpvoice.AppContainer
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult.Armed
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private class InstTriggers : TriggerRepository {
    val store = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armedFlow = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = store
    override val handsFreeArmed: Flow<Boolean> get() = armedFlow
    override suspend fun findEnabled(address: String) = store.value.firstOrNull { it.deviceAddress.equals(address, true) && it.enabled }
    override suspend fun upsert(trigger: BluetoothTrigger) { store.value = store.value.filterNot { it.deviceAddress.equals(trigger.deviceAddress, true) } + trigger }
    override suspend fun remove(address: String) = Unit
    override suspend fun setHandsFreeArmed(armed: Boolean) { armedFlow.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armedFlow.value
}

private class InstGroups : GroupProvider {
    var saved: SavedGroup? = SavedGroup("g1", "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI")
    override suspend fun currentGroup(): SavedGroup? = saved
    override suspend fun createGroup(): SavedGroup = SavedGroup("g2", "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI").also { saved = it }
}

private class InstCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    val muted = mutableListOf<Boolean>()
    var stopped = false
    override fun discoveryTag(epochBucket: Long) = ByteArray(16)
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long = 1L
    override fun receive(linkId: Long, bytes: ByteArray) = Unit
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) { this.muted += muted }
    override fun stop() { stopped = true }
}

private class InstAudio : AudioRoute {
    var acquired = 0
    var released = 0
    var listener: (() -> Unit)? = null
    override fun start(onLost: () -> Unit) { listener = onLost }
    override suspend fun acquireBluetoothSco(waitForDeviceMs: Long): Boolean { acquired++; return true }
    override fun release() { released++ }
    override fun stop() = Unit
}

private class InstTransportFactory : TransportFactory {
    val adapters = mutableListOf<TransportAdapter>()
    override fun create(kind: LinkKind): TransportAdapter = object : TransportAdapter {
        override val kind = kind
        override fun start(core: SessionCore, onState: (TransportState) -> Unit) = onState(TransportState.ACTIVE)
        override fun stop() = Unit
    }.also { adapters += it }
}

private class InstContainer(app: Application) : AppContainer(app) {
    val triggers = InstTriggers()
    val groups = InstGroups()
    val core = InstCore()
    val audio = InstAudio()
    val transports = InstTransportFactory()
    override val triggerRepository: TriggerRepository get() = triggers
    override val groupProvider: GroupProvider get() = groups
    override val coreFactory: SessionCoreFactory = object : SessionCoreFactory {
        override fun open(config: SessionStartConfig): SessionCore = core
    }
    override val audioRoute: AudioRoute get() = audio
    override val transportFactory: TransportFactory get() = transports
    override val serviceControl: ServiceControl by lazy { AndroidServiceControl(app) }
    override val notificationSink: NotificationSink by lazy { AndroidNotificationSink(app) }
    override val sessionController: SessionController by lazy {
        SessionCoordinator(
            scope = scope,
            triggerRepository = triggerRepository,
            groupProvider = groupProvider,
            settingsSource = object : SessionSettingsSource {
                override suspend fun current(deviceAddress: String?) =
                    SessionPreferences("Rider", AudioPreset.BALANCED, 20)
            },
            coreFactory = coreFactory,
            audioRoute = audioRoute,
            serviceControl = serviceControl,
            notifications = notificationSink,
            runtimePermissions = runtimePermissions,
            transportFactory = transportFactory,
        )
    }
}

@RunWith(AndroidJUnit4::class)
class SessionServiceInstrumentedTest {
    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        *buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT <= 32) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.toTypedArray(),
    )

    private val app: JumpVoiceApplication
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun grantRuntimePermissions() {
        val pkg = app.packageName
        val permissions = listOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_SCAN",
            "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.NEARBY_WIFI_DEVICES",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.POST_NOTIFICATIONS",
        )
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        permissions.forEach { permission ->
            runCatching { ui.grantRuntimePermission(pkg, permission) }
        }
    }

    @Test
    fun handsFreeArmTriggerConnectDisconnectAndDisarmWithRealService() {
        val container = InstContainer(app)
        app.container = container
        runBlocking {
            container.triggers.upsert(
                BluetoothTrigger(
                    deviceAddress = "AA:BB:CC:DD:EE:01",
                    deviceName = "Intercom",
                    autoStartMode = AutoStartMode.HANDS_FREE,
                ),
            )
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitUntil(5_000) { scenario.state == Lifecycle.State.RESUMED }
            runBlocking { assertEquals(Armed, container.sessionController.armHandsFree()) }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ARMED && SessionService.running }
            val notifications = app.getSystemService(NotificationManager::class.java)
            waitUntil(5_000) {
                notifications.activeNotifications.any { it.id == SessionNotifications.ID_FOREGROUND }
            }

            runBlocking { container.sessionController.onTriggerConnected("AA:BB:CC:DD:EE:01") }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ACTIVE }
            assertEquals(1, container.audio.acquired)
            assertTrue(container.transports.adapters.isNotEmpty())

            runBlocking { container.sessionController.onTriggerDisconnected("AA:BB:CC:DD:EE:01") }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ARMED }
            assertTrue(container.core.muted.contains(true))
            assertTrue(container.core.stopped)
            assertEquals(1, container.audio.released)
            assertFalse(container.sessionController.status.value.muted)

            runBlocking { container.sessionController.disarm() }
            waitUntil(5_000) { !SessionService.running && container.sessionController.status.value.phase == SessionPhase.DISARMED }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun notificationConfirmationStartsRealServiceAndActivityTapFlow() {
        val container = InstContainer(app)
        app.container = container
        runBlocking {
            container.triggers.upsert(
                BluetoothTrigger(
                    deviceAddress = "AA:BB:CC:DD:EE:02",
                    deviceName = "Intercom",
                    autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
                ),
            )
            container.sessionController.onTriggerConnected("AA:BB:CC:DD:EE:02")
        }
        assertEquals(SessionPhase.DISARMED, container.sessionController.status.value.phase)
        assertFalse(SessionService.running)
        val notifications = app.getSystemService(NotificationManager::class.java)
        waitUntil(5_000) {
            notifications.activeNotifications.any { it.id == SessionNotifications.ID_CONFIRMATION }
        }

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitUntil(5_000) { scenario.state == Lifecycle.State.RESUMED }
            assertEquals(ConfirmResult.STARTED, runBlocking { container.sessionController.confirmTrigger("AA:BB:CC:DD:EE:02") })
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ACTIVE && SessionService.running }
            assertEquals(1, container.audio.acquired)
            assertTrue(container.core.stopped.not())
        } finally {
            runBlocking { container.sessionController.stopSession() }
            scenario.close()
        }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        error("condition not met within ${timeoutMs}ms")
    }
}
