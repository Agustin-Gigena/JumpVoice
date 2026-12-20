package com.agustingigena.jumpvoice.session

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        SessionNotifications.ensureChannels(this)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i("JumpVoiceService", "onStartCommand action=${intent?.action} startId=$startId")
        val container = (application as JumpVoiceApplication).container
        when (intent?.action) {
            ACTION_SHOW_ARMED -> {
                startForeground(
                    SessionNotifications.ID_FOREGROUND,
                    SessionNotifications.armed(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            }
            ACTION_SHOW_ACTIVE -> {
                val handsFree = intent.getBooleanExtra(EXTRA_HANDS_FREE, false)
                val status = container.sessionController.status.value
                startForeground(
                    SessionNotifications.ID_FOREGROUND,
                    SessionNotifications.active(this, handsFree, status.muted, status.activeGroupId),
                    if (handsFree) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    } else {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    },
                )
            }
            ACTION_STOP_FOREGROUND -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISARM -> scope.launch { container.sessionController.disarm() }
            ACTION_STOP_SESSION -> scope.launch { container.sessionController.stopSession() }
            ACTION_TOGGLE_MUTE -> scope.launch { container.sessionController.toggleMute() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Log.i("JumpVoiceService", "onDestroy")
        running = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        var running: Boolean = false

        const val ACTION_SHOW_ARMED = "com.agustingigena.jumpvoice.action.SHOW_ARMED"
        const val ACTION_SHOW_ACTIVE = "com.agustingigena.jumpvoice.action.SHOW_ACTIVE"
        const val ACTION_STOP_FOREGROUND = "com.agustingigena.jumpvoice.action.STOP_FOREGROUND"
        const val ACTION_DISARM = "com.agustingigena.jumpvoice.action.DISARM"
        const val ACTION_STOP_SESSION = "com.agustingigena.jumpvoice.action.STOP_SESSION"
        const val ACTION_TOGGLE_MUTE = "com.agustingigena.jumpvoice.action.TOGGLE_MUTE"
        const val EXTRA_HANDS_FREE = "hands_free"
    }
}
