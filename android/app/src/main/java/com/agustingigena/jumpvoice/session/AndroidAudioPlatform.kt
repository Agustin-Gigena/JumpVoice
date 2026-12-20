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
import android.util.Log
import kotlinx.coroutines.delay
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
        val id = if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }?.id
            }.getOrNull()
        } else {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?.id
        }
        if (id != null) Log.i(TAG, "scoDeviceId=$id")
        return id
    }

    override suspend fun connectCommunicationDevice(deviceId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val available = runCatching { audioManager.availableCommunicationDevices }.getOrDefault(emptyList())
        Log.i(
            TAG,
            "connect device=$deviceId available=" +
                available.joinToString(",") { "${it.type}:${it.id}" },
        )
        val device = available.firstOrNull { it.id == deviceId }
        if (device == null) {
            Log.i(TAG, "connect failed: device $deviceId not available")
            return false
        }
        val requested = runCatching { audioManager.setCommunicationDevice(device) }.getOrDefault(false)
        Log.i(TAG, "setCommunicationDevice accepted=$requested")
        if (!requested) return false
        val connected = withTimeoutOrNull(3_000L) {
            var current = runCatching { audioManager.communicationDevice }.getOrNull()
            while (current?.id != deviceId || current.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                delay(50L)
                current = runCatching { audioManager.communicationDevice }.getOrNull()
            }
            true
        } ?: false
        if (!connected) {
            Log.i(TAG, "connect timed out/failed, clearing communication device")
            runCatching { clearCommunicationDevice() }
        }
        Log.i(TAG, "connect result=$connected device=$deviceId")
        return connected
    }

    override fun clearCommunicationDevice() {
        if (Build.VERSION.SDK_INT >= 31) audioManager.clearCommunicationDevice()
        Log.i(TAG, "clearCommunicationDevice")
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
                if (removedDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) {
                    Log.i(TAG, "SCO device removed")
                    onLost()
                }
            }
        }
        deviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                Log.i(TAG, "communication device changed type=${device?.type} id=${device?.id}")
                if (device == null || device.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) onLost()
            }
            communicationListener = listener
            audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                    Log.i(TAG, "legacy sco broadcast state=$state")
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

    private companion object {
        const val TAG = "JumpVoiceAudio"
    }

    private fun registerInternal(receiver: BroadcastReceiver, filter: IntentFilter) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                // SCO state comes from the audio/Bluetooth system services, not our UID.
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        } catch (error: Exception) {
            Log.w(TAG, "registerReceiver failed: ${error.javaClass.simpleName}: ${error.message}")
        }
    }
}
