package com.agustingigena.jumpvoice.session

import java.io.Closeable

data class PairingSignal(
    val kind: String,
    val from: String,
    val code: String,
)

interface PairingSignalClient {
    fun publish(topic: String, signal: PairingSignal): Boolean

    fun subscribe(
        topic: String,
        onOpen: () -> Unit,
        onSignal: (PairingSignal) -> Unit,
    ): Closeable
}

object NoopPairingSignalClient : PairingSignalClient {
    override fun publish(topic: String, signal: PairingSignal): Boolean = false

    override fun subscribe(
        topic: String,
        onOpen: () -> Unit,
        onSignal: (PairingSignal) -> Unit,
    ): Closeable = Closeable { }
}

/**
 * Automatic Internet P2P signaling using only the group/session code.
 *
 * Both nodes listen on a topic derived from the group key. On stream open they
 * announce themselves; the node with the lower node id publishes its offer and
 * the higher node accepts it and returns the answer. Audio stays peer-to-peer.
 */
class InternetPairing(
    private val core: SessionCore,
    private val signalClient: PairingSignalClient,
    private val initialOfferCode: String,
    private val localNodeId: String = core.localNodeId.lowercase(),
    private val topic: String = core.pairingTopic(),
) : Closeable {
    @Volatile private var closed = false
    @Volatile private var subscription: Closeable? = null
    @Volatile private var acceptedOfferCode: String? = null
    @Volatile private var answerCode: String? = null
    @Volatile private var acceptedAnswerCode: String? = null

    fun start() {
        if (topic.isBlank() || initialOfferCode.isBlank() || closed) return
        if (subscription != null) return
        subscription = runCatching {
            signalClient.subscribe(topic, ::onStreamOpen, ::onSignal)
        }.getOrNull()
    }

    private fun onStreamOpen() {
        if (closed) return
        publish(KIND_HELLO, "")
    }

    private fun onSignal(signal: PairingSignal) {
        if (closed) return
        if (core.internetState() == "connected") return
        val peer = signal.from.trim().lowercase()
        if (peer.isEmpty() || peer == localNodeId) return
        if (localNodeId < peer) {
            handleAsOfferer(signal)
        } else {
            handleAsAnswerer(signal)
        }
    }

    private fun handleAsOfferer(signal: PairingSignal) {
        when (signal.kind) {
            KIND_HELLO -> publish(KIND_OFFER, initialOfferCode)
            KIND_ANSWER -> {
                if (signal.code.isBlank() || signal.code == acceptedAnswerCode) return
                val ok = runCatching { core.acceptInternetAnswer(signal.code) }.isSuccess
                if (ok) acceptedAnswerCode = signal.code
            }
        }
    }

    private fun handleAsAnswerer(signal: PairingSignal) {
        when (signal.kind) {
            KIND_HELLO -> {
                if (answerCode == null) {
                    publish(KIND_HELLO, "")
                } else {
                    publish(KIND_ANSWER, answerCode.orEmpty())
                }
            }
            KIND_OFFER -> {
                val code = signal.code
                if (code.isBlank()) return
                if (code == acceptedOfferCode) {
                    answerCode?.let { publish(KIND_ANSWER, it) }
                    return
                }
                val answer = runCatching { core.acceptInternetOffer(code) }.getOrNull() ?: return
                acceptedOfferCode = code
                answerCode = answer
                publish(KIND_ANSWER, answer)
            }
        }
    }

    private fun publish(kind: String, code: String) {
        if (closed) return
        runCatching { signalClient.publish(topic, PairingSignal(kind, localNodeId, code)) }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { subscription?.close() }
        subscription = null
    }

    private companion object {
        const val KIND_HELLO = "hello"
        const val KIND_OFFER = "offer"
        const val KIND_ANSWER = "answer"
    }
}
