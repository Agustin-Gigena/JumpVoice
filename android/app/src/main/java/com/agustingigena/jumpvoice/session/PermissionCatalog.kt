package com.agustingigena.jumpvoice.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

enum class Capability {
    AUDIO_CAPTURE,
    BLUETOOTH_TRIGGERS,
    BLE_L2CAP,
    WIFI_DIRECT,
    NOTIFICATIONS,
    CAMERA,
}

data class CapabilityState(
    val capability: Capability,
    val required: List<String>,
    val missing: List<String>,
) {
    val enabled: Boolean get() = missing.isEmpty()
}

interface RuntimePermissions {
    fun state(capability: Capability): CapabilityState
    fun isGranted(capability: Capability): Boolean = state(capability).enabled
    fun missingForArming(): List<String>
}

object PermissionCatalog {
    fun required(capability: Capability, sdk: Int): List<String> = when (capability) {
        Capability.AUDIO_CAPTURE -> listOf(Manifest.permission.RECORD_AUDIO)
        Capability.BLUETOOTH_TRIGGERS ->
            if (sdk >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
        Capability.BLE_L2CAP -> if (sdk >= 31) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        Capability.WIFI_DIRECT -> if (sdk >= 33) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        Capability.NOTIFICATIONS ->
            if (sdk >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        Capability.CAMERA -> listOf(Manifest.permission.CAMERA)
    }

    fun allRuntimeRequirements(sdk: Int): List<String> =
        Capability.entries.flatMap { required(it, sdk) }.distinct()

    fun state(capability: Capability, sdk: Int, granted: Set<String>): CapabilityState {
        val required = required(capability, sdk)
        return CapabilityState(capability, required, required.filterNot { it in granted })
    }

    fun armingRequirements(sdk: Int): List<String> = buildList {
        addAll(required(Capability.AUDIO_CAPTURE, sdk))
        addAll(required(Capability.BLUETOOTH_TRIGGERS, sdk))
        addAll(required(Capability.NOTIFICATIONS, sdk))
    }.distinct()

    fun missingForArming(sdk: Int, granted: Set<String>): List<String> =
        armingRequirements(sdk).filterNot { it in granted }

    fun missingForInitialSetup(sdk: Int, granted: Set<String>): List<String> =
        allRuntimeRequirements(sdk).filterNot { it in granted }
}

class AndroidRuntimePermissions(
    private val context: Context,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : RuntimePermissions {
    override fun state(capability: Capability): CapabilityState {
        val required = PermissionCatalog.required(capability, sdk)
        val granted = required.filter(::isGranted).toSet()
        return PermissionCatalog.state(capability, sdk, granted)
    }

    override fun missingForArming(): List<String> =
        PermissionCatalog.armingRequirements(sdk).filterNot(::isGranted)

    private fun isGranted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
