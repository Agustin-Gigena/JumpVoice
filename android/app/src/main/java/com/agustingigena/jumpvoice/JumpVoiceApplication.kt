package com.agustingigena.jumpvoice

import android.app.Application
import com.agustingigena.jumpvoice.session.SessionNotifications

open class JumpVoiceApplication : Application() {
    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        SessionNotifications.ensureChannels(this)
        container = createContainer()
    }

    protected open fun createContainer(): AppContainer = AppContainer(this)
}
