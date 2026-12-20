package com.agustingigena.jumpvoice.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as JumpVoiceApplication
        val container = app.container
        val pending = goAsync()
        container.scope.launch {
            try {
                container.sessionController.onBootCompleted()
            } finally {
                pending?.finish()
            }
        }
    }
}
