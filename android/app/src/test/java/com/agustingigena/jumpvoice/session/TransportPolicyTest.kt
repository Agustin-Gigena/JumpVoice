package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPolicyTest {
    @Test
    fun orderIsWifiThenBluetoothThenInternet() {
        assertEquals(
            listOf(
                ConnectionTransport.WIFI_DIRECT,
                ConnectionTransport.BLE_L2CAP,
                ConnectionTransport.INTERNET,
            ),
            TransportPolicy.ORDER,
        )
    }

    @Test
    fun lowerAndHigherTransportSelectionFollowsOrder() {
        assertNull(TransportPolicy.lowerThan(ConnectionTransport.INTERNET))
        assertEquals(ConnectionTransport.BLE_L2CAP, TransportPolicy.lowerThan(ConnectionTransport.WIFI_DIRECT))
        assertEquals(ConnectionTransport.INTERNET, TransportPolicy.lowerThan(ConnectionTransport.BLE_L2CAP))
        assertEquals(
            listOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.BLE_L2CAP),
            TransportPolicy.higherThan(ConnectionTransport.INTERNET),
        )
        assertEquals(listOf(ConnectionTransport.WIFI_DIRECT), TransportPolicy.higherThan(ConnectionTransport.BLE_L2CAP))
        assertTrue(TransportPolicy.higherThan(ConnectionTransport.WIFI_DIRECT).isEmpty())
    }

    @Test
    fun highestVerifiedTransportWins() {
        assertEquals(
            ConnectionTransport.WIFI_DIRECT,
            TransportPolicy.highest(
                setOf(ConnectionTransport.INTERNET, ConnectionTransport.WIFI_DIRECT),
            ),
        )
        assertEquals(
            ConnectionTransport.BLE_L2CAP,
            TransportPolicy.highest(
                setOf(ConnectionTransport.INTERNET, ConnectionTransport.BLE_L2CAP),
            ),
        )
    }

    @Test
    fun probeWindowsAndRetryCadenceMatchSpec() {
        assertEquals(8_000L, TransportPolicy.probeWindowMs(LinkKind.WIFI_DIRECT))
        assertEquals(7_000L, TransportPolicy.probeWindowMs(LinkKind.BLE_L2CAP))
        assertEquals(8_000L, TransportPolicy.initialDeadlineMs(ConnectionTransport.WIFI_DIRECT))
        assertEquals(15_000L, TransportPolicy.initialDeadlineMs(ConnectionTransport.BLE_L2CAP))
        assertNull(TransportPolicy.initialDeadlineMs(ConnectionTransport.INTERNET))
        assertFalse(TransportPolicy.retryDue(29_999L, 0L))
        assertTrue(TransportPolicy.retryDue(30_000L, 0L))
        assertTrue(TransportPolicy.retryDue(30_000L, null))
    }
}
