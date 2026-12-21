package com.agustingigena.jumpvoice.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParticipantAvatarTest {
    @Test
    fun initialsUseFirstAndLastWord() {
        assertEquals("AR", participantInitials("Ana Ríos"))
        assertEquals("A", participantInitials("Ana"))
        assertEquals("?", participantInitials("   "))
    }

    @Test
    fun colorIndexIsDeterministicPerNode() {
        val id = "0123456789abcdef0123456789abcdef"
        assertEquals(participantColorIndex(id), participantColorIndex(id))
        assertTrue(participantColorIndex(id) in 0 until PARTICIPANT_COLOR_COUNT)
    }
}
