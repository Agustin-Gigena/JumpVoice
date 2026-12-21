package com.agustingigena.jumpvoice.transport.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Looper
import android.util.Log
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
            Log.i("JumpVoiceWifi", "broadcast action=${intent.action}")
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val state = networkInfo(intent)?.detailedState
                    if (state != NetworkInfo.DetailedState.CONNECTING) onConnectionChanged?.invoke()
                }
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
                WifiP2pManager.DnsSdServiceResponseListener { instance, type, device ->
                    Log.i(
                        "JumpVoiceWifi",
                        "service instance=$instance type=$type device=${device.deviceAddress}",
                    )
                    WifiP2pServiceName.decode(instance)?.let { record ->
                        onService(P2pDevice(device.deviceAddress, device.deviceName), record)
                    }
                },
                WifiP2pManager.DnsSdTxtRecordListener { _, record, device ->
                    Log.i("JumpVoiceWifi", "txt device=${device.deviceAddress} record=$record")
                    onService(P2pDevice(device.deviceAddress, device.deviceName), record.toMap())
                },
            )
            registerReceiver()
            installLocalService(instanceName, serviceType, txt)
            val request = WifiP2pDnsSdServiceRequest.newInstance(serviceType)
            serviceRequest = request
            manager.addServiceRequest(
                channel,
                request,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        discoverServices()
                    }

                    override fun onFailure(reason: Int) {
                        onFailure("addServiceRequest:$reason")
                    }
                },
            )
        } catch (_: SecurityException) {
            onFailure("wifi-direct permission")
        }
    }

    private fun networkInfo(intent: Intent): NetworkInfo? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO, NetworkInfo::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO)
        }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            // Connection/state broadcasts come from the Wi-Fi Direct system service, not our UID.
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        receiverRegistered = true
    }

    private fun installLocalService(instanceName: String, serviceType: String, txt: Map<String, String>) {
        val dnsName = WifiP2pServiceName.encode(txt) ?: instanceName
        val info = WifiP2pDnsSdServiceInfo.newInstance(dnsName, serviceType, txt)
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
        if (serviceRequest == null) return
        try {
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

    override fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean, Int?) -> Unit) {
        try {
            val config = WifiP2pConfig().apply {
                this.deviceAddress = deviceAddress
                this.groupOwnerIntent = groupOwnerIntent
            }
            manager.connect(
                channel,
                config,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = onResult(true, null)
                    override fun onFailure(reason: Int) {
                        onResult(false, reason)
                        onFailure("wifi-direct action failed:$reason")
                    }
                },
            )
        } catch (_: SecurityException) {
            onResult(false, null); onFailure("wifi-direct permission")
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
                onInfo(
                    if (info != null && info.groupFormed) {
                        P2pConnectionInfo(info.groupOwnerAddress?.hostAddress.orEmpty(), info.isGroupOwner)
                    } else {
                        null
                    },
                )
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
