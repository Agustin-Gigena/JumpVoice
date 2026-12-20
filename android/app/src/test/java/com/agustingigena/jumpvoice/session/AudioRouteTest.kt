package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudioPlatform(
    override val sdkInt: Int,
    var scoDeviceId: Int? = 7,
    var selectSucceeds: Boolean = true,
    var legacyConnectResult: Boolean = true,
    var nullScoResponses: Int = 0,
) : AudioPlatform {
    val calls = mutableListOf<String>()
    private var onLost: (() -> Unit)? = null

    override fun scoDeviceId(): Int? {
        if (nullScoResponses > 0) {
            nullScoResponses--
            return null
        }
        return scoDeviceId
    }
    override suspend fun connectCommunicationDevice(deviceId: Int): Boolean {
        calls += "select:$deviceId"
        return selectSucceeds
    }
    override fun clearCommunicationDevice() { calls += "clear" }
    override fun setModeCommunication() { calls += "mode:communication" }
    override fun setModeNormal() { calls += "mode:normal" }
    override fun startLegacySco() { calls += "sco:start" }
    override fun stopLegacySco() { calls += "sco:stop" }
    override fun setLegacyScoOn(on: Boolean) { calls += "sco:on:$on" }
    override fun setSpeakerphoneOn(on: Boolean) { calls += "speaker:$on" }
    override suspend fun awaitLegacyScoConnected(): Boolean {
        calls += "sco:await"
        return legacyConnectResult
    }
    override fun registerSignalHandling(onLost: () -> Unit) { this.onLost = onLost; calls += "signal:register" }
    override fun unregisterSignalHandling() { onLost = null; calls += "signal:unregister" }
    fun emitLost() { onLost?.invoke() }
    fun emitLostCallbackRaw() { onLost?.invoke() }
}

class AudioRouteTest {
    @Test
    fun modernRouteSelectsScoCommunicationDeviceAndClearsOnRelease() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35)
        val route = AudioRouteFactory(platform).create()
        var lostCount = 0
        route.start { lostCount++ }

        assertTrue(route.acquireBluetoothSco())
        assertEquals(listOf("signal:register", "mode:communication", "select:7"), platform.calls)
        assertTrue(platform.calls.none { it.startsWith("speaker:true") })

        platform.emitLost()
        assertEquals(1, lostCount)
        platform.emitLostCallbackRaw()
        assertEquals(2, lostCount)

        route.release()
        route.release()
        assertEquals(listOf("signal:register", "mode:communication", "select:7", "clear", "mode:normal"), platform.calls)
        route.stop()
        assertTrue(platform.calls.contains("signal:unregister"))
    }

    @Test
    fun modernRouteFailsWithoutSelectingSpeakerWhenNoScoDevice() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, scoDeviceId = null)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertFalse(platform.calls.any { it.startsWith("speaker:") })
        assertFalse(platform.calls.any { it.startsWith("select:") })
    }

    @Test
    fun modernRouteWaitsForScoDeviceToBecomeAvailable() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, scoDeviceId = 7, nullScoResponses = 2)
        val route = AudioRouteFactory(platform).create()
        route.start {}

        assertTrue(route.acquireBluetoothSco(waitForDeviceMs = 500L))
        assertEquals(listOf("signal:register", "mode:communication", "select:7"), platform.calls)
    }

    @Test
    fun modernRouteGivesUpWaitingForScoDeviceAfterTimeout() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, scoDeviceId = null)
        val route = AudioRouteFactory(platform).create()
        route.start {}

        assertFalse(route.acquireBluetoothSco(waitForDeviceMs = 250L))
        assertEquals(listOf("signal:register"), platform.calls)
    }

    @Test
    fun modernRouteFailsIfCommunicationSelectionRejected() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, selectSucceeds = false)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertEquals(listOf("signal:register", "mode:communication", "select:7", "mode:normal"), platform.calls)
    }

    @Test
    fun legacyRouteNeverEnablesSpeakerAndWaitsForSco() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 30)
        val route = AudioRouteFactory(platform).create()
        var lostCount = 0
        route.start { lostCount++ }

        assertTrue(route.acquireBluetoothSco())
        assertEquals(
            listOf(
                "signal:register",
                "speaker:false",
                "mode:communication",
                "sco:start",
                "sco:await",
                "sco:on:true",
            ),
            platform.calls,
        )
        assertFalse(platform.calls.contains("speaker:true"))

        platform.emitLost()
        assertEquals(1, lostCount)
        route.release()
        assertTrue(platform.calls.contains("sco:on:false"))
        assertTrue(platform.calls.contains("sco:stop"))
        assertTrue(platform.calls.contains("mode:normal"))
        assertFalse(platform.calls.contains("speaker:true"))
    }

    @Test
    fun legacyRouteTimesOutAndCleansUpWithoutMarkingActive() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 29, legacyConnectResult = false)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertEquals(
            listOf(
                "signal:register",
                "speaker:false",
                "mode:communication",
                "sco:start",
                "sco:await",
                "sco:on:false",
                "sco:stop",
                "mode:normal",
                "speaker:false",
            ),
            platform.calls,
        )
    }

    @Test
    fun legacyRouteFailsWithoutSpeakerWhenNoScoDevice() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 29, scoDeviceId = null)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertTrue(platform.calls.none { it.startsWith("speaker:true") })
        assertFalse(platform.calls.contains("sco:start"))
    }
}
