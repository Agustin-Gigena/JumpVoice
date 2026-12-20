package com.agustingigena.jumpvoice.transport.ble

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

private class FakeBleSocket(
    private val bytes: ByteArray = ByteArray(0),
) : BleL2capSocket {
    override val input: InputStream = ByteArrayInputStream(bytes)
    override val output: OutputStream = ByteArrayOutputStream()
    override fun close() = Unit
}

private class FakeBleServer(private val socket: BleL2capSocket) : BleL2capServerSocket {
    var closed = false
    private var accepted = false
    override val psm: Int = 0x1234
    override fun accept(): BleL2capSocket {
        if (!accepted) { accepted = true; return socket }
        throw IOException("closed")
    }
    override fun close() { closed = true }
}

private class FakeBleFacade : BleL2capFacade {
    var openServerError: Exception? = null
    var peerListener: ((BlePeer) -> Unit)? = null
    var advertisedUuid: UUID? = null
    var advertisedPsm: Int? = null
    val connects = mutableListOf<Pair<String, Int>>()
    var stopped = false
    var scanning = false
    val server = FakeBleServer(FakeBleSocket("incoming".toByteArray()))
    override fun startAdvertising(serviceUuid: UUID, psm: Int, nodeId: String, onFailure: (String) -> Unit) {
        advertisedUuid = serviceUuid; advertisedPsm = psm
    }
    override fun stopAdvertising() = Unit
    override fun startScanning(serviceUuids: List<UUID>, onPeer: (BlePeer) -> Unit, onFailure: (String) -> Unit) {
        peerListener = onPeer; scanning = true
    }
    override fun stopScanning() { scanning = false }
    override fun openServer(): BleL2capServerSocket {
        openServerError?.let { throw it }
        return server
    }
    override fun connect(deviceAddress: String, psm: Int): BleL2capSocket {
        connects += deviceAddress to psm
        return FakeBleSocket()
    }
    override fun stop() { stopped = true; stopScanning() }
    fun emitPeer(peer: BlePeer) { peerListener?.invoke(peer) }
}

private class BleTestCore(val nodeId: String) : SessionCore {
    override val localNodeId = nodeId
    val received = ByteArrayOutputStream()
    var attachedKind: LinkKind? = null
    override fun discoveryTag(epochBucket: Long) = ByteArray(16) { 0x22 }
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attachedKind = kind; return 1L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class BleL2capTransportTest {
    @Test
    fun lowerNodePrefixInitiatesConnectionAndHigherWaits() {
        val facade = FakeBleFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = BleL2capTransport(facade, scope, rotationIntervalMs = 60_000)
        transport.start(BleTestCore("00000000000000000000000000000001")) {}
        facade.emitPeer(BlePeer("AA:BB:CC:DD:EE:01", psm = 0x2345, nodePrefix = "ffffffffffffffff"))
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline && facade.connects.isEmpty()) Thread.sleep(10)
        assertEquals(listOf("AA:BB:CC:DD:EE:01" to 0x2345), facade.connects)
        transport.stop(); scope.cancel()

        val facade2 = FakeBleFacade()
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport2 = BleL2capTransport(facade2, scope2, rotationIntervalMs = 60_000)
        transport2.start(BleTestCore("ffffffffffffffff0000000000000000")) {}
        facade2.emitPeer(BlePeer("AA:BB:CC:DD:EE:02", psm = 0x2346, nodePrefix = "0000000000000000"))
        Thread.sleep(100)
        assertTrue(facade2.connects.isEmpty())
        transport2.stop(); scope2.cancel()
    }

    @Test
    fun openServerFailureReportsUnavailableWithoutThrowing() {
        val facade = FakeBleFacade().apply { openServerError = IOException("Error: -1") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val states = mutableListOf<TransportState>()
        val transport = BleL2capTransport(facade, scope, rotationIntervalMs = 60_000)
        transport.start(BleTestCore("00000000000000000000000000000001")) { states += it }
        assertTrue(states.contains(TransportState.STARTING))
        assertTrue(states.contains(TransportState.UNAVAILABLE))
        transport.stop()
        scope.cancel()
    }

    @Test
    fun incomingServerSocketAttachesBleLinkAndStopsCleanly() {
        val facade = FakeBleFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = BleTestCore("00000000000000000000000000000009")
        val transport = BleL2capTransport(facade, scope, rotationIntervalMs = 60_000)
        transport.start(core) {}
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline && core.received.toString() != "incoming") Thread.sleep(10)
        assertEquals("incoming", core.received.toString())
        assertEquals(LinkKind.BLE_L2CAP, core.attachedKind)
        transport.stop()
        assertTrue(facade.stopped)
        assertTrue(facade.server.closed)
        scope.cancel()
    }
}
