package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportFallbackOrderTest {
    @Test
    fun localTransportsUseWifiThenBluetooth() {
        assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), LOCAL_TRANSPORT_ORDER)
    }

    @Test
    fun connectedTransportOrderIsWifiThenBluetoothThenInternet() {
        assertEquals(
            listOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.BLE_L2CAP, ConnectionTransport.INTERNET),
            ConnectionTransport.entries,
        )
    }
}
