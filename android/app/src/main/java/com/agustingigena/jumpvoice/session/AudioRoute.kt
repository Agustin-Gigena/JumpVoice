package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

interface AudioRoute {
    fun start(onLost: () -> Unit)
    suspend fun acquireBluetoothSco(waitForDeviceMs: Long = 0L): Boolean
    fun release()
    fun stop()
}

private suspend fun AudioPlatform.awaitScoDeviceId(waitForDeviceMs: Long): Int? {
    var id = scoDeviceId()
    if (id != null || waitForDeviceMs <= 0L) return id
    val deadlineNanos = System.nanoTime() + waitForDeviceMs * 1_000_000L
    while (id == null && System.nanoTime() < deadlineNanos) {
        delay(100L)
        id = scoDeviceId()
    }
    return id
}

interface AudioPlatform {
    val sdkInt: Int
    fun scoDeviceId(): Int?
    suspend fun connectCommunicationDevice(deviceId: Int): Boolean
    fun clearCommunicationDevice()
    fun setModeCommunication()
    fun setModeNormal()
    fun startLegacySco()
    fun stopLegacySco()
    fun setLegacyScoOn(on: Boolean)
    fun setSpeakerphoneOn(on: Boolean)
    suspend fun awaitLegacyScoConnected(): Boolean
    fun registerSignalHandling(onLost: () -> Unit)
    fun unregisterSignalHandling()
}

class AudioRouteFactory(private val platform: AudioPlatform) {
    fun create(): AudioRoute =
        if (platform.sdkInt >= 31) CommunicationDeviceAudioRoute(platform) else LegacyScoAudioRoute(platform)
}

internal class CommunicationDeviceAudioRoute(
    private val platform: AudioPlatform,
) : AudioRoute {
    private var active = false
    private var listener: (() -> Unit)? = null

    override fun start(onLost: () -> Unit) {
        listener = onLost
        platform.registerSignalHandling { if (active) onLost() }
    }

    override suspend fun acquireBluetoothSco(waitForDeviceMs: Long): Boolean {
        val deviceId = platform.awaitScoDeviceId(waitForDeviceMs) ?: return false
        platform.setModeCommunication()
        if (!platform.connectCommunicationDevice(deviceId)) {
            platform.setModeNormal()
            return false
        }
        active = true
        return true
    }

    override fun release() {
        if (!active) return
        active = false
        platform.clearCommunicationDevice()
        platform.setModeNormal()
    }

    override fun stop() {
        release()
        platform.unregisterSignalHandling()
        listener = null
    }
}

internal class LegacyScoAudioRoute(
    private val platform: AudioPlatform,
) : AudioRoute {
    private var active = false

    override fun start(onLost: () -> Unit) {
        platform.registerSignalHandling { if (active) onLost() }
    }

    override suspend fun acquireBluetoothSco(waitForDeviceMs: Long): Boolean {
        if (platform.awaitScoDeviceId(waitForDeviceMs) == null) return false
        platform.setSpeakerphoneOn(false)
        platform.setModeCommunication()
        platform.startLegacySco()
        val connected = withTimeoutOrNull(3_000L) { platform.awaitLegacyScoConnected() } ?: false
        if (!connected) {
            cleanup()
            return false
        }
        platform.setLegacyScoOn(true)
        active = true
        return true
    }

    override fun release() {
        if (!active) return
        active = false
        cleanup()
    }

    override fun stop() {
        release()
        platform.unregisterSignalHandling()
    }

    private fun cleanup() {
        platform.setLegacyScoOn(false)
        platform.stopLegacySco()
        platform.setModeNormal()
        platform.setSpeakerphoneOn(false)
    }
}
