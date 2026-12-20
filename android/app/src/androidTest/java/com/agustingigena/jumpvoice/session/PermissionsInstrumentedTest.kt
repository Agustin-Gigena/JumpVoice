package com.agustingigena.jumpvoice.session

import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PermissionsInstrumentedTest {
    @Test
    fun manifestDeclaresRequiredPermissionsAndForegroundServiceTypes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
        )
        val requested = packageInfo.requestedPermissions?.toSet().orEmpty()
        buildList {
            add("android.permission.RECORD_AUDIO")
            add("android.permission.FOREGROUND_SERVICE")
            add("android.permission.FOREGROUND_SERVICE_MICROPHONE")
            add("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE")
            add("android.permission.POST_NOTIFICATIONS")
            add("android.permission.BLUETOOTH_CONNECT")
            add("android.permission.BLUETOOTH_SCAN")
            add("android.permission.BLUETOOTH_ADVERTISE")
            add("android.permission.NEARBY_WIFI_DEVICES")
            add("android.permission.RECEIVE_BOOT_COMPLETED")
            if (Build.VERSION.SDK_INT <= 32) {
                add("android.permission.ACCESS_FINE_LOCATION")
            }
        }.forEach { permission -> assertTrue("missing $permission", permission in requested) }

        val service = packageInfo.services?.firstOrNull { it.name.endsWith("SessionService") }
            ?: error("SessionService not declared")
        val types = service.foregroundServiceType
        assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)
        assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE != 0)
    }
}
