package com.agustingigena.jumpvoice.device

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.core.parseInvite
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.SessionPhase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceLabAutoStartTest {
    @Test
    fun autoStartAndScoRoutingWithRealIntercom() {
        DeviceLabSupport.requireDeviceLab()
        val scenario = DeviceLabSupport.scenario()
        val handsFree = scenario == "autostart-handsfree"
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val container = app.container
        val address = DeviceLabSupport.triggerAddress()
        val invite = parseInvite(DeviceLabSupport.invite())
        runBlocking {
            container.settingsStore.saveOnboarding("Lab", com.agustingigena.jumpvoice.data.AudioPreset.BALANCED)
            container.settingsStore.saveGroup(invite.code, invite.groupId)
            container.triggerRepository.upsert(
                BluetoothTrigger(
                    deviceAddress = address,
                    deviceName = "Lab intercom",
                    enabled = true,
                    autoStartMode = if (handsFree) AutoStartMode.HANDS_FREE else AutoStartMode.NOTIFICATION_CONFIRMATION,
                ),
            )
        }
        val audioManager = app.getSystemService(AudioManager::class.java)
        val scenarioActivity = ActivityScenario.launch(MainActivity::class.java)
        try {
            DeviceLabSupport.waitUntil(10_000, "activity resumed") { scenarioActivity.state == Lifecycle.State.RESUMED }
            if (handsFree) {
                assertEquals(ArmResult.Armed, runBlocking { container.sessionController.armHandsFree() })
            }
            runBlocking { container.sessionController.onTriggerConnected(address) }
            if (!handsFree) {
                assertEquals(SessionPhase.DISARMED, container.sessionController.status.value.phase)
                assertEquals(ConfirmResult.STARTED, runBlocking { container.sessionController.confirmTrigger(address) })
            }
            DeviceLabSupport.waitUntil(15_000, "session active with SCO intercom connected") {
                container.sessionController.status.value.phase == SessionPhase.ACTIVE
            }
            val scoSelected = if (Build.VERSION.SDK_INT >= 31) {
                audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            } else {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            }
            assertTrue("Connect and pair the Bluetooth intercom before running this lab scenario", scoSelected)
            assertFalse(
                "phone speaker must not be selected during session",
                if (Build.VERSION.SDK_INT >= 31) {
                    audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    audioManager.isSpeakerphoneOn
                },
            )

            runBlocking { container.sessionController.onTriggerDisconnected(address) }
            DeviceLabSupport.waitUntil(15_000, "session stopped after trigger disconnect") {
                container.sessionController.status.value.phase == if (handsFree) SessionPhase.ARMED else SessionPhase.DISARMED
            }
            val speakerSelectedAfter = if (Build.VERSION.SDK_INT >= 31) {
                audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                audioManager.isSpeakerphoneOn
            }
            assertFalse("session must stop without speaker fallback", speakerSelectedAfter)
            if (handsFree) {
                runBlocking { container.sessionController.disarm() }
            }
        } finally {
            scenarioActivity.close()
        }
    }
}
