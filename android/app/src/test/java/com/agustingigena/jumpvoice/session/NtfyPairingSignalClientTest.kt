package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class NtfyPairingSignalClientTest {
    @Test
    fun publishesSignalAndParsesStreamOpenAndMessageEvents() {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val publishedBody = AtomicReference<String>()
        val serverThread = thread(isDaemon = true, name = "ntfy-test-server") {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    socket.use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        var contentLength = 0
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        val method = requestLine.substringBefore(' ')
                        if (method == "POST") {
                            val body = if (contentLength > 0) {
                                val chars = CharArray(contentLength)
                                reader.read(chars)
                                String(chars)
                            } else {
                                reader.readLine().orEmpty()
                            }
                            publishedBody.set(body)
                            val response = """{"id":"p1","event":"message"}""".toByteArray()
                            writeResponse(client, response, "application/json")
                        } else {
                            val stream = buildString {
                                append("""{"time":100,"event":"open","topic":"topic"}""")
                                append('\n')
                                append("""{"time":101,"event":"message","topic":"topic","message":"{\"v\":1,\"kind\":\"hello\",\"from\":\"peer\",\"code\":\"\"}"}""")
                                append('\n')
                            }.toByteArray()
                            writeResponse(client, stream, "application/x-ndjson")
                        }
                    }
                }
            } catch (_: SocketException) {
                // Server closed by the test.
            }
        }
        try {
            val client = NtfyPairingSignalClient("http://127.0.0.1:${server.localPort}")
            val opened = CountDownLatch(1)
            val received = CountDownLatch(1)
            val subscription = client.subscribe(
                topic = "topic",
                onOpen = { opened.countDown() },
                onSignal = { signal ->
                    if (signal.kind == "hello" && signal.from == "peer") received.countDown()
                },
            )
            try {
                assertTrue(opened.await(3, TimeUnit.SECONDS))
                assertTrue(received.await(3, TimeUnit.SECONDS))
                assertTrue(client.publish("topic", PairingSignal("offer", "me", "offer-code")))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (publishedBody.get() == null && System.nanoTime() < deadline) Thread.sleep(10)
                val body = publishedBody.get()
                assertTrue(body != null && body.contains("\"kind\":\"offer\"") && body.contains("offer-code"))
            } finally {
                subscription.close()
            }
        } finally {
            server.close()
            serverThread.join(1_000)
        }
    }

    private fun writeResponse(client: java.net.Socket, body: ByteArray, contentType: String) {
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray()
        client.getOutputStream().apply {
            write(headers)
            write(body)
            flush()
        }
    }
}
