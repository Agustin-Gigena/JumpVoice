package com.agustingigena.jumpvoice.session

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Log
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioSettings
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.ErrorReportConsentStore
import com.agustingigena.jumpvoice.transport.ble.AndroidBleL2capFacade
import com.agustingigena.jumpvoice.transport.ble.BleL2capTransport
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.Locale

class AndroidServiceControl(private val context: Context) : ServiceControl {
    override val running: Boolean get() = SessionService.running

    override fun showArmed() {
        Log.i("JumpVoiceService", "showArmed")
        send(SessionService.ACTION_SHOW_ARMED)
    }

    override fun showActive(handsFree: Boolean) {
        Log.i("JumpVoiceService", "showActive handsFree=$handsFree")
        send(SessionService.ACTION_SHOW_ACTIVE, handsFree)
    }

    override fun stop() {
        Log.i("JumpVoiceService", "stop")
        context.stopService(Intent(context, SessionService::class.java))
    }

    private fun send(action: String, handsFree: Boolean = false) {
        val intent = Intent(context, SessionService::class.java)
            .setAction(action)
            .putExtra(SessionService.EXTRA_HANDS_FREE, handsFree)
        if (SessionService.running) context.startService(intent) else context.startForegroundService(intent)
    }
}

class AndroidSessionAudioCue(private val context: Context) : SessionAudioCue {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false
    private val pendingTexts = ArrayDeque<String>()
    private var pendingFallback: Runnable? = null
    private var toneGenerator: ToneGenerator? = null
    private var toneRelease: Runnable? = null

    init {
        val engine = TextToSpeech(context.applicationContext) { status ->
            Log.i("JumpVoiceCue", "tts init status=$status")
            mainHandler.post { onTtsInit(status) }
        }
        tts = engine
    }

    override fun playConnected(groupName: String) {
        val name = groupName.trim().takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.default_group_name)
        val text = context.getString(R.string.group_entered, name)
        Log.i("JumpVoiceCue", "playConnected name=$name ttsReady=$ttsReady ttsFailed=$ttsFailed")
        mainHandler.post { playOnMain(text, flush = true) }
    }

    override fun playParticipantJoined(alias: String) {
        val name = alias.trim().takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.default_group_name)
        val text = context.getString(R.string.participant_joined, name)
        Log.i("JumpVoiceCue", "playParticipantJoined name=$name ttsReady=$ttsReady ttsFailed=$ttsFailed")
        mainHandler.post { playOnMain(text, flush = false) }
    }

    override fun playTransportFallback(fallback: TransportFallback) {
        val text = when (fallback) {
            TransportFallback.TO_BLUETOOTH -> context.getString(R.string.fallback_to_bluetooth)
            TransportFallback.TO_INTERNET -> context.getString(R.string.fallback_to_internet)
        }
        Log.i("JumpVoiceCue", "playTransportFallback fallback=$fallback")
        mainHandler.post { playOnMain(text, flush = false) }
    }

    private fun playOnMain(text: String, flush: Boolean) {
        when {
            ttsReady -> speak(text, flush)
            ttsFailed -> playFallbackTone()
            else -> {
                if (flush) pendingTexts.clear()
                pendingTexts += text
                pendingFallback?.let { mainHandler.removeCallbacks(it) }
                val fallback = Runnable {
                    if (pendingTexts.isNotEmpty()) {
                        pendingTexts.clear()
                        playFallbackTone()
                    }
                }
                pendingFallback = fallback
                mainHandler.postDelayed(fallback, TTS_INIT_FALLBACK_MS)
            }
        }
    }

    private fun onTtsInit(status: Int) {
        pendingFallback?.let { mainHandler.removeCallbacks(it) }
        pendingFallback = null
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            if (engine != null) {
                val result = runCatching { engine.setLanguage(Locale.getDefault()) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ttsReady) ttsFailed = true
            } else {
                ttsFailed = true
            }
        } else {
            ttsFailed = true
        }
        val pending = pendingTexts.toList()
        pendingTexts.clear()
        if (pending.isNotEmpty()) {
            if (ttsReady) {
                pending.forEachIndexed { index, text -> speak(text, flush = index == 0) }
            } else {
                playFallbackTone()
            }
        }
    }

    private fun speak(text: String, flush: Boolean) {
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
        }
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val result = runCatching {
            tts?.speak(text, mode, params, UTTERANCE_ID)
        }.getOrNull()
        Log.i("JumpVoiceCue", "speak result=$result")
        if (result != TextToSpeech.SUCCESS) {
            ttsFailed = true
            playFallbackTone()
        }
    }

    private fun playFallbackTone() {
        Log.i("JumpVoiceCue", "playFallbackTone")
        runCatching {
            toneRelease?.let { mainHandler.removeCallbacks(it) }
            toneGenerator?.let { runCatching { it.release() } }
            val generator = ToneGenerator(AudioManager.STREAM_VOICE_CALL, TONE_VOLUME)
            toneGenerator = generator
            generator.startTone(ToneGenerator.TONE_PROP_ACK, TONE_DURATION_MS)
            val release = Runnable {
                if (toneGenerator === generator) {
                    runCatching { generator.release() }
                    toneGenerator = null
                }
            }
            toneRelease = release
            mainHandler.postDelayed(release, TONE_RELEASE_DELAY_MS)
        }
    }

    private companion object {
        const val UTTERANCE_ID = "jumpvoice_connected"
        const val TONE_VOLUME = 90
        const val TONE_DURATION_MS = 500
        const val TONE_RELEASE_DELAY_MS = 800L
        const val TTS_INIT_FALLBACK_MS = 1_500L
    }
}

class AndroidNotificationSink(
    private val context: Context,
    private val consentStore: ErrorReportConsentStore = ErrorReportConsentStore(context),
) : NotificationSink {
    private val manager = context.getSystemService(android.app.NotificationManager::class.java)

    override fun postConfirmation(trigger: BluetoothTrigger) {
        Log.i("JumpVoiceNotify", "post confirmation device=${trigger.deviceName}")
        manager.notify(SessionNotifications.ID_CONFIRMATION, SessionNotifications.confirmation(context, trigger))
    }

    override fun cancelConfirmation(address: String) {
        Log.i("JumpVoiceNotify", "cancel confirmation device=$address")
        manager.cancel(SessionNotifications.ID_CONFIRMATION)
    }

    override fun postSetupNeeded(trigger: BluetoothTrigger) {
        Log.i("JumpVoiceNotify", "post setup needed device=${trigger.deviceName}")
        manager.notify(SessionNotifications.ID_SETUP, SessionNotifications.setupNeeded(context, trigger))
    }

    override fun postSessionStopped(reason: SessionEndReason) {
        Log.i("JumpVoiceNotify", "post session stopped reason=$reason")
        postSessionFailure(
            reason,
            SessionFailure(
                category = "session_${reason.name.lowercase()}",
                message = reason.name,
            ),
        )
    }

    override fun postSessionFailure(reason: SessionEndReason, failure: SessionFailure) {
        Log.i(
            "JumpVoiceNotify",
            "post failure reason=$reason category=${failure.category} " +
                "message=${SessionErrorReport.redact(failure.message)} " +
                "details=${failure.details.mapValues { SessionErrorReport.redact(it.value) }}",
        )
        val consent = consentStore.consent
        if (consent == ErrorReportConsent.UNSET) consentStore.markPromptPending()
        val reportUrl = if (consent == ErrorReportConsent.GRANTED) {
            SessionErrorReport.buildIssueUrl(context, failure)
        } else {
            null
        }
        manager.notify(
            SessionNotifications.ID_STOPPED,
            SessionNotifications.sessionStopped(context, reason, reportUrl),
        )
    }

    override fun postBootReminder() {
        manager.notify(SessionNotifications.ID_BOOT_REMINDER, SessionNotifications.bootReminder(context))
    }
}

interface PairedDeviceSource {
    fun bondedDevices(): List<Pair<String, String>>
    suspend fun isConnected(address: String): Boolean = false
}

class AndroidPairedDeviceSource(
    private val context: Context,
    private val permissions: RuntimePermissions,
) : PairedDeviceSource {
    override fun bondedDevices(): List<Pair<String, String>> {
        if (!permissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) return emptyList()
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
            adapter.bondedDevices.map { it.address to (it.name ?: it.address) }.sortedBy { it.second }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    override suspend fun isConnected(address: String): Boolean {
        if (!permissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) return false
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
            val paired = adapter.bondedDevices.any { it.address.equals(address, ignoreCase = true) }
            paired && (
                profileConnected(adapter, BluetoothProfile.HEADSET, address) ||
                    profileConnected(adapter, BluetoothProfile.A2DP, address)
                )
        } catch (_: SecurityException) {
            false
        }.also { Log.i("JumpVoicePair", "isConnected address=$address result=$it") }
    }

    private suspend fun profileConnected(
        adapter: BluetoothAdapter,
        profile: Int,
        address: String,
    ): Boolean = withTimeoutOrNull(1_500L) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profileType: Int, proxy: BluetoothProfile) {
                    val connected = runCatching {
                        proxy.connectedDevices.any { it.address.equals(address, ignoreCase = true) }
                    }.getOrDefault(false)
                    runCatching { adapter.closeProfileProxy(profileType, proxy) }
                    if (continuation.isActive) continuation.resume(connected)
                }

                override fun onServiceDisconnected(profileType: Int) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
            if (!runCatching { adapter.getProfileProxy(context, listener, profile) }.getOrDefault(false)) {
                if (continuation.isActive) continuation.resume(false)
            }
        }
    } ?: false
}

class AndroidTransportFactory(
    private val app: Application,
    private val scope: CoroutineScope,
) : TransportFactory {
    override fun create(kind: LinkKind): TransportAdapter? = when (kind) {
        LinkKind.WIFI_DIRECT -> WifiDirectTransport(
            facade = AndroidWifiP2pFacade(app),
            socketFactory = AndroidP2pSocketFactory,
            scope = scope,
            locationEnabled = {
                Build.VERSION.SDK_INT >= 33 ||
                    app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
            },
            ioDispatcher = Dispatchers.IO,
        )
        LinkKind.BLE_L2CAP -> BleL2capTransport(
            facade = AndroidBleL2capFacade(app),
            scope = scope,
            ioDispatcher = Dispatchers.IO,
        )
    }
}
