package com.agustingigena.jumpvoice.transport.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Looper
import java.net.ServerSocket
import java.net.Socket

// Runtime permissions are checked by SessionCoordinator before Wi-Fi Direct starts.
@SuppressLint("MissingPermission")
class AndroidWifiP2pFacade(
    private val context: Context,
) : WifiP2pFacade {
    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, Looper.getMainLooper(), null)
    private var localService: WifiP2pDnsSdServiceInfo? = null
    private var serviceRequest: WifiP2pDnsSdServiceRequest? = null
    private var onConnectionChanged: (() -> Unit)? = null
    private var onFailure: (String) -> Unit = {}
    private var receiverRegistered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> onConnectionChanged?.invoke()
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) onFailure("wifi-direct disabled")
                }
            }
        }
    }

    override fun start(
        instanceName: String,
        serviceType: String,
        txt: Map<String, String>,
        onService: (P2pDevice, Map<String, String>) -> Unit,
        onConnectionChanged: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        this.onConnectionChanged = onConnectionChanged
        this.onFailure = onFailure
        try {
            manager.setDnsSdResponseListeners(
                channel,
                WifiP2pManager.DnsSdServiceResponseListener { _, _, _ -> },
                WifiP2pManager.DnsSdTxtRecordListener { _, record, device ->
                    onService(P2pDevice(device.deviceAddress, device.deviceName), record.toMap())
                },
            )
            registerReceiver()
            installLocalService(instanceName, serviceType, txt)
            val request = WifiP2pDnsSdServiceRequest.newInstance()
            serviceRequest = request
            manager.addServiceRequest(channel, request, resultListener())
        } catch (_: SecurityException) {
            onFailure("wifi-direct permission")
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        receiverRegistered = true
    }

    private fun installLocalService(instanceName: String, serviceType: String, txt: Map<String, String>) {
        val info = WifiP2pDnsSdServiceInfo.newInstance(instanceName, serviceType, txt)
        localService = info
        manager.addLocalService(channel, info, resultListener())
    }

    override fun updateLocalService(instanceName: String, serviceType: String, txt: Map<String, String>) {
        val current = localService ?: return
        try {
            manager.removeLocalService(channel, current, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { installLocalService(instanceName, serviceType, txt) }
                override fun onFailure(reason: Int) { onFailure("removeLocalService:$reason") }
            })
        } catch (_: SecurityException) {
            onFailure("wifi-direct permission")
        }
    }

    override fun discoverServices() {
        val request = serviceRequest ?: return
        try {
            manager.addServiceRequest(channel, request, resultListener())
            manager.discoverServices(channel, resultListener())
        } catch (_: SecurityException) {
            onFailure("wifi-direct permission")
        }
    }

    override fun createGroup(onResult: (Boolean) -> Unit) {
        try {
            manager.createGroup(channel, resultListener { ok -> onResult(ok) })
        } catch (_: SecurityException) {
            onResult(false); onFailure("wifi-direct permission")
        }
    }

    override fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean) -> Unit) {
        try {
            val config = WifiP2pConfig().apply {
                this.deviceAddress = deviceAddress
                this.groupOwnerIntent = groupOwnerIntent
            }
            manager.connect(channel, config, resultListener { ok -> onResult(ok) })
        } catch (_: SecurityException) {
            onResult(false); onFailure("wifi-direct permission")
        }
    }

    override fun requestGroupInfo(onInfo: (P2pGroupInfo?) -> Unit) {
        try {
            manager.requestGroupInfo(channel) { group -> onInfo(group?.let { P2pGroupInfo(it.isGroupOwner) }) }
        } catch (_: SecurityException) {
            onInfo(null)
        }
    }

    override fun requestConnectionInfo(onInfo: (P2pConnectionInfo?) -> Unit) {
        try {
            manager.requestConnectionInfo(channel) { info ->
                onInfo(info?.let { P2pConnectionInfo(it.groupOwnerAddress?.hostAddress.orEmpty(), it.isGroupOwner) })
            }
        } catch (_: SecurityException) {
            onInfo(null)
        }
    }

    override fun removeGroup() {
        runCatching { manager.removeGroup(channel, resultListener()) }
    }

    override fun stop() {
        serviceRequest?.let { runCatching { manager.removeServiceRequest(channel, it, resultListener()) } }
        localService?.let { runCatching { manager.removeLocalService(channel, it, resultListener()) } }
        runCatching { manager.stopPeerDiscovery(channel, resultListener()) }
        runCatching { manager.cancelConnect(channel, resultListener()) }
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
        serviceRequest = null
        localService = null
        onConnectionChanged = null
    }

    private fun resultListener(onResult: (Boolean) -> Unit = {}): WifiP2pManager.ActionListener =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() = onResult(true)
            override fun onFailure(reason: Int) {
                onResult(false)
                onFailure("wifi-direct action failed:$reason")
            }
        }
}

object AndroidP2pSocketFactory : P2pSocketFactory {
    override fun openServer(port: Int): ServerSocket = ServerSocket(port)
    override fun connect(address: String, port: Int): Socket = Socket(address, port)
}
