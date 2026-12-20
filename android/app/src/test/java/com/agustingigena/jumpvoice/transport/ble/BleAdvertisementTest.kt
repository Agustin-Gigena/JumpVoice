package com.agustingigena.jumpvoice.transport.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleAdvertisementTest {
    @Test
    fun uuidIsDeterministicFromTagBytes() {
        val tag = ByteArray(16) { it.toByte() }
        assertEquals(BleAdvertisement.uuidForTag(tag), BleAdvertisement.uuidForTag(tag.copyOf()))
        assertNotEquals(BleAdvertisement.uuidForTag(tag), BleAdvertisement.uuidForTag(ByteArray(16) { (it + 1).toByte() }))
    }

    @Test
    fun scanResponsePayloadRoundTripsPsmAndNodePrefix() {
        val nodeId = "00112233445566778899aabbccddeeff"
        val payload = BleAdvertisement.encodeScanResponsePayload(0x1234, nodeId)
        assertEquals(10, payload.size)
        val decoded = BleAdvertisement.decodeScanResponsePayload(payload)
        assertEquals(BleAdvertisement.PeerAd(0x1234, "0011223344556677"), decoded)
        assertNull(BleAdvertisement.decodeScanResponsePayload(ByteArray(9)))
        assertNull(BleAdvertisement.decodeScanResponsePayload(ByteArray(10)))
    }

    @Test
    fun nodePrefixIsFirstEightBytesLowercase() {
        assertEquals("0011223344556677", BleAdvertisement.nodePrefix("00112233445566778899AABBCCDDEEFF"))
    }
}
