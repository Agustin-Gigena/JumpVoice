package com.agustingigena.jumpvoice.transport.wifi

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

private class FakeWifiP2pFacade : WifiP2pFacade {
    var serviceListener: ((P2pDevice, Map<String, String>) -> Unit)? = null
    var connectionListener: (() -> Unit)? = null
    var connectionInfo: P2pConnectionInfo? = null
    var createdGroups = 0
    val connects = mutableListOf<Pair<String, Int>>()
    var failNextConnect = false
    var removedGroups = 0
    var stopped = false
    var localTxt: Map<String, String> = emptyMap()
    override fun start(instanceName: String, serviceType: String, txt: Map<String, String>, onService: (P2pDevice, Map<String, String>) -> Unit, onConnectionChanged: () -> Unit, onFailure: (String) -> Unit) {
        serviceListener = onService; connectionListener = onConnectionChanged; localTxt = txt
    }
    override fun updateLocalService(instanceName: String, serviceType: String, txt: Map<String, String>) { localTxt = txt }
    override fun discoverServices() = Unit
    override fun createGroup(onResult: (Boolean) -> Unit) { createdGroups++; onResult(true) }
    override fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean, Int?) -> Unit) {
        connects += deviceAddress to groupOwnerIntent
        if (failNextConnect) {
            failNextConnect = false
            onResult(false, 0)
        } else {
            onResult(true, null)
        }
    }
    override fun requestGroupInfo(onInfo: (P2pGroupInfo?) -> Unit) = onInfo(null)
    override fun requestConnectionInfo(onInfo: (P2pConnectionInfo?) -> Unit) = onInfo(connectionInfo)
    override fun removeGroup() { removedGroups++ }
    override fun stop() { stopped = true }
    fun emitService(device: P2pDevice, txt: Map<String, String>) { serviceListener?.invoke(device, txt) }
    fun emitConnection() { connectionListener?.invoke() }
}

private class FakeSocketCore(val nodeId: String, val tag: ByteArray) : SessionCore {
    override val localNodeId = nodeId
    val received = ByteArrayOutputStream()
    var attached = false
    override fun discoveryTag(epochBucket: Long) = tag
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attached = true; return 1L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class WifiDirectTransportTest {
    private val tag = ByteArray(16) { 0x11 }
    private val tagHex = "11".repeat(16)
    private val factory = object : P2pSocketFactory {
        override fun openServer(port: Int): ServerSocket = error("not used")
        override fun connect(address: String, port: Int): Socket = error("not used")
    }

    private fun record(nodeId: String, go: Boolean) = mapOf(
        "tag" to tagHex, "node" to nodeId, "go" to if (go) "1" else "0", "port" to "47800",
    )

    @Test
    fun smallestNodeIdInitiatesGroupOwnerNegotiationAndIgnoresMismatchedTag() {
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = WifiDirectTransport(facade, factory, scope, discoveryIntervalMs = 60_000)
        val core = FakeSocketCore("00000000000000000000000000000001", tag)
        transport.start(core) {}
        facade.emitService(P2pDevice("peer", "Peer"), mapOf("tag" to "ff".repeat(16), "node" to "00000000000000000000000000000009"))
        assertEquals(0, facade.createdGroups)
        assertTrue(facade.connects.isEmpty())
        facade.emitService(P2pDevice("peer", "Peer"), record("00000000000000000000000000000009", false))
        assertEquals(listOf("peer" to WifiDirectTransport.GROUP_OWNER_INTENT_MAX), facade.connects)
        transport.stop(); scope.cancel()
    }

    @Test
    fun retriesConnectWhenPeerIsNotYetRegistered() {
        val facade = FakeWifiP2pFacade()
        facade.failNextConnect = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = WifiDirectTransport(facade, factory, scope, discoveryIntervalMs = 60_000)
        transport.start(FakeSocketCore("00000000000000000000000000000001", tag)) {}
        facade.emitService(P2pDevice("peer", "Peer"), record("00000000000000000000000000000009", false))
        assertEquals(1, facade.connects.size)
        Thread.sleep(WifiDirectTransport.CONNECT_RETRY_DELAY_MS + 300)
        assertEquals(2, facade.connects.size)
        transport.stop(); scope.cancel()
    }

    @Test
    fun existingGroupOwnerIsJoinedAsClientAndMismatchedTagIgnored() {
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = WifiDirectTransport(facade, factory, scope, discoveryIntervalMs = 60_000)
        transport.start(FakeSocketCore("00000000000000000000000000000009", tag)) {}
        facade.emitService(P2pDevice("owner", "Owner"), mapOf("tag" to "ff".repeat(16), "node" to "00000000000000000000000000000001", "go" to "1"))
        assertTrue(facade.connects.isEmpty())
        facade.emitService(P2pDevice("owner", "Owner"), record("00000000000000000000000000000001", true))
        assertEquals(listOf("owner" to WifiDirectTransport.GROUP_OWNER_INTENT_MIN), facade.connects)
        assertEquals(0, facade.createdGroups)
        transport.stop(); scope.cancel()
    }

    @Test
    fun ownerAcceptsTcpClientAndAttachesLink() {
        val server = ServerSocket(0)
        val loopbackFactory = object : P2pSocketFactory {
            override fun openServer(port: Int): ServerSocket = server
            override fun connect(address: String, port: Int): Socket = error("not used")
        }
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = FakeSocketCore("00000000000000000000000000000001", tag)
        val transport = WifiDirectTransport(facade, loopbackFactory, scope, port = 0)
        transport.start(core) {}
        facade.connectionInfo = P2pConnectionInfo("127.0.0.1", isGroupOwner = true)
        facade.emitConnection()
        val client = Socket("127.0.0.1", server.localPort)
        client.getOutputStream().write("ping".toByteArray())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && core.received.toString() != "ping") Thread.sleep(20)
        assertEquals("ping", core.received.toString())
        assertTrue(core.attached)
        client.close(); transport.stop(); server.close(); scope.cancel()
    }
}
