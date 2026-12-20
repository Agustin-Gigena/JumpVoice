package com.agustingigena.jumpvoice.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupInviteCodecTest {
    private val invite = "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI"

    @Test
    fun roundTripsNameWithoutChangingLegacyInvite() {
        val encoded = GroupInviteCodec.encode(invite, "Ruta 2 – Montaña")
        val (core, name) = GroupInviteCodec.decode(encoded)

        assertEquals(invite, core)
        assertEquals("Ruta 2 – Montaña", name)
        assertEquals(invite to null, GroupInviteCodec.decode(invite))
        assertEquals(invite to null, GroupInviteCodec.decode("$invite~%%%"))
    }
}
