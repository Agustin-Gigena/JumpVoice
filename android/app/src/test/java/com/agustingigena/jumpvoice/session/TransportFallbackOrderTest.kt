package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportFallbackOrderTest {
    @Test
    fun localTransportsUseWifiThenBluetooth() {
        assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), LOCAL_TRANSPORT_ORDER)
    }
}
