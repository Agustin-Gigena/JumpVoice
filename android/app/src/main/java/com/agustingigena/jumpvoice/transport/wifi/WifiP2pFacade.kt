package com.agustingigena.jumpvoice.transport.wifi

import java.net.ServerSocket
import java.net.Socket

data class P2pDevice(val deviceAddress: String, val deviceName: String)
data class P2pGroupInfo(val isGroupOwner: Boolean)
data class P2pConnectionInfo(val groupOwnerAddress: String, val isGroupOwner: Boolean)

interface WifiP2pFacade {
    fun start(
        instanceName: String,
        serviceType: String,
        txt: Map<String, String>,
        onService: (P2pDevice, Map<String, String>) -> Unit,
        onConnectionChanged: () -> Unit,
        onFailure: (String) -> Unit,
    )
    fun updateLocalService(instanceName: String, serviceType: String, txt: Map<String, String>)
    fun discoverServices()
    fun createGroup(onResult: (Boolean) -> Unit)
    fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean, Int?) -> Unit)
    fun requestGroupInfo(onInfo: (P2pGroupInfo?) -> Unit)
    fun requestConnectionInfo(onInfo: (P2pConnectionInfo?) -> Unit)
    fun removeGroup()
    fun stop()
}

interface P2pSocketFactory {
    fun openServer(port: Int): ServerSocket
    fun connect(address: String, port: Int): Socket
}
