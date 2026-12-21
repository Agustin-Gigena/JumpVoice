package com.agustingigena.jumpvoice.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GroupHistoryCodecTest {
    private val encrypt = { value: String -> "enc:$value" }
    private val decrypt = { value: String? ->
        value?.takeIf { it.startsWith("enc:") }?.removePrefix("enc:")
    }

    @Test
    fun roundTripEncryptsInviteCodesAndSortsNewestFirst() {
        val raw = GroupHistoryCodec.encode(
            listOf(
                SavedGroup("g1", "jv1.aaa", "Ruta Norte", 10L),
                SavedGroup("g2", "jv1.bbb", "Equipo Sur", 30L),
            ),
            encrypt,
        )
        assertTrue(raw.contains("\"inviteCodeEncrypted\":\"enc:jv1.aaa\""))
        assertFalse(raw.contains("\"inviteCode\""))
        assertEquals(listOf("g2", "g1"), GroupHistoryCodec.decode(raw, decrypt).map { it.groupId })
    }

    @Test
    fun upsertReplacesSameGroupAndKeepsExistingName() {
        val existing = listOf(SavedGroup("g1", "jv1.old", "Ruta Norte", 10L))
        val updated = GroupHistoryCodec.upsert(existing, SavedGroup("g1", "jv1.new", null, 20L))
        assertEquals(1, updated.size)
        assertEquals("Ruta Norte", updated.single().groupName)
        assertEquals(20L, updated.single().lastUsedAt)
    }

    @Test
    fun withCurrentSeedsLegacyGroupPreservingItsTimestamp() {
        val current = SavedGroup("g1", "jv1.current", "Ruta Norte")
        assertEquals(listOf(current), GroupHistoryCodec.withCurrent(emptyList(), current))
        val existing = listOf(SavedGroup("g1", "jv1.current", "Ruta Norte", 42L))
        assertEquals(42L, GroupHistoryCodec.withCurrent(existing, current).single().lastUsedAt)
    }

    @Test
    fun decodeIgnoresCorruptJsonAndUndecryptableEntries() {
        val valid = JSONObject()
            .put("groupId", "g1")
            .put("inviteCodeEncrypted", "enc:jv1.good")
            .put("groupName", "Ruta Norte")
            .put("lastUsedAt", 5L)
        val invalid = JSONObject()
            .put("groupId", "g2")
            .put("inviteCodeEncrypted", "not-encrypted")
            .put("lastUsedAt", 1L)
        val raw = JSONArray().put(invalid).put(valid).toString()
        val decoded = GroupHistoryCodec.decode(raw) { encrypted -> decrypt(encrypted) }
        assertEquals(listOf("g1"), decoded.map { it.groupId })
        assertEquals(emptyList<SavedGroup>(), GroupHistoryCodec.decode("{not-json", decrypt))
    }
}
