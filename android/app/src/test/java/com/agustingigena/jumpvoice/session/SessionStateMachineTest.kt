package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateMachineTest {
    private val notificationTrigger = BluetoothTrigger(
        deviceAddress = "AA:BB:CC:DD:EE:01",
        deviceName = "Intercom",
        action = TriggerAction.JOIN_LAST_GROUP,
        autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
    )
    private val handsFreeTrigger = notificationTrigger.copy(autoStartMode = AutoStartMode.HANDS_FREE)

    @Test
    fun notificationModeConnectionPostsConfirmationAndDoesNotStartSession() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        assertEquals(listOf(SessionEffect.PostConfirmation(notificationTrigger)), effects)
        assertFalse(machine.state.active)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
        assertEquals(notificationTrigger.deviceAddress, machine.state.pendingConfirmationAddress)
    }

    @Test
    fun confirmationAcceptedStartsSessionFromNotificationMode() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        val effects = machine.onEvent(SessionEvent.ConfirmationAccepted(notificationTrigger))

        assertEquals(listOf(SessionEffect.StartSession(notificationTrigger.deviceAddress)), effects)
        assertTrue(machine.state.active)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertNull(machine.state.pendingConfirmationAddress)
        assertFalse(machine.state.muted)
    }

    @Test
    fun armingHandsFreeStartsForegroundAndAutoStartsOnTriggerConnection() {
        val machine = SessionStateMachine()

        val armEffects = machine.onEvent(SessionEvent.ArmHandsFreeRequested)

        assertEquals(
            listOf(SessionEffect.PersistArmedTrue, SessionEffect.StartArmedForeground),
            armEffects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)

        val connectEffects = machine.onEvent(SessionEvent.TriggerConnected(handsFreeTrigger))

        assertEquals(listOf(SessionEffect.StartSession(handsFreeTrigger.deviceAddress)), connectEffects)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertEquals(handsFreeTrigger.deviceAddress, machine.state.activeTriggerAddress)
    }

    @Test
    fun handsFreeTriggerWithoutArmedServiceFallsBackToConfirmationNotification() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.TriggerConnected(handsFreeTrigger))

        assertEquals(listOf(SessionEffect.PostConfirmation(handsFreeTrigger)), effects)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun disconnectStopsSessionMutesAndKeepsHandsFreeArmed() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.TriggerDisconnected(handsFreeTrigger.deviceAddress))

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.TRIGGER_DISCONNECTED),
                SessionEffect.ReleaseAudioRoute,
                SessionEffect.PostSessionStopped(SessionEndReason.TRIGGER_DISCONNECTED),
            ),
            effects,
        )
        assertFalse(machine.state.active)
        assertTrue(machine.state.armed)
        assertEquals(SessionPhase.ARMED, machine.state.phase)
    }

    @Test
    fun disconnectInNotificationModeReturnsToDisarmed() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))
        machine.onEvent(SessionEvent.ConfirmationAccepted(notificationTrigger))

        machine.onEvent(SessionEvent.TriggerDisconnected(notificationTrigger.deviceAddress))

        assertFalse(machine.state.active)
        assertFalse(machine.state.armed)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun scoLossStopsSessionAndMutesWithoutSpeakerFallback() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.ScoLost)

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.SCO_LOST),
                SessionEffect.ReleaseAudioRoute,
                SessionEffect.PostSessionStopped(SessionEndReason.SCO_LOST),
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertTrue(machine.state.armed)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun disarmCancelsPendingConfirmationWhenNotArmed() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        val effects = machine.onEvent(SessionEvent.DisarmRequested)

        assertEquals(
            listOf(SessionEffect.CancelConfirmation(notificationTrigger.deviceAddress)),
            effects,
        )
        assertNull(machine.state.pendingConfirmationAddress)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun stopRequestedMutesAndStopsSessionButKeepsArmed() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.StopRequested)

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.USER_LEFT),
                SessionEffect.ReleaseAudioRoute,
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun muteOnlyAppliesToActiveSession() {
        val idle = SessionStateMachine()
        assertTrue(idle.onEvent(SessionEvent.MuteChanged(true)).isEmpty())
        assertFalse(idle.state.muted)

        val active = armedActiveMachine(handsFreeTrigger)
        assertEquals(listOf(SessionEffect.ApplyMute(true)), active.onEvent(SessionEvent.MuteChanged(true)))
        assertTrue(active.state.muted)
    }

    @Test
    fun activeSessionIgnoresSecondTriggerConnection() {
        val machine = armedActiveMachine(handsFreeTrigger)
        val other = notificationTrigger.copy(deviceAddress = "AA:BB:CC:DD:EE:02")

        assertTrue(machine.onEvent(SessionEvent.TriggerConnected(other)).isEmpty())
        assertEquals(handsFreeTrigger.deviceAddress, machine.state.activeTriggerAddress)
    }

    @Test
    fun appVisibleRearmsForegroundOnlyWhenPersistedArmedAndServiceNotRunning() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.AppVisible(storedArmed = true, serviceRunning = false))

        assertEquals(listOf(SessionEffect.StartArmedForeground), effects)
        assertTrue(machine.state.armed)

        val alreadyRunning = SessionStateMachine()
        assertTrue(
            alreadyRunning.onEvent(SessionEvent.AppVisible(storedArmed = true, serviceRunning = true)).isEmpty(),
        )
        assertTrue(alreadyRunning.state.armed)
    }

    @Test
    fun startFailureRevertsToArmedAndReleasesResources() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.SessionStartFailed(handsFreeTrigger.deviceAddress))

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.START_FAILED),
                SessionEffect.ReleaseAudioRoute,
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun manualStartAndStopDoesNotRequireTrigger() {
        val machine = SessionStateMachine()

        val startEffects = machine.onEvent(SessionEvent.StartRequested)
        assertEquals(listOf(SessionEffect.StartSession(null)), startEffects)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)

        val stopEffects = machine.onEvent(SessionEvent.StopRequested)
        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.USER_LEFT),
                SessionEffect.ReleaseAudioRoute,
            ),
            stopEffects,
        )
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    private fun armedActiveMachine(trigger: BluetoothTrigger): SessionStateMachine {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.ArmHandsFreeRequested)
        machine.onEvent(SessionEvent.TriggerConnected(trigger))
        return machine
    }
}
