package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class AudioProfileStoreTest {
    @Test
    fun deviceProfileIsIndependentFromBuiltInProfile() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        val address = "aa:bb:cc:dd:ee:99"

        val builtinBefore = store.audioSettingsFor(null)
        store.setAudioSettings(
            AudioSettings(micChain = ChainSettings(gainDb = 4.5f)),
            address,
        )
        store.setAudioSettings(
            AudioSettings(micChain = ChainSettings(gainDb = -2f)),
            null,
        )

        assertEquals(4.5f, store.audioSettingsFor(address.uppercase()).micChain.gainDb, 0.001f)
        assertEquals(-2f, store.audioSettingsFor(null).micChain.gainDb, 0.001f)
        assertEquals(builtinBefore.playbackChain, store.audioSettingsFor(address).playbackChain)
    }
}
