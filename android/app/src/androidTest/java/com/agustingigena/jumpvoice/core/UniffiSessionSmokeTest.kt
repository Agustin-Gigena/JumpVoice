package com.agustingigena.jumpvoice.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCoreFactory
import com.agustingigena.jumpvoice.session.SessionStartConfig
import com.agustingigena.jumpvoice.session.UniffiSessionCoreFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UniffiSessionSmokeTest {
    @Test
    fun opensRealSessionAndExposesRotatingTag() {
        val factory: SessionCoreFactory = UniffiSessionCoreFactory()
        val core = try {
            factory.open(
                SessionStartConfig(
                    inviteCode = "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI",
                    displayName = "Instrumented",
                    preset = AudioPreset.BALANCED,
                    bufferMs = 20,
                ),
            )
        } catch (error: Exception) {
            val message = error.toString()
            assertFalse("Android audio context must be initialized: $message", message.contains("context was not initialized"))
            if (message.contains("audio device error")) {
                org.junit.Assume.assumeTrue(
                    "audio device unavailable on this device; run on a phone or emulator with audio: $message",
                    false,
                )
                return
            }
            throw error
        }
        try {
            assertTrue(core.localNodeId.isNotBlank())
            assertEquals(16, core.discoveryTag(0L).size)
            val linkId = core.attachLink(
                com.agustingigena.jumpvoice.session.LinkKind.BLE_L2CAP,
                "test",
                object : LinkIo {
                    override fun write(bytes: ByteArray): Boolean = true
                    override fun close() = Unit
                },
            )
            core.detachLink(linkId)
            core.setMuted(true)
        } finally {
            core.stop()
        }
    }
}
