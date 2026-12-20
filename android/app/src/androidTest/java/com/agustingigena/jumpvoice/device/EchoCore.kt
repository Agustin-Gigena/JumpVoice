package com.agustingigena.jumpvoice.device

import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EchoCore(
    override val localNodeId: String,
    private val invite: String,
) : SessionCore {
    private val nextLink = AtomicLong(1)
    private val ios = CopyOnWriteArrayList<LinkIo>()
    val attached = AtomicInteger(0)
    val receivedChunks = AtomicInteger(0)
    private val receivedBuffer = ByteArrayOutputStream()

    override fun discoveryTag(epochBucket: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(invite.toByteArray())
        return digest.copyOf(16)
    }

    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        ios += io
        attached.incrementAndGet()
        io.write("jv-device-lab:$localNodeId".toByteArray())
        return nextLink.getAndIncrement()
    }

    override fun receive(linkId: Long, bytes: ByteArray) {
        synchronized(receivedBuffer) { receivedBuffer.write(bytes) }
        receivedChunks.incrementAndGet()
    }

    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() {
        ios.forEach { it.close() }
        ios.clear()
    }

    fun receivedString(): String = synchronized(receivedBuffer) { receivedBuffer.toString(Charsets.UTF_8.name()) }

    fun sendToAll(payload: ByteArray): Int = ios.count { it.write(payload) }
}
