package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.TriggerAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TriggerStoreTest {
    @Test
    fun codecRoundTripsTriggersAndRejectsCorruptJson() {
        val triggers = listOf(
            BluetoothTrigger(
                deviceAddress = "AA:BB:CC:DD:EE:01",
                deviceName = "Intercom A",
                enabled = true,
                action = TriggerAction.JOIN_LAST_GROUP,
                targetGroupId = "00112233445566778899aabbccddeeff",
                autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
            ),
            BluetoothTrigger(
                deviceAddress = "AA:BB:CC:DD:EE:02",
                deviceName = "Intercom B",
                enabled = false,
                action = TriggerAction.CREATE_NEW_GROUP,
                targetGroupId = null,
                autoStartMode = AutoStartMode.HANDS_FREE,
            ),
        )
        assertEquals(triggers, TriggerCodec.decode(TriggerCodec.encode(triggers)))
        assertTrue(TriggerCodec.decode("not-json").isEmpty())
        assertTrue(TriggerCodec.decode(null).isEmpty())
    }

    @Test
    fun repositoryPersistsUpsertRemoveAndArmFlag() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "triggers-${UUID.randomUUID()}.preferences_pb")
        val dataScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = dataScope, produceFile = { file })
        try {
            val repository = DataStoreTriggerRepository(dataStore)
            val trigger = BluetoothTrigger(
                deviceAddress = "aa:bb:cc:dd:ee:01",
                deviceName = "Intercom",
                enabled = true,
                action = TriggerAction.JOIN_LAST_GROUP,
                targetGroupId = null,
                autoStartMode = AutoStartMode.HANDS_FREE,
            )

            repository.upsert(trigger)
            assertEquals(listOf(trigger), repository.triggers.first())
            assertEquals(trigger, repository.findEnabled("AA:BB:CC:DD:EE:01"))
            assertNull(repository.findEnabled("00:00:00:00:00:00"))

            repository.upsert(trigger.copy(deviceName = "Updated"))
            assertEquals(1, repository.triggers.first().size)
            assertEquals("Updated", repository.triggers.first().single().deviceName)

            assertFalse(repository.getHandsFreeArmed())
            repository.setHandsFreeArmed(true)
            assertTrue(repository.getHandsFreeArmed())

            repository.upsert(trigger.copy(enabled = false))
            assertNull(repository.findEnabled(trigger.deviceAddress))

            repository.remove(trigger.deviceAddress)
            assertTrue(repository.triggers.first().isEmpty())
        } finally {
            dataScope.cancel()
            file.delete()
        }
    }
}
