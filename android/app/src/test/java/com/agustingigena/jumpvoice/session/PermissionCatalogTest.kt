package com.agustingigena.jumpvoice.session

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCatalogTest {
    @Test
    fun wifiDirectUsesFineLocationUntilApi32AndNearbyWifiFromApi33() {
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), PermissionCatalog.required(Capability.WIFI_DIRECT, 29))
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), PermissionCatalog.required(Capability.WIFI_DIRECT, 32))
        assertEquals(listOf(Manifest.permission.NEARBY_WIFI_DEVICES), PermissionCatalog.required(Capability.WIFI_DIRECT, 33))
        assertEquals(listOf(Manifest.permission.NEARBY_WIFI_DEVICES), PermissionCatalog.required(Capability.WIFI_DIRECT, 35))
    }

    @Test
    fun bleUsesFineLocationUntilApi30AndBluetoothRuntimePermissionsFromApi31() {
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), PermissionCatalog.required(Capability.BLE_L2CAP, 29))
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), PermissionCatalog.required(Capability.BLE_L2CAP, 30))
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            ),
            PermissionCatalog.required(Capability.BLE_L2CAP, 31),
        )
    }

    @Test
    fun bluetoothTriggersNeedConnectOnlyFromApi31() {
        assertTrue(PermissionCatalog.required(Capability.BLUETOOTH_TRIGGERS, 30).isEmpty())
        assertEquals(listOf(Manifest.permission.BLUETOOTH_CONNECT), PermissionCatalog.required(Capability.BLUETOOTH_TRIGGERS, 31))
    }

    @Test
    fun cameraIsRequiredForQrScanningOnAllSupportedApis() {
        assertEquals(listOf(Manifest.permission.CAMERA), PermissionCatalog.required(Capability.CAMERA, 29))
        assertEquals(listOf(Manifest.permission.CAMERA), PermissionCatalog.required(Capability.CAMERA, 35))
    }

    @Test
    fun initialSetupRequirementsCoverEveryRuntimeCapability() {
        val requirements = PermissionCatalog.allRuntimeRequirements(35)
        assertTrue(requirements.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(requirements.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(requirements.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(requirements.contains(Manifest.permission.BLUETOOTH_ADVERTISE))
        assertTrue(requirements.contains(Manifest.permission.NEARBY_WIFI_DEVICES))
        assertTrue(requirements.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(requirements.contains(Manifest.permission.CAMERA))
        assertEquals(requirements.size, requirements.distinct().size)
    }

    @Test
    fun notificationsAreRuntimeOnlyFromApi33() {
        assertTrue(PermissionCatalog.required(Capability.NOTIFICATIONS, 32).isEmpty())
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), PermissionCatalog.required(Capability.NOTIFICATIONS, 33))
    }

    @Test
    fun armingRequiresMicrophoneBluetoothAndNotificationsByVersion() {
        assertEquals(
            listOf(Manifest.permission.RECORD_AUDIO),
            PermissionCatalog.missingForArming(30, emptySet()),
        )
        assertEquals(
            listOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS,
            ),
            PermissionCatalog.missingForArming(35, emptySet()),
        )
        val granted35 = setOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        assertTrue(PermissionCatalog.missingForArming(35, granted35).isEmpty())
    }

    @Test
    fun capabilityStateReportsMissingPermissionsAndDisabledFunction() {
        val state = PermissionCatalog.state(
            Capability.AUDIO_CAPTURE,
            35,
            granted = emptySet(),
        )
        assertFalse(state.enabled)
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), state.missing)

        val granted = PermissionCatalog.state(
            Capability.AUDIO_CAPTURE,
            35,
            granted = setOf(Manifest.permission.RECORD_AUDIO),
        )
        assertTrue(granted.enabled)
        assertTrue(granted.missing.isEmpty())
    }
}
