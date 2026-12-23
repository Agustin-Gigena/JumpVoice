package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult.Armed
import com.agustingigena.jumpvoice.session.ArmResult.MissingPermissions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.Closeable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTriggerRepository : TriggerRepository {
    val store = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armed = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = store
    override val handsFreeArmed: Flow<Boolean> get() = armed
    override suspend fun findEnabled(address: String): BluetoothTrigger? =
        store.value.firstOrNull { it.deviceAddress.equals(address, true) && it.enabled }
    override suspend fun upsert(trigger: BluetoothTrigger) { store.value = store.value.filterNot { it.deviceAddress.equals(trigger.deviceAddress, true) } + trigger }
    override suspend fun remove(address: String) { store.value = store.value.filterNot { it.deviceAddress.equals(address, true) } }
    override suspend fun setHandsFreeArmed(armed: Boolean) { this.armed.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armed.value
}

private class FakeGroupProvider(var saved: SavedGroup? = SavedGroup("g1", "jv1.test")) : GroupProvider {
    var createCalls = 0
    override suspend fun currentGroup(): SavedGroup? = saved
    override suspend fun createGroup(): SavedGroup {
        createCalls += 1
        return SavedGroup("g-new", "jv1.new").also { saved = it }
    }
}

private class FakeCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    var participantsValue: List<ParticipantInfo> = emptyList()
    var verifiedTransportValues: Set<ConnectionTransport> = emptySet()
    var internetStateValue = "none"
    var internetOffers = 0
    var failInternetOffer = false
    var pairingTopicValue = ""
    override fun pairingTopic() = pairingTopicValue
    val muted = mutableListOf<Boolean>()
    var stopped = false
    val linked = mutableListOf<Pair<LinkKind, String?>>()
    override fun participants() = participantsValue
    override fun discoveryTag(epochBucket: Long) = ByteArray(16) { epochBucket.toByte() }
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        linked += kind to remoteHint
        return linked.size.toLong()
    }
    override fun receive(linkId: Long, bytes: ByteArray) = Unit
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) { this.muted += muted }
    override fun verifiedTransports() = verifiedTransportValues
    override fun internetState() = internetStateValue
    override fun startInternetOffer(): String {
        internetOffers += 1
        if (failInternetOffer) error("internet unavailable")
        return "offer-code"
    }
    override fun stop() { stopped = true }
}

private class FakeCoreFactory : SessionCoreFactory {
    val opened = mutableListOf<SessionStartConfig>()
    val core = FakeCore()
    override fun open(config: SessionStartConfig): SessionCore {
        opened += config
        return core
    }
}

private class FakeAudioCue : SessionAudioCue {
    val connected = mutableListOf<String>()
    val participants = mutableListOf<String>()
    val fallbackEvents = mutableListOf<TransportFallback>()
    override fun playConnected(groupName: String) { connected += groupName }
    override fun playParticipantJoined(alias: String) { participants += alias }
    override fun playTransportFallback(fallback: TransportFallback) { fallbackEvents += fallback }
}

private class FakeAudioRoute : AudioRoute {
    var acquired = 0
    var released = 0
    var acquireResult = true
    var lastWaitForDeviceMs = -1L
    var lostListener: (() -> Unit)? = null
    override fun start(onLost: () -> Unit) { lostListener = onLost }
    override suspend fun acquireBluetoothSco(waitForDeviceMs: Long): Boolean {
        acquired++
        lastWaitForDeviceMs = waitForDeviceMs
        return acquireResult
    }
    override fun release() { released++ }
    override fun stop() = Unit
    fun loseSco() { lostListener?.invoke() }
}

private class FakeServiceControl(override var running: Boolean = false) : ServiceControl {
    val events = mutableListOf<String>()
    override fun showArmed() { running = true; events += "armed" }
    override fun showActive(handsFree: Boolean) { running = true; events += "active:$handsFree" }
    override fun stop() { running = false; events += "stop" }
}

private class FakeNotifications : NotificationSink {
    val events = mutableListOf<String>()
    override fun postConfirmation(trigger: BluetoothTrigger) { events += "confirm:${trigger.deviceAddress}" }
    override fun cancelConfirmation(address: String) { events += "cancel:$address" }
    override fun postSetupNeeded(trigger: BluetoothTrigger) { events += "setup:${trigger.deviceAddress}" }
    override fun postSessionStopped(reason: SessionEndReason) { events += "stopped:$reason" }
    override fun postBootReminder() { events += "boot" }
}

private class FakePermissions : RuntimePermissions {
    var missingArm = listOf<String>()
    var audioEnabled = true
    var denied = emptySet<Capability>()
    override fun state(capability: Capability) = CapabilityState(capability, emptyList(), emptyList())
    override fun isGranted(capability: Capability): Boolean =
        if (capability == Capability.AUDIO_CAPTURE) audioEnabled else capability !in denied
    override fun missingForArming(): List<String> = missingArm
}

private class RecordingPairingSignalClient : PairingSignalClient {
    val subscribed = mutableListOf<String>()
    val published = mutableListOf<PairingSignal>()

    override fun publish(topic: String, signal: PairingSignal): Boolean {
        published += signal
        return true
    }

    override fun subscribe(
        topic: String,
        onOpen: () -> Unit,
        onSignal: (PairingSignal) -> Unit,
    ): Closeable {
        subscribed += topic
        return Closeable { }
    }
}

private class FakeTransportFactory : TransportFactory {
    val adapters = mutableListOf<TransportAdapter>()
    val startedKinds = mutableListOf<LinkKind>()
    val stoppedKinds = mutableListOf<LinkKind>()
    override fun create(kind: LinkKind): TransportAdapter {
        val adapter = object : TransportAdapter {
            override val kind = kind
            var started = false
            var stopped = false
            override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
                started = true
                startedKinds += kind
                onState(TransportState.ACTIVE)
            }
            override fun stop() {
                stopped = true
                stoppedKinds += kind
            }
        }
        adapters += adapter
        return adapter
    }
}

private class Fixture(
    scope: TestScope,
    announceDelaySeconds: Int = 0,
    pairingSignalClient: PairingSignalClient = NoopPairingSignalClient,
) {
    val triggers = FakeTriggerRepository()
    val groups = FakeGroupProvider()
    val cores = FakeCoreFactory()
    val audio = FakeAudioRoute()
    val service = FakeServiceControl()
    val notifications = FakeNotifications()
    val permissions = FakePermissions()
    val transports = FakeTransportFactory()
    val cue = FakeAudioCue()
    val coordinator = SessionCoordinator(
        scope = scope.backgroundScope,
        ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        triggerRepository = triggers,
        groupProvider = groups,
        settingsSource = object : SessionSettingsSource {
            override suspend fun current(deviceAddress: String?) = SessionPreferences(
                "Rider",
                AudioPreset.BALANCED,
                20,
                AudioSettings(connectionAnnounceDelaySeconds = announceDelaySeconds),
            )
        },
        coreFactory = cores,
        audioRoute = audio,
        serviceControl = service,
        notifications = notifications,
        runtimePermissions = permissions,
        transportFactory = transports,
        audioCue = cue,
        pairingSignalClient = pairingSignalClient,
    )

    fun addTrigger(trigger: BluetoothTrigger) = triggers.store.value.let { triggers.store.value = it + trigger }
}

class SessionCoordinatorTest {
    @Test
    fun notificationModeTriggersConfirmationWithoutStartingCoreOrService() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom", autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION)
        f.addTrigger(trigger)

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(listOf("confirm:${trigger.deviceAddress}"), f.notifications.events)
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(0, f.audio.acquired)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun confirmationStartsJoinLastGroupSessionAndShowsActiveForeground() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertEquals(1, f.audio.acquired)
        assertEquals(1, f.cores.opened.size)
        assertEquals("jv1.test", f.cores.opened.single().inviteCode)
        assertTrue(f.cores.core.muted.isEmpty())
        assertEquals(listOf("active:false"), f.service.events)
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals("g1", f.coordinator.status.value.activeGroupId)
    }

    @Test
    fun sessionStartPlaysConnectedCueWithSavedGroupName() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")

        assertTrue(f.coordinator.startManualSession())
        runCurrent()

        assertEquals(listOf("Ruta Norte"), f.cue.connected)
    }

    @Test
    fun connectionCueWaitsConfiguredDelay() = runTest {
        val f = Fixture(this, announceDelaySeconds = 5)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")

        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(4_999L)
        runCurrent()
        assertTrue(f.cue.connected.isEmpty())
        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf("Ruta Norte"), f.cue.connected)
    }

    @Test
    fun connectionCueIsCancelledIfSessionStopsBeforeDelay() = runTest {
        val f = Fixture(this, announceDelaySeconds = 5)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")

        assertTrue(f.coordinator.startManualSession())
        f.coordinator.stopSession()
        advanceTimeBy(6_000L)
        runCurrent()

        assertTrue(f.cue.connected.isEmpty())
    }

    @Test
    fun handsFreeTriggerStartPlaysConnectedCueWithSavedGroupName() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Haylou GT5",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)

        assertEquals(Armed, f.coordinator.armHandsFree())
        f.coordinator.onTriggerConnected(trigger.deviceAddress)
        runCurrent()

        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals(listOf("Ruta Norte"), f.cue.connected)
        assertEquals(8_000L, f.audio.lastWaitForDeviceMs)
    }

    @Test
    fun joinLastGroupWithoutSavedGroupPostsSetupNotificationAndNeverCreatesSilently() = runTest {
        val f = Fixture(this)
        f.groups.saved = null
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertTrue(f.notifications.events.contains("setup:${trigger.deviceAddress}"))
        assertEquals(0, f.groups.createCalls)
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(0, f.audio.acquired)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun createNewGroupTriggerCreatesGroupAndStartsHostSession() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:02",
            deviceName = "Intercom",
            action = TriggerAction.CREATE_NEW_GROUP,
        )
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertEquals(1, f.groups.createCalls)
        assertEquals("jv1.new", f.cores.opened.single().inviteCode)
        assertEquals("g-new", f.coordinator.status.value.activeGroupId)
        assertEquals(1, f.audio.acquired)
    }

    @Test
    fun armingHandsFreeIsBlockedWhenPermissionsAreMissing() = runTest {
        val f = Fixture(this)
        f.permissions.missingArm = listOf("android.permission.RECORD_AUDIO")

        val result = f.coordinator.armHandsFree()

        assertEquals(MissingPermissions(listOf("android.permission.RECORD_AUDIO")), result)
        assertFalse(f.triggers.armed.value)
        assertTrue(f.service.events.isEmpty())
    }

    @Test
    fun armedHandsFreeAutoStartsOnTriggerConnection() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        assertEquals(Armed, f.coordinator.armHandsFree())
        assertTrue(f.triggers.armed.value)
        assertEquals(listOf("armed"), f.service.events)

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals(1, f.audio.acquired)
        assertEquals(listOf("armed", "active:true"), f.service.events)
    }

    @Test
    fun triggerDisconnectMutesStopsReleasesAudioAndKeepsHandsFreeArmed() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        f.coordinator.onTriggerDisconnected(trigger.deviceAddress)

        assertEquals(listOf(true), f.cores.core.muted)
        assertTrue(f.cores.core.stopped)
        assertEquals(1, f.audio.released)
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
        assertTrue(f.triggers.armed.value)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.TRIGGER_DISCONNECTED}"))
        assertEquals("armed", f.service.events.last())
    }

    @Test
    fun scoLossStopsSessionWithoutSpeakerFallbackAndNotifies() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)
        f.coordinator.confirmTrigger(trigger.deviceAddress)

        f.coordinator.onScoLost()

        assertEquals(listOf(true), f.cores.core.muted)
        assertTrue(f.cores.core.stopped)
        assertEquals(1, f.audio.released)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.SCO_LOST}"))
    }

    @Test
    fun disarmStopsActiveSessionAndClearsArmedFlag() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        f.coordinator.disarm()

        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
        assertFalse(f.triggers.armed.value)
        assertTrue(f.cores.core.stopped)
        assertEquals("stop", f.service.events.last())
    }

    @Test
    fun bootPostsReminderOnlyWhenArmedAndNeverStartsForeground() = runTest {
        val f = Fixture(this)
        f.triggers.armed.value = true

        f.coordinator.onBootCompleted()

        assertEquals(listOf("boot"), f.notifications.events)
        assertTrue(f.service.events.isEmpty())
    }

    @Test
    fun appVisibleRearmsOnlyWhenStoredArmedAndServiceNotRunning() = runTest {
        val f = Fixture(this)
        f.triggers.armed.value = true
        assertFalse(f.service.running)

        f.coordinator.onAppVisible()

        assertEquals(listOf("armed"), f.service.events)
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun missingMicrophoneBlocksConfirmation() = runTest {
        val f = Fixture(this)
        f.permissions.audioEnabled = false
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.MISSING_MICROPHONE, f.coordinator.confirmTrigger(trigger.deviceAddress))
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun manualSessionStartsWithoutBluetoothScoWhenGroupExists() = runTest {
        val f = Fixture(this)
        f.audio.acquireResult = false

        assertTrue(f.coordinator.startManualSession())

        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals(1, f.cores.opened.size)
        assertTrue(f.notifications.events.none { it.startsWith("stopped:") })
        assertEquals(0, f.audio.released)
    }

    @Test
    fun scoooFailureDuringStartMutesAndLeavesHandsFreeArmed() = runTest {
        val f = Fixture(this)
        f.audio.acquireResult = false
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertTrue(f.cores.opened.isEmpty())
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.START_FAILED}"))
    }

    @Test
    fun announcesRemoteParticipantOnceAfterNameGrace() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        assertTrue(f.coordinator.startManualSession())
        f.cores.core.participantsValue = listOf(
            ParticipantInfo("00000000000000000000000000000002", "Ana", false, false),
        )
        advanceTimeBy(2_000L)
        f.cores.core.participantsValue = f.cores.core.participantsValue
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf("Ana"), f.cue.participants)
        advanceTimeBy(500L)
        assertEquals(listOf("Ana"), f.cue.participants)
    }

    @Test
    fun remoteParticipantIsNotShownWhenNoLongerConnected() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        assertTrue(f.coordinator.startManualSession())
        f.cores.core.participantsValue = listOf(
            ParticipantInfo("00000000000000000000000000000002", "Ana", false, false),
        )
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, f.coordinator.status.value.participants.size)
        f.cores.core.participantsValue = emptyList()
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(0, f.coordinator.status.value.participants.size)
    }

    @Test
    fun togglingMuteDuringActiveSessionUpdatesCoreAndKeepsSessionActive() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)
        f.coordinator.confirmTrigger(trigger.deviceAddress)

        f.coordinator.setMuted(true)

        assertTrue(f.coordinator.status.value.muted)
        assertEquals(listOf(true), f.cores.core.muted)
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertFalse(f.cores.core.stopped)
    }

    @Test
    fun soloSessionStaysActiveWithoutPeersOrFailure() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertTrue(f.coordinator.status.value.connectedTransports.isEmpty())
        assertTrue(f.notifications.events.none { it.startsWith("stopped:") })
        assertFalse(f.notifications.events.any { it.contains("START_FAILED") })
    }

    @Test
    fun initialSoloSequenceUsesOneCarrierAtATime() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        assertTrue(f.coordinator.startManualSession())
        runCurrent()
        assertEquals(listOf(LinkKind.WIFI_DIRECT), f.transports.startedKinds)
        advanceTimeBy(LOCAL_BLE_GRACE_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), f.transports.startedKinds)
        assertEquals(listOf(LinkKind.WIFI_DIRECT), f.transports.stoppedKinds)
        advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS - LOCAL_BLE_GRACE_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(1, f.cores.core.internetOffers)
        assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), f.transports.stoppedKinds)
        assertTrue(f.coordinator.status.value.connectedTransports.isEmpty())
    }

    @Test
    fun internetCarrierProbesWifiWithoutStoppingInternet() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(30_000L + FALLBACK_POLL_MS)
        runCurrent()
        assertTrue(LinkKind.WIFI_DIRECT in f.transports.startedKinds)
        assertEquals(setOf(ConnectionTransport.INTERNET), f.coordinator.status.value.connectedTransports)
        assertFalse(LinkKind.BLE_L2CAP in f.transports.startedKinds)
    }

    @Test
    fun verifiedWifiCandidatePromotesAndStopsInternet() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(30_000L + FALLBACK_POLL_MS)
        runCurrent()
        f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.WIFI_DIRECT)
        advanceTimeBy(FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(setOf(ConnectionTransport.WIFI_DIRECT), f.coordinator.status.value.connectedTransports)
        assertTrue(LinkKind.WIFI_DIRECT in f.transports.startedKinds)
        assertEquals(ConnectionTransport.WIFI_DIRECT, TransportPolicy.highest(f.coordinator.status.value.connectedTransports))
        assertEquals(null, f.coordinator.status.value.transportFallback)
    }

    @Test
    fun unverifiedProbeIsStoppedAfterWindowAndKeepsInternet() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(30_000L + TransportPolicy.WIFI_PROBE_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(setOf(ConnectionTransport.INTERNET), f.coordinator.status.value.connectedTransports)
        assertTrue(LinkKind.WIFI_DIRECT in f.transports.stoppedKinds)
    }

    @Test
    fun internetOfferFailureIsRetriedOnNextCycleWithoutStoppingSession() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.failInternetOffer = true
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(1, f.cores.core.internetOffers)
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        f.cores.core.failInternetOffer = false
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(2, f.cores.core.internetOffers)
    }

    @Test
    fun statusPublishesConnectedTransportsFromCore() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.verifiedTransportValues =
            setOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.INTERNET)
        f.cores.core.internetStateValue = "connected"
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(
            setOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.INTERNET),
            f.coordinator.status.value.connectedTransports,
        )
    }

    @Test
    fun internetFallbackStartsAutomaticPairing() = runTest {
        val signal = RecordingPairingSignalClient()
        val f = Fixture(this, pairingSignalClient = signal)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.pairingTopicValue = "pairing-topic"
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(1, f.cores.core.internetOffers)
        assertEquals(listOf("pairing-topic"), signal.subscribed)
    }

    @Test
    fun localLinkConnectedBeforeTimeoutSkipsBluetoothAndInternet() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.WIFI_DIRECT)
        assertTrue(f.coordinator.startManualSession())
        advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS + FALLBACK_POLL_MS)
        runCurrent()
        assertEquals(listOf(LinkKind.WIFI_DIRECT), f.transports.startedKinds)
        assertEquals(0, f.cores.core.internetOffers)
        assertTrue(f.cue.fallbackEvents.isEmpty())
    }

    @Test
    fun wifiDirectDeniedStartsBluetoothImmediately() = runTest {
        val f = Fixture(this)
        f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
        f.permissions.denied = setOf(Capability.WIFI_DIRECT)
        assertTrue(f.coordinator.startManualSession())
        runCurrent()
        assertEquals(listOf(LinkKind.BLE_L2CAP), f.transports.startedKinds)
    }

    private companion object {
        const val FALLBACK_POLL_MS = 250L
        const val LOCAL_BLE_GRACE_MS = 8_000L
        const val LOCAL_INTERNET_FALLBACK_MS = 15_000L
    }
}
