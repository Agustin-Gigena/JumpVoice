package com.agustingigena.jumpvoice.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class AndroidAudioPlatform(
    private val context: Context,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : AudioPlatform {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var deviceCallback: AudioDeviceCallback? = null
    private var communicationListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var legacyReceiver: BroadcastReceiver? = null

    override val sdkInt: Int get() = sdk

    override fun scoDeviceId(): Int? {
        if (Build.VERSION.SDK_INT >= 31) {
            return runCatching {
                audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }?.id
            }.getOrNull()
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?.id
    }

    override suspend fun connectCommunicationDevice(deviceId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val device = audioManager.availableCommunicationDevices.firstOrNull { it.id == deviceId } ?: return false
        var requested = false
        val connected = withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine { continuation ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                        when (state) {
                            AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                                unregisterScoReceiver(this)
                                if (continuation.isActive) continuation.resume(true)
                            }
                            AudioManager.SCO_AUDIO_STATE_ERROR -> {
                                unregisterScoReceiver(this)
                                if (continuation.isActive) continuation.resume(false)
                            }
                        }
                    }
                }
                registerInternal(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                continuation.invokeOnCancellation { unregisterScoReceiver(receiver) }
                requested = runCatching { audioManager.setCommunicationDevice(device) }.getOrDefault(false)
                if (!requested) {
                    unregisterScoReceiver(receiver)
                    if (continuation.isActive) continuation.resume(false)
                    return@suspendCancellableCoroutine
                }
                if (audioManager.communicationDevice?.id == deviceId && audioManager.isBluetoothScoOn) {
                    unregisterScoReceiver(receiver)
                    if (continuation.isActive) continuation.resume(true)
                }
            }
        } ?: false
        if (requested && !connected) {
            runCatching { clearCommunicationDevice() }
        }
        return connected
    }

    override fun clearCommunicationDevice() {
        if (Build.VERSION.SDK_INT >= 31) audioManager.clearCommunicationDevice()
    }

    override fun setModeCommunication() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    override fun setModeNormal() {
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    override fun startLegacySco() {
        audioManager.startBluetoothSco()
    }

    override fun stopLegacySco() {
        audioManager.stopBluetoothSco()
    }

    override fun setLegacyScoOn(on: Boolean) {
        audioManager.setBluetoothScoOn(on)
    }

    override fun setSpeakerphoneOn(on: Boolean) {
        audioManager.setSpeakerphoneOn(on)
    }

    override suspend fun awaitLegacyScoConnected(): Boolean = suspendCancellableCoroutine { continuation ->
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                when (state) {
                    AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                        unregisterScoReceiver(this)
                        if (continuation.isActive) continuation.resume(true)
                    }
                    AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
                    AudioManager.SCO_AUDIO_STATE_ERROR -> {
                        unregisterScoReceiver(this)
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
            }
        }
        registerInternal(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        continuation.invokeOnCancellation { unregisterScoReceiver(receiver) }
    }

    override fun registerSignalHandling(onLost: () -> Unit) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) onLost()
            }
        }
        deviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                if (device == null || device.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) onLost()
            }
            communicationListener = listener
            audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                    if (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED ||
                        state == AudioManager.SCO_AUDIO_STATE_ERROR
                    ) {
                        onLost()
                    }
                }
            }
            legacyReceiver = receiver
            registerInternal(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        }
    }

    override fun unregisterSignalHandling() {
        deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        if (Build.VERSION.SDK_INT >= 31) {
            communicationListener?.let { audioManager.removeOnCommunicationDeviceChangedListener(it) }
            communicationListener = null
        }
        legacyReceiver?.let { unregisterScoReceiver(it) }
        legacyReceiver = null
    }

    private fun unregisterScoReceiver(receiver: BroadcastReceiver) {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun registerInternal(receiver: BroadcastReceiver, filter: IntentFilter) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        } catch (_: Exception) {
            // Caller observes timeout/failure; no silent fallback to speaker.
        }
    }
}
