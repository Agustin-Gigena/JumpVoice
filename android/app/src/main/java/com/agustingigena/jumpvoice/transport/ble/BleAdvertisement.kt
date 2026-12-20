package com.agustingigena.jumpvoice.transport.ble

import java.util.UUID

object BleAdvertisement {
    data class PeerAd(val psm: Int, val nodePrefix: String)

    fun uuidForTag(tag: ByteArray): UUID {
        require(tag.size == 16) { "discovery tag must be 16 bytes" }
        val msb = tag.copyOfRange(0, 8).fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        val lsb = tag.copyOfRange(8, 16).fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        return UUID(msb, lsb)
    }

    fun encodeScanResponsePayload(psm: Int, nodeId: String): ByteArray {
        val prefix = nodeId.lowercase().chunked(2).take(8).map { it.toInt(16).toByte() }
        return byteArrayOf((psm and 0xFF).toByte(), ((psm shr 8) and 0xFF).toByte()) + prefix
    }

    fun decodeScanResponsePayload(bytes: ByteArray): PeerAd? {
        if (bytes.size != 10) return null
        val psm = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        if (psm <= 0) return null
        val prefix = bytes.copyOfRange(2, 10).joinToString("") { "%02x".format(it) }
        return PeerAd(psm, prefix)
    }

    fun nodePrefix(nodeId: String): String = nodeId.lowercase().take(16)
}
