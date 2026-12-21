package com.agustingigena.jumpvoice.transport.wifi

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportAdapter
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.IoLinkSocket
import com.agustingigena.jumpvoice.transport.LinkConnection
import com.agustingigena.jumpvoice.transport.epochBucket
import com.agustingigena.jumpvoice.transport.toHex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class WifiDirectTransport(
    private val facade: WifiP2pFacade,
    private val socketFactory: P2pSocketFactory,
    private val scope: CoroutineScope,
    private val port: Int = DEFAULT_PORT,
    private val locationEnabled: () -> Boolean = { true },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val discoveryIntervalMs: Long = DEFAULT_DISCOVERY_INTERVAL_MS,
    private val maxQueuedBytes: Int = MAX_QUEUED_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransportAdapter {
    override val kind: LinkKind = LinkKind.WIFI_DIRECT
    private var started = false
    private var core: SessionCore? = null
    private var onState: ((TransportState) -> Unit)? = null
    private var localNodeId = ""
    private var currentTag = ""
    private var currentEpoch = -1L
    private val peers = mutableMapOf<String, Peer>()
    private var inGroup = false
    private var isOwner = false
    private var connectingTo: String? = null
    private var connectRetryJob: Job? = null
    private var connectRetryCount = 0
    private var discoveryJob: Job? = null
    private var serverJob: Job? = null
    private var clientJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private val connections = CopyOnWriteArrayList<LinkConnection>()

    override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
        if (started) return
        if (!locationEnabled()) {
            onState(TransportState.UNAVAILABLE)
            return
        }
        started = true
        this.core = core
        this.onState = onState
        localNodeId = core.localNodeId.lowercase()
        currentEpoch = epochBucket(clock())
        currentTag = core.discoveryTag(currentEpoch).toHex()
        onState(TransportState.STARTING)
        try {
            facade.start(SERVICE_INSTANCE, SERVICE_TYPE, txt(), ::onService, ::onConnectionChanged, ::onFailure)
        } catch (_: SecurityException) {
            report(TransportState.UNAVAILABLE)
            return
        }
        discoveryJob = scope.launch {
            while (isActive && started) {
                delay(discoveryIntervalMs)
                val epoch = epochBucket(clock())
                if (epoch != currentEpoch) {
                    currentEpoch = epoch
                    currentTag = core.discoveryTag(epoch).toHex()
                    facade.updateLocalService(SERVICE_INSTANCE, SERVICE_TYPE, txt())
                }
                if (!inGroup && connectingTo == null) facade.discoverServices()
            }
        }
    }

    private fun txt(): Map<String, String> = mapOf(
        "tag" to currentTag,
        "node" to localNodeId,
        "go" to if (isOwner) "1" else "0",
        "port" to port.toString(),
    )

    private fun onService(device: P2pDevice, record: Map<String, String>) {
        val recordTag = record["tag"]?.lowercase()?.take(16) ?: return
        val localPrefix = localNodeId.takeLast(8)
        val peerNodeId = record["node"]?.lowercase()?.takeLast(8) ?: return
        if (!started || recordTag != currentTag.take(16)) return
        if (peerNodeId == localPrefix) return
        peers[device.deviceAddress] = Peer(device.deviceAddress, device.deviceName, peerNodeId, record["go"] == "1")
        if (inGroup || connectingTo != null) return
        val target = peers.values.minByOrNull { it.nodeId } ?: return
        val ownerIntent = if (localPrefix < target.nodeId) {
            GROUP_OWNER_INTENT_MAX
        } else {
            GROUP_OWNER_INTENT_MIN
        }
        connectToPeer(target, ownerIntent)
    }

    private fun connectToPeer(peer: Peer, ownerIntent: Int, retry: Boolean = false) {
        if (connectingTo != null) return
        if (!retry) {
            connectRetryJob?.cancel()
            connectRetryCount = 0
        }
        connectingTo = peer.address
        facade.connect(peer.address, ownerIntent) { ok, reason ->
            if (ok) {
                connectRetryCount = 0
                return@connect
            }
            connectingTo = null
            if (started && !inGroup && reason == 0 && connectRetryCount < MAX_CONNECT_RETRIES) {
                connectRetryCount++
                connectRetryJob?.cancel()
                connectRetryJob = scope.launch {
                    delay(CONNECT_RETRY_DELAY_MS)
                    if (started && !inGroup && connectingTo == null) {
                        val latest = peers[peer.address] ?: peer
                        val intent = if (localNodeId.takeLast(8) < latest.nodeId) {
                            GROUP_OWNER_INTENT_MAX
                        } else {
                            GROUP_OWNER_INTENT_MIN
                        }
                        connectToPeer(latest, intent, retry = true)
                    }
                }
            } else {
                connectRetryCount = 0
                report(TransportState.UNAVAILABLE)
            }
        }
    }

    private fun onConnectionChanged() {
        if (!started) return
        facade.requestConnectionInfo { info ->
            if (!started) return@requestConnectionInfo
            if (info == null) {
                if (inGroup) {
                    resetGroupState()
                } else if (connectingTo != null) {
                    connectingTo = null
                    connectRetryJob?.cancel()
                    connectRetryCount = 0
                    report(TransportState.STARTING)
                    if (started) runCatching { facade.discoverServices() }
                }
                return@requestConnectionInfo
            }
            val wasInGroup = inGroup
            inGroup = true
            isOwner = info.isGroupOwner
            connectingTo = null
            connectRetryJob?.cancel()
            connectRetryCount = 0
            if (!wasInGroup) {
                facade.updateLocalService(SERVICE_INSTANCE, SERVICE_TYPE, txt())
                report(TransportState.ACTIVE)
            }
            if (isOwner) startServerLoop() else startClientLoop(info.groupOwnerAddress)
        }
    }

    private fun startServerLoop() {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch(ioDispatcher) {
            try {
                val server = socketFactory.openServer(port)
                serverSocket = server
                while (isActive && started && isOwner) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    handleSocket(socket, null)
                }
            } catch (_: Exception) {
                if (started) report(TransportState.UNAVAILABLE)
            }
        }
    }

    private fun startClientLoop(ownerAddress: String) {
        if (clientJob?.isActive == true) return
        clientJob = scope.launch(ioDispatcher) {
            var backoffMs = 500L
            while (isActive && started && inGroup && !isOwner) {
                try {
                    val socket = socketFactory.connect(ownerAddress, port)
                    val connection = handleSocket(socket, ownerAddress)
                    connection.awaitClosed()
                    backoffMs = 500L
                } catch (_: Exception) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                }
            }
        }
    }

    private fun handleSocket(socket: java.net.Socket, remoteHint: String?): LinkConnection {
        connections.removeAll { it.closed }
        val linkSocket = IoLinkSocket(socket.getInputStream(), socket.getOutputStream()) {
            runCatching { socket.close() }
        }
        val connection = LinkConnection(
            core = core ?: error("Transport started without core"),
            kind = LinkKind.WIFI_DIRECT,
            remoteHint = remoteHint,
            socket = linkSocket,
            scope = scope,
            dispatcher = ioDispatcher,
            maxQueuedBytes = maxQueuedBytes,
        )
        connections += connection
        return connection
    }

    private fun resetGroupState() {
        inGroup = false
        isOwner = false
        connectingTo = null
        connectRetryJob?.cancel()
        connectRetryJob = null
        connectRetryCount = 0
        serverJob?.cancel()
        serverJob = null
        clientJob?.cancel()
        clientJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        connections.toList().forEach { it.close() }
        connections.clear()
        report(TransportState.STARTING)
        if (started) runCatching { facade.discoverServices() }
    }

    override fun stop() {
        if (!started) return
        started = false
        discoveryJob?.cancel(); discoveryJob = null
        connectRetryJob?.cancel(); connectRetryJob = null
        connectRetryCount = 0
        serverJob?.cancel(); serverJob = null
        clientJob?.cancel(); clientJob = null
        runCatching { serverSocket?.close() }; serverSocket = null
        connections.toList().forEach { it.close() }
        connections.clear()
        runCatching { facade.removeGroup() }
        runCatching { facade.stop() }
        peers.clear()
        inGroup = false; isOwner = false; connectingTo = null
        onState?.invoke(TransportState.STOPPED)
    }

    private fun onFailure(message: String) {
        android.util.Log.w("JumpVoiceWifi", "transport failure=$message")
        if (started) report(TransportState.UNAVAILABLE)
    }

    private fun report(state: TransportState) {
        if (started) onState?.invoke(state)
    }

    private data class Peer(val address: String, val name: String, val nodeId: String, val isGo: Boolean)

    companion object {
        const val DEFAULT_PORT = 47800
        const val MAX_QUEUED_BYTES = 256 * 1024
        const val DEFAULT_DISCOVERY_INTERVAL_MS = 10_000L
        const val GROUP_OWNER_INTENT_MIN = 0
        const val GROUP_OWNER_INTENT_MAX = 15
        const val CONNECT_RETRY_DELAY_MS = 1_500L
        const val MAX_CONNECT_RETRIES = 5
        const val SERVICE_INSTANCE = "_jv"
        const val SERVICE_TYPE = "_jv._tcp"
    }
}
