package com.agustingigena.jumpvoice.data

import com.agustingigena.jumpvoice.core.InviteInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DefaultGroupProviderTest {
    @Test
    fun currentGroupReturnsStoredGroupOrNull() = runTest {
        var stored: SavedGroup? = null
        val provider = DefaultGroupProvider(
            readCurrent = { stored },
            saveGroup = { stored = it },
            generateInvite = { error("must not be called") },
        )
        assertNull(provider.currentGroup())

        stored = SavedGroup(groupId = "abcd", inviteCode = "jv1.x.y")
        assertEquals(stored, provider.currentGroup())
    }

    @Test
    fun createGroupGeneratesInviteAndPersistsIt() = runTest {
        val saved = mutableListOf<SavedGroup>()
        val provider = DefaultGroupProvider(
            readCurrent = { saved.lastOrNull() },
            saveGroup = { saved += it },
            generateInvite = { InviteInfo(code = "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI", groupId = "11111111111111111111111111111111") },
        )

        val group = provider.createGroup()

        assertEquals("11111111111111111111111111111111", group.groupId)
        assertEquals(listOf(group), saved)
    }
}
