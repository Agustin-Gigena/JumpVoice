package com.agustingigena.jumpvoice.transport.ble

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class BlePeer(val deviceAddress: String, val psm: Int, val nodePrefix: String)

interface BleL2capSocket : Closeable {
    val input: InputStream
    val output: OutputStream
}

interface BleL2capServerSocket : Closeable {
    val psm: Int
    fun accept(): BleL2capSocket
}

interface BleL2capFacade {
    fun startAdvertising(serviceUuid: UUID, psm: Int, nodeId: String, onFailure: (String) -> Unit)
    fun stopAdvertising()
    fun startScanning(serviceUuids: List<UUID>, onPeer: (BlePeer) -> Unit, onFailure: (String) -> Unit)
    fun stopScanning()
    fun openServer(): BleL2capServerSocket
    fun connect(deviceAddress: String, psm: Int): BleL2capSocket
    fun stop()
}
