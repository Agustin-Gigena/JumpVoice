package com.agustingigena.jumpvoice

import android.app.Application
import com.agustingigena.jumpvoice.core.generateInvite
import com.agustingigena.jumpvoice.data.DataStoreTriggerRepository
import com.agustingigena.jumpvoice.data.DefaultGroupProvider
import com.agustingigena.jumpvoice.data.ErrorReportConsentStore
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.SettingsStore
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.AndroidAudioPlatform
import com.agustingigena.jumpvoice.session.AndroidNotificationSink
import com.agustingigena.jumpvoice.session.AndroidPairedDeviceSource
import com.agustingigena.jumpvoice.session.AndroidRuntimePermissions
import com.agustingigena.jumpvoice.session.AndroidServiceControl
import com.agustingigena.jumpvoice.session.AndroidTransportFactory
import com.agustingigena.jumpvoice.session.AndroidSessionAudioCue
import com.agustingigena.jumpvoice.session.AudioRoute
import com.agustingigena.jumpvoice.session.AudioRouteFactory
import com.agustingigena.jumpvoice.session.NotificationSink
import com.agustingigena.jumpvoice.session.NtfyPairingSignalClient
import com.agustingigena.jumpvoice.session.PairedDeviceSource
import com.agustingigena.jumpvoice.session.PairingSignalClient
import com.agustingigena.jumpvoice.session.RuntimePermissions
import com.agustingigena.jumpvoice.session.ServiceControl
import com.agustingigena.jumpvoice.session.SessionAudioCue
import com.agustingigena.jumpvoice.session.SessionController
import com.agustingigena.jumpvoice.session.SessionCoordinator
import com.agustingigena.jumpvoice.session.SessionCoreFactory
import com.agustingigena.jumpvoice.session.SessionIntentBus
import com.agustingigena.jumpvoice.session.SessionPreferences
import com.agustingigena.jumpvoice.session.SessionSettingsSource
import com.agustingigena.jumpvoice.session.TransportFactory
import com.agustingigena.jumpvoice.session.UniffiSessionCoreFactory
import com.agustingigena.jumpvoice.updater.AppUpdater
import com.agustingigena.jumpvoice.updater.GitHubAppUpdater
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

open class AppContainer(
    protected val app: Application,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val intentBus = SessionIntentBus()

    open val settingsStore: SettingsStore by lazy { SettingsStore(app) }
    open val errorReportConsentStore: ErrorReportConsentStore by lazy { ErrorReportConsentStore(app) }
    open val triggerRepository: TriggerRepository by lazy { DataStoreTriggerRepository.create(app) }
    open val runtimePermissions: RuntimePermissions by lazy { AndroidRuntimePermissions(app) }
    open val serviceControl: ServiceControl by lazy { AndroidServiceControl(app) }
    open val notificationSink: NotificationSink by lazy {
        AndroidNotificationSink(app, errorReportConsentStore)
    }
    open val audioRoute: AudioRoute by lazy { AudioRouteFactory(AndroidAudioPlatform(app)).create() }
    open val audioCue: SessionAudioCue by lazy { AndroidSessionAudioCue(app) }
    open val pairingSignalClient: PairingSignalClient by lazy { NtfyPairingSignalClient() }
    open val coreFactory: SessionCoreFactory by lazy { UniffiSessionCoreFactory() }
    open val pairedDeviceSource: PairedDeviceSource by lazy { AndroidPairedDeviceSource(app, runtimePermissions) }
    open val transportFactory: TransportFactory by lazy { AndroidTransportFactory(app, scope) }
    open val appUpdater: AppUpdater by lazy { GitHubAppUpdater(app) }
    open val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO

    open val groupProvider: GroupProvider by lazy {
        DefaultGroupProvider(
            readCurrent = {
                val settings = settingsStore.settings.first()
                val groupId = settings.groupId
                val inviteCode = settings.inviteCode
                if (groupId != null && inviteCode != null) {
                    SavedGroup(groupId, inviteCode, settings.groupName)
                } else {
                    null
                }
            },
            saveGroup = { group ->
                settingsStore.saveGroup(
                    group.inviteCode,
                    group.groupId,
                    group.groupName?.takeIf { it.isNotBlank() } ?: app.getString(R.string.default_group_name),
                )
            },
            generateInvite = { generateInvite() },
        )
    }

    open val settingsSource: SessionSettingsSource by lazy {
        object : SessionSettingsSource {
            override suspend fun current(deviceAddress: String?): SessionPreferences {
                val settings = settingsStore.settings.first()
                val connectedTrigger = runCatching {
                    triggerRepository.triggers.first().firstOrNull { trigger ->
                        trigger.enabled && pairedDeviceSource.isConnected(trigger.deviceAddress)
                    }?.deviceAddress
                }.getOrNull()
                val connectedBonded = runCatching {
                    pairedDeviceSource.bondedDevices().firstOrNull { device ->
                        pairedDeviceSource.isConnected(device.first)
                    }?.first
                }.getOrNull()
                val profileAddress = deviceAddress ?: connectedTrigger ?: connectedBonded
                return SessionPreferences(
                    displayName = settings.displayName,
                    preset = settings.preset,
                    bufferMs = settings.bufferMs,
                    audioSettings = settingsStore.audioSettingsFor(profileAddress),
                )
            }
        }
    }

    open val sessionController: SessionController by lazy {
        SessionCoordinator(
            scope = scope,
            ioDispatcher = ioDispatcher,
            triggerRepository = triggerRepository,
            groupProvider = groupProvider,
            settingsSource = settingsSource,
            coreFactory = coreFactory,
            audioRoute = audioRoute,
            serviceControl = serviceControl,
            notifications = notificationSink,
            runtimePermissions = runtimePermissions,
            transportFactory = transportFactory,
            audioCue = audioCue,
            trace = { message -> android.util.Log.i("JumpVoiceSession", message) },
            pairingSignalClient = pairingSignalClient,
        )
    }
}
