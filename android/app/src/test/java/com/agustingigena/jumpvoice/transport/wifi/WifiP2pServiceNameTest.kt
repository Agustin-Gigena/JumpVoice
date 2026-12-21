package com.agustingigena.jumpvoice.transport.wifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiP2pServiceNameTest {
    private val record = mapOf(
        "tag" to "11".repeat(16),
        "node" to "aabbccddeeff00112233445566778899",
        "go" to "1",
        "port" to "47800",
    )

    @Test
    fun encodesMetadataWithinDnsSdInstanceLimitAndRoundTrips() {
        val encoded = WifiP2pServiceName.encode(record)
        assertTrue(encoded != null)
        assertTrue(encoded!!.toByteArray(Charsets.UTF_8).size <= 30)

        val decoded = WifiP2pServiceName.decode(encoded)
        assertEquals(
            mapOf(
                "tag" to record["tag"]!!.take(16),
                "node" to record["node"]!!.takeLast(8),
                "go" to "1",
            ),
            decoded,
        )
    }

    @Test
    fun rejectsMalformedRecordsAndInstances() {
        assertNull(WifiP2pServiceName.encode(record + ("tag" to "not-hex")))
        assertNull(WifiP2pServiceName.decode("_jv"))
        assertNull(WifiP2pServiceName.decode("jv_${"11".repeat(8)}_short_0"))
    }
}
