package com.agustingigena.jumpvoice.transport

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class BlockingInputStream : InputStream() {
    private val gate = CountDownLatch(1)
    override fun read(): Int { gate.await(); return -1 }
    override fun read(b: ByteArray, off: Int, len: Int): Int { gate.await(); return -1 }
    override fun close() { gate.countDown() }
}

private class BlockingOutputStream : OutputStream() {
    val gate = CountDownLatch(1)
    val bytes = ByteArrayOutputStream()
    override fun write(b: Int) { gate.await(); bytes.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) { gate.await(); bytes.write(b, off, len) }
}

private class TestCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    var attached = 0
    var detached = 0
    val received = ByteArrayOutputStream()
    var io: LinkIo? = null
    override fun discoveryTag(epochBucket: Long) = ByteArray(16)
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attached++; this.io = io; return 7L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) { detached++ }
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class LinkConnectionTest {
    @Test
    fun writeReturnsFalseWhenQueueIsFullAndForwardsAfterDrain() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = TestCore()
        val output = BlockingOutputStream()
        val connection = LinkConnection(
            core, LinkKind.BLE_L2CAP, "peer",
            IoLinkSocket(BlockingInputStream(), output) {},
            scope, Dispatchers.IO, maxQueuedBytes = 8,
        )
        try {
            assertTrue(connection.write(ByteArray(8) { 1 }))
            assertFalse(connection.write(byteArrayOf(2)))
            output.gate.countDown()
            waitUntil(2_000) { connection.write(byteArrayOf(3)) }
            waitUntil(2_000) { output.bytes.size() == 9 }
            assertEquals(9, output.bytes.size())
        } finally {
            connection.close()
            scope.cancel()
        }
        assertEquals(7L, connection.linkId)
        assertEquals(1, core.detached)
        assertEquals(2, core.attached + 1)
    }

    @Test
    fun readLoopForwardsBytesAndDetachesOnceOnEof() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = TestCore()
        val input = "hello".toByteArray()
        val connection = LinkConnection(
            core, LinkKind.WIFI_DIRECT, null,
            IoLinkSocket(ByteArrayInputStream(input), ByteArrayOutputStream()) {},
            scope, Dispatchers.IO, maxQueuedBytes = 1024,
        )
        waitUntil(2_000) { core.received.size() == input.size && connection.closed }
        assertEquals("hello", core.received.toString(Charsets.UTF_8.name()))
        connection.close()
        assertEquals(1, core.detached)
        scope.cancel()
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        error("condition not met within ${timeoutMs}ms")
    }
}
