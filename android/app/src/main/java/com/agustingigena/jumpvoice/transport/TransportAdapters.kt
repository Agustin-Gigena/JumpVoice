package com.agustingigena.jumpvoice.transport

import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

const val DISCOVERY_TAG_EPOCH_SECONDS = 300L

fun epochBucket(nowMs: Long): Long = (nowMs / 1000L) / DISCOVERY_TAG_EPOCH_SECONDS

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

interface LinkSocket : Closeable {
    val input: InputStream
    val output: OutputStream
}

class IoLinkSocket(
    override val input: InputStream,
    override val output: OutputStream,
    private val onClose: () -> Unit,
) : LinkSocket {
    override fun close() {
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { onClose() }
    }
}

class LinkConnection(
    private val core: SessionCore,
    private val kind: LinkKind,
    val remoteHint: String?,
    private val socket: LinkSocket,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val maxQueuedBytes: Int,
    private val onClosed: () -> Unit = {},
) : Closeable {
    private val closing = AtomicBoolean(false)
    private val closedFlag = AtomicBoolean(false)
    private val queuedBytes = AtomicInteger(0)
    private val queue = Channel<ByteArray>(Channel.UNLIMITED)
    private val closedSignal = CompletableDeferred<Unit>()
    private var detach: (() -> Unit)? = null
    private var writer: Job? = null
    private var reader: Job? = null
    val linkId: Long
    val closed: Boolean get() = closedFlag.get()

    init {
        linkId = core.attachLink(kind, remoteHint, object : LinkIo {
            override fun write(bytes: ByteArray): Boolean = enqueue(bytes)
            override fun close() { this@LinkConnection.close() }
        })
        detach = { core.detachLink(linkId) }
        writer = scope.launch(dispatcher) { writeLoop() }
        reader = scope.launch(dispatcher) { readLoop() }
    }

    fun write(bytes: ByteArray): Boolean = enqueue(bytes)

    suspend fun awaitClosed() { closedSignal.await() }

    private fun enqueue(bytes: ByteArray): Boolean {
        if (closedFlag.get()) return false
        while (true) {
            val current = queuedBytes.get()
            if (current + bytes.size > maxQueuedBytes) return false
            if (queuedBytes.compareAndSet(current, current + bytes.size)) break
        }
        if (queue.trySend(bytes).isFailure) {
            queuedBytes.addAndGet(-bytes.size)
            return false
        }
        return true
    }

    private suspend fun writeLoop() {
        try {
            socket.output.use { output ->
                for (chunk in queue) {
                    output.write(chunk)
                    output.flush()
                    queuedBytes.addAndGet(-chunk.size)
                }
            }
        } catch (_: Exception) {
            close()
        }
    }

    private suspend fun readLoop() {
        try {
            socket.input.use { input ->
                val buffer = ByteArray(4096)
                while (!closedFlag.get()) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) core.receive(linkId, buffer.copyOf(read))
                }
            }
        } catch (_: Exception) {
        } finally {
            close()
        }
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        queue.close()
        runCatching { socket.close() }
        writer?.cancel()
        reader?.cancel()
        runCatching { detach?.invoke() }
        closedFlag.set(true)
        closedSignal.complete(Unit)
        onClosed()
    }
}
