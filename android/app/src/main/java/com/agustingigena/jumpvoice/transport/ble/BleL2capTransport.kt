package com.agustingigena.jumpvoice.transport.ble

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportAdapter
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.IoLinkSocket
import com.agustingigena.jumpvoice.transport.LinkConnection
import com.agustingigena.jumpvoice.transport.epochBucket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

class BleL2capTransport(
    private val facade: BleL2capFacade,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val rotationIntervalMs: Long = 300_000L,
    private val maxQueuedBytes: Int = MAX_QUEUED_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransportAdapter {
    override val kind: LinkKind = LinkKind.BLE_L2CAP
    private var started = false
    private var core: SessionCore? = null
    private var onState: ((TransportState) -> Unit)? = null
    private var localNodeId = ""
    private var localPrefix = ""
    private var server: BleL2capServerSocket? = null
    private var acceptJob: Job? = null
    private var rotationJob: Job? = null
    private val connections = CopyOnWriteArrayList<LinkConnection>()
    private val pendingConnects = mutableSetOf<String>()

    override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
        if (started) return
        started = true
        this.core = core
        this.onState = onState
        localNodeId = core.localNodeId.lowercase()
        localPrefix = BleAdvertisement.nodePrefix(localNodeId)
        onState(TransportState.STARTING)
        try {
            val socketServer = facade.openServer()
            server = socketServer
            val epoch = currentEpoch()
            facade.startAdvertising(uuidFor(core, epoch), socketServer.psm, localNodeId, ::onFailure)
            startScanning(core, epoch)
            acceptJob = scope.launch(ioDispatcher) {
                while (isActive && started) {
                    val incoming = try { socketServer.accept() } catch (_: Exception) { break }
                    handleSocket(incoming, null)
                }
            }
            rotationJob = scope.launch {
                while (isActive && started) {
                    delay(rotationIntervalMs)
                    val nextEpoch = currentEpoch()
                    facade.stopAdvertising()
                    facade.stopScanning()
                    facade.startAdvertising(uuidFor(core, nextEpoch), socketServer.psm, localNodeId, ::onFailure)
                    startScanning(core, nextEpoch)
                }
            }
            onState(TransportState.ACTIVE)
        } catch (error: Exception) {
            onFailure("ble unavailable: ${error.javaClass.simpleName}")
        }
    }

    private fun currentEpoch(): Long = epochBucket(clock())

    private fun uuidFor(core: SessionCore, epoch: Long) =
        BleAdvertisement.uuidForTag(core.discoveryTag(epoch))

    private fun startScanning(core: SessionCore, epoch: Long) {
        val uuids = listOf(epoch - 1, epoch, epoch + 1).map { uuidFor(core, it) }
        facade.startScanning(uuids, ::onPeer, ::onFailure)
    }

    private fun onPeer(peer: BlePeer) {
        if (!started) return
        // Only the node with the smaller prefix initiates; the other side waits for accept().
        if (localPrefix >= peer.nodePrefix) return
        if (pendingConnects.contains(peer.deviceAddress)) return
        if (connections.any { !it.closed && it.remoteHint == peer.deviceAddress }) return
        pendingConnects += peer.deviceAddress
        scope.launch(ioDispatcher) {
            try {
                val socket = facade.connect(peer.deviceAddress, peer.psm)
                pendingConnects -= peer.deviceAddress
                handleSocket(socket, peer.deviceAddress)
            } catch (_: Exception) {
                pendingConnects -= peer.deviceAddress
            }
        }
    }

    private fun handleSocket(socket: BleL2capSocket, remoteHint: String?) {
        connections.removeAll { it.closed }
        val linkSocket = IoLinkSocket(socket.input, socket.output) {
            runCatching { socket.close() }
        }
        val connection = LinkConnection(
            core = core ?: return,
            kind = LinkKind.BLE_L2CAP,
            remoteHint = remoteHint,
            socket = linkSocket,
            scope = scope,
            dispatcher = ioDispatcher,
            maxQueuedBytes = maxQueuedBytes,
        )
        connections += connection
    }

    override fun stop() {
        if (!started) return
        started = false
        rotationJob?.cancel(); rotationJob = null
        acceptJob?.cancel(); acceptJob = null
        runCatching { server?.close() }; server = null
        connections.toList().forEach { it.close() }
        connections.clear()
        pendingConnects.clear()
        runCatching { facade.stop() }
        onState?.invoke(TransportState.STOPPED)
    }

    private fun onFailure(message: String) {
        if (started) onState?.invoke(TransportState.UNAVAILABLE)
    }

    companion object {
        const val MAX_QUEUED_BYTES = 8 * 1024
    }
}
