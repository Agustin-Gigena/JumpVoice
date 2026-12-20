package com.agustingigena.jumpvoice.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

// Runtime permissions are checked by SessionCoordinator before BLE links start.
@SuppressLint("MissingPermission")
class AndroidBleL2capFacade(
    context: Context,
) : BleL2capFacade {
    private val adapter: BluetoothAdapter =
        context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null

    override fun openServer(): BleL2capServerSocket {
        val server = adapter.listenUsingInsecureL2capChannel()
        return object : BleL2capServerSocket {
            override val psm: Int = server.psm
            override fun accept(): BleL2capSocket = wrap(server.accept())
            override fun close() { runCatching { server.close() } }
        }
    }

    override fun startAdvertising(serviceUuid: UUID, psm: Int, nodeId: String, onFailure: (String) -> Unit) {
        val bleAdvertiser = adapter.bluetoothLeAdvertiser
        if (bleAdvertiser == null) {
            onFailure("advertiser unavailable")
            return
        }
        advertiser = bleAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(serviceUuid))
            .build()
        val response = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(serviceUuid), BleAdvertisement.encodeScanResponsePayload(psm, nodeId))
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) = onFailure("advertise failed:$errorCode")
        }
        advertiseCallback = callback
        try {
            bleAdvertiser.startAdvertising(settings, data, response, callback)
        } catch (_: SecurityException) {
            onFailure("advertise permission")
        }
    }

    override fun startScanning(serviceUuids: List<UUID>, onPeer: (BlePeer) -> Unit, onFailure: (String) -> Unit) {
        val bleScanner = adapter.bluetoothLeScanner
        if (bleScanner == null) {
            onFailure("scanner unavailable")
            return
        }
        scanner = bleScanner
        val filters = serviceUuids.map { uuid ->
            ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid)).build()
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                for (uuid in serviceUuids) {
                    val payload = record.getServiceData(ParcelUuid(uuid)) ?: continue
                    val ad = BleAdvertisement.decodeScanResponsePayload(payload) ?: continue
                    val address = try { result.device.address } catch (_: SecurityException) { return }
                    onPeer(BlePeer(address, ad.psm, ad.nodePrefix))
                    return
                }
            }
            override fun onScanFailed(errorCode: Int) = onFailure("scan failed:$errorCode")
        }
        scanCallback = callback
        try {
            bleScanner.startScan(filters, settings, callback)
        } catch (_: SecurityException) {
            onFailure("scan permission")
        }
    }

    override fun stopAdvertising() {
        val currentAdvertiser = advertiser
        val callback = advertiseCallback
        if (currentAdvertiser != null && callback != null) runCatching { currentAdvertiser.stopAdvertising(callback) }
        advertiser = null
        advertiseCallback = null
    }

    override fun stopScanning() {
        val currentScanner = scanner
        val callback = scanCallback
        if (currentScanner != null && callback != null) runCatching { currentScanner.stopScan(callback) }
        scanner = null
        scanCallback = null
    }

    override fun connect(deviceAddress: String, psm: Int): BleL2capSocket {
        val device: BluetoothDevice = adapter.getRemoteDevice(deviceAddress)
        val socket = device.createInsecureL2capChannel(psm)
        try {
            socket.connect()
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
        return wrap(socket)
    }

    override fun stop() {
        stopAdvertising()
        stopScanning()
    }

    private fun wrap(socket: BluetoothSocket): BleL2capSocket = object : BleL2capSocket {
        override val input: InputStream get() = socket.inputStream
        override val output: OutputStream get() = socket.outputStream
        override fun close() { runCatching { socket.close() } }
    }
}
