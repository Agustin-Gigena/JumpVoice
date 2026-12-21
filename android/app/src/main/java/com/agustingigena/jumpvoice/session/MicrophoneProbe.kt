package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.core.AudioEngineHandle
import com.agustingigena.jumpvoice.core.AudioSettings as FfiAudioSettings

/**
 * Opens the same Rust/Oboe capture path used by a voice session and exposes
 * its smoothed input level in dBFS. Calibration runs outside an active session.
 */
internal class MicrophoneProbe(
    private val audioRoute: AudioRoute,
    private val settingsProvider: () -> FfiAudioSettings,
) {
    private var handle: AudioEngineHandle? = null
    private var scoAcquired = false

    suspend fun start(deviceAddress: String?): Boolean {
        stop()
        if (!deviceAddress.isNullOrBlank()) {
            scoAcquired = runCatching { audioRoute.acquireBluetoothSco(2_000L) }.getOrDefault(false)
            if (!scoAcquired) return false
        }
        val engine = try {
            AudioEngineHandle(settingsProvider())
        } catch (_: Exception) {
            releaseRoute()
            return false
        }
        val started = try {
            engine.start()
            true
        } catch (_: Exception) {
            false
        }
        if (!started) {
            runCatching { engine.close() }
            releaseRoute()
            return false
        }
        handle = engine
        return true
    }

    fun levelDbfs(): Float = handle?.micLevelDbfs()?.toFloat() ?: -120f

    fun stop() {
        handle?.let { engine ->
            runCatching { engine.stop() }
            runCatching { engine.close() }
        }
        handle = null
        releaseRoute()
    }

    private fun releaseRoute() {
        if (!scoAcquired) return
        scoAcquired = false
        runCatching { audioRoute.release() }
    }
}
