package com.agustingigena.jumpvoice.session

import android.util.Log
import org.json.JSONObject
import java.io.Closeable
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Public, account-free rendezvous for exchanging encrypted WebRTC offer/answer
 * codes. The topic is an HMAC of the group key, so unrelated users cannot find
 * each other's session, and the audio itself never goes through this service.
 */
class NtfyPairingSignalClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
) : PairingSignalClient {
    override fun publish(topic: String, signal: PairingSignal): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL("${baseUrl.trimEnd('/')}/$topic").openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            val body = encodeSignal(signal).toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            connection.responseCode in 200..299
        } catch (error: Exception) {
            Log.w(TAG, "publish failed: ${error.javaClass.simpleName}")
            false
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    override fun subscribe(
        topic: String,
        onOpen: () -> Unit,
        onSignal: (PairingSignal) -> Unit,
    ): Closeable {
        val closed = AtomicBoolean(false)
        val connectionRef = AtomicReference<HttpURLConnection?>(null)
        val thread = Thread({
            while (!closed.get()) {
                var current: HttpURLConnection? = null
                try {
                    current = URL("${baseUrl.trimEnd('/')}/$topic/json").openConnection() as HttpURLConnection
                    connectionRef.set(current)
                    current.requestMethod = "GET"
                    current.connectTimeout = CONNECT_TIMEOUT_MS
                    current.readTimeout = STREAM_READ_TIMEOUT_MS
                    current.setRequestProperty("Accept", "application/x-ndjson")
                    if (current.responseCode !in 200..299) {
                        current.disconnect()
                        connectionRef.compareAndSet(current, null)
                        if (!closed.get()) Thread.sleep(RECONNECT_DELAY_MS)
                        continue
                    }
                    var openTime: Long? = null
                    current.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (!closed.get()) {
                            val line = reader.readLine() ?: break
                            val event = parseNtfyEvent(line) ?: continue
                            when (event.event) {
                                "open" -> {
                                    openTime = event.time
                                    if (!closed.get()) runCatching { onOpen() }
                                }
                                "message" -> {
                                    val openedAt = openTime
                                    if (openedAt != null && event.time < openedAt) continue
                                    val raw = event.message ?: continue
                                    val signal = decodeSignal(raw) ?: continue
                                    if (!closed.get()) runCatching { onSignal(signal) }
                                }
                            }
                        }
                    }
                } catch (error: Exception) {
                    if (!closed.get()) Log.w(TAG, "stream reconnecting: ${error.javaClass.simpleName}")
                } finally {
                    runCatching { current?.disconnect() }
                    connectionRef.compareAndSet(current, null)
                }
                if (!closed.get()) {
                    try {
                        Thread.sleep(RECONNECT_DELAY_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }, "jumpvoice-pairing").apply {
            isDaemon = true
            start()
        }
        return Closeable {
            closed.set(true)
            connectionRef.get()?.let { runCatching { it.disconnect() } }
        }
    }

    private fun encodeSignal(signal: PairingSignal): String = JSONObject()
        .put("v", 1)
        .put("kind", signal.kind)
        .put("from", signal.from)
        .put("code", signal.code)
        .toString()

    private fun decodeSignal(raw: String): PairingSignal? = try {
        val json = JSONObject(raw)
        val kind = json.optString("kind")
        val from = json.optString("from")
        val code = json.optString("code")
        if (json.optInt("v", 0) == 1 && kind in VALID_KINDS && from.isNotBlank()) {
            PairingSignal(kind, from, code)
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    private fun parseNtfyEvent(line: String): NtfyEvent? = try {
        val json = JSONObject(line)
        val message = if (json.has("message") && !json.isNull("message")) {
            json.optString("message")
        } else {
            null
        }
        NtfyEvent(
            event = json.optString("event"),
            time = json.optLong("time", 0L),
            message = message,
        )
    } catch (_: Exception) {
        null
    }

    private data class NtfyEvent(val event: String, val time: Long, val message: String?)

    private companion object {
        const val TAG = "JumpVoicePairing"
        const val DEFAULT_BASE_URL = "https://ntfy.sh"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val STREAM_READ_TIMEOUT_MS = 120_000
        const val RECONNECT_DELAY_MS = 2_000L
        val VALID_KINDS = setOf("hello", "offer", "answer")
    }
}
