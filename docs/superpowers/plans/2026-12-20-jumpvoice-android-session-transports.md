# Plan de implementación: sesión Android, autoarranque y transportes locales

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Implementar la capa de sesión Android de JumpVoice (servicio en primer plano, dos modos de autoarranque, disparadores Bluetooth por dispositivo y enrutado SCO) y los adaptadores de transporte locales Wi‑Fi Direct y BLE L2CAP CoC, con pruebas JVM/Robolectric, instrumentación en emulador y un runner self‑hosted para 2–4 teléfonos físicos.

**Arquitectura:** El núcleo Rust sigue siendo dueño del mesh, cifrado y audio; este plan consume su objeto UniFFI de sesión a través de un adaptador fino (`SessionCore`) y nunca reimplementa handshake, routing ni DSP en Kotlin. `SessionCoordinator` concentra el ciclo de vida y la máquina de estados pura decide transiciones; `SessionService` es un servicio en primer plano delgado que refleja el estado en notificaciones. Los adaptadores `WifiDirectTransport` y `BleL2capTransport` solo abren sockets orientados a bytes, aplican backpressure con colas acotadas y entregan enlaces al núcleo mediante `LinkIo`; el descubrimiento usa una etiqueta rotatoria de 5 minutos derivada por el núcleo de la clave del grupo. Las pruebas de lógica usan fakes; el emulador prueba ciclo de vida, permisos, notificaciones y bindings con adaptadores falsos; el laboratorio físico prueba radios, SCO y autoarranque reales.

**Stack técnico:** Android 10+ (API 29+), `compileSdk`/`targetSdk` 35, Kotlin 2.0.21, Jetpack Compose BOM 2024.12.01, DataStore 1.1.1, UniFFI 0.33 con JNA 5.12.0, Gradle 8.11.1, AGP 8.7.3, JDK 17, JUnit 4.13.2, Robolectric 4.14.1, AndroidX Test 1.6.x, coroutines‑test 1.9.0, Wi‑Fi Direct (`WifiP2pManager`), BLE L2CAP CoC (`BluetoothAdapter.listenUsingInsecureL2capChannel` / `BluetoothDevice.createInsecureL2capChannel`), `AudioManager` comunicación/SCO, `actions/upload-artifact`, `reactivecircus/android-emulator-runner`.

## Restricciones globales

- Android 10+ (API 29+), `compileSdk`/`targetSdk` 35, `minSdk` 29.
- El núcleo Rust es portable y compartido con la futura app iOS; todo el código Rust propio mantiene `#![forbid(unsafe_code)]` y prohíbe `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- Sin FFI escrito a mano: UniFFI es el único puente entre Rust y Kotlin. Este plan no agrega Rust ni lógica de mesh/audio en Kotlin; solo consume el contrato UniFFI de sesión de los Planes 3–5 y las invitaciones existentes de Plan 1/2.
- La versión 1 apunta a 2–4 nodos; no hay cuentas, backend de la app, TURN, relay de medios, chat, archivos ni ubicación.
- El audio interno corre a 48 kHz con `cpal`, `nnnoiseless` y Opus; Android solo selecciona el dispositivo de comunicación/SCO. No hay fallback al altavoz del teléfono durante una sesión activa; si el intercomunicador se desconecta o falla SCO, se detiene la sesión y se silencia el micrófono.
- Autoarranque: el modo confirmación por notificación es el predeterminado; el modo manos libres es un servicio en primer plano persistente con tipos `microphone` y `connectedDevice`, se arma únicamente desde una app visible, no se inicia desde `BOOT_COMPLETED` y tras un reinicio publica una notificación normal de recordatorio para que el usuario abra la app una vez.
- Wi‑Fi Direct: como máximo una pertenencia activa a un grupo P2P por nodo (group owner o cliente) en v1; el group owner se elige de forma determinista y única por formación de grupo.
- BLE L2CAP CoC: disponible desde API 29; aplicación de backpressure mediante colas acotadas y señal de congestión al núcleo; el router del núcleo evita reenviar varios streams por un enlace BLE saturado.
- Descubrimiento local: etiqueta rotatoria derivada por el núcleo de la clave del grupo (epoch de 5 minutos); la clave del grupo nunca se anuncia. El descubrimiento solo encuentra pares que poseen la invitación.
- Permisos por versión: ubicación para descubrimiento Wi‑Fi Direct/BLE en Android 10–12; `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`/`BLUETOOTH_ADVERTISE` desde Android 12; dispositivos Wi‑Fi cercanos (`NEARBY_WIFI_DEVICES`) y notificaciones desde Android 13; micrófono en tiempo de ejecución. Si se deniega un permiso, la UI explica qué función queda desactivada; no falla ni degrada silenciosamente.
- Cada tarea termina con un commit enfocado. Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/`, `android/app/src/main/jniLibs/` ni el Kotlin generado `jumpvoice_bindings.kt`.
- Specs y planes en español; código, identificadores, comentarios, commits e issues en inglés. La UI usa recursos de strings en inglés (`values/`) y español (`values-es/`).
- Las claves de grupo siguen cifradas con Android Keystore mediante `GroupCipher`/`SettingsStore`; ningún log ni notificación incluye la clave ni el código completo de invitación.

## Dependencias y contrato con el núcleo

Este plan es el Plan 6 de la secuencia del spec. Consume:

- De Plan 1/2 (ya en el repo): `InviteInfo`, `generateInvite()`, `parseInvite(code)`, `FfiException`, `SettingsStore`, `GroupCipher`, `AudioPreset`, UI Compose y `scripts/build-android.sh`.
- De Planes 3–5 (núcleo de mesh, motor de audio e internet P2P): un objeto de sesión Rust expuesto por UniFFI en `bindings/` con esta superficie exacta. Si los nombres generados difieren, el único lugar a ajustar es `UniffiSessionCoreFactory` (Tarea 5); ninguna otra parte de Android conoce UniFFI.

```rust
// Contrato UniFFI consumido (Rust visible desde Kotlin, generado por UniFFI):
#[derive(uniffi::Record)]
pub struct SessionConfig {
    pub invite_code: String, // invite code jv1... del grupo
    pub display_name: String,
    pub preset: String,      // "LATENCY" | "BALANCED" | "QUALITY"
    pub buffer_ms: u32,
}

#[derive(uniffi::Enum)]
pub enum LinkKind { WifiDirect, BleL2cap }

#[uniffi::export(callback_interface)]
pub trait TransportLinkIo: Send + Sync {
    fn write(&self, bytes: Vec<u8>) -> bool; // false = congestión: el núcleo aplica backpressure
    fn close(&self);
}

// Objeto Session exportado como Arc<Session>:
// - localNodeId() -> String (32 hex chars)
// - discoveryTag(epochBucket: i64) -> Vec<u8> (16 bytes; HMAC-SHA256(group key, "jv-discovery" || epochBucket), epochBucket = unix_seconds / 300)
// - attachLink(kind: LinkKind, remoteHint: String?, io: Box<dyn TransportLinkIo>) -> i64
// - receive(linkId: i64, bytes: Vec<u8>)
// - detachLink(linkId: i64)
// - setMuted(muted: bool)
// - stop()
#[uniffi::export]
pub fn open_session(config: SessionConfig) -> Arc<Session> { /* Planes 3–5 */ }
```

Nombres Kotlin generados esperados en `com.agustingigena.jumpvoice.core`: `SessionConfig`, `LinkKind` (`WIFI_DIRECT`, `BLE_L2CAP`), `TransportLinkIo`, `openSession(config)`, `Session` con `localNodeId()`, `discoveryTag(epochBucket)`, `attachLink(kind, remoteHint, io)`, `receive(linkId, bytes)`, `detachLink(linkId)`, `setMuted(muted)`, `stop()`.

## Estructura de archivos

Modificar:
- `android/app/build.gradle.kts` — dependencias de test JVM/Robolectric/androidTest, `testInstrumentationRunner`, `testOptions.unitTests.isIncludeAndroidResources`.
- `android/app/src/main/AndroidManifest.xml` — permisos, `JumpVoiceApplication`, `SessionService` (`microphone|connectedDevice`), receptores de ACL Bluetooth y `BOOT_COMPLETED`.
- `android/app/src/main/res/values/strings.xml` y `values-es/strings.xml` — textos de permisos, sesión, disparadores y notificaciones.
- `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt` — `onStart` visible, manejo de extra de confirmación desde notificación.
- `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModel.kt` — estado de sesión, permisos, disparadores y acciones.
- `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt` — integración de controles de sesión, panel de permisos y navegación a disparadores.
- `.github/workflows/ci.yml` — job Android de unidad/lint/build.
- `.gitignore` — ignorar `/artifacts/`.

Crear (código de producción):
- `android/app/src/main/java/com/agustingigena/jumpvoice/JumpVoiceApplication.kt` — `Application` con contenedor inyectable.
- `android/app/src/main/java/com/agustingigena/jumpvoice/AppContainer.kt` — grafo de dependencias Android.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt` — enums, `BluetoothTrigger`, `SessionStatus`, `TransportState`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/PermissionCatalog.kt` — permisos por API, `Capability`, `CapabilityState`, `RuntimePermissions`, `AndroidRuntimePermissions`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionStateMachine.kt` — máquina de estados pura y efectos.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/AudioRoute.kt` — interrogación de audio y rutas SCO/dispositivo de comunicación.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidAudioPlatform.kt` — implementación Android de `AudioPlatform`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt` — interfaces `SessionCore`, `LinkIo`, `SessionStartConfig`, `SessionCoreFactory`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt` — adaptador fino al objeto UniFFI de sesión.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt` — `SessionController`, `ServiceControl`, `NotificationSink`, `SessionSettingsSource`, `TransportAdapter`, `TransportFactory`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt` — orquestación de sesión, autoarranque, SCO y transportes.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionService.kt` — servicio en primer plano.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionNotifications.kt` — canales, builders, IDs y PendingIntents.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionIntentBus.kt` — señal de confirmación para `MainActivity`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/BluetoothTriggerReceiver.kt` — receptor manifest de ACL conectado/desconectado.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/BootCompletedReceiver.kt` — recordatorio de rearme sin iniciar FGS.
- `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt` — `AndroidServiceControl`, `AndroidNotificationSink`, `AndroidPairedDeviceSource`, `AndroidTransportFactory`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/data/TriggerStore.kt` — codec JSON y `TriggerRepository` sobre DataStore.
- `android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupProvider.kt` — `SavedGroup`, `GroupProvider`, `DefaultGroupProvider`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/TransportAdapters.kt` — `LinkSocket`, `IoLinkSocket`, `LinkConnection` con cola acotada, helpers de epoch/hex.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiP2pFacade.kt` — fachada testeable de `WifiP2pManager`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransport.kt` — GO determinista, descubrimiento y sockets TCP del grupo.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/AndroidWifiP2pFacade.kt` — implementación Android y `AndroidP2pSocketFactory`.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisement.kt` — UUID de etiqueta y payload de scan response.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capFacade.kt` — fachada testeable de BLE L2CAP.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransport.kt` — servidor/cliente CoC, descubrimiento y backpressure.
- `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/AndroidBleL2capFacade.kt` — implementación Android con anuncio, escaneo, PSM y sockets CoC.
- `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt` — estado de sesión, armar/desarmar, silencio, explicación manos libres.
- `android/app/src/main/java/com/agustingigena/jumpvoice/ui/PermissionsPanel.kt` — explicaciones y solicitud de permisos por capacidad.
- `android/app/src/main/java/com/agustingigena/jumpvoice/ui/TriggersScreen.kt` — configuración de disparadores por dispositivo emparejado.
- `android/app/src/main/res/drawable/ic_notification.xml` — ícono pequeño de notificación.

Crear (pruebas y CI):
- `android/app/src/test/java/com/agustingigena/jumpvoice/session/PermissionCatalogTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/data/TriggerStoreTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionStateMachineTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/session/AudioRouteTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/data/DefaultGroupProviderTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionAndroidComponentsTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/transport/LinkConnectionTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisementTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransportTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransportTest.kt`
- `android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/SessionServiceInstrumentedTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/PermissionsInstrumentedTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/core/UniffiSessionSmokeTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSupport.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/EchoCore.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabTransportTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabAutoStartTest.kt`
- `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSoakTest.kt`
- `scripts/device-lab/run-device-lab.sh`
- `.github/workflows/android-emulator.yml`
- `.github/workflows/android-device-lab.yml`

---

### Tarea 1: Dependencias de prueba, permisos de manifiesto y catálogo de permisos por versión

**Archivos:**
- Modificar: `android/app/build.gradle.kts`
- Modificar: `android/app/src/main/AndroidManifest.xml` (solo permisos; componentes en Tarea 7)
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/PermissionCatalog.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/PermissionCatalogTest.kt`

**Interfaces:**
- Consume: `Build.VERSION.SDK_INT` en producción; en tests el SDK se inyecta como entero.
- Produce: `Capability { AUDIO_CAPTURE, BLUETOOTH_TRIGGERS, BLE_L2CAP, WIFI_DIRECT, NOTIFICATIONS }`; `CapabilityState { capability, required, missing, enabled }`; `RuntimePermissions { state(capability), isGranted(capability), missingForArming() }`; `PermissionCatalog.required(capability, sdk)`, `state(...)`, `armingRequirements(sdk)`, `missingForArming(sdk, granted)`; `AndroidRuntimePermissions(context, sdk)`.

- [ ] **Paso 1: Escribir el test de permisos por versión**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/PermissionCatalogTest.kt`:

```kotlin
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
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.PermissionCatalogTest'
```

Esperado: FALLA al compilar porque `session/PermissionCatalog.kt` todavía no existe.

- [ ] **Paso 3: Agregar dependencias de test y configuración de instrumentación**

En `android/app/build.gradle.kts` agregar `testInstrumentationRunner` dentro de `defaultConfig`, `testOptions` dentro de `android`, y las dependencias de prueba:

```kotlin
defaultConfig {
    applicationId = "com.agustingigena.jumpvoice"
    minSdk = 29
    targetSdk = 35
    versionCode = 1
    versionName = "0.1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}
```

```kotlin
testOptions {
    unitTests.isIncludeAndroidResources = true
}
```

```kotlin
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("net.java.dev.jna:jna:5.12.0@aar")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
```

- [ ] **Paso 4: Declarar permisos de manifiesto**

En `android/app/src/main/AndroidManifest.xml`, antes de `<application>`, declarar:

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
<uses-permission
    android:name="android.permission.ACCESS_FINE_LOCATION"
    android:maxSdkVersion="32" />
<uses-permission
    android:name="android.permission.NEARBY_WIFI_DEVICES"
    android:usesPermissionFlags="neverForLocation" />
<uses-permission
    android:name="android.permission.BLUETOOTH"
    android:maxSdkVersion="30" />
<uses-permission
    android:name="android.permission.BLUETOOTH_ADMIN"
    android:maxSdkVersion="30" />
<uses-permission
    android:name="android.permission.BLUETOOTH_SCAN"
    android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
```

- [ ] **Paso 5: Implementar el catálogo de permisos**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/PermissionCatalog.kt`:

```kotlin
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
    }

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
```

- [ ] **Paso 6: Ejecutar el test y verificar que pasa**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.PermissionCatalogTest'
```

Esperado: `BUILD SUCCESSFUL`, 6 tests ejecutados y en verde.

- [ ] **Paso 7: Commit de Tarea 1**

```bash
git add android/app/build.gradle.kts android/app/src/main/AndroidManifest.xml android/app/src/main/java/com/agustingigena/jumpvoice/session/PermissionCatalog.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/PermissionCatalogTest.kt
git commit -m "feat(android): add versioned permission catalog and manifest permissions"
```

---

### Tarea 2: Modelos de disparadores, almacén DataStore y bandera de armado manos libres

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/data/TriggerStore.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/data/TriggerStoreTest.kt`

**Interfaces:**
- Consume: `DataStore<Preferences>` (DataStore 1.1.1), `preferencesDataStore`.
- Produce: `LinkKind { WIFI_DIRECT, BLE_L2CAP }`; `TriggerAction { JOIN_LAST_GROUP, CREATE_NEW_GROUP }`; `AutoStartMode { NOTIFICATION_CONFIRMATION, HANDS_FREE }`; `SessionPhase { DISARMED, ARMED, ACTIVE }`; `SessionEndReason { USER_LEFT, TRIGGER_DISCONNECTED, SCO_LOST, START_FAILED }`; `TransportState { STARTING, ACTIVE, PERMISSION_DENIED, UNAVAILABLE, STOPPED }`; `BluetoothTrigger(deviceAddress, deviceName, enabled, action, targetGroupId, autoStartMode)`; `SessionStatus(phase, activeTriggerAddress, activeGroupId, muted, pendingConfirmationAddress, transportStates)`; `TriggerCodec.encode/decode`; `TriggerRepository` con `triggers`, `handsFreeArmed`, `findEnabled`, `upsert`, `remove`, `setHandsFreeArmed`, `getHandsFreeArmed`; `DataStoreTriggerRepository.create(context)`.

- [ ] **Paso 1: Escribir los tests del codec y del repositorio DataStore**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/data/TriggerStoreTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.TriggerAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TriggerStoreTest {
    @Test
    fun codecRoundTripsTriggersAndRejectsCorruptJson() {
        val triggers = listOf(
            BluetoothTrigger(
                deviceAddress = "AA:BB:CC:DD:EE:01",
                deviceName = "Intercom A",
                enabled = true,
                action = TriggerAction.JOIN_LAST_GROUP,
                targetGroupId = "00112233445566778899aabbccddeeff",
                autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
            ),
            BluetoothTrigger(
                deviceAddress = "AA:BB:CC:DD:EE:02",
                deviceName = "Intercom B",
                enabled = false,
                action = TriggerAction.CREATE_NEW_GROUP,
                targetGroupId = null,
                autoStartMode = AutoStartMode.HANDS_FREE,
            ),
        )
        assertEquals(triggers, TriggerCodec.decode(TriggerCodec.encode(triggers)))
        assertTrue(TriggerCodec.decode("not-json").isEmpty())
        assertTrue(TriggerCodec.decode(null).isEmpty())
    }

    @Test
    fun repositoryPersistsUpsertRemoveAndArmFlag() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "triggers-${UUID.randomUUID()}.preferences_pb")
        val dataScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = dataScope, produceFile = { file })
        try {
            val repository = DataStoreTriggerRepository(dataStore)
            val trigger = BluetoothTrigger(
                deviceAddress = "aa:bb:cc:dd:ee:01",
                deviceName = "Intercom",
                enabled = true,
                action = TriggerAction.JOIN_LAST_GROUP,
                targetGroupId = null,
                autoStartMode = AutoStartMode.HANDS_FREE,
            )

            repository.upsert(trigger)
            assertEquals(listOf(trigger), repository.triggers.first())
            assertEquals(trigger, repository.findEnabled("AA:BB:CC:DD:EE:01"))
            assertNull(repository.findEnabled("00:00:00:00:00:00"))

            repository.upsert(trigger.copy(deviceName = "Updated"))
            assertEquals(1, repository.triggers.first().size)
            assertEquals("Updated", repository.triggers.first().single().deviceName)

            assertFalse(repository.getHandsFreeArmed())
            repository.setHandsFreeArmed(true)
            assertTrue(repository.getHandsFreeArmed())

            repository.upsert(trigger.copy(enabled = false))
            assertNull(repository.findEnabled(trigger.deviceAddress))

            repository.remove(trigger.deviceAddress)
            assertTrue(repository.triggers.first().isEmpty())
        } finally {
            dataScope.cancel()
            file.delete()
        }
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.TriggerStoreTest'
```

Esperado: FALLA al compilar porque `SessionModels.kt` y `TriggerStore.kt` no existen.

- [ ] **Paso 3: Crear los modelos de sesión y disparadores**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

enum class LinkKind { WIFI_DIRECT, BLE_L2CAP }

enum class TriggerAction { JOIN_LAST_GROUP, CREATE_NEW_GROUP }

enum class AutoStartMode { NOTIFICATION_CONFIRMATION, HANDS_FREE }

enum class SessionPhase { DISARMED, ARMED, ACTIVE }

enum class SessionEndReason { USER_LEFT, TRIGGER_DISCONNECTED, SCO_LOST, START_FAILED }

enum class TransportState { STARTING, ACTIVE, PERMISSION_DENIED, UNAVAILABLE, STOPPED }

data class BluetoothTrigger(
    val deviceAddress: String,
    val deviceName: String,
    val enabled: Boolean = true,
    val action: TriggerAction = TriggerAction.JOIN_LAST_GROUP,
    val targetGroupId: String? = null,
    val autoStartMode: AutoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
)

data class SessionStatus(
    val phase: SessionPhase = SessionPhase.DISARMED,
    val activeTriggerAddress: String? = null,
    val activeGroupId: String? = null,
    val muted: Boolean = false,
    val pendingConfirmationAddress: String? = null,
    val transportStates: Map<LinkKind, TransportState> = emptyMap(),
)
```

- [ ] **Paso 4: Implementar el codec JSON y el repositorio DataStore**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/data/TriggerStore.kt`:

```kotlin
package com.agustingigena.jumpvoice.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.TriggerAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.triggerDataStore: DataStore<Preferences> by preferencesDataStore(name = "jumpvoice_triggers")

object TriggerCodec {
    fun encode(triggers: List<BluetoothTrigger>): String {
        val array = JSONArray()
        for (trigger in triggers) {
            array.put(
                JSONObject()
                    .put("deviceAddress", trigger.deviceAddress)
                    .put("deviceName", trigger.deviceName)
                    .put("enabled", trigger.enabled)
                    .put("action", trigger.action.name)
                    .put("targetGroupId", trigger.targetGroupId ?: JSONObject.NULL)
                    .put("autoStartMode", trigger.autoStartMode.name),
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<BluetoothTrigger> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val address = item.optString("deviceAddress")
                    if (address.isBlank()) continue
                    val action = runCatching { TriggerAction.valueOf(item.optString("action")) }
                        .getOrDefault(TriggerAction.JOIN_LAST_GROUP)
                    val mode = runCatching { AutoStartMode.valueOf(item.optString("autoStartMode")) }
                        .getOrDefault(AutoStartMode.NOTIFICATION_CONFIRMATION)
                    val targetGroupId = if (item.isNull("targetGroupId")) {
                        null
                    } else {
                        item.optString("targetGroupId").takeIf { it.isNotBlank() }
                    }
                    add(
                        BluetoothTrigger(
                            deviceAddress = address,
                            deviceName = item.optString("deviceName", address),
                            enabled = item.optBoolean("enabled", true),
                            action = action,
                            targetGroupId = targetGroupId,
                            autoStartMode = mode,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

interface TriggerRepository {
    val triggers: Flow<List<BluetoothTrigger>>
    val handsFreeArmed: Flow<Boolean>
    suspend fun findEnabled(address: String): BluetoothTrigger?
    suspend fun upsert(trigger: BluetoothTrigger)
    suspend fun remove(address: String)
    suspend fun setHandsFreeArmed(armed: Boolean)
    suspend fun getHandsFreeArmed(): Boolean
}

class DataStoreTriggerRepository(
    private val dataStore: DataStore<Preferences>,
) : TriggerRepository {
    override val triggers: Flow<List<BluetoothTrigger>> =
        dataStore.data.map { TriggerCodec.decode(it[Keys.TRIGGERS]) }

    override val handsFreeArmed: Flow<Boolean> =
        dataStore.data.map { it[Keys.HANDS_FREE_ARMED] ?: false }

    override suspend fun findEnabled(address: String): BluetoothTrigger? =
        triggers.first().firstOrNull {
            it.deviceAddress.equals(address, ignoreCase = true) && it.enabled
        }

    override suspend fun upsert(trigger: BluetoothTrigger) {
        dataStore.edit { preferences ->
            val current = TriggerCodec.decode(preferences[Keys.TRIGGERS])
                .filterNot { it.deviceAddress.equals(trigger.deviceAddress, ignoreCase = true) }
            preferences[Keys.TRIGGERS] = TriggerCodec.encode(current + trigger)
        }
    }

    override suspend fun remove(address: String) {
        dataStore.edit { preferences ->
            val current = TriggerCodec.decode(preferences[Keys.TRIGGERS])
                .filterNot { it.deviceAddress.equals(address, ignoreCase = true) }
            preferences[Keys.TRIGGERS] = TriggerCodec.encode(current)
        }
    }

    override suspend fun setHandsFreeArmed(armed: Boolean) {
        dataStore.edit { it[Keys.HANDS_FREE_ARMED] = armed }
    }

    override suspend fun getHandsFreeArmed(): Boolean = handsFreeArmed.first()

    private object Keys {
        val TRIGGERS = stringPreferencesKey("triggers_json")
        val HANDS_FREE_ARMED = booleanPreferencesKey("hands_free_armed")
    }

    companion object {
        fun create(context: Context): DataStoreTriggerRepository =
            DataStoreTriggerRepository(context.triggerDataStore)
    }
}
```

- [ ] **Paso 5: Ejecutar el test y verificar que pasa**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.TriggerStoreTest'
```

Esperado: `BUILD SUCCESSFUL`, 2 tests en verde.

- [ ] **Paso 6: Commit de Tarea 2**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt android/app/src/main/java/com/agustingigena/jumpvoice/data/TriggerStore.kt android/app/src/test/java/com/agustingigena/jumpvoice/data/TriggerStoreTest.kt
git commit -m "feat(android): persist Bluetooth triggers and hands-free arm flag"
```

---

### Tarea 3: Máquina de estados pura de sesión y autoarranque

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionStateMachine.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionStateMachineTest.kt`

**Interfaces:**
- Consume: `BluetoothTrigger`, `AutoStartMode`, `SessionPhase`, `SessionEndReason` (Tarea 2).
- Produce: `SessionMachineState { armed, active, activeTriggerAddress, muted, pendingConfirmationAddress, phase }`; `SessionEvent` (`AppVisible`, `ArmHandsFreeRequested`, `DisarmRequested`, `TriggerConnected`, `TriggerDisconnected`, `ConfirmationAccepted`, `StartRequested`, `StopRequested`, `MuteChanged`, `ScoLost`, `SessionStartFailed`); `SessionEffect` (`PersistArmedTrue`, `PersistArmedFalse`, `StartArmedForeground`, `StopForeground`, `PostConfirmation`, `CancelConfirmation`, `StartSession`, `StopSession`, `ApplyMute`, `ReleaseAudioRoute`, `PostSessionStopped`); `SessionStateMachine.onEvent(event): List<SessionEffect>`.

Reglas que el test fija:
- Modo notificación: conectar el disparador publica confirmación; no inicia sesión ni FGS. Solo `ConfirmationAccepted` inicia la sesión.
- Modo manos libres: armar setea `armed=true` y pide FGS armado; conectar el disparador con `armed=true` inicia sesión automáticamente. Si no está armado, publica confirmación (no puede iniciar captura desde segundo plano).
- `DisarmRequested` detiene una sesión activa, cancela confirmación pendiente, persiste `false` y pide detener FGS.
- Desconexión del disparador activo o `ScoLost` silencia, detiene la sesión, libera la ruta de audio y notifica; en manos libres queda `ARMED` (no vuelve a `DISARMED`), en modo notificación queda `DISARMED`.
- Una sesión activa ignora nuevas conexiones de disparador. `MuteChanged` solo aplica con sesión activa.
- `SessionStartFailed` revierte a estado inactivo y limpia la ruta; conserva `armed` si manos libres estaba armado.

- [ ] **Paso 1: Escribir los tests de la máquina de estados**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionStateMachineTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateMachineTest {
    private val notificationTrigger = BluetoothTrigger(
        deviceAddress = "AA:BB:CC:DD:EE:01",
        deviceName = "Intercom",
        action = TriggerAction.JOIN_LAST_GROUP,
        autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
    )
    private val handsFreeTrigger = notificationTrigger.copy(autoStartMode = AutoStartMode.HANDS_FREE)

    @Test
    fun notificationModeConnectionPostsConfirmationAndDoesNotStartSession() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        assertEquals(listOf(SessionEffect.PostConfirmation(notificationTrigger)), effects)
        assertFalse(machine.state.active)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
        assertEquals(notificationTrigger.deviceAddress, machine.state.pendingConfirmationAddress)
    }

    @Test
    fun confirmationAcceptedStartsSessionFromNotificationMode() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        val effects = machine.onEvent(SessionEvent.ConfirmationAccepted(notificationTrigger))

        assertEquals(listOf(SessionEffect.StartSession(notificationTrigger.deviceAddress)), effects)
        assertTrue(machine.state.active)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertNull(machine.state.pendingConfirmationAddress)
        assertFalse(machine.state.muted)
    }

    @Test
    fun armingHandsFreeStartsForegroundAndAutoStartsOnTriggerConnection() {
        val machine = SessionStateMachine()

        val armEffects = machine.onEvent(SessionEvent.ArmHandsFreeRequested)

        assertEquals(
            listOf(SessionEffect.PersistArmedTrue, SessionEffect.StartArmedForeground),
            armEffects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)

        val connectEffects = machine.onEvent(SessionEvent.TriggerConnected(handsFreeTrigger))

        assertEquals(listOf(SessionEffect.StartSession(handsFreeTrigger.deviceAddress)), connectEffects)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertEquals(handsFreeTrigger.deviceAddress, machine.state.activeTriggerAddress)
    }

    @Test
    fun handsFreeTriggerWithoutArmedServiceFallsBackToConfirmationNotification() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.TriggerConnected(handsFreeTrigger))

        assertEquals(listOf(SessionEffect.PostConfirmation(handsFreeTrigger)), effects)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun disconnectStopsSessionMutesAndKeepsHandsFreeArmed() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.TriggerDisconnected(handsFreeTrigger.deviceAddress))

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.TRIGGER_DISCONNECTED),
                SessionEffect.ReleaseAudioRoute,
                SessionEffect.PostSessionStopped(SessionEndReason.TRIGGER_DISCONNECTED),
            ),
            effects,
        )
        assertFalse(machine.state.active)
        assertTrue(machine.state.armed)
        assertEquals(SessionPhase.ARMED, machine.state.phase)
    }

    @Test
    fun disconnectInNotificationModeReturnsToDisarmed() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))
        machine.onEvent(SessionEvent.ConfirmationAccepted(notificationTrigger))

        machine.onEvent(SessionEvent.TriggerDisconnected(notificationTrigger.deviceAddress))

        assertFalse(machine.state.active)
        assertFalse(machine.state.armed)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun scoLossStopsSessionAndMutesWithoutSpeakerFallback() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.ScoLost)

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.SCO_LOST),
                SessionEffect.ReleaseAudioRoute,
                SessionEffect.PostSessionStopped(SessionEndReason.SCO_LOST),
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertTrue(machine.state.armed)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun disarmCancelsPendingConfirmationWhenNotArmed() {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.TriggerConnected(notificationTrigger))

        val effects = machine.onEvent(SessionEvent.DisarmRequested)

        assertEquals(
            listOf(SessionEffect.CancelConfirmation(notificationTrigger.deviceAddress)),
            effects,
        )
        assertNull(machine.state.pendingConfirmationAddress)
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    @Test
    fun stopRequestedMutesAndStopsSessionButKeepsArmed() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.StopRequested)

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.USER_LEFT),
                SessionEffect.ReleaseAudioRoute,
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun muteOnlyAppliesToActiveSession() {
        val idle = SessionStateMachine()
        assertTrue(idle.onEvent(SessionEvent.MuteChanged(true)).isEmpty())
        assertFalse(idle.state.muted)

        val active = armedActiveMachine(handsFreeTrigger)
        assertEquals(listOf(SessionEffect.ApplyMute(true)), active.onEvent(SessionEvent.MuteChanged(true)))
        assertTrue(active.state.muted)
    }

    @Test
    fun activeSessionIgnoresSecondTriggerConnection() {
        val machine = armedActiveMachine(handsFreeTrigger)
        val other = notificationTrigger.copy(deviceAddress = "AA:BB:CC:DD:EE:02")

        assertTrue(machine.onEvent(SessionEvent.TriggerConnected(other)).isEmpty())
        assertEquals(handsFreeTrigger.deviceAddress, machine.state.activeTriggerAddress)
    }

    @Test
    fun appVisibleRearmsForegroundOnlyWhenPersistedArmedAndServiceNotRunning() {
        val machine = SessionStateMachine()

        val effects = machine.onEvent(SessionEvent.AppVisible(storedArmed = true, serviceRunning = false))

        assertEquals(listOf(SessionEffect.StartArmedForeground), effects)
        assertTrue(machine.state.armed)

        val alreadyRunning = SessionStateMachine()
        assertTrue(
            alreadyRunning.onEvent(SessionEvent.AppVisible(storedArmed = true, serviceRunning = true)).isEmpty(),
        )
        assertTrue(alreadyRunning.state.armed)
    }

    @Test
    fun startFailureRevertsToArmedAndReleasesResources() {
        val machine = armedActiveMachine(handsFreeTrigger)

        val effects = machine.onEvent(SessionEvent.SessionStartFailed(handsFreeTrigger.deviceAddress))

        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.START_FAILED),
                SessionEffect.ReleaseAudioRoute,
            ),
            effects,
        )
        assertEquals(SessionPhase.ARMED, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)
    }

    @Test
    fun manualStartAndStopDoesNotRequireTrigger() {
        val machine = SessionStateMachine()

        val startEffects = machine.onEvent(SessionEvent.StartRequested)
        assertEquals(listOf(SessionEffect.StartSession(null)), startEffects)
        assertEquals(SessionPhase.ACTIVE, machine.state.phase)
        assertNull(machine.state.activeTriggerAddress)

        val stopEffects = machine.onEvent(SessionEvent.StopRequested)
        assertEquals(
            listOf(
                SessionEffect.ApplyMute(true),
                SessionEffect.StopSession(SessionEndReason.USER_LEFT),
                SessionEffect.ReleaseAudioRoute,
            ),
            stopEffects,
        )
        assertEquals(SessionPhase.DISARMED, machine.state.phase)
    }

    private fun armedActiveMachine(trigger: BluetoothTrigger): SessionStateMachine {
        val machine = SessionStateMachine()
        machine.onEvent(SessionEvent.ArmHandsFreeRequested)
        machine.onEvent(SessionEvent.TriggerConnected(trigger))
        return machine
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionStateMachineTest'
```

Esperado: FALLA al compilar porque `SessionStateMachine.kt` no existe.

- [ ] **Paso 3: Implementar la máquina de estados pura**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionStateMachine.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

data class SessionMachineState(
    val armed: Boolean = false,
    val active: Boolean = false,
    val activeTriggerAddress: String? = null,
    val muted: Boolean = false,
    val pendingConfirmationAddress: String? = null,
) {
    val phase: SessionPhase
        get() = when {
            active -> SessionPhase.ACTIVE
            armed -> SessionPhase.ARMED
            else -> SessionPhase.DISARMED
        }
}

sealed interface SessionEvent {
    data class AppVisible(val storedArmed: Boolean, val serviceRunning: Boolean) : SessionEvent
    data object ArmHandsFreeRequested : SessionEvent
    data object DisarmRequested : SessionEvent
    data class TriggerConnected(val trigger: BluetoothTrigger) : SessionEvent
    data class TriggerDisconnected(val deviceAddress: String) : SessionEvent
    data class ConfirmationAccepted(val trigger: BluetoothTrigger) : SessionEvent
    data object StartRequested : SessionEvent
    data object StopRequested : SessionEvent
    data class MuteChanged(val muted: Boolean) : SessionEvent
    data object ScoLost : SessionEvent
    data class SessionStartFailed(val triggerAddress: String?) : SessionEvent
}

sealed interface SessionEffect {
    data object PersistArmedTrue : SessionEffect
    data object PersistArmedFalse : SessionEffect
    data object StartArmedForeground : SessionEffect
    data object StopForeground : SessionEffect
    data class PostConfirmation(val trigger: BluetoothTrigger) : SessionEffect
    data class CancelConfirmation(val deviceAddress: String) : SessionEffect
    data class StartSession(val triggerAddress: String?) : SessionEffect
    data class StopSession(val reason: SessionEndReason) : SessionEffect
    data class ApplyMute(val muted: Boolean) : SessionEffect
    data object ReleaseAudioRoute : SessionEffect
    data class PostSessionStopped(val reason: SessionEndReason) : SessionEffect
}

class SessionStateMachine(initial: SessionMachineState = SessionMachineState()) {
    var state: SessionMachineState = initial
        private set

    fun onEvent(event: SessionEvent): List<SessionEffect> {
        val effects = mutableListOf<SessionEffect>()
        when (event) {
            is SessionEvent.AppVisible -> {
                state = if (event.storedArmed) {
                    if (!event.serviceRunning) effects += SessionEffect.StartArmedForeground
                    state.copy(armed = true)
                } else {
                    state.copy(armed = false)
                }
            }

            SessionEvent.ArmHandsFreeRequested -> {
                state = state.copy(armed = true)
                effects += SessionEffect.PersistArmedTrue
                effects += SessionEffect.StartArmedForeground
            }

            SessionEvent.DisarmRequested -> {
                effects += stopActiveEffects(SessionEndReason.USER_LEFT)
                state.pendingConfirmationAddress?.let { address ->
                    effects += SessionEffect.CancelConfirmation(address)
                    state = state.copy(pendingConfirmationAddress = null)
                }
                if (state.armed) {
                    state = state.copy(armed = false)
                    effects += SessionEffect.PersistArmedFalse
                    effects += SessionEffect.StopForeground
                }
            }

            is SessionEvent.TriggerConnected -> {
                val trigger = event.trigger
                if (!trigger.enabled || state.active) return emptyList()
                if (trigger.autoStartMode == AutoStartMode.HANDS_FREE && state.armed) {
                    state.pendingConfirmationAddress?.let {
                        effects += SessionEffect.CancelConfirmation(it)
                    }
                    state = state.copy(
                        active = true,
                        activeTriggerAddress = trigger.deviceAddress,
                        muted = false,
                        pendingConfirmationAddress = null,
                    )
                    effects += SessionEffect.StartSession(trigger.deviceAddress)
                } else {
                    state.pendingConfirmationAddress?.let { previous ->
                        if (!previous.equals(trigger.deviceAddress, ignoreCase = true)) {
                            effects += SessionEffect.CancelConfirmation(previous)
                        }
                    }
                    state = state.copy(pendingConfirmationAddress = trigger.deviceAddress)
                    effects += SessionEffect.PostConfirmation(trigger)
                }
            }

            is SessionEvent.TriggerDisconnected -> {
                state.pendingConfirmationAddress?.let { pending ->
                    if (pending.equals(event.deviceAddress, ignoreCase = true)) {
                        state = state.copy(pendingConfirmationAddress = null)
                        effects += SessionEffect.CancelConfirmation(pending)
                    }
                }
                val activeAddress = state.activeTriggerAddress
                if (state.active && activeAddress != null &&
                    activeAddress.equals(event.deviceAddress, ignoreCase = true)
                ) {
                    effects += stopActiveEffects(SessionEndReason.TRIGGER_DISCONNECTED)
                }
            }

            is SessionEvent.ConfirmationAccepted -> {
                val trigger = event.trigger
                if (!trigger.enabled || state.active) return emptyList()
                state.pendingConfirmationAddress?.let { pending ->
                    if (!pending.equals(trigger.deviceAddress, ignoreCase = true)) {
                        effects += SessionEffect.CancelConfirmation(pending)
                    }
                }
                state = state.copy(
                    active = true,
                    activeTriggerAddress = trigger.deviceAddress,
                    muted = false,
                    pendingConfirmationAddress = null,
                )
                effects += SessionEffect.StartSession(trigger.deviceAddress)
            }

            SessionEvent.StartRequested -> {
                if (state.active) return emptyList()
                state.pendingConfirmationAddress?.let { pending ->
                    effects += SessionEffect.CancelConfirmation(pending)
                }
                state = state.copy(
                    active = true,
                    activeTriggerAddress = null,
                    muted = false,
                    pendingConfirmationAddress = null,
                )
                effects += SessionEffect.StartSession(null)
            }

            SessionEvent.StopRequested -> {
                effects += stopActiveEffects(SessionEndReason.USER_LEFT)
            }

            is SessionEvent.MuteChanged -> {
                if (!state.active) return emptyList()
                state = state.copy(muted = event.muted)
                effects += SessionEffect.ApplyMute(event.muted)
            }

            SessionEvent.ScoLost -> {
                effects += stopActiveEffects(SessionEndReason.SCO_LOST)
            }

            is SessionEvent.SessionStartFailed -> {
                if (state.active && state.activeTriggerAddress == event.triggerAddress) {
                    state = state.copy(active = false, activeTriggerAddress = null, muted = false)
                    effects += SessionEffect.ApplyMute(true)
                    effects += SessionEffect.StopSession(SessionEndReason.START_FAILED)
                    effects += SessionEffect.ReleaseAudioRoute
                }
            }
        }
        return effects
    }

    private fun stopActiveEffects(reason: SessionEndReason): List<SessionEffect> {
        if (!state.active) return emptyList()
        state = state.copy(active = false, activeTriggerAddress = null, muted = false)
        return buildList {
            add(SessionEffect.ApplyMute(true))
            add(SessionEffect.StopSession(reason))
            add(SessionEffect.ReleaseAudioRoute)
            if (reason != SessionEndReason.USER_LEFT) {
                add(SessionEffect.PostSessionStopped(reason))
            }
        }
    }
}
```

- [ ] **Paso 4: Ejecutar el test y verificar que pasa**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionStateMachineTest'
```

Esperado: `BUILD SUCCESSFUL`, 14 tests en verde.

- [ ] **Paso 5: Commit de Tarea 3**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionStateMachine.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionStateMachineTest.kt
git commit -m "feat(android): add pure session state machine for auto-start policy"
```

### Tarea 4: Enrutado de audio SCO / dispositivo de comunicación por versión

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/AudioRoute.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidAudioPlatform.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/AudioRouteTest.kt`

**Interfaces:**
- Consume: `AudioManager`, `AudioDeviceInfo.TYPE_BLUETOOTH_SCO`, `AudioManager.setCommunicationDevice` (API 31+), `startBluetoothSco`/`setBluetoothScoOn` (API 29–30), `MODIFY_AUDIO_SETTINGS`.
- Produce: `AudioRoute { start(onLost), acquireBluetoothSco(): Boolean, release(), stop() }`; `AudioPlatform`; `AudioRouteFactory(platform).create()`; `CommunicationDeviceAudioRoute`; `LegacyScoAudioRoute`; `AndroidAudioPlatform(context)`.

Reglas que los tests fijan:
- API 31+: se elige el único dispositivo `TYPE_BLUETOOTH_SCO` con `setCommunicationDevice`; si no hay SCO, `acquireBluetoothSco()` devuelve `false` sin seleccionar altavoz.
- API 29–30: se llama `setSpeakerphoneOn(false)` (nunca `true`), `startBluetoothSco()`, se espera SCO conectado con timeout de 3 s y recién entonces `setBluetoothScoOn(true)`; fallo hace cleanup completo.
- Pérdida de SCO/dispositivo: el callback solo dispara si la ruta está activa; la sesión (Tarea 6) debe detenerse y nunca seleccionar el altavoz del teléfono.
- `release()` es idempotente, limpia el dispositivo de comunicación/legacy SCO y vuelve a `MODE_NORMAL`.

- [ ] **Paso 1: Escribir los tests de las rutas de audio**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/AudioRouteTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudioPlatform(
    override val sdkInt: Int,
    var scoDeviceId: Int? = 7,
    var selectSucceeds: Boolean = true,
    var legacyConnectResult: Boolean = true,
) : AudioPlatform {
    val calls = mutableListOf<String>()
    private var onLost: (() -> Unit)? = null

    override fun scoDeviceId(): Int? = scoDeviceId
    override fun setCommunicationDevice(deviceId: Int): Boolean {
        calls += "select:$deviceId"
        return selectSucceeds
    }
    override fun clearCommunicationDevice() { calls += "clear" }
    override fun setModeCommunication() { calls += "mode:communication" }
    override fun setModeNormal() { calls += "mode:normal" }
    override fun startLegacySco() { calls += "sco:start" }
    override fun stopLegacySco() { calls += "sco:stop" }
    override fun setLegacyScoOn(on: Boolean) { calls += "sco:on:$on" }
    override fun setSpeakerphoneOn(on: Boolean) { calls += "speaker:$on" }
    override suspend fun awaitLegacyScoConnected(): Boolean {
        calls += "sco:await"
        return legacyConnectResult
    }
    override fun registerSignalHandling(onLost: () -> Unit) { this.onLost = onLost; calls += "signal:register" }
    override fun unregisterSignalHandling() { onLost = null; calls += "signal:unregister" }
    fun emitLost() { onLost?.invoke() }
    fun emitLostCallbackRaw() { onLost?.invoke() }
}

class AudioRouteTest {
    @Test
    fun modernRouteSelectsScoCommunicationDeviceAndClearsOnRelease() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35)
        val route = AudioRouteFactory(platform).create()
        var lostCount = 0
        route.start { lostCount++ }

        assertTrue(route.acquireBluetoothSco())
        assertEquals(listOf("signal:register", "mode:communication", "select:7"), platform.calls)
        assertTrue(platform.calls.none { it.startsWith("speaker:true") })

        platform.emitLost()
        assertEquals(1, lostCount)
        platform.emitLostCallbackRaw()
        assertEquals(2, lostCount)

        route.release()
        route.release()
        assertEquals(listOf("signal:register", "mode:communication", "select:7", "clear", "mode:normal"), platform.calls)
        route.stop()
        assertTrue(platform.calls.contains("signal:unregister"))
    }

    @Test
    fun modernRouteFailsWithoutSelectingSpeakerWhenNoScoDevice() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, scoDeviceId = null)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertFalse(platform.calls.any { it.startsWith("speaker:") })
        assertFalse(platform.calls.any { it.startsWith("select:") })
    }

    @Test
    fun modernRouteFailsIfCommunicationSelectionRejected() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 35, selectSucceeds = false)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertEquals(listOf("signal:register", "mode:communication", "select:7", "mode:normal"), platform.calls)
    }

    @Test
    fun legacyRouteNeverEnablesSpeakerAndWaitsForSco() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 30)
        val route = AudioRouteFactory(platform).create()
        var lostCount = 0
        route.start { lostCount++ }

        assertTrue(route.acquireBluetoothSco())
        assertEquals(
            listOf(
                "signal:register",
                "speaker:false",
                "mode:communication",
                "sco:start",
                "sco:await",
                "sco:on:true",
            ),
            platform.calls,
        )
        assertFalse(platform.calls.contains("speaker:true"))

        platform.emitLost()
        assertEquals(1, lostCount)
        route.release()
        assertEquals("sco:on:false", platform.calls.last())
        assertTrue(platform.calls.contains("sco:stop"))
        assertTrue(platform.calls.contains("mode:normal"))
    }

    @Test
    fun legacyRouteTimesOutAndCleansUpWithoutMarkingActive() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 29, legacyConnectResult = false)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertEquals(
            listOf(
                "signal:register",
                "speaker:false",
                "mode:communication",
                "sco:start",
                "sco:await",
                "sco:on:false",
                "sco:stop",
                "mode:normal",
                "speaker:false",
            ),
            platform.calls,
        )
    }

    @Test
    fun legacyRouteFailsWithoutSpeakerWhenNoScoDevice() = runTest {
        val platform = FakeAudioPlatform(sdkInt = 29, scoDeviceId = null)
        val route = AudioRouteFactory(platform).create()
        route.start {}
        assertFalse(route.acquireBluetoothSco())
        assertTrue(platform.calls.none { it.startsWith("speaker:true") })
        assertFalse(platform.calls.contains("sco:start"))
    }
}
```

> Nota de implementación: `LegacyScoAudioRoute.acquireBluetoothSco` debe envolver `awaitLegacyScoConnected()` con `withTimeoutOrNull(3_000)`; el test `legacyRouteTimesOutAndCleansUpWithoutMarkingActive` verifica el camino de retorno `false`.

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.AudioRouteTest'
```

Esperado: FALLA al compilar porque `AudioRoute.kt` y `AndroidAudioPlatform.kt` no existen.

- [ ] **Paso 3: Implementar las rutas de audio por versión**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/AudioRoute.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.withTimeoutOrNull

interface AudioRoute {
    fun start(onLost: () -> Unit)
    suspend fun acquireBluetoothSco(): Boolean
    fun release()
    fun stop()
}

interface AudioPlatform {
    val sdkInt: Int
    fun scoDeviceId(): Int?
    fun setCommunicationDevice(deviceId: Int): Boolean
    fun clearCommunicationDevice()
    fun setModeCommunication()
    fun setModeNormal()
    fun startLegacySco()
    fun stopLegacySco()
    fun setLegacyScoOn(on: Boolean)
    fun setSpeakerphoneOn(on: Boolean)
    suspend fun awaitLegacyScoConnected(): Boolean
    fun registerSignalHandling(onLost: () -> Unit)
    fun unregisterSignalHandling()
}

class AudioRouteFactory(private val platform: AudioPlatform) {
    fun create(): AudioRoute =
        if (platform.sdkInt >= 31) CommunicationDeviceAudioRoute(platform) else LegacyScoAudioRoute(platform)
}

internal class CommunicationDeviceAudioRoute(
    private val platform: AudioPlatform,
) : AudioRoute {
    private var active = false
    private var listener: (() -> Unit)? = null

    override fun start(onLost: () -> Unit) {
        listener = onLost
        platform.registerSignalHandling { if (active) onLost() }
    }

    override suspend fun acquireBluetoothSco(): Boolean {
        val deviceId = platform.scoDeviceId() ?: return false
        platform.setModeCommunication()
        if (!platform.setCommunicationDevice(deviceId)) {
            platform.setModeNormal()
            return false
        }
        active = true
        return true
    }

    override fun release() {
        if (!active) return
        active = false
        platform.clearCommunicationDevice()
        platform.setModeNormal()
    }

    override fun stop() {
        release()
        platform.unregisterSignalHandling()
        listener = null
    }
}

internal class LegacyScoAudioRoute(
    private val platform: AudioPlatform,
) : AudioRoute {
    private var active = false

    override fun start(onLost: () -> Unit) {
        platform.registerSignalHandling { if (active) onLost() }
    }

    override suspend fun acquireBluetoothSco(): Boolean {
        if (platform.scoDeviceId() == null) return false
        platform.setSpeakerphoneOn(false)
        platform.setModeCommunication()
        platform.startLegacySco()
        val connected = withTimeoutOrNull(3_000L) { platform.awaitLegacyScoConnected() } ?: false
        if (!connected) {
            cleanup()
            return false
        }
        platform.setLegacyScoOn(true)
        active = true
        return true
    }

    override fun release() {
        if (!active) return
        active = false
        cleanup()
    }

    override fun stop() {
        release()
        platform.unregisterSignalHandling()
    }

    private fun cleanup() {
        platform.setLegacyScoOn(false)
        platform.stopLegacySco()
        platform.setModeNormal()
        platform.setSpeakerphoneOn(false)
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidAudioPlatform.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class AndroidAudioPlatform(
    private val context: Context,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : AudioPlatform {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var deviceCallback: AudioDeviceCallback? = null
    private var communicationListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var legacyReceiver: BroadcastReceiver? = null

    override val sdkInt: Int get() = sdk

    override fun scoDeviceId(): Int? {
        if (sdk >= 31) {
            return runCatching {
                audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }?.id
            }.getOrNull()
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?.id
    }

    override fun setCommunicationDevice(deviceId: Int): Boolean {
        if (sdk < 31) return false
        val device = audioManager.availableCommunicationDevices.firstOrNull { it.id == deviceId } ?: return false
        return audioManager.setCommunicationDevice(device)
    }

    override fun clearCommunicationDevice() {
        if (sdk >= 31) audioManager.clearCommunicationDevice()
    }

    override fun setModeCommunication() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    override fun setModeNormal() {
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    override fun startLegacySco() {
        audioManager.startBluetoothSco()
    }

    override fun stopLegacySco() {
        audioManager.stopBluetoothSco()
    }

    override fun setLegacyScoOn(on: Boolean) {
        audioManager.setBluetoothScoOn(on)
    }

    override fun setSpeakerphoneOn(on: Boolean) {
        audioManager.setSpeakerphoneOn(on)
    }

    override suspend fun awaitLegacyScoConnected(): Boolean = suspendCancellableCoroutine { continuation ->
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                when (state) {
                    AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                        unregisterScoReceiver(this)
                        if (continuation.isActive) continuation.resume(true)
                    }
                    AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
                    AudioManager.SCO_AUDIO_STATE_ERROR -> {
                        unregisterScoReceiver(this)
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
            }
        }
        registerInternal(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        continuation.invokeOnCancellation { unregisterScoReceiver(receiver) }
    }

    override fun registerSignalHandling(onLost: () -> Unit) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) onLost()
            }
        }
        deviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
        if (sdk >= 31) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                if (device == null || device.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) onLost()
            }
            communicationListener = listener
            audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                    if (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED ||
                        state == AudioManager.SCO_AUDIO_STATE_ERROR
                    ) {
                        onLost()
                    }
                }
            }
            legacyReceiver = receiver
            registerInternal(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        }
    }

    override fun unregisterSignalHandling() {
        deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        if (sdk >= 31) {
            communicationListener?.let { audioManager.removeOnCommunicationDeviceChangedListener(it) }
            communicationListener = null
        }
        legacyReceiver?.let { unregisterScoReceiver(it) }
        legacyReceiver = null
    }

    private fun unregisterScoReceiver(receiver: BroadcastReceiver) {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun registerInternal(receiver: BroadcastReceiver, filter: IntentFilter) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        } catch (_: Exception) {
            // Caller observes timeout/failure; no silent fallback to speaker.
        }
    }
}
```

- [ ] **Paso 4: Ejecutar el test y verificar que pasa**

Ejecutar:

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.AudioRouteTest'
```

Esperado: `BUILD SUCCESSFUL`, 6 tests en verde.

- [ ] **Paso 5: Commit de Tarea 4**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/AudioRoute.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidAudioPlatform.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/AudioRouteTest.kt
git commit -m "feat(android): add versioned SCO communication-device routing"
```

---

### Tarea 5: Contrato del núcleo (`SessionCore`), adaptador UniFFI y proveedor de grupos

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupProvider.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/data/DefaultGroupProviderTest.kt`

**Interfaces:**
- Consume: contrato UniFFI de servicio de la sección "Dependencias y contrato con el núcleo"; `generateInvite()` y `InviteInfo` de `com.agustingigena.jumpvoice.core`; `AudioPreset`.
- Produce: `LinkIo { write(bytes): Boolean, close() }`; `SessionCore { localNodeId: String, discoveryTag(epochBucket: Long): ByteArray, attachLink(kind, remoteHint, io): Long, receive(linkId, bytes), detachLink(linkId), setMuted(muted), stop() }`; `SessionStartConfig(inviteCode, displayName, preset, bufferMs)`; `SessionCoreFactory { open(config): SessionCore }`; `UniffiSessionCoreFactory`; `SavedGroup(groupId, inviteCode)`; `GroupProvider { currentGroup(): SavedGroup?, createGroup(): SavedGroup }`; `DefaultGroupProvider(readCurrent, saveGroup, generateInvite)`.

- [ ] **Paso 1: Escribir el test del proveedor de grupos**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/data/DefaultGroupProviderTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.data

import com.agustingigena.jumpvoice.core.InviteInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DefaultGroupProviderTest {
    @Test
    fun currentGroupReturnsStoredGroupOrNull() = runTest {
        var stored: SavedGroup? = null
        val provider = DefaultGroupProvider(
            readCurrent = { stored },
            saveGroup = { stored = it },
            generateInvite = { error("must not be called") },
        )
        assertNull(provider.currentGroup())

        stored = SavedGroup(groupId = "abcd", inviteCode = "jv1.x.y")
        assertEquals(stored, provider.currentGroup())
    }

    @Test
    fun createGroupGeneratesInviteAndPersistsIt() = runTest {
        val saved = mutableListOf<SavedGroup>()
        val provider = DefaultGroupProvider(
            readCurrent = { saved.lastOrNull() },
            saveGroup = { saved += it },
            generateInvite = { InviteInfo(code = "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI", groupId = "11111111111111111111111111111111") },
        )

        val group = provider.createGroup()

        assertEquals("11111111111111111111111111111111", group.groupId)
        assertEquals(listOf(group), saved)
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.DefaultGroupProviderTest'
```

Esperado: FALLA al compilar porque `GroupProvider.kt` no existe.

- [ ] **Paso 3: Crear el contrato `SessionCore` y el adaptador UniFFI**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset

interface LinkIo {
    /** Returns false when the transport queue is full or the link is closed; the core applies backpressure. */
    fun write(bytes: ByteArray): Boolean
    fun close()
}

interface SessionCore {
    val localNodeId: String
    /** 16-byte rotating discovery tag for the given 5-minute epoch bucket. */
    fun discoveryTag(epochBucket: Long): ByteArray
    fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long
    fun receive(linkId: Long, bytes: ByteArray)
    fun detachLink(linkId: Long)
    fun setMuted(muted: Boolean)
    fun stop()
}

data class SessionStartConfig(
    val inviteCode: String,
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
)

interface SessionCoreFactory {
    fun open(config: SessionStartConfig): SessionCore
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.core.LinkKind as FfiLinkKind
import com.agustingigena.jumpvoice.core.Session
import com.agustingigena.jumpvoice.core.SessionConfig
import com.agustingigena.jumpvoice.core.TransportLinkIo
import com.agustingigena.jumpvoice.core.openSession

class UniffiSessionCoreFactory : SessionCoreFactory {
    override fun open(config: SessionStartConfig): SessionCore {
        val session = openSession(
            SessionConfig(
                inviteCode = config.inviteCode,
                displayName = config.displayName,
                preset = config.preset.name,
                bufferMs = config.bufferMs.toUInt(),
            ),
        )
        return UniffiSessionCore(session)
    }
}

private class UniffiSessionCore(
    private val session: Session,
) : SessionCore {
    override val localNodeId: String
        get() = session.localNodeId()

    override fun discoveryTag(epochBucket: Long): ByteArray = session.discoveryTag(epochBucket)

    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        val ffiKind = when (kind) {
            LinkKind.WIFI_DIRECT -> FfiLinkKind.WIFI_DIRECT
            LinkKind.BLE_L2CAP -> FfiLinkKind.BLE_L2CAP
        }
        return session.attachLink(
            ffiKind,
            remoteHint,
            object : TransportLinkIo {
                override fun write(bytes: ByteArray): Boolean = io.write(bytes)
                override fun close() = io.close()
            },
        )
    }

    override fun receive(linkId: Long, bytes: ByteArray) = session.receive(linkId, bytes)

    override fun detachLink(linkId: Long) = session.detachLink(linkId)

    override fun setMuted(muted: Boolean) = session.setMuted(muted)

    override fun stop() = session.stop()
}
```

- [ ] **Paso 4: Implementar el proveedor de grupos**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupProvider.kt`:

```kotlin
package com.agustingigena.jumpvoice.data

import com.agustingigena.jumpvoice.core.InviteInfo

data class SavedGroup(
    val groupId: String,
    val inviteCode: String,
)

interface GroupProvider {
    suspend fun currentGroup(): SavedGroup?
    suspend fun createGroup(): SavedGroup
}

class DefaultGroupProvider(
    private val readCurrent: suspend () -> SavedGroup?,
    private val saveGroup: suspend (SavedGroup) -> Unit,
    private val generateInvite: () -> InviteInfo,
) : GroupProvider {
    override suspend fun currentGroup(): SavedGroup? = readCurrent()

    override suspend fun createGroup(): SavedGroup {
        val info = generateInvite()
        val group = SavedGroup(groupId = info.groupId, inviteCode = info.code)
        saveGroup(group)
        return group
    }
}
```

- [ ] **Paso 5: Ejecutar el test y verificar que pasa**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.data.DefaultGroupProviderTest'
```

Esperado: `BUILD SUCCESSFUL`, 2 tests en verde. El binding UniFFI real se compila cuando los Planes 3–5 exponen el contrato y se valida en `UniffiSessionSmokeTest` (Tarea 11).

- [ ] **Paso 6: Commit de Tarea 5**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt android/app/src/main/java/com/agustingigena/jumpvoice/data/GroupProvider.kt android/app/src/test/java/com/agustingigena/jumpvoice/data/DefaultGroupProviderTest.kt
git commit -m "feat(android): add session core port, UniFFI adapter and group provider"
```

---

### Tarea 6: Coordinador de sesión con puertos, autoarranque, SCO y transportes

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`

**Interfaces:**
- Consume: `TriggerRepository` (Tarea 2), `GroupProvider` (Tarea 5), `SessionCoreFactory`/`SessionCore` (Tarea 5), `AudioRoute` (Tarea 4), `RuntimePermissions` (Tarea 1), `SessionStateMachine` (Tarea 3), `TransportAdapter`/`TransportFactory` (Tarea 8/9; aquí solo interfaz), `AudioPreset`.
- Produce: `SessionController` (API consumida por Activity/Service/ViewModel/Receptores); `ServiceControl { running: Boolean, showArmed(), showActive(handsFree), stop() }`; `NotificationSink { postConfirmation, cancelConfirmation, postSetupNeeded, postSessionStopped, postBootReminder }`; `SessionPreferences`/`SessionSettingsSource`; `ArmResult { Armed, MissingPermissions }`; `ConfirmResult { STARTED, MISSING_MICROPHONE, TRIGGER_UNAVAILABLE }`; `TransportFactory { create(kind): TransportAdapter? }`; `SessionCoordinator` (implementa `SessionController`).

- [ ] **Paso 1: Escribir los tests del coordinador con fakes**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult.Armed
import com.agustingigena.jumpvoice.session.ArmResult.MissingPermissions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTriggerRepository : TriggerRepository {
    val store = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armed = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = store
    override val handsFreeArmed: Flow<Boolean> get() = armed
    override suspend fun findEnabled(address: String): BluetoothTrigger? =
        store.value.firstOrNull { it.deviceAddress.equals(address, true) && it.enabled }
    override suspend fun upsert(trigger: BluetoothTrigger) { store.value = store.value.filterNot { it.deviceAddress.equals(trigger.deviceAddress, true) } + trigger }
    override suspend fun remove(address: String) { store.value = store.value.filterNot { it.deviceAddress.equals(address, true) } }
    override suspend fun setHandsFreeArmed(armed: Boolean) { this.armed.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armed.value
}

private class FakeGroupProvider(var saved: SavedGroup? = SavedGroup("g1", "jv1.test")) : GroupProvider {
    var createCalls = 0
    override suspend fun currentGroup(): SavedGroup? = saved
    override suspend fun createGroup(): SavedGroup {
        createCalls += 1
        return SavedGroup("g-new", "jv1.new").also { saved = it }
    }
}

private class FakeCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    val muted = mutableListOf<Boolean>()
    var stopped = false
    val linked = mutableListOf<Pair<LinkKind, String?>>()
    override fun discoveryTag(epochBucket: Long) = ByteArray(16) { epochBucket.toByte() }
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        linked += kind to remoteHint
        return linked.size.toLong()
    }
    override fun receive(linkId: Long, bytes: ByteArray) = Unit
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) { this.muted += muted }
    override fun stop() { stopped = true }
}

private class FakeCoreFactory : SessionCoreFactory {
    val opened = mutableListOf<SessionStartConfig>()
    val core = FakeCore()
    override fun open(config: SessionStartConfig): SessionCore {
        opened += config
        return core
    }
}

private class FakeAudioRoute : AudioRoute {
    var acquired = 0
    var released = 0
    var acquireResult = true
    var lostListener: (() -> Unit)? = null
    override fun start(onLost: () -> Unit) { lostListener = onLost }
    override suspend fun acquireBluetoothSco(): Boolean { acquired++; return acquireResult }
    override fun release() { released++ }
    override fun stop() = Unit
    fun loseSco() { lostListener?.invoke() }
}

private class FakeServiceControl(override var running: Boolean = false) : ServiceControl {
    val events = mutableListOf<String>()
    override fun showArmed() { running = true; events += "armed" }
    override fun showActive(handsFree: Boolean) { running = true; events += "active:$handsFree" }
    override fun stop() { running = false; events += "stop" }
}

private class FakeNotifications : NotificationSink {
    val events = mutableListOf<String>()
    override fun postConfirmation(trigger: BluetoothTrigger) { events += "confirm:${trigger.deviceAddress}" }
    override fun cancelConfirmation(address: String) { events += "cancel:$address" }
    override fun postSetupNeeded(trigger: BluetoothTrigger) { events += "setup:${trigger.deviceAddress}" }
    override fun postSessionStopped(reason: SessionEndReason) { events += "stopped:$reason" }
    override fun postBootReminder() { events += "boot" }
}

private class FakePermissions : RuntimePermissions {
    var missingArm = listOf<String>()
    var audioEnabled = true
    override fun state(capability: Capability) = CapabilityState(capability, emptyList(), emptyList())
    override fun isGranted(capability: Capability): Boolean =
        if (capability == Capability.AUDIO_CAPTURE) audioEnabled else true
    override fun missingForArming(): List<String> = missingArm
}

private class FakeTransportFactory : TransportFactory {
    val adapters = mutableListOf<TransportAdapter>()
    override fun create(kind: LinkKind): TransportAdapter {
        val adapter = object : TransportAdapter {
            override val kind = kind
            var started = false
            var stopped = false
            override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
                started = true
                onState(TransportState.ACTIVE)
            }
            override fun stop() { stopped = true }
        }
        adapters += adapter
        return adapter
    }
}

private class Fixture(scope: TestScope) {
    val triggers = FakeTriggerRepository()
    val groups = FakeGroupProvider()
    val cores = FakeCoreFactory()
    val audio = FakeAudioRoute()
    val service = FakeServiceControl()
    val notifications = FakeNotifications()
    val permissions = FakePermissions()
    val transports = FakeTransportFactory()
    val coordinator = SessionCoordinator(
        scope = scope,
        ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        triggerRepository = triggers,
        groupProvider = groups,
        settingsSource = object : SessionSettingsSource {
            override suspend fun current() = SessionPreferences("Rider", AudioPreset.BALANCED, 20)
        },
        coreFactory = cores,
        audioRoute = audio,
        serviceControl = service,
        notifications = notifications,
        runtimePermissions = permissions,
        transportFactory = transports,
    )

    fun addTrigger(trigger: BluetoothTrigger) = triggers.store.value.let { triggers.store.value = it + trigger }
}

class SessionCoordinatorTest {
    @Test
    fun notificationModeTriggersConfirmationWithoutStartingCoreOrService() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom", autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION)
        f.addTrigger(trigger)

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(listOf("confirm:${trigger.deviceAddress}"), f.notifications.events)
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(0, f.audio.acquired)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun confirmationStartsJoinLastGroupSessionAndShowsActiveForeground() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertEquals(1, f.audio.acquired)
        assertEquals(1, f.cores.opened.size)
        assertEquals("jv1.test", f.cores.opened.single().inviteCode)
        assertTrue(f.cores.core.muted.isEmpty())
        assertEquals(listOf("active:false"), f.service.events)
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals("g1", f.coordinator.status.value.activeGroupId)
    }

    @Test
    fun joinLastGroupWithoutSavedGroupPostsSetupNotificationAndNeverCreatesSilently() = runTest {
        val f = Fixture(this)
        f.groups.saved = null
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertTrue(f.notifications.events.contains("setup:${trigger.deviceAddress}"))
        assertEquals(0, f.groups.createCalls)
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(0, f.audio.acquired)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun createNewGroupTriggerCreatesGroupAndStartsHostSession() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:02",
            deviceName = "Intercom",
            action = TriggerAction.CREATE_NEW_GROUP,
        )
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.STARTED, f.coordinator.confirmTrigger(trigger.deviceAddress))

        assertEquals(1, f.groups.createCalls)
        assertEquals("jv1.new", f.cores.opened.single().inviteCode)
        assertEquals("g-new", f.coordinator.status.value.activeGroupId)
        assertEquals(1, f.audio.acquired)
    }

    @Test
    fun armingHandsFreeIsBlockedWhenPermissionsAreMissing() = runTest {
        val f = Fixture(this)
        f.permissions.missingArm = listOf("android.permission.RECORD_AUDIO")

        val result = f.coordinator.armHandsFree()

        assertEquals(MissingPermissions(listOf("android.permission.RECORD_AUDIO")), result)
        assertFalse(f.triggers.armed.value)
        assertTrue(f.service.events.isEmpty())
    }

    @Test
    fun armedHandsFreeAutoStartsOnTriggerConnection() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        assertEquals(Armed, f.coordinator.armHandsFree())
        assertTrue(f.triggers.armed.value)
        assertEquals(listOf("armed"), f.service.events)

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertEquals(1, f.audio.acquired)
        assertEquals(listOf("armed", "active:true"), f.service.events)
    }

    @Test
    fun triggerDisconnectMutesStopsReleasesAudioAndKeepsHandsFreeArmed() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        f.coordinator.onTriggerDisconnected(trigger.deviceAddress)

        assertEquals(listOf(true), f.cores.core.muted)
        assertTrue(f.cores.core.stopped)
        assertEquals(1, f.audio.released)
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
        assertTrue(f.triggers.armed.value)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.TRIGGER_DISCONNECTED}"))
        assertEquals("armed", f.service.events.last())
    }

    @Test
    fun scoLossStopsSessionWithoutSpeakerFallbackAndNotifies() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)
        f.coordinator.confirmTrigger(trigger.deviceAddress)

        f.coordinator.onScoLost()

        assertEquals(listOf(true), f.cores.core.muted)
        assertTrue(f.cores.core.stopped)
        assertEquals(1, f.audio.released)
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.SCO_LOST}"))
    }

    @Test
    fun disarmStopsActiveSessionAndClearsArmedFlag() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        f.coordinator.disarm()

        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
        assertFalse(f.triggers.armed.value)
        assertTrue(f.cores.core.stopped)
        assertEquals("stop", f.service.events.last())
    }

    @Test
    fun bootPostsReminderOnlyWhenArmedAndNeverStartsForeground() = runTest {
        val f = Fixture(this)
        f.triggers.armed.value = true

        f.coordinator.onBootCompleted()

        assertEquals(listOf("boot"), f.notifications.events)
        assertTrue(f.service.events.isEmpty())
    }

    @Test
    fun appVisibleRearmsOnlyWhenStoredArmedAndServiceNotRunning() = runTest {
        val f = Fixture(this)
        f.triggers.armed.value = true
        assertFalse(f.service.running)

        f.coordinator.onAppVisible()

        assertEquals(listOf("armed"), f.service.events)
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun missingMicrophoneBlocksConfirmation() = runTest {
        val f = Fixture(this)
        f.permissions.audioEnabled = false
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertEquals(ConfirmResult.MISSING_MICROPHONE, f.coordinator.confirmTrigger(trigger.deviceAddress))
        assertTrue(f.cores.opened.isEmpty())
        assertEquals(SessionPhase.DISARMED, f.coordinator.status.value.phase)
    }

    @Test
    fun scoooFailureDuringStartMutesAndLeavesHandsFreeArmed() = runTest {
        val f = Fixture(this)
        f.audio.acquireResult = false
        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        f.addTrigger(trigger)
        f.coordinator.armHandsFree()

        f.coordinator.onTriggerConnected(trigger.deviceAddress)

        assertTrue(f.cores.opened.isEmpty())
        assertEquals(SessionPhase.ARMED, f.coordinator.status.value.phase)
        assertTrue(f.notifications.events.contains("stopped:${SessionEndReason.START_FAILED}"))
    }

    @Test
    fun togglingMuteDuringActiveSessionUpdatesCoreAndKeepsSessionActive() = runTest {
        val f = Fixture(this)
        val trigger = BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom")
        f.addTrigger(trigger)
        f.coordinator.onTriggerConnected(trigger.deviceAddress)
        f.coordinator.confirmTrigger(trigger.deviceAddress)

        f.coordinator.setMuted(true)

        assertTrue(f.coordinator.status.value.muted)
        assertEquals(listOf(true), f.cores.core.muted)
        assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
        assertFalse(f.cores.core.stopped)
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'
```

Esperado: FALLA al compilar porque `SessionPorts.kt` y `SessionCoordinator.kt` no existen.

- [ ] **Paso 3: Crear los puertos de sesión**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.AudioPreset
import kotlinx.coroutines.flow.StateFlow

sealed interface ArmResult {
    data object Armed : ArmResult
    data class MissingPermissions(val permissions: List<String>) : ArmResult
}

enum class ConfirmResult { STARTED, MISSING_MICROPHONE, TRIGGER_UNAVAILABLE }

interface SessionController {
    val status: StateFlow<SessionStatus>
    suspend fun onAppVisible()
    suspend fun armHandsFree(): ArmResult
    suspend fun disarm()
    suspend fun onTriggerConnected(address: String)
    suspend fun onTriggerDisconnected(address: String)
    suspend fun confirmTrigger(address: String): ConfirmResult
    suspend fun startManualSession(): Boolean
    suspend fun stopSession()
    suspend fun setMuted(muted: Boolean)
    suspend fun toggleMute()
    suspend fun onScoLost()
    suspend fun onBootCompleted()
}

interface ServiceControl {
    val running: Boolean
    fun showArmed()
    fun showActive(handsFree: Boolean)
    fun stop()
}

interface NotificationSink {
    fun postConfirmation(trigger: BluetoothTrigger)
    fun cancelConfirmation(address: String)
    fun postSetupNeeded(trigger: BluetoothTrigger)
    fun postSessionStopped(reason: SessionEndReason)
    fun postBootReminder()
}

data class SessionPreferences(
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
)

interface SessionSettingsSource {
    suspend fun current(): SessionPreferences
}

interface TransportAdapter {
    val kind: LinkKind
    fun start(core: SessionCore, onState: (TransportState) -> Unit)
    fun stop()
}

interface TransportFactory {
    fun create(kind: LinkKind): TransportAdapter?
}
```

- [ ] **Paso 4: Implementar `SessionCoordinator`**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SessionCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val triggerRepository: TriggerRepository,
    private val groupProvider: GroupProvider,
    private val settingsSource: SessionSettingsSource,
    private val coreFactory: SessionCoreFactory,
    private val audioRoute: AudioRoute,
    private val serviceControl: ServiceControl,
    private val notifications: NotificationSink,
    private val runtimePermissions: RuntimePermissions,
    private val transportFactory: TransportFactory,
) : SessionController {
    private val machine = SessionStateMachine()
    private val mutex = Mutex()
    private val _status = MutableStateFlow(SessionStatus())
    override val status: StateFlow<SessionStatus> = _status.asStateFlow()
    private var activeCore: SessionCore? = null
    private var activeGroupId: String? = null
    private val adapters = mutableListOf<TransportAdapter>()
    private val transportStates = mutableMapOf<LinkKind, TransportState>()

    init {
        audioRoute.start { scope.launch { onScoLost() } }
    }

    override suspend fun onAppVisible() = mutex.withLock {
        val storedArmed = triggerRepository.getHandsFreeArmed()
        applyLocked(SessionEvent.AppVisible(storedArmed, serviceControl.running))
    }

    override suspend fun armHandsFree(): ArmResult = mutex.withLock {
        val missing = runtimePermissions.missingForArming()
        if (missing.isNotEmpty()) return@withLock ArmResult.MissingPermissions(missing)
        applyLocked(SessionEvent.ArmHandsFreeRequested)
        ArmResult.Armed
    }

    override suspend fun disarm() = mutex.withLock { applyLocked(SessionEvent.DisarmRequested) }

    override suspend fun onTriggerConnected(address: String) = mutex.withLock {
        val trigger = triggerRepository.findEnabled(address) ?: return@withLock
        applyLocked(SessionEvent.TriggerConnected(trigger))
    }

    override suspend fun onTriggerDisconnected(address: String) = mutex.withLock {
        applyLocked(SessionEvent.TriggerDisconnected(address))
    }

    override suspend fun confirmTrigger(address: String): ConfirmResult = mutex.withLock {
        if (!runtimePermissions.isGranted(Capability.AUDIO_CAPTURE)) {
            return@withLock ConfirmResult.MISSING_MICROPHONE
        }
        val trigger = triggerRepository.findEnabled(address)
            ?: return@withLock ConfirmResult.TRIGGER_UNAVAILABLE
        applyLocked(SessionEvent.ConfirmationAccepted(trigger))
        ConfirmResult.STARTED
    }

    override suspend fun startManualSession(): Boolean = mutex.withLock {
        if (!runtimePermissions.isGranted(Capability.AUDIO_CAPTURE)) return@withLock false
        if (withContext(ioDispatcher) { groupProvider.currentGroup() } == null) return@withLock false
        applyLocked(SessionEvent.StartRequested)
        true
    }

    override suspend fun stopSession() = mutex.withLock { applyLocked(SessionEvent.StopRequested) }

    override suspend fun setMuted(muted: Boolean) = mutex.withLock { applyLocked(SessionEvent.MuteChanged(muted)) }

    override suspend fun toggleMute() = mutex.withLock {
        if (machine.state.active) applyLocked(SessionEvent.MuteChanged(!machine.state.muted))
    }

    override suspend fun onScoLost() = mutex.withLock { applyLocked(SessionEvent.ScoLost) }

    override suspend fun onBootCompleted() {
        if (triggerRepository.getHandsFreeArmed()) notifications.postBootReminder()
    }

    private suspend fun applyLocked(event: SessionEvent) {
        val effects = machine.onEvent(event)
        publish()
        for (effect in effects) executeLocked(effect)
        publish()
    }

    private suspend fun executeLocked(effect: SessionEffect) {
        when (effect) {
            SessionEffect.PersistArmedTrue -> triggerRepository.setHandsFreeArmed(true)
            SessionEffect.PersistArmedFalse -> triggerRepository.setHandsFreeArmed(false)
            SessionEffect.StartArmedForeground ->
                if (machine.state.active) serviceControl.showActive(handsFree = true) else serviceControl.showArmed()
            SessionEffect.StopForeground -> serviceControl.stop()
            is SessionEffect.PostConfirmation -> notifications.postConfirmation(effect.trigger)
            is SessionEffect.CancelConfirmation -> notifications.cancelConfirmation(effect.deviceAddress)
            is SessionEffect.StartSession -> startSessionLocked(effect.triggerAddress)
            is SessionEffect.StopSession -> stopSessionLocked()
            is SessionEffect.ApplyMute -> {
                activeCore?.setMuted(effect.muted)
                if (machine.state.active) serviceControl.showActive(handsFree = machine.state.armed)
            }
            SessionEffect.ReleaseAudioRoute -> audioRoute.release()
            is SessionEffect.PostSessionStopped -> notifications.postSessionStopped(effect.reason)
        }
    }

    private suspend fun startSessionLocked(triggerAddress: String?) {
        val trigger = triggerAddress?.let { triggerRepository.findEnabled(it) }
        if (triggerAddress != null && trigger == null) {
            failStartLocked(triggerAddress)
            return
        }
        val action = trigger?.action ?: TriggerAction.JOIN_LAST_GROUP
        var joinTarget: SavedGroup? = null
        if (action == TriggerAction.JOIN_LAST_GROUP) {
            val current = withContext(ioDispatcher) { groupProvider.currentGroup() }
            if (current == null || (trigger?.targetGroupId != null && trigger.targetGroupId != current.groupId)) {
                trigger?.let(notifications::postSetupNeeded)
                failStartLocked(triggerAddress)
                return
            }
            joinTarget = current
        }
        if (!audioRoute.acquireBluetoothSco()) {
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        val group = joinTarget ?: try {
            withContext(ioDispatcher) { groupProvider.createGroup() }
        } catch (_: Exception) {
            audioRoute.release()
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        val preferences = withContext(ioDispatcher) { settingsSource.current() }
        val core = try {
            withContext(ioDispatcher) {
                coreFactory.open(
                    SessionStartConfig(
                        inviteCode = group.inviteCode,
                        displayName = preferences.displayName,
                        preset = preferences.preset,
                        bufferMs = preferences.bufferMs,
                    ),
                )
            }
        } catch (_: Exception) {
            audioRoute.release()
            notifications.postSessionStopped(SessionEndReason.START_FAILED)
            failStartLocked(triggerAddress)
            return
        }
        activeCore = core
        activeGroupId = group.groupId
        transportStates.clear()
        startTransportsLocked(core)
        serviceControl.showActive(handsFree = machine.state.armed)
    }

    private suspend fun failStartLocked(triggerAddress: String?) {
        applyLocked(SessionEvent.SessionStartFailed(triggerAddress))
    }

    private fun startTransportsLocked(core: SessionCore) {
        for (kind in listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)) {
            val capability = if (kind == LinkKind.WIFI_DIRECT) Capability.WIFI_DIRECT else Capability.BLE_L2CAP
            if (!runtimePermissions.isGranted(capability)) {
                transportStates[kind] = TransportState.PERMISSION_DENIED
                continue
            }
            val adapter = transportFactory.create(kind)
            if (adapter == null) {
                transportStates[kind] = TransportState.UNAVAILABLE
                continue
            }
            transportStates[kind] = TransportState.STARTING
            adapters += adapter
            adapter.start(core) { state ->
                scope.launch {
                    mutex.withLock {
                        transportStates[kind] = state
                        publish()
                    }
                }
            }
        }
    }

    private fun stopSessionLocked() {
        adapters.forEach { runCatching { it.stop() } }
        adapters.clear()
        activeCore?.let { runCatching { it.stop() } }
        activeCore = null
        activeGroupId = null
        transportStates.clear()
        if (machine.state.armed) serviceControl.showArmed() else serviceControl.stop()
    }

    private fun publish() {
        val machineState = machine.state
        _status.value = SessionStatus(
            phase = machineState.phase,
            activeTriggerAddress = machineState.activeTriggerAddress,
            activeGroupId = activeGroupId,
            muted = machineState.muted,
            pendingConfirmationAddress = machineState.pendingConfirmationAddress,
            transportStates = transportStates.toMap(),
        )
    }
}
```

- [ ] **Paso 5: Ejecutar el test y verificar que pasa**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'
```

Esperado: `BUILD SUCCESSFUL`, 14 tests en verde.

- [ ] **Paso 6: Commit de Tarea 6**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt
git commit -m "feat(android): orchestrate session lifecycle, auto-start and SCO routing"
```

### Tarea 7: Base de transportes con backpressure y adaptadores Wi‑Fi Direct y BLE L2CAP

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/TransportAdapters.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiP2pFacade.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransport.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/AndroidWifiP2pFacade.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisement.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capFacade.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransport.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/AndroidBleL2capFacade.kt`
- Tests: `android/app/src/test/java/com/agustingigena/jumpvoice/transport/LinkConnectionTest.kt`, `android/app/src/test/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransportTest.kt`, `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisementTest.kt`, `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransportTest.kt`

**Interfaces:**
- Consume: `SessionCore`/`LinkIo`/`LinkKind`/`TransportState`/`TransportAdapter` (Tareas 2, 5, 6); `AudioManager` no; `BluetoothAdapter`, `WifiP2pManager`.
- Produce: `LinkSocket { input, output, close }`; `IoLinkSocket`; `LinkConnection(core, kind, remoteHint, socket, scope, dispatcher, maxQueuedBytes, onClosed)` con `linkId`, `closed`, `awaitClosed()`, `write` acotado; `epochBucket(nowMs)`; `ByteArray.toHex()`; `WifiP2pFacade`, `P2pSocketFactory`, `P2pDevice`, `P2pGroupInfo`, `P2pConnectionInfo`; `WifiDirectTransport(facade, socketFactory, scope, port, locationEnabled, clock, discoveryIntervalMs, maxQueuedBytes, ioDispatcher)`; `AndroidWifiP2pFacade(context)`, `AndroidP2pSocketFactory`; `BleAdvertisement { uuidForTag, encodeScanResponsePayload, decodeScanResponsePayload, nodePrefix }`; `BlePeer(deviceAddress, psm, nodePrefix)`; `BleL2capSocket`, `BleL2capServerSocket`, `BleL2capFacade`; `BleL2capTransport(facade, scope, clock, rotationIntervalMs, maxQueuedBytes, ioDispatcher)`; `AndroidBleL2capFacade(context)`.

Reglas que los tests fijan:
- `LinkConnection.write` devuelve `false` cuando la cola supera `maxQueuedBytes` o el socket está cerrado; el escritor bloqueado no bloquea al núcleo. Al cerrar/EOF se llama `core.detachLink(linkId)` una sola vez.
- Wi‑Fi Direct: solo se considera descubrimiento con el `tag` rotatorio actual; si hay un GO conocido, el nodo se une al GO de menor `nodeId` con `GROUP_OWNER_INTENT_MIN`; si no hay GO, solo el `nodeId` menor llama `createGroup()`; nunca hay dos `createGroup` ni `connect` simultáneos; `stop()` cierra sockets y llama `removeGroup`/`stop`. El GO acepta conexiones TCP y adjunta links `WIFI_DIRECT`; el cliente conecta al `groupOwnerAddress` con reintentos.
- BLE: el anuncio principal lleva el UUID de 128 bits derivado de la etiqueta y el scan response lleva `PSM (2 bytes LE) + prefijo NodeId (8 bytes)`; solo el nodo con prefijo menor inicia `connect(device, psm)`; las conexiones entrantes se aceptan; links usan `LinkKind.BLE_L2CAP`; el defecto `maxQueuedBytes` de BLE es 8 KiB; `stop()` cierra servidor/advertiser/scanner y links.

- [ ] **Paso 1: Escribir los tests de cola/link, anuncio BLE, Wi‑Fi Direct y BLE**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/transport/LinkConnectionTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class BlockingOutputStream : OutputStream() {
    val gate = CountDownLatch(1)
    val bytes = ByteArrayOutputStream()
    override fun write(b: Int) { gate.await(); bytes.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) { gate.await(); bytes.write(b, off, len) }
}

private class TestCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    var attached = 0
    var detached = 0
    val received = ByteArrayOutputStream()
    var io: LinkIo? = null
    override fun discoveryTag(epochBucket: Long) = ByteArray(16)
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attached++; this.io = io; return 7L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) { detached++ }
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class LinkConnectionTest {
    @Test
    fun writeReturnsFalseWhenQueueIsFullAndForwardsAfterDrain() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = TestCore()
        val output = BlockingOutputStream()
        val connection = LinkConnection(
            core, LinkKind.BLE_L2CAP, "peer",
            IoLinkSocket(ByteArrayInputStream(ByteArray(0)), output) {},
            scope, Dispatchers.IO, maxQueuedBytes = 8,
        )
        try {
            assertTrue(connection.write(ByteArray(8) { 1 }))
            assertFalse(connection.write(byteArrayOf(2)))
            output.gate.countDown()
            waitUntil(2_000) { connection.write(byteArrayOf(3)) }
            assertEquals(9, output.bytes.size())
        } finally {
            connection.close()
            scope.cancel()
        }
        assertEquals(7L, connection.linkId)
        assertEquals(1, core.detached)
        assertEquals(2, core.attached + 1)
    }

    @Test
    fun readLoopForwardsBytesAndDetachesOnceOnEof() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = TestCore()
        val input = "hello".toByteArray()
        val connection = LinkConnection(
            core, LinkKind.WIFI_DIRECT, null,
            IoLinkSocket(ByteArrayInputStream(input), ByteArrayOutputStream()) {},
            scope, Dispatchers.IO, maxQueuedBytes = 1024,
        )
        waitUntil(2_000) { core.received.size() == input.size && connection.closed }
        assertEquals("hello", core.received.toString(Charsets.UTF_8.name()))
        connection.close()
        assertEquals(1, core.detached)
        scope.cancel()
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        error("condition not met within ${timeoutMs}ms")
    }
}
```

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisementTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleAdvertisementTest {
    @Test
    fun uuidIsDeterministicFromTagBytes() {
        val tag = ByteArray(16) { it.toByte() }
        assertEquals(BleAdvertisement.uuidForTag(tag), BleAdvertisement.uuidForTag(tag.copyOf()))
        assertNotEquals(BleAdvertisement.uuidForTag(tag), BleAdvertisement.uuidForTag(ByteArray(16) { (it + 1).toByte() }))
    }

    @Test
    fun scanResponsePayloadRoundTripsPsmAndNodePrefix() {
        val nodeId = "00112233445566778899aabbccddeeff"
        val payload = BleAdvertisement.encodeScanResponsePayload(0x1234, nodeId)
        assertEquals(10, payload.size)
        val decoded = BleAdvertisement.decodeScanResponsePayload(payload)
        assertEquals(BleAdvertisement.PeerAd(0x1234, "0011223344556677"), decoded)
        assertNull(BleAdvertisement.decodeScanResponsePayload(ByteArray(9)))
        assertNull(BleAdvertisement.decodeScanResponsePayload(ByteArray(10)))
    }

    @Test
    fun nodePrefixIsFirstEightBytesLowercase() {
        assertEquals("0011223344556677", BleAdvertisement.nodePrefix("00112233445566778899AABBCCDDEEFF"))
    }
}
```

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransportTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.wifi

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

private class FakeWifiP2pFacade : WifiP2pFacade {
    var serviceListener: ((P2pDevice, Map<String, String>) -> Unit)? = null
    var connectionListener: (() -> Unit)? = null
    var connectionInfo: P2pConnectionInfo? = null
    var createdGroups = 0
    val connects = mutableListOf<Pair<String, Int>>()
    var removedGroups = 0
    var stopped = false
    var localTxt: Map<String, String> = emptyMap()
    override fun start(instanceName: String, serviceType: String, txt: Map<String, String>, onService: (P2pDevice, Map<String, String>) -> Unit, onConnectionChanged: () -> Unit, onFailure: (String) -> Unit) {
        serviceListener = onService; connectionListener = onConnectionChanged; localTxt = txt
    }
    override fun updateLocalService(instanceName: String, serviceType: String, txt: Map<String, String>) { localTxt = txt }
    override fun discoverServices() = Unit
    override fun createGroup(onResult: (Boolean) -> Unit) { createdGroups++; onResult(true) }
    override fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean) -> Unit) {
        connects += deviceAddress to groupOwnerIntent; onResult(true)
    }
    override fun requestGroupInfo(onInfo: (P2pGroupInfo?) -> Unit) = onInfo(null)
    override fun requestConnectionInfo(onInfo: (P2pConnectionInfo?) -> Unit) = onInfo(connectionInfo)
    override fun removeGroup() { removedGroups++ }
    override fun stop() { stopped = true }
    fun emitService(device: P2pDevice, txt: Map<String, String>) { serviceListener?.invoke(device, txt) }
    fun emitConnection() { connectionListener?.invoke() }
}

private class FakeSocketCore(val nodeId: String, val tag: ByteArray) : SessionCore {
    override val localNodeId = nodeId
    val received = ByteArrayOutputStream()
    var attached = false
    override fun discoveryTag(epochBucket: Long) = tag
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attached = true; return 1L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class WifiDirectTransportTest {
    private val tag = ByteArray(16) { 0x11 }
    private val tagHex = "11".repeat(16)
    private val factory = object : P2pSocketFactory {
        override fun openServer(port: Int): ServerSocket = error("not used")
        override fun connect(address: String, port: Int): Socket = error("not used")
    }

    private fun record(nodeId: String, go: Boolean) = mapOf(
        "tag" to tagHex, "node" to nodeId, "go" to if (go) "1" else "0", "port" to "47800",
    )

    @Test
    fun smallestNodeIdCreatesGroupAndIgnoresMismatchedTag() {
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = WifiDirectTransport(facade, factory, scope, discoveryIntervalMs = 60_000)
        val core = FakeSocketCore("00000000000000000000000000000001", tag)
        transport.start(core) {}
        facade.emitService(P2pDevice("peer", "Peer"), mapOf("tag" to "ff".repeat(16), "node" to "00000000000000000000000000000009"))
        assertEquals(0, facade.createdGroups)
        facade.emitService(P2pDevice("peer", "Peer"), record("00000000000000000000000000000009", false))
        assertEquals(1, facade.createdGroups)
        assertTrue(facade.connects.isEmpty())
        transport.stop(); scope.cancel()
    }

    @Test
    fun existingGroupOwnerIsJoinedAsClientAndMismatchedTagIgnored() {
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = WifiDirectTransport(facade, factory, scope, discoveryIntervalMs = 60_000)
        transport.start(FakeSocketCore("00000000000000000000000000000009", tag)) {}
        facade.emitService(P2pDevice("owner", "Owner"), mapOf("tag" to "ff".repeat(16), "node" to "00000000000000000000000000000001", "go" to "1"))
        assertTrue(facade.connects.isEmpty())
        facade.emitService(P2pDevice("owner", "Owner"), record("00000000000000000000000000000001", true))
        assertEquals(listOf("owner" to WifiDirectTransport.GROUP_OWNER_INTENT_MIN), facade.connects)
        assertEquals(0, facade.createdGroups)
        transport.stop(); scope.cancel()
    }

    @Test
    fun ownerAcceptsTcpClientAndAttachesLink() {
        val server = ServerSocket(0)
        val loopbackFactory = object : P2pSocketFactory {
            override fun openServer(port: Int): ServerSocket = server
            override fun connect(address: String, port: Int): Socket = error("not used")
        }
        val facade = FakeWifiP2pFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = FakeSocketCore("00000000000000000000000000000001", tag)
        val transport = WifiDirectTransport(facade, loopbackFactory, scope, port = 0)
        transport.start(core) {}
        facade.connectionInfo = P2pConnectionInfo("127.0.0.1", isGroupOwner = true)
        facade.emitConnection()
        val client = Socket("127.0.0.1", server.localPort)
        client.getOutputStream().write("ping".toByteArray())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && core.received.toString() != "ping") Thread.sleep(20)
        assertEquals("ping", core.received.toString())
        assertTrue(core.attached)
        client.close(); transport.stop(); server.close(); scope.cancel()
    }
}
```

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransportTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.ble

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

private class FakeBleSocket(
    private val bytes: ByteArray = ByteArray(0),
) : BleL2capSocket {
    override val input: InputStream = ByteArrayInputStream(bytes)
    override val output: OutputStream = ByteArrayOutputStream()
    override fun close() = Unit
}

private class FakeBleServer(private val socket: BleL2capSocket) : BleL2capServerSocket {
    var closed = false
    private var accepted = false
    override val psm: Int = 0x1234
    override fun accept(): BleL2capSocket {
        if (!accepted) { accepted = true; return socket }
        throw IOException("closed")
    }
    override fun close() { closed = true }
}

private class FakeBleFacade : BleL2capFacade {
    var peerListener: ((BlePeer) -> Unit)? = null
    var advertisedUuid: UUID? = null
    var advertisedPsm: Int? = null
    val connects = mutableListOf<Pair<String, Int>>()
    var stopped = false
    var scanning = false
    val server = FakeBleServer(FakeBleSocket("incoming".toByteArray()))
    override fun startAdvertising(serviceUuid: UUID, psm: Int, nodeId: String, onFailure: (String) -> Unit) {
        advertisedUuid = serviceUuid; advertisedPsm = psm
    }
    override fun stopAdvertising() = Unit
    override fun startScanning(serviceUuids: List<UUID>, onPeer: (BlePeer) -> Unit, onFailure: (String) -> Unit) {
        peerListener = onPeer; scanning = true
    }
    override fun stopScanning() { scanning = false }
    override fun openServer(): BleL2capServerSocket = server
    override fun connect(deviceAddress: String, psm: Int): BleL2capSocket {
        connects += deviceAddress to psm
        return FakeBleSocket()
    }
    override fun stop() { stopped = true; stopScanning() }
    fun emitPeer(peer: BlePeer) { peerListener?.invoke(peer) }
}

private class BleTestCore(val nodeId: String) : SessionCore {
    override val localNodeId = nodeId
    val received = ByteArrayOutputStream()
    var attachedKind: LinkKind? = null
    override fun discoveryTag(epochBucket: Long) = ByteArray(16) { 0x22 }
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long { attachedKind = kind; return 1L }
    override fun receive(linkId: Long, bytes: ByteArray) { received.write(bytes) }
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() = Unit
}

class BleL2capTransportTest {
    @Test
    fun lowerNodePrefixInitiatesConnectionAndHigherWaits() {
        val facade = FakeBleFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transport = BleL2capTransport(facade, scope, rotationIntervalMs = 60_000)
        transport.start(BleTestCore("00000000000000000000000000000001")) {}
        // local prefix is 0000000000000000; peer ffffffffffffffff => local is lower and connects
        facade.emitPeer(BlePeer("AA:BB:CC:DD:EE:01", psm = 0x2345, nodePrefix = "ffffffffffffffff"))
        assertEquals(listOf("AA:BB:CC:DD:EE:01" to 0x2345), facade.connects)
        transport.stop(); scope.cancel()

        val facade2 = FakeBleFacade()
        val transport2 = BleL2capTransport(facade2, scope, rotationIntervalMs = 60_000)
        transport2.start(BleTestCore("ffffffffffffffff0000000000000000")) {}
        facade2.emitPeer(BlePeer("AA:BB:CC:DD:EE:02", psm = 0x2346, nodePrefix = "0000000000000000"))
        assertTrue(facade2.connects.isEmpty())
        transport2.stop(); scope.cancel()
    }

    @Test
    fun incomingServerSocketAttachesBleLinkAndStopsCleanly() {
        val facade = FakeBleFacade()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val core = BleTestCore("00000000000000000000000000000009")
        val transport = BleL2capTransport(facade, scope, rotationIntervalMs = 60_000)
        transport.start(core) {}
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline && core.received.toString() != "incoming") Thread.sleep(10)
        assertEquals("incoming", core.received.toString())
        assertEquals(LinkKind.BLE_L2CAP, core.attachedKind)
        transport.stop()
        assertTrue(facade.stopped)
        assertTrue(facade.server.closed)
        scope.cancel()
    }
}
```

- [ ] **Paso 2: Ejecutar los tests y verificar que fallan**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.transport.*'
```

Esperado: FALLA al compilar porque las clases de transporte no existen.

- [ ] **Paso 3: Implementar la base de links y backpressure**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/TransportAdapters.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport

import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred

const val DISCOVERY_TAG_EPOCH_SECONDS = 300L

fun epochBucket(nowMs: Long): Long = (nowMs / 1000L) / DISCOVERY_TAG_EPOCH_SECONDS

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

interface LinkSocket : Closeable {
    val input: InputStream
    val output: OutputStream
}

class IoLinkSocket(
    override val input: InputStream,
    override val output: OutputStream,
    private val onClose: () -> Unit,
) : LinkSocket {
    override fun close() {
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { onClose() }
    }
}

class LinkConnection(
    private val core: SessionCore,
    private val kind: LinkKind,
    val remoteHint: String?,
    private val socket: LinkSocket,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val maxQueuedBytes: Int,
    private val onClosed: () -> Unit = {},
) : Closeable {
    private val closedFlag = AtomicBoolean(false)
    private val queuedBytes = AtomicInteger(0)
    private val queue = Channel<ByteArray>(Channel.UNLIMITED)
    private val closedSignal = CompletableDeferred<Unit>()
    private var detach: (() -> Unit)? = null
    private var writer: Job? = null
    private var reader: Job? = null
    val linkId: Long
    val closed: Boolean get() = closedFlag.get()

    init {
        linkId = core.attachLink(kind, remoteHint, object : LinkIo {
            override fun write(bytes: ByteArray): Boolean = enqueue(bytes)
            override fun close() { this@LinkConnection.close() }
        })
        detach = { core.detachLink(linkId) }
        writer = scope.launch(dispatcher) { writeLoop() }
        reader = scope.launch(dispatcher) { readLoop() }
    }

    fun write(bytes: ByteArray): Boolean = enqueue(bytes)

    suspend fun awaitClosed() { closedSignal.await() }

    private fun enqueue(bytes: ByteArray): Boolean {
        if (closedFlag.get()) return false
        while (true) {
            val current = queuedBytes.get()
            if (current + bytes.size > maxQueuedBytes) return false
            if (queuedBytes.compareAndSet(current, current + bytes.size)) break
        }
        if (queue.trySend(bytes).isFailure) {
            queuedBytes.addAndGet(-bytes.size)
            return false
        }
        return true
    }

    private suspend fun writeLoop() {
        try {
            socket.output.use { output ->
                for (chunk in queue) {
                    output.write(chunk)
                    output.flush()
                    queuedBytes.addAndGet(-chunk.size)
                }
            }
        } catch (_: Exception) {
            close()
        }
    }

    private suspend fun readLoop() {
        try {
            socket.input.use { input ->
                val buffer = ByteArray(4096)
                while (!closedFlag.get()) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) core.receive(linkId, buffer.copyOf(read))
                }
            }
        } catch (_: Exception) {
        } finally {
            close()
        }
    }

    override fun close() {
        if (!closedFlag.compareAndSet(false, true)) return
        queue.close()
        runCatching { socket.close() }
        writer?.cancel()
        reader?.cancel()
        runCatching { detach?.invoke() }
        closedSignal.complete(Unit)
        onClosed()
    }
}
```

- [ ] **Paso 4: Implementar el adaptador Wi‑Fi Direct**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiP2pFacade.kt`:

```kotlin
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
    fun connect(deviceAddress: String, groupOwnerIntent: Int, onResult: (Boolean) -> Unit)
    fun requestGroupInfo(onInfo: (P2pGroupInfo?) -> Unit)
    fun requestConnectionInfo(onInfo: (P2pConnectionInfo?) -> Unit)
    fun removeGroup()
    fun stop()
}

interface P2pSocketFactory {
    fun openServer(port: Int): ServerSocket
    fun connect(address: String, port: Int): Socket
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/WifiDirectTransport.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.wifi

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportAdapter
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.IoLinkSocket
import com.agustingigena.jumpvoice.transport.LinkConnection
import com.agustingigena.jumpvoice.transport.epochBucket
import com.agustingigena.jumpvoice.transport.toHex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class WifiDirectTransport(
    private val facade: WifiP2pFacade,
    private val socketFactory: P2pSocketFactory,
    private val scope: CoroutineScope,
    private val port: Int = DEFAULT_PORT,
    private val locationEnabled: () -> Boolean = { true },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val discoveryIntervalMs: Long = DEFAULT_DISCOVERY_INTERVAL_MS,
    private val maxQueuedBytes: Int = MAX_QUEUED_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransportAdapter {
    override val kind: LinkKind = LinkKind.WIFI_DIRECT
    private var started = false
    private var core: SessionCore? = null
    private var onState: ((TransportState) -> Unit)? = null
    private var localNodeId = ""
    private var currentTag = ""
    private var currentEpoch = -1L
    private val peers = mutableMapOf<String, Peer>()
    private var inGroup = false
    private var isOwner = false
    private var pendingFormation = false
    private var connectingTo: String? = null
    private var discoveryJob: Job? = null
    private var serverJob: Job? = null
    private var clientJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private val connections = CopyOnWriteArrayList<LinkConnection>()

    override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
        if (started) return
        if (!locationEnabled()) {
            onState(TransportState.UNAVAILABLE)
            return
        }
        started = true
        this.core = core
        this.onState = onState
        localNodeId = core.localNodeId.lowercase()
        currentEpoch = epochBucket(clock())
        currentTag = core.discoveryTag(currentEpoch).toHex()
        onState(TransportState.STARTING)
        try {
            facade.start(SERVICE_INSTANCE, SERVICE_TYPE, txt(), ::onService, ::onConnectionChanged, ::onFailure)
            facade.discoverServices()
        } catch (_: SecurityException) {
            report(TransportState.UNAVAILABLE)
            return
        }
        discoveryJob = scope.launch {
            while (isActive && started) {
                delay(discoveryIntervalMs)
                val epoch = epochBucket(clock())
                if (epoch != currentEpoch) {
                    currentEpoch = epoch
                    currentTag = core.discoveryTag(epoch).toHex()
                    facade.updateLocalService(SERVICE_INSTANCE, SERVICE_TYPE, txt())
                }
                if (!inGroup && connectingTo == null && !pendingFormation) facade.discoverServices()
            }
        }
    }

    private fun txt(): Map<String, String> = mapOf(
        "tag" to currentTag,
        "node" to localNodeId,
        "go" to if (isOwner) "1" else "0",
        "port" to port.toString(),
    )

    private fun onService(device: P2pDevice, record: Map<String, String>) {
        if (!started || record["tag"] != currentTag) return
        val peerNodeId = record["node"]?.lowercase() ?: return
        if (peerNodeId == localNodeId) return
        peers[device.deviceAddress] = Peer(device.deviceAddress, device.deviceName, peerNodeId, record["go"] == "1")
        if (inGroup || pendingFormation || connectingTo != null) return
        val known = peers.values.toList()
        val knownOwners = known.filter { it.isGo }
        if (knownOwners.isNotEmpty()) {
            connectAsClient(knownOwners.minByOrNull { it.nodeId } ?: return)
            return
        }
        val smallest = known.minByOrNull { it.nodeId } ?: return
        if (localNodeId < smallest.nodeId) {
            pendingFormation = true
            facade.createGroup { ok ->
                pendingFormation = false
                if (!ok) report(TransportState.UNAVAILABLE)
            }
        }
    }

    private fun connectAsClient(peer: Peer) {
        connectingTo = peer.address
        facade.connect(peer.address, GROUP_OWNER_INTENT_MIN) { ok ->
            connectingTo = null
            if (!ok) report(TransportState.UNAVAILABLE)
        }
    }

    private fun onConnectionChanged() {
        if (!started) return
        facade.requestConnectionInfo { info ->
            if (!started) return@requestConnectionInfo
            if (info == null) {
                if (inGroup) resetGroupState()
                return@requestConnectionInfo
            }
            val wasInGroup = inGroup
            inGroup = true
            isOwner = info.isGroupOwner
            if (!wasInGroup) {
                facade.updateLocalService(SERVICE_INSTANCE, SERVICE_TYPE, txt())
                report(TransportState.ACTIVE)
            }
            if (isOwner) startServerLoop() else startClientLoop(info.groupOwnerAddress)
        }
    }

    private fun startServerLoop() {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch(ioDispatcher) {
            try {
                val server = socketFactory.openServer(port)
                serverSocket = server
                while (isActive && started && isOwner) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    handleSocket(socket, null)
                }
            } catch (_: Exception) {
                if (started) report(TransportState.UNAVAILABLE)
            }
        }
    }

    private fun startClientLoop(ownerAddress: String) {
        if (clientJob?.isActive == true) return
        clientJob = scope.launch(ioDispatcher) {
            var backoffMs = 500L
            while (isActive && started && inGroup && !isOwner) {
                try {
                    val socket = socketFactory.connect(ownerAddress, port)
                    val connection = handleSocket(socket, ownerAddress)
                    connection.awaitClosed()
                    backoffMs = 500L
                } catch (_: Exception) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                }
            }
        }
    }

    private fun handleSocket(socket: java.net.Socket, remoteHint: String?): LinkConnection {
        connections.removeAll { it.closed }
        val linkSocket = IoLinkSocket(socket.getInputStream(), socket.getOutputStream()) {
            runCatching { socket.close() }
        }
        val connection = LinkConnection(
            core = core ?: error("Transport started without core"),
            kind = LinkKind.WIFI_DIRECT,
            remoteHint = remoteHint,
            socket = linkSocket,
            scope = scope,
            dispatcher = ioDispatcher,
            maxQueuedBytes = maxQueuedBytes,
        )
        connections += connection
        return connection
    }

    private fun resetGroupState() {
        inGroup = false
        isOwner = false
        pendingFormation = false
        connectingTo = null
        serverJob?.cancel()
        serverJob = null
        clientJob?.cancel()
        clientJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        connections.toList().forEach { it.close() }
        connections.clear()
        report(TransportState.STARTING)
        if (started) runCatching { facade.discoverServices() }
    }

    override fun stop() {
        if (!started) return
        started = false
        discoveryJob?.cancel(); discoveryJob = null
        serverJob?.cancel(); serverJob = null
        clientJob?.cancel(); clientJob = null
        runCatching { serverSocket?.close() }; serverSocket = null
        connections.toList().forEach { it.close() }
        connections.clear()
        runCatching { facade.removeGroup() }
        runCatching { facade.stop() }
        peers.clear()
        inGroup = false; isOwner = false; pendingFormation = false; connectingTo = null
        onState?.invoke(TransportState.STOPPED)
    }

    private fun onFailure(message: String) {
        if (started) report(TransportState.UNAVAILABLE)
    }

    private fun report(state: TransportState) {
        if (started) onState?.invoke(state)
    }

    private data class Peer(val address: String, val name: String, val nodeId: String, val isGo: Boolean)

    companion object {
        const val DEFAULT_PORT = 47800
        const val MAX_QUEUED_BYTES = 256 * 1024
        const val DEFAULT_DISCOVERY_INTERVAL_MS = 10_000L
        const val GROUP_OWNER_INTENT_MIN = 0
        const val SERVICE_INSTANCE = "_jv"
        const val SERVICE_TYPE = "_jv._tcp"
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/wifi/AndroidWifiP2pFacade.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.wifi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.WifiP2pDnsSdServiceRequest
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import java.net.ServerSocket
import java.net.Socket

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
```

- [ ] **Paso 5: Implementar BLE L2CAP CoC**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleAdvertisement.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.ble

import java.util.UUID

object BleAdvertisement {
    data class PeerAd(val psm: Int, val nodePrefix: String)

    fun uuidForTag(tag: ByteArray): UUID {
        require(tag.size == 16) { "discovery tag must be 16 bytes" }
        val msb = tag.copyOfRange(0, 8).fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        val lsb = tag.copyOfRange(8, 16).fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        return UUID(msb, lsb)
    }

    fun encodeScanResponsePayload(psm: Int, nodeId: String): ByteArray {
        val prefix = nodeId.lowercase().chunked(2).take(8).map { it.toInt(16).toByte() }
        return byteArrayOf((psm and 0xFF).toByte(), ((psm shr 8) and 0xFF).toByte()) + prefix
    }

    fun decodeScanResponsePayload(bytes: ByteArray): PeerAd? {
        if (bytes.size != 10) return null
        val psm = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        if (psm <= 0) return null
        val prefix = bytes.copyOfRange(2, 10).joinToString("") { "%02x".format(it) }
        return PeerAd(psm, prefix)
    }

    fun nodePrefix(nodeId: String): String = nodeId.lowercase().take(16)
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capFacade.kt`:

```kotlin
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
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/BleL2capTransport.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.ble

import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import com.agustingigena.jumpvoice.session.TransportAdapter
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.IoLinkSocket
import com.agustingigena.jumpvoice.transport.LinkConnection
import com.agustingigena.jumpvoice.transport.epochBucket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

class BleL2capTransport(
    private val facade: BleL2capFacade,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val rotationIntervalMs: Long = 300_000L,
    private val maxQueuedBytes: Int = MAX_QUEUED_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransportAdapter {
    override val kind: LinkKind = LinkKind.BLE_L2CAP
    private var started = false
    private var core: SessionCore? = null
    private var onState: ((TransportState) -> Unit)? = null
    private var localNodeId = ""
    private var localPrefix = ""
    private var server: BleL2capServerSocket? = null
    private var acceptJob: Job? = null
    private var rotationJob: Job? = null
    private val connections = CopyOnWriteArrayList<LinkConnection>()
    private val pendingConnects = mutableSetOf<String>()

    override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
        if (started) return
        started = true
        this.core = core
        this.onState = onState
        localNodeId = core.localNodeId.lowercase()
        localPrefix = BleAdvertisement.nodePrefix(localNodeId)
        onState(TransportState.STARTING)
        try {
            val socketServer = facade.openServer()
            server = socketServer
            val epoch = currentEpoch()
            facade.startAdvertising(uuidFor(core, epoch), socketServer.psm, localNodeId, ::onFailure)
            startScanning(core, epoch)
            acceptJob = scope.launch(ioDispatcher) {
                while (isActive && started) {
                    val incoming = try { socketServer.accept() } catch (_: Exception) { break }
                    handleSocket(incoming, null)
                }
            }
            rotationJob = scope.launch {
                while (isActive && started) {
                    delay(rotationIntervalMs)
                    val nextEpoch = currentEpoch()
                    facade.stopAdvertising()
                    facade.stopScanning()
                    facade.startAdvertising(uuidFor(core, nextEpoch), socketServer.psm, localNodeId, ::onFailure)
                    startScanning(core, nextEpoch)
                }
            }
            onState(TransportState.ACTIVE)
        } catch (_: SecurityException) {
            onFailure("ble permission")
        }
    }

    private fun currentEpoch(): Long = epochBucket(clock())

    private fun uuidFor(core: SessionCore, epoch: Long) =
        BleAdvertisement.uuidForTag(core.discoveryTag(epoch))

    private fun startScanning(core: SessionCore, epoch: Long) {
        val uuids = listOf(epoch - 1, epoch, epoch + 1).map { uuidFor(core, it) }
        facade.startScanning(uuids, ::onPeer, ::onFailure)
    }

    private fun onPeer(peer: BlePeer) {
        if (!started || peer.nodePrefix >= localPrefix) return
        if (peer.nodePrefix == localPrefix) return
        if (pendingConnects.contains(peer.deviceAddress)) return
        if (connections.any { !it.closed && it.remoteHint == peer.deviceAddress }) return
        pendingConnects += peer.deviceAddress
        scope.launch(ioDispatcher) {
            try {
                val socket = facade.connect(peer.deviceAddress, peer.psm)
                pendingConnects -= peer.deviceAddress
                handleSocket(socket, peer.deviceAddress)
            } catch (_: Exception) {
                pendingConnects -= peer.deviceAddress
            }
        }
    }

    private fun handleSocket(socket: BleL2capSocket, remoteHint: String?) {
        connections.removeAll { it.closed }
        val linkSocket = IoLinkSocket(socket.input, socket.output) {
            runCatching { socket.close() }
        }
        val connection = LinkConnection(
            core = core ?: return,
            kind = LinkKind.BLE_L2CAP,
            remoteHint = remoteHint,
            socket = linkSocket,
            scope = scope,
            dispatcher = ioDispatcher,
            maxQueuedBytes = maxQueuedBytes,
        )
        connections += connection
    }

    override fun stop() {
        if (!started) return
        started = false
        rotationJob?.cancel(); rotationJob = null
        acceptJob?.cancel(); acceptJob = null
        runCatching { server?.close() }; server = null
        connections.toList().forEach { it.close() }
        connections.clear()
        pendingConnects.clear()
        runCatching { facade.stop() }
        onState?.invoke(TransportState.STOPPED)
    }

    private fun onFailure(message: String) {
        if (started) onState?.invoke(TransportState.UNAVAILABLE)
    }

    companion object {
        const val MAX_QUEUED_BYTES = 8 * 1024
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/transport/ble/AndroidBleL2capFacade.kt`:

```kotlin
package com.agustingigena.jumpvoice.transport.ble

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
```

- [ ] **Paso 6: Ejecutar los tests y verificar que pasan**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.transport.*'
```

Esperado: `BUILD SUCCESSFUL`, 10 tests en verde.

- [ ] **Paso 7: Commit de Tarea 7**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/transport android/app/src/test/java/com/agustingigena/jumpvoice/transport
git commit -m "feat(android): add backpressured Wi-Fi Direct and BLE L2CAP transports"
```

### Tarea 8: Servicio en primer plano, notificaciones, receptores y contenedor Android

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionIntentBus.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionNotifications.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionService.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/BluetoothTriggerReceiver.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/BootCompletedReceiver.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/AppContainer.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/JumpVoiceApplication.kt`
- Crear: `android/app/src/main/res/drawable/ic_notification.xml`
- Modificar: `android/app/src/main/AndroidManifest.xml` (application name, servicio y receptores)
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt`
- Modificar: `android/app/src/main/res/values/strings.xml` y `values-es/strings.xml` (strings de notificación y permisos de esta tarea)
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionAndroidComponentsTest.kt`

**Interfaces:**
- Consume: `SessionController` (Tarea 6), `RuntimePermissions` (Tarea 1), `TriggerRepository` (Tarea 2), `GroupProvider` (Tarea 5), `AudioRouteFactory`/`AndroidAudioPlatform` (Tarea 4), `UniffiSessionCoreFactory` (Tarea 5), `DataStoreTriggerRepository`, `WifiDirectTransport`/`AndroidWifiP2pFacade`/`AndroidP2pSocketFactory` y `BleL2capTransport`/`AndroidBleL2capFacade` (Tarea 7), `SettingsStore`.
- Produce: `SessionIntentBus`; `SessionNotifications` con `ensureChannels`, `armed`, `active`, `confirmation`, `setupNeeded`, `bootReminder`, `sessionStopped`, IDs y canales; `SessionService.running` y acciones `ACTION_SHOW_ARMED`, `ACTION_SHOW_ACTIVE`, `ACTION_STOP_FOREGROUND`, `ACTION_DISARM`, `ACTION_STOP_SESSION`, `ACTION_TOGGLE_MUTE`, `EXTRA_HANDS_FREE`; `AndroidServiceControl`, `AndroidNotificationSink`, `AndroidPairedDeviceSource`, `AndroidTransportFactory`; `AppContainer` con propiedades `open val` perezosas; `JumpVoiceApplication.container`; `MainActivity.EXTRA_CONFIRM_TRIGGER_ADDRESS`.

Reglas que los tests fijan:
- `SessionNotifications`: canal de sesión con importancia baja/sin sonido y canal de alertas; notificación armada con acción Desarmar; notificación activa con acciones Silenciar/Dejar de silenciar y Detener sesión; confirmación con PendingIntent a `MainActivity` que lleva `EXTRA_CONFIRM_TRIGGER_ADDRESS`; recordatorio de reinicio abre la app sin iniciar servicio.
- `BootCompletedReceiver`: con `hands_free_armed=true` publica recordatorio y nunca inicia FGS; con `false` no publica nada.
- `BluetoothTriggerReceiver`: sin permiso `BLUETOOTH_TRIGGERS` no hace nada; con permiso traduce `ACTION_ACL_CONNECTED`→`onTriggerConnected(address)` y `ACTION_ACL_DISCONNECTED`→`onTriggerDisconnected(address)`.
- `SessionService` usa `startForeground` con tipos `MICROPHONE | CONNECTED_DEVICE` cuando está armado en manos libres y solo `MICROPHONE` para una sesión de modo notificación; nunca inicia el servicio desde `BOOT_COMPLETED`.
- `MainActivity` notifica al bus de intención la confirmación al abrirse desde una notificación y llama `onAppVisible()` en `onStart()` para rearmar desde una actividad visible.

- [ ] **Paso 1: Escribir el test Robolectric de notificaciones y receptores**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionAndroidComponentsTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.SessionIntentBus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

private class RecordingSessionController(
    override val status: StateFlow<SessionStatus> = MutableStateFlow(SessionStatus()),
) : SessionController {
    val connected = mutableListOf<String>()
    val disconnected = mutableListOf<String>()
    var bootCalls = 0
    var armResult: ArmResult = ArmResult.Armed
    override suspend fun onAppVisible() = Unit
    override suspend fun armHandsFree(): ArmResult = armResult
    override suspend fun disarm() = Unit
    override suspend fun onTriggerConnected(address: String) { connected += address }
    override suspend fun onTriggerDisconnected(address: String) { disconnected += address }
    override suspend fun confirmTrigger(address: String): ConfirmResult = ConfirmResult.STARTED
    override suspend fun startManualSession(): Boolean = true
    override suspend fun stopSession() = Unit
    override suspend fun setMuted(muted: Boolean) = Unit
    override suspend fun toggleMute() = Unit
    override suspend fun onScoLost() = Unit
    override suspend fun onBootCompleted() { bootCalls++ }
}

private class FakeTriggerRepository(var armed: Boolean = false) : TriggerRepository {
    override val triggers: Flow<List<BluetoothTrigger>> = MutableStateFlow(emptyList())
    override val handsFreeArmed: Flow<Boolean> = MutableStateFlow(armed)
    override suspend fun findEnabled(address: String) = null
    override suspend fun upsert(trigger: BluetoothTrigger) = Unit
    override suspend fun remove(address: String) = Unit
    override suspend fun setHandsFreeArmed(armed: Boolean) { this.armed = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armed
}

private class TestPermissions(var bluetoothGranted: Boolean = true) : RuntimePermissions {
    override fun state(capability: Capability) = CapabilityState(capability, emptyList(), emptyList())
    override fun isGranted(capability: Capability) =
        if (capability == Capability.BLUETOOTH_TRIGGERS) bluetoothGranted else true
    override fun missingForArming(): List<String> = emptyList()
}

private class TestContainer(
    app: android.app.Application,
    val controller: RecordingSessionController = RecordingSessionController(),
    val triggers: FakeTriggerRepository = FakeTriggerRepository(),
    val permissions: TestPermissions = TestPermissions(),
) : com.agustingigena.jumpvoice.AppContainer(app) {
    override val sessionController: SessionController get() = controller
    override val triggerRepository: TriggerRepository get() = triggers
    override val runtimePermissions: RuntimePermissions get() = permissions
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SessionAndroidComponentsTest {
    private val app: JumpVoiceApplication
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationChannelsAndBuildersHaveExpectedContract() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        SessionNotifications.ensureChannels(context)
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_SESSION))
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_ALERTS))

        val armed = SessionNotifications.armed(context)
        assertEquals(SessionNotifications.CHANNEL_SESSION, armed.channelId)
        assertTrue(armed.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(armed.actions.any { it.title.toString() == context.getString(com.agustingigena.jumpvoice.R.string.action_disarm) })

        val confirm = SessionNotifications.confirmation(
            context,
            BluetoothTrigger("AA:BB:CC:DD:EE:01", "Intercom"),
        )
        assertEquals(SessionNotifications.CHANNEL_ALERTS, confirm.channelId)
        val content = shadowOf(confirm.contentIntent).savedIntent
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            content.getStringExtra(com.agustingigena.jumpvoice.MainActivity.EXTRA_CONFIRM_TRIGGER_ADDRESS),
        )
        assertNotNull(confirm.contentIntent)
    }

    @Test
    fun bootReceiverPostsReminderOnlyWhenArmedAndNeverStartsService() = runTest {
        val controller = RecordingSessionController()
        val triggers = FakeTriggerRepository(armed = true)
        app.container = TestContainer(app, controller = controller, triggers = triggers)
        val receiver = BootCompletedReceiver()
        val intent = Intent(Intent.ACTION_BOOT_COMPLETED)
        receiver.onReceive(app, intent)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, controller.bootCalls)

        val manager = app.getSystemService(NotificationManager::class.java)
        assertNotNull(manager.getNotificationChannel(SessionNotifications.CHANNEL_ALERTS))
        assertTrue(manager.activeNotifications.any { it.id == SessionNotifications.ID_BOOT_REMINDER })
    }

    @Test
    fun triggerReceiverGatesOnPermissionAndForwardsAclAddresses() {
        val controller = RecordingSessionController()
        val permissions = TestPermissions(bluetoothGranted = true)
        app.container = TestContainer(app, controller = controller, permissions = permissions)
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("AA:BB:CC:DD:EE:01")
        val receiver = BluetoothTriggerReceiver()

        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), controller.connected)

        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), controller.disconnected)

        permissions.bluetoothGranted = false
        receiver.onReceive(
            app,
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, device),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, controller.connected.size)
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionAndroidComponentsTest'
```

Esperado: FALLA al compilar porque los componentes Android de sesión no existen.

- [ ] **Paso 3: Crear notificaciones, intención y servicio**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionIntentBus.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SessionIntentBus {
    private val _pendingConfirmation = MutableStateFlow<String?>(null)
    val pendingConfirmation: StateFlow<String?> = _pendingConfirmation.asStateFlow()

    fun openTriggerConfirmation(deviceAddress: String) {
        _pendingConfirmation.value = deviceAddress
    }

    fun consumeConfirmation() {
        _pendingConfirmation.value = null
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionNotifications.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.R

object SessionNotifications {
    const val CHANNEL_SESSION = "session_ongoing"
    const val CHANNEL_ALERTS = "session_alerts"
    const val ID_FOREGROUND = 1001
    const val ID_CONFIRMATION = 1002
    const val ID_SETUP = 1003
    const val ID_BOOT_REMINDER = 1004
    const val ID_STOPPED = 1005

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SESSION,
                context.getString(R.string.notif_channel_session_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                context.getString(R.string.notif_channel_alerts_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    fun armed(context: Context): Notification = base(context, CHANNEL_SESSION)
        .setOngoing(true)
        .setContentTitle(context.getString(R.string.notif_armed_title))
        .setContentText(context.getString(R.string.notif_armed_text))
        .setContentIntent(openApp(context, requestCode = 1))
        .addAction(action(context, R.string.action_disarm, SessionService.ACTION_DISARM, requestCode = 2))
        .build()

    fun active(context: Context, handsFree: Boolean, muted: Boolean, groupId: String?): Notification {
        val text = when {
            muted -> context.getString(R.string.notif_active_text_muted)
            groupId != null -> context.getString(R.string.notif_active_text, groupId.take(8))
            else -> context.getString(R.string.notif_active_text_unknown)
        }
        return base(context, CHANNEL_SESSION)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(context.getString(R.string.notif_active_title))
            .setContentText(text)
            .setContentIntent(openApp(context, requestCode = 1))
            .addAction(
                action(
                    context,
                    if (muted) R.string.action_unmute else R.string.action_mute,
                    SessionService.ACTION_TOGGLE_MUTE,
                    requestCode = 3,
                ),
            )
            .addAction(
                action(context, R.string.action_stop_session, SessionService.ACTION_STOP_SESSION, requestCode = 4),
            )
            .build()
    }

    fun confirmation(context: Context, trigger: BluetoothTrigger): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_confirm_title))
        .setContentText(context.getString(R.string.notif_confirm_text, trigger.deviceName))
        .setContentIntent(openApp(context, requestCode = 5, confirmTriggerAddress = trigger.deviceAddress))
        .addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_notification),
                context.getString(R.string.action_start),
                openApp(context, requestCode = 5, confirmTriggerAddress = trigger.deviceAddress),
            ).build(),
        )
        .build()

    fun setupNeeded(context: Context, trigger: BluetoothTrigger): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_setup_title))
        .setContentText(context.getString(R.string.notif_setup_text, trigger.deviceName))
        .setContentIntent(openApp(context, requestCode = 6))
        .build()

    fun bootReminder(context: Context): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_boot_title))
        .setContentText(context.getString(R.string.notif_boot_text))
        .setContentIntent(openApp(context, requestCode = 7))
        .build()

    fun sessionStopped(context: Context, reason: SessionEndReason): Notification {
        val text = when (reason) {
            SessionEndReason.TRIGGER_DISCONNECTED -> context.getString(R.string.notif_stopped_disconnected)
            SessionEndReason.SCO_LOST -> context.getString(R.string.notif_stopped_sco_lost)
            SessionEndReason.START_FAILED -> context.getString(R.string.notif_stopped_start_failed)
            SessionEndReason.USER_LEFT -> context.getString(R.string.notif_stopped_disconnected)
        }
        return base(context, CHANNEL_ALERTS)
            .setAutoCancel(true)
            .setContentTitle(context.getString(R.string.notif_stopped_title))
            .setContentText(text)
            .setContentIntent(openApp(context, requestCode = 8))
            .build()
    }

    private fun base(context: Context, channel: String): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setOnlyAlertOnce(true)

    private fun action(
        context: Context,
        titleRes: Int,
        action: String,
        requestCode: Int,
    ): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_notification),
            context.getString(titleRes),
            servicePendingIntent(context, action, requestCode),
        ).build()

    private fun servicePendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, SessionService::class.java).setAction(action)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun openApp(
        context: Context,
        requestCode: Int,
        confirmTriggerAddress: String? = null,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        MainActivity.intent(context, confirmTriggerAddress),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionService.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        SessionNotifications.ensureChannels(this)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as JumpVoiceApplication).container
        when (intent?.action) {
            ACTION_SHOW_ARMED -> {
                startForeground(
                    SessionNotifications.ID_FOREGROUND,
                    SessionNotifications.armed(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            }
            ACTION_SHOW_ACTIVE -> {
                val handsFree = intent.getBooleanExtra(EXTRA_HANDS_FREE, false)
                val status = container.sessionController.status.value
                startForeground(
                    SessionNotifications.ID_FOREGROUND,
                    SessionNotifications.active(this, handsFree, status.muted, status.activeGroupId),
                    if (handsFree) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    } else {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    },
                )
            }
            ACTION_STOP_FOREGROUND -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISARM -> scope.launch { container.sessionController.disarm() }
            ACTION_STOP_SESSION -> scope.launch { container.sessionController.stopSession() }
            ACTION_TOGGLE_MUTE -> scope.launch { container.sessionController.toggleMute() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        var running: Boolean = false

        const val ACTION_SHOW_ARMED = "com.agustingigena.jumpvoice.action.SHOW_ARMED"
        const val ACTION_SHOW_ACTIVE = "com.agustingigena.jumpvoice.action.SHOW_ACTIVE"
        const val ACTION_STOP_FOREGROUND = "com.agustingigena.jumpvoice.action.STOP_FOREGROUND"
        const val ACTION_DISARM = "com.agustingigena.jumpvoice.action.DISARM"
        const val ACTION_STOP_SESSION = "com.agustingigena.jumpvoice.action.STOP_SESSION"
        const val ACTION_TOGGLE_MUTE = "com.agustingigena.jumpvoice.action.TOGGLE_MUTE"
        const val EXTRA_HANDS_FREE = "hands_free"
    }
}
```

- [ ] **Paso 4: Crear receptores, puertos Android, contenedor y aplicación**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/BootCompletedReceiver.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as JumpVoiceApplication
        val pending = goAsync()
        app.container.scope.launch {
            try {
                app.container.sessionController.onBootCompleted()
            } finally {
                pending?.finish()
            }
        }
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/BluetoothTriggerReceiver.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.agustingigena.jumpvoice.JumpVoiceApplication
import kotlinx.coroutines.launch

class BluetoothTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED && action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        val app = context.applicationContext as JumpVoiceApplication
        val container = app.container
        if (!container.runtimePermissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) return
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val address = try { device.address } catch (_: SecurityException) { return } ?: return
        val pending = goAsync()
        container.scope.launch {
            try {
                if (action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                    container.sessionController.onTriggerConnected(address)
                } else {
                    container.sessionController.onTriggerDisconnected(address)
                }
            } finally {
                pending?.finish()
            }
        }
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import com.agustingigena.jumpvoice.data.BluetoothTrigger
import com.agustingigena.jumpvoice.transport.TransportAdapter
import com.agustingigena.jumpvoice.transport.ble.AndroidBleL2capFacade
import com.agustingigena.jumpvoice.transport.ble.BleL2capTransport
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class AndroidServiceControl(private val context: Context) : ServiceControl {
    override val running: Boolean get() = SessionService.running

    override fun showArmed() = send(SessionService.ACTION_SHOW_ARMED)

    override fun showActive(handsFree: Boolean) = send(SessionService.ACTION_SHOW_ACTIVE, handsFree)

    override fun stop() {
        context.stopService(Intent(context, SessionService::class.java))
    }

    private fun send(action: String, handsFree: Boolean = false) {
        val intent = Intent(context, SessionService::class.java)
            .setAction(action)
            .putExtra(SessionService.EXTRA_HANDS_FREE, handsFree)
        if (SessionService.running) context.startService(intent) else context.startForegroundService(intent)
    }
}

class AndroidNotificationSink(private val context: Context) : NotificationSink {
    private val manager = context.getSystemService(android.app.NotificationManager::class.java)

    override fun postConfirmation(trigger: BluetoothTrigger) {
        manager.notify(SessionNotifications.ID_CONFIRMATION, SessionNotifications.confirmation(context, trigger))
    }

    override fun cancelConfirmation(address: String) {
        manager.cancel(SessionNotifications.ID_CONFIRMATION)
    }

    override fun postSetupNeeded(trigger: BluetoothTrigger) {
        manager.notify(SessionNotifications.ID_SETUP, SessionNotifications.setupNeeded(context, trigger))
    }

    override fun postSessionStopped(reason: SessionEndReason) {
        manager.notify(SessionNotifications.ID_STOPPED, SessionNotifications.sessionStopped(context, reason))
    }

    override fun postBootReminder() {
        manager.notify(SessionNotifications.ID_BOOT_REMINDER, SessionNotifications.bootReminder(context))
    }
}

interface PairedDeviceSource {
    fun bondedDevices(): List<Pair<String, String>>
}

class AndroidPairedDeviceSource(
    private val context: Context,
    private val permissions: RuntimePermissions,
) : PairedDeviceSource {
    override fun bondedDevices(): List<Pair<String, String>> {
        if (!permissions.isGranted(Capability.BLUETOOTH_TRIGGERS)) return emptyList()
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
            adapter.bondedDevices.map { it.address to (it.name ?: it.address) }.sortedBy { it.second }
        } catch (_: SecurityException) {
            emptyList()
        }
    }
}

class AndroidTransportFactory(
    private val app: Application,
    private val scope: CoroutineScope,
) : TransportFactory {
    override fun create(kind: LinkKind): TransportAdapter? = when (kind) {
        LinkKind.WIFI_DIRECT -> WifiDirectTransport(
            facade = AndroidWifiP2pFacade(app),
            socketFactory = AndroidP2pSocketFactory,
            scope = scope,
            locationEnabled = { app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true },
            ioDispatcher = Dispatchers.IO,
        )
        LinkKind.BLE_L2CAP -> BleL2capTransport(
            facade = AndroidBleL2capFacade(app),
            scope = scope,
            ioDispatcher = Dispatchers.IO,
        )
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/AppContainer.kt`:

```kotlin
package com.agustingigena.jumpvoice

import android.app.Application
import com.agustingigena.jumpvoice.core.generateInvite
import com.agustingigena.jumpvoice.data.DataStoreTriggerRepository
import com.agustingigena.jumpvoice.data.DefaultGroupProvider
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.SettingsStore
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.AndroidAudioPlatform
import com.agustingigena.jumpvoice.session.AndroidNotificationSink
import com.agustingigena.jumpvoice.session.AndroidPairedDeviceSource
import com.agustingigena.jumpvoice.session.AndroidRuntimePermissions
import com.agustingigena.jumpvoice.session.AndroidServiceControl
import com.agustingigena.jumpvoice.session.AndroidTransportFactory
import com.agustingigena.jumpvoice.session.AudioRoute
import com.agustingigena.jumpvoice.session.AudioRouteFactory
import com.agustingigena.jumpvoice.session.NotificationSink
import com.agustingigena.jumpvoice.session.PairedDeviceSource
import com.agustingigena.jumpvoice.session.RuntimePermissions
import com.agustingigena.jumpvoice.session.ServiceControl
import com.agustingigena.jumpvoice.session.SessionController
import com.agustingigena.jumpvoice.session.SessionCoordinator
import com.agustingigena.jumpvoice.session.SessionCoreFactory
import com.agustingigena.jumpvoice.session.SessionIntentBus
import com.agustingigena.jumpvoice.session.SessionPreferences
import com.agustingigena.jumpvoice.session.SessionSettingsSource
import com.agustingigena.jumpvoice.session.TransportFactory
import com.agustingigena.jumpvoice.session.UniffiSessionCoreFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

open class AppContainer(
    protected val app: Application,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val intentBus = SessionIntentBus()

    open val settingsStore: SettingsStore by lazy { SettingsStore(app) }
    open val triggerRepository: TriggerRepository by lazy { DataStoreTriggerRepository.create(app) }
    open val runtimePermissions: RuntimePermissions by lazy { AndroidRuntimePermissions(app) }
    open val serviceControl: ServiceControl by lazy { AndroidServiceControl(app) }
    open val notificationSink: NotificationSink by lazy { AndroidNotificationSink(app) }
    open val audioRoute: AudioRoute by lazy { AudioRouteFactory(AndroidAudioPlatform(app)).create() }
    open val coreFactory: SessionCoreFactory by lazy { UniffiSessionCoreFactory() }
    open val pairedDeviceSource: PairedDeviceSource by lazy { AndroidPairedDeviceSource(app, runtimePermissions) }
    open val transportFactory: TransportFactory by lazy { AndroidTransportFactory(app, scope) }
    open val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO

    open val groupProvider: GroupProvider by lazy {
        DefaultGroupProvider(
            readCurrent = {
                val settings = settingsStore.settings.first()
                val groupId = settings.groupId
                val inviteCode = settings.inviteCode
                if (groupId != null && inviteCode != null) SavedGroup(groupId, inviteCode) else null
            },
            saveGroup = { group -> settingsStore.saveGroup(group.inviteCode, group.groupId) },
            generateInvite = { generateInvite() },
        )
    }

    open val settingsSource: SessionSettingsSource by lazy {
        object : SessionSettingsSource {
            override suspend fun current(): SessionPreferences {
                val settings = settingsStore.settings.first()
                return SessionPreferences(settings.displayName, settings.preset, settings.bufferMs)
            }
        }
    }

    open val sessionController: SessionController by lazy {
        SessionCoordinator(
            scope = scope,
            ioDispatcher = ioDispatcher,
            triggerRepository = triggerRepository,
            groupProvider = groupProvider,
            settingsSource = settingsSource,
            coreFactory = coreFactory,
            audioRoute = audioRoute,
            serviceControl = serviceControl,
            notifications = notificationSink,
            runtimePermissions = runtimePermissions,
            transportFactory = transportFactory,
        )
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/JumpVoiceApplication.kt`:

```kotlin
package com.agustingigena.jumpvoice

import android.app.Application
import com.agustingigena.jumpvoice.session.SessionNotifications

open class JumpVoiceApplication : Application() {
    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        SessionNotifications.ensureChannels(this)
        container = createContainer()
    }

    protected open fun createContainer(): AppContainer = AppContainer(this)
}
```

- [ ] **Paso 5: Registrar componentes y manejar intención visible**

En `android/app/src/main/AndroidManifest.xml`:

- En `<application>` agregar `android:name=".JumpVoiceApplication"`.
- Antes de `</application>` agregar:

```xml
<service
    android:name=".session.SessionService"
    android:exported="false"
    android:foregroundServiceType="microphone|connectedDevice" />

<receiver
    android:name=".session.BluetoothTriggerReceiver"
    android:exported="false">
    <intent-filter>
        <action android:name="android.bluetooth.device.action.ACL_CONNECTED" />
        <action android:name="android.bluetooth.device.action.ACL_DISCONNECTED" />
    </intent-filter>
</receiver>

<receiver
    android:name=".session.BootCompletedReceiver"
    android:exported="false">
    <intent-filter>
        <action android:name="android.intent.action.BOOT_COMPLETED" />
    </intent-filter>
</receiver>
```

Actualizar `MainActivity.kt`:

```kotlin
package com.agustingigena.jumpvoice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.agustingigena.jumpvoice.ui.JumpVoiceApp
import com.agustingigena.jumpvoice.ui.JumpVoiceTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            JumpVoiceTheme {
                JumpVoiceApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            (application as JumpVoiceApplication).container.sessionController.onAppVisible()
        }
    }

    private fun handleIntent(intent: Intent?) {
        val address = intent?.getStringExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS) ?: return
        (application as JumpVoiceApplication).container.intentBus.openTriggerConfirmation(address)
        intent.removeExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS)
    }

    companion object {
        const val EXTRA_CONFIRM_TRIGGER_ADDRESS = "com.agustingigena.jumpvoice.CONFIRM_TRIGGER_ADDRESS"

        fun intent(context: Context, confirmTriggerAddress: String? = null): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (confirmTriggerAddress != null) {
                    putExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS, confirmTriggerAddress)
                }
            }
    }
}
```

Agregar strings de notificación a `values/strings.xml` y sus equivalentes a `values-es/strings.xml` (claves exactas): `notif_channel_session_name`, `notif_channel_alerts_name`, `notif_armed_title`, `notif_armed_text`, `notif_active_title`, `notif_active_text` (`%1$s`), `notif_active_text_unknown`, `notif_active_text_muted`, `notif_confirm_title`, `notif_confirm_text` (`%1$s`), `notif_setup_title`, `notif_setup_text` (`%1$s`), `notif_boot_title`, `notif_boot_text`, `notif_stopped_title`, `notif_stopped_disconnected`, `notif_stopped_sco_lost`, `notif_stopped_start_failed`, `action_disarm`, `action_stop_session`, `action_mute`, `action_unmute`, `action_start`. Valores ingleses: "JumpVoice armed", "Waiting for the Bluetooth intercom", "Session active", "Connected: %1$s", "Session active", "Microphone muted", "Start JumpVoice?", "%1$s connected. Tap to start the session.", "Group setup needed", "Open JumpVoice to choose a group for %1$s.", "Re-arm JumpVoice hands-free", "Open JumpVoice once to re-arm hands-free mode after reboot.", "Session stopped", "Bluetooth intercom disconnected. Microphone muted.", "Bluetooth audio lost. Microphone muted.", "Could not start the session. Check the Bluetooth intercom.", "Disarm", "Stop session", "Mute", "Unmute", "Start". Traducir a español en `values-es` (por ejemplo "JumpVoice armado", "Esperando el intercomunicador Bluetooth", "Sesión activa", "Conectado: %1$s", "Micrófono silenciado", "¿Iniciar JumpVoice?", "%1$s conectado. Tocá para iniciar la sesión.", "Falta configurar el grupo", "Abrí JumpVoice para elegir un grupo para %1$s.", "Rearmar JumpVoice manos libres", "Abrí JumpVoice una vez para rearmar el modo manos libres tras reiniciar.", "Sesión detenida", "El intercomunicador Bluetooth se desconectó. Micrófono silenciado.", "Se perdió el audio Bluetooth. Micrófono silenciado.", "No se pudo iniciar la sesión. Revisá el intercomunicador Bluetooth.", "Desarmar", "Detener sesión", "Silenciar", "Activar micrófono", "Iniciar").

Agregar `android/app/src/main/res/drawable/ic_notification.xml`:

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M12,14a3,3 0,0 0,3 -3V5a3,3 0,0 0,-6 0v6a3,3 0,0 0,3 3zM19,11h-2a5,5 0,0 1,-10 0H5a7,7 0,0 0,6 6.92V21h2v-3.08A7,7 0,0 0,19 11z" />
</vector>
```

- [ ] **Paso 6: Ejecutar el test y verificar que pasa**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionAndroidComponentsTest'
```

Esperado: `BUILD SUCCESSFUL`, 3 tests en verde.

- [ ] **Paso 7: Commit de Tarea 8**

```bash
git add android/app/src/main/AndroidManifest.xml android/app/src/main/res android/app/src/main/java/com/agustingigena/jumpvoice/AppContainer.kt android/app/src/main/java/com/agustingigena/jumpvoice/JumpVoiceApplication.kt android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt android/app/src/main/java/com/agustingigena/jumpvoice/session android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionAndroidComponentsTest.kt
git commit -m "feat(android): add foreground session service, notifications and trigger receivers"
```

### Tarea 9: UI Compose de permisos, controles de sesión y disparadores Bluetooth

**Archivos:**
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModel.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/PermissionsPanel.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/TriggersScreen.kt`
- Modificar: `android/app/src/main/res/values/strings.xml` y `values-es/strings.xml`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt`

**Interfaces:**
- Consume: `SessionController`, `ArmResult`, `ConfirmResult`, `TriggerRepository`, `RuntimePermissions`, `PairedDeviceSource`, `SessionIntentBus`, `SettingsStore`, `AudioPreset`.
- Produce: `AppState` ampliado con `session: SessionStatus`, `triggers: List<BluetoothTrigger>`, `bondedDevices: List<Pair<String, String>>`, `permissions: List<CapabilityState>`, `armMissingPermissions: List<String>`, `audioCaptureEnabled: Boolean`, `handsFreeArmed: Boolean`, `tapConfirmationAddress: String?`; métodos `refreshPermissions`, `refreshBondedDevices`, `armHandsFree`, `disarm`, `startSession`, `stopSession`, `toggleMute`, `acceptPendingConfirmation`, `upsertTrigger`, `removeTrigger`; composables `PermissionsPanel`, `SessionControls`, `TriggersScreen`.

Reglas que los tests/UI fijan:
- Si falta un permiso, `PermissionsPanel` muestra el texto de capacidad desactivada y un botón para solicitar los permisos faltantes; no hay fallo silencioso.
- El switch de manos libres pide confirmación explícita (notificación persistente y coste de batería) antes de llamar `armHandsFree`; si faltan permisos de armado, primero los solicita.
- Guardar un disparador habilitado en modo `HANDS_FREE` arma el servicio manos libres desde la UI visible; en modo notificación solo persiste la configuración.
- Tocar una notificación de confirmación deja `tapConfirmationAddress` en el bus; cuando existe permiso de micrófono, la app llama `confirmTrigger` automáticamente (iniciando la sesión). Si falta micrófono, permanece pendiente y `PermissionsPanel` pide otorgarlo.
- La pantalla de disparadores lista dispositivos emparejados, permite habilitar, elegir `JOIN_LAST_GROUP`/`CREATE_NEW_GROUP`, elegir modo de autoarranque, guardar y quitar; para unirse muestra el grupo guardado actual o advierte que falta un grupo (no crea uno en silencio).
- `MainActivity` y la UI usan recursos en inglés y español; no hay literales de UI en Kotlin.

- [ ] **Paso 1: Escribir el test del ViewModel**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.agustingigena.jumpvoice.AppContainer
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.PairedDeviceSource
import com.agustingigena.jumpvoice.session.RuntimePermissions
import com.agustingigena.jumpvoice.session.SessionController
import com.agustingigena.jumpvoice.session.SessionStatus
import com.agustingigena.jumpvoice.session.TriggerAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class UiFakeController : SessionController {
    val statusFlow = MutableStateFlow(SessionStatus())
    override val status: StateFlow<SessionStatus> = statusFlow
    val calls = mutableListOf<String>()
    var armResult: ArmResult = ArmResult.Armed
    var confirmResult: ConfirmResult = ConfirmResult.STARTED
    override suspend fun onAppVisible() { calls += "visible" }
    override suspend fun armHandsFree(): ArmResult { calls += "arm"; return armResult }
    override suspend fun disarm() { calls += "disarm" }
    override suspend fun onTriggerConnected(address: String) = Unit
    override suspend fun onTriggerDisconnected(address: String) = Unit
    override suspend fun confirmTrigger(address: String): ConfirmResult { calls += "confirm:$address"; return confirmResult }
    override suspend fun startManualSession(): Boolean = true
    override suspend fun stopSession() { calls += "stop" }
    override suspend fun setMuted(muted: Boolean) = Unit
    override suspend fun toggleMute() = Unit
    override suspend fun onScoLost() = Unit
    override suspend fun onBootCompleted() = Unit
}

private class UiFakeTriggers : TriggerRepository {
    val triggersFlow = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armedFlow = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = triggersFlow
    override val handsFreeArmed: Flow<Boolean> get() = armedFlow
    override suspend fun findEnabled(address: String) = null
    override suspend fun upsert(trigger: BluetoothTrigger) {
        triggersFlow.value = triggersFlow.value.filterNot { it.deviceAddress == trigger.deviceAddress } + trigger
    }
    override suspend fun remove(address: String) {
        triggersFlow.value = triggersFlow.value.filterNot { it.deviceAddress == address }
    }
    override suspend fun setHandsFreeArmed(armed: Boolean) { armedFlow.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armedFlow.value
}

private class UiFakePermissions : RuntimePermissions {
    var missingArm = emptyList<String>()
    var audioGranted = true
    override fun state(capability: Capability): CapabilityState {
        val required = if (capability == Capability.AUDIO_CAPTURE) listOf(android.Manifest.permission.RECORD_AUDIO) else emptyList()
        val missing = if (capability == Capability.AUDIO_CAPTURE && !audioGranted) required else emptyList()
        return CapabilityState(capability, required, missing)
    }
    override fun isGranted(capability: Capability): Boolean =
        if (capability == Capability.AUDIO_CAPTURE) audioGranted else true
    override fun missingForArming(): List<String> = missingArm
}

private class UiFakePaired : PairedDeviceSource {
    override fun bondedDevices() = listOf("AA:BB:CC:DD:EE:01" to "Intercom")
}

private class UiTestContainer(
    app: Application,
    val controller: UiFakeController,
    val triggers: UiFakeTriggers,
    val permissions: UiFakePermissions,
) : AppContainer(app) {
    override val sessionController: SessionController get() = controller
    override val triggerRepository: TriggerRepository get() = triggers
    override val runtimePermissions: RuntimePermissions get() = permissions
    override val pairedDeviceSource: PairedDeviceSource = UiFakePaired()
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class JumpVoiceViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun savingHandsFreeTriggerArmsServiceAndStoresTrigger() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        val triggers = UiFakeTriggers()
        val permissions = UiFakePermissions()
        app.container = UiTestContainer(app, controller, triggers, permissions)
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        val trigger = BluetoothTrigger(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Intercom",
            action = TriggerAction.JOIN_LAST_GROUP,
            autoStartMode = AutoStartMode.HANDS_FREE,
        )
        viewModel.upsertTrigger(trigger)
        advanceUntilIdle()

        assertEquals(listOf("arm"), controller.calls)
        assertEquals(listOf(trigger), viewModel.state.value.triggers)
    }

    @Test
    fun permissionStateAndArmingMissingPermissionsAreExposed() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val permissions = UiFakePermissions().apply {
            audioGranted = false
            missingArm = listOf("android.permission.BLUETOOTH_CONNECT")
        }
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()

        viewModel.refreshPermissions()
        advanceUntilIdle()

        assertEquals(listOf("android.permission.BLUETOOTH_CONNECT"), viewModel.state.value.armMissingPermissions)
        assertEquals(5, viewModel.state.value.permissions.size)
        assertTrue(viewModel.state.value.permissions.any { !it.enabled })
    }

    @Test
    fun pendingNotificationTapStartsConfirmationOnlyWhenTapAddressExists() = runTest {
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val controller = UiFakeController()
        val container = UiTestContainer(app, controller, UiFakeTriggers(), UiFakePermissions())
        app.container = container
        val viewModel = JumpVoiceViewModel(app)
        advanceUntilIdle()
        container.intentBus.openTriggerConfirmation("AA:BB:CC:DD:EE:01")
        advanceUntilIdle()

        viewModel.acceptPendingConfirmation()
        advanceUntilIdle()

        assertEquals(listOf("confirm:AA:BB:CC:DD:EE:01"), controller.calls)
        assertEquals(null, viewModel.state.value.tapConfirmationAddress)
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.JumpVoiceViewModelTest'
```

Esperado: FALLA al compilar porque `JumpVoiceViewModel` aún no expone los métodos/estado nuevos.

- [ ] **Paso 3: Ampliar `JumpVoiceViewModel`**

Reescribir `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModel.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.SessionPhase
import com.agustingigena.jumpvoice.session.SessionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppState(
    val loading: Boolean = true,
    val onboarded: Boolean = false,
    val displayName: String = "",
    val preset: AudioPreset = AudioPreset.BALANCED,
    val bufferMs: Int = 20,
    val groupId: String? = null,
    val inviteCode: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val session: SessionStatus = SessionStatus(),
    val triggers: List<BluetoothTrigger> = emptyList(),
    val bondedDevices: List<Pair<String, String>> = emptyList(),
    val permissions: List<CapabilityState> = emptyList(),
    val armMissingPermissions: List<String> = emptyList(),
    val audioCaptureEnabled: Boolean = false,
    val handsFreeArmed: Boolean = false,
    val tapConfirmationAddress: String? = null,
)

class JumpVoiceViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as JumpVoiceApplication).container
    private val store = container.settingsStore
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.settingsStore.settings.collect { stored ->
                _state.update {
                    it.copy(
                        loading = false,
                        onboarded = stored.onboarded,
                        displayName = stored.displayName,
                        preset = stored.preset,
                        bufferMs = stored.bufferMs,
                        groupId = stored.groupId,
                        inviteCode = stored.inviteCode,
                    )
                }
            }
        }
        viewModelScope.launch {
            container.sessionController.status.collect { status -> _state.update { it.copy(session = status) } }
        }
        viewModelScope.launch {
            container.triggerRepository.triggers.collect { triggers -> _state.update { it.copy(triggers = triggers) } }
        }
        viewModelScope.launch {
            container.triggerRepository.handsFreeArmed.collect { armed -> _state.update { it.copy(handsFreeArmed = armed) } }
        }
        viewModelScope.launch {
            container.intentBus.pendingConfirmation.collect { address ->
                _state.update { it.copy(tapConfirmationAddress = address) }
            }
        }
        refreshPermissions()
    }

    fun completeOnboarding(name: String, preset: AudioPreset) {
        val trimmedName = name.trim()
        viewModelScope.launch {
            store.saveOnboarding(trimmedName, preset)
            _state.update { it.copy(onboarded = true, displayName = trimmedName, preset = preset) }
        }
    }

    fun setPreset(preset: AudioPreset) {
        viewModelScope.launch {
            store.setPreset(preset)
            _state.update { it.copy(preset = preset) }
        }
    }

    fun setBufferMs(bufferMs: Int) {
        viewModelScope.launch {
            store.setBufferMs(bufferMs)
            _state.update { it.copy(bufferMs = bufferMs) }
        }
    }

    fun clearMessages() = _state.update { it.copy(error = null, notice = null) }

    fun refreshPermissions() {
        val states = Capability.entries.map { container.runtimePermissions.state(it) }
        _state.update {
            it.copy(
                permissions = states,
                armMissingPermissions = container.runtimePermissions.missingForArming(),
                audioCaptureEnabled = states.firstOrNull { state -> state.capability == Capability.AUDIO_CAPTURE }?.enabled == true,
            )
        }
    }

    fun refreshBondedDevices() {
        viewModelScope.launch {
            val devices = withContext(Dispatchers.IO) { container.pairedDeviceSource.bondedDevices() }
            _state.update { it.copy(bondedDevices = devices) }
        }
    }

    fun armHandsFree() {
        viewModelScope.launch {
            when (val result = container.sessionController.armHandsFree()) {
                ArmResult.Armed -> refreshPermissions()
                is ArmResult.MissingPermissions -> {
                    refreshPermissions()
                    _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_arm_permissions)) }
                }
            }
        }
    }

    fun disarm() {
        viewModelScope.launch { container.sessionController.disarm() }
    }

    fun startSession() {
        viewModelScope.launch {
            if (!container.sessionController.startManualSession()) {
                _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_session_start)) }
            }
        }
    }

    fun stopSession() {
        viewModelScope.launch { container.sessionController.stopSession() }
    }

    fun toggleMute() {
        viewModelScope.launch { container.sessionController.toggleMute() }
    }

    fun acceptPendingConfirmation() {
        val address = _state.value.tapConfirmationAddress ?: return
        if (!_state.value.audioCaptureEnabled) return
        viewModelScope.launch {
            when (container.sessionController.confirmTrigger(address)) {
                ConfirmResult.STARTED -> container.intentBus.consumeConfirmation()
                ConfirmResult.MISSING_MICROPHONE -> refreshPermissions()
                ConfirmResult.TRIGGER_UNAVAILABLE -> {
                    container.intentBus.consumeConfirmation()
                    _state.update { it.copy(error = getApplication<Application>().getString(R.string.error_trigger_unavailable)) }
                }
            }
        }
    }

    fun upsertTrigger(trigger: BluetoothTrigger) {
        viewModelScope.launch {
            container.triggerRepository.upsert(trigger)
            if (trigger.enabled && trigger.autoStartMode == AutoStartMode.HANDS_FREE) {
                armHandsFree()
            }
        }
    }

    fun removeTrigger(address: String) {
        viewModelScope.launch { container.triggerRepository.remove(address) }
    }

    fun createGroup() {
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            try {
                val info = withContext(Dispatchers.IO) { com.agustingigena.jumpvoice.core.generateInvite() }
                store.saveGroup(info.code, info.groupId)
                _state.update {
                    it.copy(
                        groupId = info.groupId,
                        inviteCode = info.code,
                        notice = getApplication<Application>().getString(R.string.group_created),
                    )
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(error = getApplication<Application>().getString(R.string.error_random))
                }
            }
        }
    }

    fun joinGroup(code: String) {
        viewModelScope.launch {
            _state.update { it.copy(error = null, notice = null) }
            try {
                val info = withContext(Dispatchers.IO) { com.agustingigena.jumpvoice.core.parseInvite(code) }
                store.saveGroup(info.code, info.groupId)
                _state.update { it.copy(groupId = info.groupId, inviteCode = info.code) }
            } catch (_: Exception) {
                _state.update {
                    it.copy(error = getApplication<Application>().getString(R.string.error_invalid_invite))
                }
            }
        }
    }

    fun leaveGroup() {
        viewModelScope.launch {
            store.clearGroup()
            _state.update { it.copy(groupId = null, inviteCode = null, error = null, notice = null) }
        }
    }
}
```

- [ ] **Paso 4: Crear panel de permisos, controles de sesión y pantalla de disparadores**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/PermissionsPanel.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.CapabilityState

internal fun capabilityMessage(capability: Capability): Int = when (capability) {
    Capability.AUDIO_CAPTURE -> R.string.permission_audio_disabled
    Capability.BLUETOOTH_TRIGGERS -> R.string.permission_bluetooth_triggers_disabled
    Capability.BLE_L2CAP -> R.string.permission_ble_disabled
    Capability.WIFI_DIRECT -> R.string.permission_wifi_direct_disabled
    Capability.NOTIFICATIONS -> R.string.permission_notifications_disabled
}

@Composable
fun PermissionsPanel(
    permissions: List<CapabilityState>,
    onRequest: (List<String>) -> Unit,
) {
    val disabled = permissions.filterNot { it.enabled }
    if (disabled.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(R.string.permissions_title), style = MaterialTheme.typography.titleMedium)
            disabled.forEach { state ->
                Text(
                    text = stringResource(capabilityMessage(state.capability)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { onRequest(state.missing.distinct()) }) {
                    Text(stringResource(R.string.grant_permission))
                }
            }
        }
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.SessionPhase

@Composable
fun SessionControls(
    state: AppState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onToggleMute: () -> Unit,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    var showExplanation by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(
                    when (state.session.phase) {
                        SessionPhase.DISARMED -> R.string.session_phase_disarmed
                        SessionPhase.ARMED -> R.string.session_phase_armed
                        SessionPhase.ACTIVE -> R.string.session_phase_active
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            state.session.activeGroupId?.let { groupId ->
                Text(
                    text = stringResource(R.string.active_group, groupId.take(8)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (state.session.phase == SessionPhase.ACTIVE) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onToggleMute) {
                        Text(stringResource(if (state.session.muted) R.string.unmute_microphone else R.string.mute_microphone))
                    }
                    Button(onClick = onStop) {
                        Text(stringResource(R.string.stop_session))
                    }
                }
            } else if (state.session.phase == SessionPhase.DISARMED && state.inviteCode != null) {
                Button(onClick = onStart, enabled = state.audioCaptureEnabled) {
                    Text(stringResource(R.string.start_session))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.hands_free_arm_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.hands_free_arm_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.handsFreeArmed,
                    onCheckedChange = { checked ->
                        if (!checked) {
                            onDisarm()
                        } else if (state.armMissingPermissions.isNotEmpty()) {
                            onRequestPermissions(state.armMissingPermissions)
                        } else {
                            showExplanation = true
                        }
                    },
                )
            }
            if (state.armMissingPermissions.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.arm_missing_permissions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    if (showExplanation) {
        AlertDialog(
            onDismissRequest = { showExplanation = false },
            title = { Text(stringResource(R.string.hands_free_explain_title)) },
            text = { Text(stringResource(R.string.hands_free_explain_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showExplanation = false
                    onArm()
                }) {
                    Text(stringResource(R.string.continue_label))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExplanation = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/TriggersScreen.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.TriggerAction

@Composable
fun TriggersScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    LaunchedEffect(Unit) { viewModel.refreshBondedDevices() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.triggers_title)) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.triggers_explanation),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.bondedDevices.isEmpty()) {
                Text(
                    text = stringResource(R.string.triggers_permission_needed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                val bluetooth = state.permissions.firstOrNull { it.capability == com.agustingigena.jumpvoice.session.Capability.BLUETOOTH_TRIGGERS }
                if (bluetooth != null && !bluetooth.enabled) {
                    TextButton(onClick = { onRequestPermissions(bluetooth.missing) }) {
                        Text(stringResource(R.string.grant_permission))
                    }
                }
            }
            state.bondedDevices.forEach { (address, name) ->
                val existing = state.triggers.firstOrNull { it.deviceAddress.equals(address, ignoreCase = true) }
                TriggerEditor(
                    address = address,
                    name = name,
                    initial = existing,
                    currentGroupId = state.groupId,
                    onSave = { trigger -> viewModel.upsertTrigger(trigger) },
                    onRemove = { viewModel.removeTrigger(address) },
                )
            }
        }
    }
}

@Composable
private fun TriggerEditor(
    address: String,
    name: String,
    initial: BluetoothTrigger?,
    currentGroupId: String?,
    onSave: (BluetoothTrigger) -> Unit,
    onRemove: () -> Unit,
) {
    var enabled by rememberSaveable(address, initial) { mutableStateOf(initial?.enabled ?: false) }
    var action by rememberSaveable(address, initial) { mutableStateOf(initial?.action ?: TriggerAction.JOIN_LAST_GROUP) }
    var mode by rememberSaveable(address, initial) { mutableStateOf(initial?.autoStartMode ?: AutoStartMode.NOTIFICATION_CONFIRMATION) }
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.trigger_enabled), modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = action == TriggerAction.JOIN_LAST_GROUP, onClick = { action = TriggerAction.JOIN_LAST_GROUP })
                Text(stringResource(R.string.trigger_action_join))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = action == TriggerAction.CREATE_NEW_GROUP, onClick = { action = TriggerAction.CREATE_NEW_GROUP })
                Text(stringResource(R.string.trigger_action_create))
            }
            if (action == TriggerAction.JOIN_LAST_GROUP) {
                Text(
                    text = if (currentGroupId != null) {
                        stringResource(R.string.trigger_join_group_current, currentGroupId.take(8))
                    } else {
                        stringResource(R.string.trigger_join_needs_group)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = mode == AutoStartMode.NOTIFICATION_CONFIRMATION,
                    onClick = { mode = AutoStartMode.NOTIFICATION_CONFIRMATION },
                )
                Text(stringResource(R.string.trigger_mode_notification))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = mode == AutoStartMode.HANDS_FREE, onClick = { mode = AutoStartMode.HANDS_FREE })
                Text(stringResource(R.string.trigger_mode_hands_free))
            }
            Row {
                Button(onClick = {
                    onSave(
                        BluetoothTrigger(
                            deviceAddress = address,
                            deviceName = name,
                            enabled = enabled,
                            action = action,
                            targetGroupId = currentGroupId,
                            autoStartMode = mode,
                        ),
                    )
                }) { Text(stringResource(R.string.trigger_save)) }
                if (initial != null) {
                    TextButton(onClick = onRemove) { Text(stringResource(R.string.trigger_remove)) }
                }
            }
        }
    }
}
```

- [ ] **Paso 5: Integrar en `JumpVoiceApp`**

Modificar `JumpVoiceApp.kt` de forma mínima y exacta:

1. En `JumpVoiceApp(viewModel)` crear el launcher de permisos y el efecto de confirmación:
```kotlin
val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions(),
) { viewModel.refreshPermissions() }
val requestPermissions: (List<String>) -> Unit = { permissions ->
    permissionLauncher.launch(permissions.distinct().toTypedArray())
}
LaunchedEffect(Unit) { viewModel.refreshPermissions() }
LaunchedEffect(state.tapConfirmationAddress, state.audioCaptureEnabled) {
    if (state.tapConfirmationAddress != null && state.audioCaptureEnabled) {
        viewModel.acceptPendingConfirmation()
    }
}
```
2. Añadir `var showTriggers by rememberSaveable { mutableStateOf(false) }` y una rama `showTriggers -> TriggersScreen(state, viewModel, onBack = { showTriggers = false }, onRequestPermissions = requestPermissions)`.
3. En `HomeScreen` agregar, después del título de estado:
```kotlin
SessionControls(
    state = state,
    onStart = viewModel::startSession,
    onStop = viewModel::stopSession,
    onToggleMute = viewModel::toggleMute,
    onArm = viewModel::armHandsFree,
    onDisarm = viewModel::disarm,
    onRequestPermissions = requestPermissions,
)
Spacer(Modifier.height(12.dp))
PermissionsPanel(state.permissions, requestPermissions)
```
4. En `SettingsScreen` agregar un botón `TextButton(onClick = { showTriggers = true }) { Text(stringResource(R.string.settings_triggers)) }` y `PermissionsPanel(state.permissions, requestPermissions)`; pasar `requestPermissions` y `onOpenTriggers` por parámetros (no usar variables globales).

Agregar strings nuevas (claves exactas) a `values/` y `values-es/`:
`permissions_title`, `grant_permission`, `permission_audio_disabled`, `permission_bluetooth_triggers_disabled`, `permission_ble_disabled`, `permission_wifi_direct_disabled`, `permission_notifications_disabled`, `session_phase_disarmed`, `session_phase_armed`, `session_phase_active`, `active_group` (`%1$s`), `start_session`, `stop_session`, `mute_microphone`, `unmute_microphone`, `hands_free_arm_title`, `hands_free_arm_description`, `hands_free_explain_title`, `hands_free_explain_body`, `arm_missing_permissions`, `triggers_title`, `triggers_explanation`, `trigger_enabled`, `trigger_action_join`, `trigger_action_create`, `trigger_mode_notification`, `trigger_mode_hands_free`, `trigger_join_group_current` (`%1$s`), `trigger_join_needs_group`, `trigger_save`, `trigger_remove`, `triggers_permission_needed`, `settings_triggers`, `cancel`, `error_arm_permissions`, `error_session_start`, `error_trigger_unavailable`. Usar mensajes claros por capacidad (por ejemplo, en inglés: “Microphone denied: sessions cannot start.”, “Bluetooth permission denied: Bluetooth triggers and BLE links are disabled.”, “Wi-Fi permission denied: Wi-Fi Direct links are disabled.”, “Notifications denied: confirmation and reboot reminders will not be shown.”) y sus traducciones al español.

- [ ] **Paso 6: Ejecutar el test y verificar que pasa**

```bash
cd android && gradle :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.JumpVoiceViewModelTest'
```

Esperado: `BUILD SUCCESSFUL`, 3 tests en verde (con el fake de micrófono otorgado en el test de confirmación).

- [ ] **Paso 7: Commit de Tarea 9**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/ui android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt
git commit -m "feat(android): add session controls, permission explanations and trigger settings UI"
```

### Tarea 10: Pruebas instrumentadas de emulador y CI de unidad/emulador

**Archivos:**
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/PermissionsInstrumentedTest.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/SessionServiceInstrumentedTest.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/core/UniffiSessionSmokeTest.kt`
- Modificar: `.github/workflows/ci.yml`
- Crear: `.github/workflows/android-emulator.yml`

**Interfaces:**
- Consume: `JumpVoiceApplication`, `AppContainer` (propiedades `open val`), `SessionController`, `SessionCoordinator`, `AndroidServiceControl`, `AndroidNotificationSink`, `AndroidRuntimePermissions`, `SessionNotifications`, `Scripts/build-android.sh`, contrato UniFFI de sesión.
- Produce: pruebas instrumentadas ejecutables con `gradle :app:connectedDebugAndroidTest` en API 29, 34 y 35 con contenedor de prueba y adaptadores falsos; job `android` en CI de pull request; workflow `android-emulator.yml` con matriz API 29/34/35 y KVM; sin Firebase Test Lab.

Reglas:
- Los tests de emulador no usan radios reales: inyectan fakes de `SessionCoreFactory`, `AudioRoute`, `TransportFactory`, `TriggerRepository` y `GroupProvider`, pero ejecutan el `SessionService` real, notificaciones reales, `AndroidServiceControl` real y restricciones reales de FGS de Android 14/15.
- `PermissionsInstrumentedTest` verifica el manifiesto efectivo (permisos y `foregroundServiceType` con `MICROPHONE` y `CONNECTED_DEVICE`).
- `SessionServiceInstrumentedTest` lanza `MainActivity` visible antes de armar/iniciar FGS (`ActivityScenario`), espera con polling acotado y verifica: armar manos libres → `SessionPhase.ARMED`, servicio corriendo y notificación `ID_FOREGROUND`; conectar disparador → `ACTIVE`, `audio.acquired==1`; desconectar → vuelve a `ARMED`, `core.muted` contiene `true`, `audio.released==1`, sin excepción de FGS; desarmar → `DISARMED` y servicio detenido. También verifica el modo notificación: conexión no arma servicio ni abre core; notificación `ID_CONFIRMATION`; confirmar desde actividad visible inicia sesión.
- `UniffiSessionSmokeTest` abre una sesión real con el invite fijo de prueba `jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI`, valida `localNodeId` no vacío y `discoveryTag(0).size == 16`, adjunta un `LinkIo` de prueba, lo desprende y detiene la sesión.

- [ ] **Paso 1: Escribir las pruebas instrumentadas**

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/PermissionsInstrumentedTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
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
        listOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_SCAN",
            "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.NEARBY_WIFI_DEVICES",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.RECEIVE_BOOT_COMPLETED",
        ).forEach { permission -> assertTrue("missing $permission", permission in requested) }

        val service = packageInfo.services?.firstOrNull { it.name.endsWith("SessionService") }
            ?: error("SessionService not declared")
        val types = service.foregroundServiceType
        assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)
        assertTrue(types and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE != 0)
    }
}
```

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/session/SessionServiceInstrumentedTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.agustingigena.jumpvoice.AppContainer
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.GroupProvider
import com.agustingigena.jumpvoice.data.SavedGroup
import com.agustingigena.jumpvoice.data.TriggerRepository
import com.agustingigena.jumpvoice.session.ArmResult.Armed
import com.agustingigena.jumpvoice.transport.TransportAdapter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Build

private class InstTriggers : TriggerRepository {
    val store = MutableStateFlow<List<BluetoothTrigger>>(emptyList())
    val armedFlow = MutableStateFlow(false)
    override val triggers: Flow<List<BluetoothTrigger>> get() = store
    override val handsFreeArmed: Flow<Boolean> get() = armedFlow
    override suspend fun findEnabled(address: String) = store.value.firstOrNull { it.deviceAddress.equals(address, true) && it.enabled }
    override suspend fun upsert(trigger: BluetoothTrigger) { store.value = store.value.filterNot { it.deviceAddress.equals(trigger.deviceAddress, true) } + trigger }
    override suspend fun remove(address: String) = Unit
    override suspend fun setHandsFreeArmed(armed: Boolean) { armedFlow.value = armed }
    override suspend fun getHandsFreeArmed(): Boolean = armedFlow.value
}

private class InstGroups : GroupProvider {
    var saved: SavedGroup? = SavedGroup("g1", "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI")
    override suspend fun currentGroup(): SavedGroup? = saved
    override suspend fun createGroup(): SavedGroup = SavedGroup("g2", "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI").also { saved = it }
}

private class InstCore : SessionCore {
    override val localNodeId = "00000000000000000000000000000001"
    val muted = mutableListOf<Boolean>()
    var stopped = false
    override fun discoveryTag(epochBucket: Long) = ByteArray(16)
    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long = 1L
    override fun receive(linkId: Long, bytes: ByteArray) = Unit
    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) { this.muted += muted }
    override fun stop() { stopped = true }
}

private class InstAudio : AudioRoute {
    var acquired = 0
    var released = 0
    var listener: (() -> Unit)? = null
    override fun start(onLost: () -> Unit) { listener = onLost }
    override suspend fun acquireBluetoothSco(): Boolean { acquired++; return true }
    override fun release() { released++ }
    override fun stop() = Unit
}

private class InstTransportFactory : TransportFactory {
    val adapters = mutableListOf<TransportAdapter>()
    override fun create(kind: LinkKind): TransportAdapter = object : TransportAdapter {
        override val kind = kind
        override fun start(core: SessionCore, onState: (TransportState) -> Unit) = onState(TransportState.ACTIVE)
        override fun stop() = Unit
    }.also { adapters += it }
}

private class InstContainer(app: Application) : AppContainer(app) {
    val triggers = InstTriggers()
    val groups = InstGroups()
    val core = InstCore()
    val audio = InstAudio()
    val transports = InstTransportFactory()
    override val triggerRepository: TriggerRepository get() = triggers
    override val groupProvider: GroupProvider get() = groups
    override val coreFactory: SessionCoreFactory = object : SessionCoreFactory {
        override fun open(config: SessionStartConfig): SessionCore = core
    }
    override val audioRoute: AudioRoute get() = audio
    override val transportFactory: TransportFactory get() = transports
    override val serviceControl: ServiceControl by lazy { AndroidServiceControl(app) }
    override val notificationSink: NotificationSink by lazy { AndroidNotificationSink(app) }
    override val sessionController: SessionController by lazy {
        SessionCoordinator(
            scope = scope,
            triggerRepository = triggerRepository,
            groupProvider = groupProvider,
            settingsSource = object : SessionSettingsSource {
                override suspend fun current() = SessionPreferences("Rider", AudioPreset.BALANCED, 20)
            },
            coreFactory = coreFactory,
            audioRoute = audioRoute,
            serviceControl = serviceControl,
            notifications = notificationSink,
            runtimePermissions = runtimePermissions,
            transportFactory = transportFactory,
        )
    }
}

@RunWith(AndroidJUnit4::class)
class SessionServiceInstrumentedTest {
    private val app: JumpVoiceApplication
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun grantRuntimePermissions() {
        val pkg = app.packageName
        val permissions = buildList {
            add("android.permission.RECORD_AUDIO")
            add("android.permission.BLUETOOTH_CONNECT")
            add("android.permission.BLUETOOTH_SCAN")
            add("android.permission.BLUETOOTH_ADVERTISE")
            add("android.permission.NEARBY_WIFI_DEVICES")
            add("android.permission.ACCESS_FINE_LOCATION")
            add("android.permission.POST_NOTIFICATIONS")
        }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        permissions.forEach { permission ->
            ui.executeShellCommand("pm grant $pkg $permission").use { it.close() }
        }
    }

    @Test
    fun handsFreeArmTriggerConnectDisconnectAndDisarmWithRealService() {
        val container = InstContainer(app)
        app.container = container
        runBlocking {
            container.triggers.upsert(
                BluetoothTrigger(
                    deviceAddress = "AA:BB:CC:DD:EE:01",
                    deviceName = "Intercom",
                    autoStartMode = AutoStartMode.HANDS_FREE,
                ),
            )
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitUntil(5_000) { scenario.state == Lifecycle.State.RESUMED }
            runBlocking { assertEquals(Armed, container.sessionController.armHandsFree()) }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ARMED && SessionService.running }
            val notifications = app.getSystemService(NotificationManager::class.java)
            assertTrue(notifications.activeNotifications.any { it.id == SessionNotifications.ID_FOREGROUND })

            runBlocking { container.sessionController.onTriggerConnected("AA:BB:CC:DD:EE:01") }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ACTIVE }
            assertEquals(1, container.audio.acquired)
            assertTrue(container.transports.adapters.isNotEmpty())

            runBlocking { container.sessionController.onTriggerDisconnected("AA:BB:CC:DD:EE:01") }
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ARMED }
            assertTrue(container.core.muted.contains(true))
            assertTrue(container.core.stopped)
            assertEquals(1, container.audio.released)
            assertFalse(container.sessionController.status.value.muted)

            runBlocking { container.sessionController.disarm() }
            waitUntil(5_000) { !SessionService.running && container.sessionController.status.value.phase == SessionPhase.DISARMED }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun notificationConfirmationStartsRealServiceAndActivityTapFlow() {
        val container = InstContainer(app)
        app.container = container
        runBlocking {
            container.triggers.upsert(
                BluetoothTrigger(
                    deviceAddress = "AA:BB:CC:DD:EE:02",
                    deviceName = "Intercom",
                    autoStartMode = AutoStartMode.NOTIFICATION_CONFIRMATION,
                ),
            )
            container.sessionController.onTriggerConnected("AA:BB:CC:DD:EE:02")
        }
        assertEquals(SessionPhase.DISARMED, container.sessionController.status.value.phase)
        assertFalse(SessionService.running)
        val notifications = app.getSystemService(NotificationManager::class.java)
        assertTrue(notifications.activeNotifications.any { it.id == SessionNotifications.ID_CONFIRMATION })

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitUntil(5_000) { scenario.state == Lifecycle.State.RESUMED }
            assertEquals(ConfirmResult.STARTED, runBlocking { container.sessionController.confirmTrigger("AA:BB:CC:DD:EE:02") })
            waitUntil(5_000) { container.sessionController.status.value.phase == SessionPhase.ACTIVE && SessionService.running }
            assertEquals(1, container.audio.acquired)
        } finally {
            runBlocking { container.sessionController.stopSession() }
            scenario.close()
        }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        error("condition not met within ${timeoutMs}ms")
    }
}
```

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/core/UniffiSessionSmokeTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.SessionCoreFactory
import com.agustingigena.jumpvoice.session.SessionStartConfig
import com.agustingigena.jumpvoice.session.UniffiSessionCoreFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UniffiSessionSmokeTest {
    @Test
    fun opensRealSessionAndExposesRotatingTag() {
        val factory: SessionCoreFactory = UniffiSessionCoreFactory()
        val core = factory.open(
            SessionStartConfig(
                inviteCode = "jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI",
                displayName = "Instrumented",
                preset = AudioPreset.BALANCED,
                bufferMs = 20,
            ),
        )
        try {
            assertTrue(core.localNodeId.isNotBlank())
            assertEquals(16, core.discoveryTag(0L).size)
            val linkId = core.attachLink(
                com.agustingigena.jumpvoice.session.LinkKind.BLE_L2CAP,
                "test",
                object : LinkIo {
                    override fun write(bytes: ByteArray): Boolean = true
                    override fun close() = Unit
                },
            )
            core.detachLink(linkId)
            core.setMuted(true)
        } finally {
            core.stop()
        }
    }
}
```

- [ ] **Paso 2: Ejecutar instrumentación local en emulador (si está disponible)**

```bash
bash scripts/build-android.sh
cd android && gradle :app:connectedDebugAndroidTest
```

Esperado: `BUILD SUCCESSFUL`; en un emulador API 29/34/35 los tests pasan o `UniffiSessionSmokeTest` falla señalando el contrato de bindings si los Planes 3–5 aún no están integrados.

- [ ] **Paso 3: Agregar job Android a CI de pull request**

En `.github/workflows/ci.yml`, agregar un job `android` junto al job `rust`:

```yaml
  android:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.11.1'
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android, x86_64-linux-android
      - uses: android-actions/setup-android@v3
      - name: Install Android SDK packages and NDK
        run: |
          sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;27.2.12479018"
          cargo install cargo-ndk --version 4.1.2 --locked
          echo "ANDROID_NDK_HOME=$ANDROID_SDK_ROOT/ndk/27.2.12479018" >> "$GITHUB_ENV"
      - name: Build native bindings and debug APK
        run: bash scripts/build-android.sh
      - name: Android unit tests and lint
        working-directory: android
        run: gradle :app:testDebugUnitTest :app:lintDebug
```

- [ ] **Paso 4: Crear workflow de instrumentación en emulador**

Crear `.github/workflows/android-emulator.yml`:

```yaml
name: Android emulator instrumentation

on:
  push:
    branches: [main]
  pull_request:

jobs:
  emulator:
    runs-on: ubuntu-latest
    strategy:
      fail-fast: false
      matrix:
        api: [29, 34, 35]
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.11.1'
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android, x86_64-linux-android
      - uses: android-actions/setup-android@v3
      - name: Install Android SDK packages and NDK
        run: |
          sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;27.2.12479018"
          cargo install cargo-ndk --version 4.1.2 --locked
          echo "ANDROID_NDK_HOME=$ANDROID_SDK_ROOT/ndk/27.2.12479018" >> "$GITHUB_ENV"
      - name: Build native bindings and debug APK
        run: bash scripts/build-android.sh
      - name: Enable KVM
        run: |
          echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
          sudo udevadm control --reload-rules
          sudo udevadm trigger --name-match=kvm
      - name: Run instrumented tests with fake adapters
        uses: reactivecircus/android-emulator-runner@v2
        with:
          api-level: ${{ matrix.api }}
          target: google_apis
          arch: x86_64
          profile: pixel_5
          disable-animations: true
          script: |
            adb shell settings put global window_animation_scale 0 || true
            cd android
            gradle :app:connectedDebugAndroidTest
```

- [ ] **Paso 5: Verificar sintaxis/CI y commit de Tarea 10**

```bash
python3 - <<'PY'
import yaml
for path in [".github/workflows/ci.yml", ".github/workflows/android-emulator.yml"]:
    yaml.safe_load(open(path))
    print("ok", path)
PY
git add android/app/src/androidTest .github/workflows/ci.yml .github/workflows/android-emulator.yml
git commit -m "test(android): add emulator instrumentation and CI matrix"
```

Esperado: ambos YAML parsean sin error y el commit incluye solo pruebas y workflows (no `jniLibs` ni bindings generados).

### Tarea 11: Runner físico self-hosted para 2–4 teléfonos y pruebas de laboratorio

**Archivos:**
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSupport.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/EchoCore.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabTransportTest.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabAutoStartTest.kt`
- Crear: `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSoakTest.kt`
- Crear: `scripts/device-lab/run-device-lab.sh`
- Crear: `.github/workflows/android-device-lab.yml`
- Modificar: `.gitignore` (agregar `/artifacts/`)

**Interfaces:**
- Consume: adaptadores Android reales `WifiDirectTransport`/`AndroidWifiP2pFacade`/`AndroidP2pSocketFactory`, `BleL2capTransport`/`AndroidBleL2capFacade`, `JumpVoiceApplication`/`AppContainer` de producción, `SessionService`, `AudioManager`, `SettingsStore` (guardar invite con `parseInvite`), `TriggerRepository`.
- Produce: `DeviceLabSupport` con argumentos de instrumentación (`deviceLab`, `scenario`, `invite`, `nodeIndex`, `soakSeconds`, `triggerAddress`) y polling acotado; `EchoCore` (`SessionCore` de prueba que saluda y registra bytes); `DeviceLabTransportTest`, `DeviceLabAutoStartTest`, `DeviceLabSoakTest`; script `run-device-lab.sh` con `--scenario`, `--serials`, `--trigger-map`, `--soak-minutes`, `--dry-run`; workflow self-hosted manual/nocturno con guard de repositorio y rama, sin `pull_request`.

Cobertura del laboratorio físico:
- `wi-fi-direct` y `ble`: 2–4 dispositivos reales abren el adaptador real con `EchoCore`, se descubren por la etiqueta derivada del invite fijo de prueba y verifican intercambio bidireccional de bytes; en Wi‑Fi Direct el `nodeId` menor queda GO y los mayores se unen al mismo grupo; en BLE solo el prefijo menor inicia la conexión CoC.
- `autostart-notification` y `autostart-handsfree`: un dispositivo por nodo con intercomunicador emparejado/conectado (`--trigger-map serial=MAC`); usan contenedor de producción (núcleo real + audio real + `SessionService` real). Verifican notificación de confirmación vs. arranque automático armado, selección real de SCO (`TYPE_BLUETOOTH_SCO`), desconexión → sesión detenida + micrófono silenciado + sin altavoz, y fase final (`DISARMED` en notificación, `ARMED` en manos libres).
- `soak`: 2–4 dispositivos con Wi‑Fi Direct real envían un heartbeat cada 5 s durante `--soak-minutes` (por defecto 30) y verifican que los enlaces siguen adjuntos y hay bytes recibidos; el script guarda logs de instrumentación y `logcat` por dispositivo en `artifacts/device-lab/<scenario>/`.
- Todos los tests de laboratorio usan `Assume.assumeTrue` cuando falta `-e deviceLab true`, por lo que `connectedDebugAndroidTest` en emulador los omite; el script siempre pasa `-e deviceLab true` y falla si el dispositivo no tiene permisos otorgados explícitamente por `pm grant`.

- [ ] **Paso 1: Crear soporte y núcleo de eco de laboratorio**

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSupport.kt`:

```kotlin
package com.agustingigena.jumpvoice.device

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

object DeviceLabSupport {
    val args: Bundle get() = InstrumentationRegistry.getArguments()

    fun requireDeviceLab() {
        assumeTrue("device lab only", args.getString("deviceLab") == "true")
    }

    fun scenario(): String = args.getString("scenario") ?: error("missing -e scenario")
    fun invite(): String = args.getString("invite") ?: error("missing -e invite")
    fun nodeIndex(): Int = args.getString("nodeIndex")?.toIntOrNull() ?: 0
    fun soakSeconds(): Long = (args.getString("soakSeconds")?.toLongOrNull() ?: 60L).coerceAtLeast(10L)
    fun triggerAddress(): String = args.getString("triggerAddress")?.takeIf { it.isNotBlank() }
        ?: error("missing -e triggerAddress; configure --trigger-map")

    fun waitUntil(timeoutMs: Long, description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("timeout after ${timeoutMs}ms: $description")
    }
}
```

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/EchoCore.kt`:

```kotlin
package com.agustingigena.jumpvoice.device

import com.agustingigena.jumpvoice.session.LinkIo
import com.agustingigena.jumpvoice.session.LinkKind
import com.agustingigena.jumpvoice.session.SessionCore
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EchoCore(
    override val localNodeId: String,
    private val invite: String,
) : SessionCore {
    private val nextLink = AtomicLong(1)
    private val ios = CopyOnWriteArrayList<LinkIo>()
    val attached = AtomicInteger(0)
    val receivedChunks = AtomicInteger(0)
    private val receivedBuffer = ByteArrayOutputStream()

    override fun discoveryTag(epochBucket: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(invite.toByteArray())
        return digest.copyOf(16)
    }

    override fun attachLink(kind: LinkKind, remoteHint: String?, io: LinkIo): Long {
        ios += io
        attached.incrementAndGet()
        io.write("jv-device-lab:$localNodeId".toByteArray())
        return nextLink.getAndIncrement()
    }

    override fun receive(linkId: Long, bytes: ByteArray) {
        synchronized(receivedBuffer) { receivedBuffer.write(bytes) }
        receivedChunks.incrementAndGet()
    }

    override fun detachLink(linkId: Long) = Unit
    override fun setMuted(muted: Boolean) = Unit
    override fun stop() {
        ios.forEach { it.close() }
        ios.clear()
    }

    fun receivedString(): String = synchronized(receivedBuffer) { receivedBuffer.toString(Charsets.UTF_8.name()) }

    fun sendToAll(payload: ByteArray): Int = ios.count { it.write(payload) }
}
```

- [ ] **Paso 2: Crear pruebas de transporte, autoarranque y soak**

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabTransportTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.device

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.RuntimePermissions
import com.agustingigena.jumpvoice.session.TransportState
import com.agustingigena.jumpvoice.transport.ble.AndroidBleL2capFacade
import com.agustingigena.jumpvoice.transport.ble.BleL2capTransport
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceLabTransportTest {
    @Test
    fun realRadioExchangesBytesWithMatchingInviteTag() {
        DeviceLabSupport.requireDeviceLab()
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val scenario = DeviceLabSupport.scenario()
        val permissions = app.container.runtimePermissions
        val capability = if (scenario == "ble") Capability.BLE_L2CAP else Capability.WIFI_DIRECT
        check(permissions.isGranted(capability)) { "Missing runtime permission for $scenario; grant it before running the lab" }

        val nodeId = "%032d".format(DeviceLabSupport.nodeIndex() + 1)
        val core = EchoCore(nodeId, DeviceLabSupport.invite())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val adapter = when (scenario) {
            "wi-fi-direct" -> WifiDirectTransport(
                facade = AndroidWifiP2pFacade(app),
                socketFactory = AndroidP2pSocketFactory,
                scope = scope,
                locationEnabled = { true },
            )
            "ble" -> BleL2capTransport(facade = AndroidBleL2capFacade(app), scope = scope)
            else -> error("unsupported transport scenario $scenario")
        }
        var lastState = TransportState.STOPPED
        try {
            adapter.start(core) { lastState = it }
            DeviceLabSupport.waitUntil(90_000, "peer bytes from $scenario (state=$lastState)") {
                core.receivedString().contains("jv-device-lab:")
            }
            assertTrue(core.attached.get() >= 1)
            assertTrue(core.receivedString().contains("jv-device-lab:"))
        } finally {
            adapter.stop()
            core.stop()
            scope.cancel()
        }
    }
}
```

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabAutoStartTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.device

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.core.parseInvite
import com.agustingigena.jumpvoice.session.ArmResult
import com.agustingigena.jumpvoice.session.AutoStartMode
import com.agustingigena.jumpvoice.session.BluetoothTrigger
import com.agustingigena.jumpvoice.session.ConfirmResult
import com.agustingigena.jumpvoice.session.SessionEndReason
import com.agustingigena.jumpvoice.session.SessionPhase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceLabAutoStartTest {
    @Test
    fun autoStartAndScoRoutingWithRealIntercom() {
        DeviceLabSupport.requireDeviceLab()
        val scenario = DeviceLabSupport.scenario()
        val handsFree = scenario == "autostart-handsfree"
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val container = app.container
        val address = DeviceLabSupport.triggerAddress()
        val invite = parseInvite(DeviceLabSupport.invite())
        runBlocking {
            container.settingsStore.saveOnboarding("Lab", com.agustingigena.jumpvoice.data.AudioPreset.BALANCED)
            container.settingsStore.saveGroup(invite.code, invite.groupId)
            container.triggerRepository.upsert(
                BluetoothTrigger(
                    deviceAddress = address,
                    deviceName = "Lab intercom",
                    enabled = true,
                    autoStartMode = if (handsFree) AutoStartMode.HANDS_FREE else AutoStartMode.NOTIFICATION_CONFIRMATION,
                ),
            )
        }
        val audioManager = app.getSystemService(AudioManager::class.java)
        val scenarioActivity = ActivityScenario.launch(MainActivity::class.java)
        try {
            DeviceLabSupport.waitUntil(10_000, "activity resumed") { scenarioActivity.state == Lifecycle.State.RESUMED }
            if (handsFree) {
                assertEquals(ArmResult.Armed, runBlocking { container.sessionController.armHandsFree() })
            }
            runBlocking { container.sessionController.onTriggerConnected(address) }
            if (!handsFree) {
                assertEquals(SessionPhase.DISARMED, container.sessionController.status.value.phase)
                assertEquals(ConfirmResult.STARTED, runBlocking { container.sessionController.confirmTrigger(address) })
            }
            DeviceLabSupport.waitUntil(15_000, "session active with SCO intercom connected") {
                container.sessionController.status.value.phase == SessionPhase.ACTIVE
            }
            val scoSelected = if (Build.VERSION.SDK_INT >= 31) {
                audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            } else {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            }
            assertTrue("Connect and pair the Bluetooth intercom before running this lab scenario", scoSelected)
            assertFalse(
                "phone speaker must not be selected during session",
                if (Build.VERSION.SDK_INT >= 31) {
                    audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    audioManager.isSpeakerphoneOn
                },
            )

            runBlocking { container.sessionController.onTriggerDisconnected(address) }
            DeviceLabSupport.waitUntil(15_000, "session stopped after trigger disconnect") {
                container.sessionController.status.value.phase == if (handsFree) SessionPhase.ARMED else SessionPhase.DISARMED
            }
            val speakerSelectedAfter = if (Build.VERSION.SDK_INT >= 31) {
                audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                audioManager.isSpeakerphoneOn
            }
            assertFalse("session must stop without speaker fallback", speakerSelectedAfter)
            if (handsFree) {
                runBlocking { container.sessionController.disarm() }
            }
        } finally {
            scenarioActivity.close()
        }
    }
}
```

Crear `android/app/src/androidTest/java/com/agustingigena/jumpvoice/device/DeviceLabSoakTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.device

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agustingigena.jumpvoice.JumpVoiceApplication
import com.agustingigena.jumpvoice.transport.wifi.AndroidP2pSocketFactory
import com.agustingigena.jumpvoice.transport.wifi.AndroidWifiP2pFacade
import com.agustingigena.jumpvoice.transport.wifi.WifiDirectTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceLabSoakTest {
    @Test
    fun wifiDirectTransportSoak() {
        DeviceLabSupport.requireDeviceLab()
        val app = ApplicationProvider.getApplicationContext<JumpVoiceApplication>()
        val core = EchoCore("%032d".format(DeviceLabSupport.nodeIndex() + 1), DeviceLabSupport.invite())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val adapter = WifiDirectTransport(
            facade = AndroidWifiP2pFacade(app),
            socketFactory = AndroidP2pSocketFactory,
            scope = scope,
            locationEnabled = { true },
        )
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + DeviceLabSupport.soakSeconds() * 1000L
        try {
            adapter.start(core) {}
            var nextHeartbeat = startedAt
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextHeartbeat) {
                    core.sendToAll("soak:${now - startedAt}".toByteArray())
                    nextHeartbeat = now + 5_000
                }
                Thread.sleep(250)
            }
            assertTrue("soak expected at least one attached link", core.attached.get() >= 1)
            assertTrue("soak expected received bytes", core.receivedChunks.get() > 0)
        } finally {
            adapter.stop()
            core.stop()
            scope.cancel()
        }
    }
}
```

- [ ] **Paso 3: Crear el script orquestador del laboratorio**

Crear `scripts/device-lab/run-device-lab.sh` (ejecutable):

```bash
#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

SCENARIO="wi-fi-direct"
SOAK_MINUTES="30"
SERIALS=""
DRY_RUN="0"
TRIGGER_MAP="${JV_TRIGGER_MAP:-}"
TEST_INVITE="jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI"
RUNNER="com.agustingigena.jumpvoice.test/androidx.test.runner.AndroidJUnitRunner"
PKG="com.agustingigena.jumpvoice"

usage() {
  cat <<'EOF'
Usage: scripts/device-lab/run-device-lab.sh [options]
  --scenario <wi-fi-direct|ble|autostart-notification|autostart-handsfree|soak>
  --soak-minutes <N>               default 30
  --serials <s1,s2[,s3[,s4]]>      2-4 physical devices
  --trigger-map "serial=MAC;..."   paired Bluetooth intercom per device (or JV_TRIGGER_MAP)
  --dry-run                        validate options and print commands
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --scenario) SCENARIO="$2"; shift 2 ;;
    --soak-minutes) SOAK_MINUTES="$2"; shift 2 ;;
    --serials) SERIALS="$2"; shift 2 ;;
    --trigger-map) TRIGGER_MAP="$2"; shift 2 ;;
    --dry-run) DRY_RUN="1"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 2 ;;
  esac
done

case "$SCENARIO" in
  wi-fi-direct|ble|autostart-notification|autostart-handsfree|soak) ;;
  *) echo "Unsupported scenario: $SCENARIO" >&2; exit 2 ;;
esac
case "$SOAK_MINUTES" in
  ''|*[!0-9]*) echo "--soak-minutes must be an integer" >&2; exit 2 ;;
esac

if [ -z "$SERIALS" ]; then
  if [ "$DRY_RUN" = "1" ]; then
    SERIALS="SERIAL1,SERIAL2"
  else
    SERIALS="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }' | paste -sd, -)"
  fi
fi
IFS=',' read -r -a DEVICES <<< "$SERIALS"
if [ "${#DEVICES[@]}" -lt 2 ] || [ "${#DEVICES[@]}" -gt 4 ]; then
  echo "JumpVoice v1 device lab requires 2-4 devices, got ${#DEVICES[@]}" >&2
  exit 2
fi

SOAK_SECONDS=$((SOAK_MINUTES * 60))
ARTIFACTS="artifacts/device-lab/$SCENARIO"
TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabTransportTest"
case "$SCENARIO" in
  soak) TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabSoakTest" ;;
  autostart-*) TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabAutoStartTest" ;;
esac

trigger_for() {
  local serial="$1"
  if [ -z "$TRIGGER_MAP" ]; then
    echo ""
    return
  fi
  echo "$TRIGGER_MAP" | tr ';' '\n' | awk -F= -v s="$serial" '$1 == s { print $2; exit }'
}

if [ "$DRY_RUN" = "1" ]; then
  echo "[dry-run] build: bash scripts/build-android.sh"
  echo "[dry-run] build: (cd android && gradle :app:assembleDebugAndroidTest)"
  for index in "${!DEVICES[@]}"; do
    serial="${DEVICES[$index]}"
    trigger="$(trigger_for "$serial")"
    echo "[dry-run] adb -s $serial install -r -t android/app/build/outputs/apk/debug/app-debug.apk"
    echo "[dry-run] adb -s $serial install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    echo "[dry-run] adb -s $serial shell am instrument -w -e deviceLab true -e class $TEST_CLASS -e scenario $SCENARIO -e invite $TEST_INVITE -e nodeIndex $index -e soakSeconds $SOAK_SECONDS ${trigger:+-e triggerAddress $trigger} $RUNNER"
  done
  exit 0
fi

bash scripts/build-android.sh
(cd android && gradle :app:assembleDebugAndroidTest)

APK_APP="android/app/build/outputs/apk/debug/app-debug.apk"
APK_TEST="android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
mkdir -p "$ARTIFACTS"
declare -a PIDS=()
declare -a LOGS=()
declare -a LOG_SERIALS=()

for index in "${!DEVICES[@]}"; do
  serial="${DEVICES[$index]}"
  trigger="$(trigger_for "$serial")"
  if [ "${SCENARIO#autostart-}" != "$SCENARIO" ] && [ -z "$trigger" ]; then
    echo "Scenario $SCENARIO requires --trigger-map (or JV_TRIGGER_MAP) for $serial" >&2
    exit 2
  fi
  echo "Preparing $serial (node $index)"
  adb -s "$serial" install -r -t "$APK_APP" >/dev/null
  adb -s "$serial" install -r -t "$APK_TEST" >/dev/null
  for permission in \
    android.permission.RECORD_AUDIO \
    android.permission.BLUETOOTH_CONNECT \
    android.permission.BLUETOOTH_SCAN \
    android.permission.BLUETOOTH_ADVERTISE \
    android.permission.NEARBY_WIFI_DEVICES \
    android.permission.ACCESS_FINE_LOCATION \
    android.permission.POST_NOTIFICATIONS; do
    adb -s "$serial" shell pm grant "$PKG" "$permission" >/dev/null 2>&1 || true
  done
  adb -s "$serial" logcat -c || true
  log="$ARTIFACTS/${serial//[:\/]/_}.log"
  LOGS+=("$log")
  LOG_SERIALS+=("$serial")
  args=(shell am instrument -w -e deviceLab true -e class "$TEST_CLASS" -e scenario "$SCENARIO" -e invite "$TEST_INVITE" -e nodeIndex "$index" -e soakSeconds "$SOAK_SECONDS")
  if [ -n "$trigger" ]; then
    args+=(-e triggerAddress "$trigger")
  fi
  (
    adb -s "$serial" "${args[@]}" "$RUNNER" | tee "$log"
  ) &
  PIDS+=("$!")
done

status=0
for pid in "${PIDS[@]}"; do
  if ! wait "$pid"; then status=1; fi
done
for index in "${!DEVICES[@]}"; do
  serial="${DEVICES[$index]}"
  adb -s "$serial" logcat -d > "$ARTIFACTS/${serial//[:\/]/_}-logcat.txt" || true
done
for log in "${LOGS[@]}"; do
  if grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$log"; then status=1; fi
  if ! grep -qE 'OK \([0-9]+ tests?\)' "$log"; then status=1; fi
done
if [ "$status" -ne 0 ]; then
  echo "Device lab scenario $SCENARIO FAILED. See $ARTIFACTS" >&2
  exit 1
fi
echo "Device lab scenario $SCENARIO passed on ${#DEVICES[@]} devices. Logs: $ARTIFACTS"
```

- [ ] **Paso 4: Probar el script en seco y agregar workflow self-hosted**

```bash
chmod +x scripts/device-lab/run-device-lab.sh
bash -n scripts/device-lab/run-device-lab.sh
scripts/device-lab/run-device-lab.sh --dry-run --scenario wi-fi-direct --serials SERIAL1,SERIAL2 --soak-minutes 30
scripts/device-lab/run-device-lab.sh --dry-run --scenario autostart-handsfree --serials SERIAL1,SERIAL2 --trigger-map "SERIAL1=AA:BB:CC:DD:EE:01;SERIAL2=AA:BB:CC:DD:EE:02"
```

Esperado: salida con comandos `[dry-run]` y exit 0; con 1 o 5 seriales falla con mensaje "requires 2-4 devices".

Agregar `/artifacts/` a `.gitignore`.

Crear `.github/workflows/android-device-lab.yml`:

```yaml
name: Android physical device lab

on:
  workflow_dispatch:
    inputs:
      scenario:
        type: choice
        options: [wi-fi-direct, ble, autostart-notification, autostart-handsfree, soak]
        default: wi-fi-direct
      soak_minutes:
        type: string
        default: '30'
  schedule:
    - cron: '0 3 * * *'

jobs:
  device-lab:
    if: github.repository == 'Agustin-Gigena/JumpVoice' && github.ref == 'refs/heads/main'
    runs-on: [self-hosted, linux, android-device-lab]
    timeout-minutes: 180
    steps:
      - uses: actions/checkout@v4
      - name: Run physical device lab
        env:
          JV_TRIGGER_MAP: ${{ vars.JV_TRIGGER_MAP }}
          SCENARIO: ${{ github.event.inputs.scenario || 'wi-fi-direct' }}
          SOAK_MINUTES: ${{ github.event.inputs.soak_minutes || '30' }}
        run: |
          bash scripts/device-lab/run-device-lab.sh \
            --scenario "$SCENARIO" \
            --soak-minutes "$SOAK_MINUTES"
      - uses: actions/upload-artifact@v4
        if: always()
        with:
          name: device-lab-logs
          path: artifacts/device-lab
```

Reglas de seguridad del runner: el workflow nunca se dispara por `pull_request` ni por forks; solo `workflow_dispatch` y `schedule` sobre `main`, con guard de repositorio; el runner self-hosted debe tener `ANDROID_HOME`, `JAVA_HOME`, `GRADLE` y 2–4 teléfonos conectados por USB con depuración habilitada y el intercomunicador emparejado/conectado cuando el escenario lo requiera.

- [ ] **Paso 5: Verificar script/workflow y commit de Tarea 11**

```bash
python3 - <<'PY'
import yaml
yaml.safe_load(open(".github/workflows/android-device-lab.yml"))
print("ok android-device-lab.yml")
PY
git add scripts/device-lab/run-device-lab.sh android/app/src/androidTest/java/com/agustingigena/jumpvoice/device .github/workflows/android-device-lab.yml .gitignore
git commit -m "test(android): add self-hosted physical device lab runner"
```

Esperado: YAML válido, `--dry-run` de ambos escenarios exitoso y el script sin dependencias de Python en tiempo de ejecución.

---

## Checklist manual de hardware (2–4 teléfonos Android 10–15)

Ejecutar esta lista en el laboratorio físico antes de cerrar la release; cada punto requiere evidencia en `artifacts/device-lab/manual/` (capturas, `adb shell dumpsys audio`, `adb shell dumpsys wifi`, logs).

1. **Instalación y permisos por versión:** instalar APK debug en al menos un API 29/30, un API 31/32 y un API 33/34/35. Negar por separado micrófono, Bluetooth, Wi‑Fi cercano/ubicación y notificaciones; verificar que la UI explica cada función desactivada, que el armado/confirmación se bloquea solo para la capacidad afectada y que no hay crashes ni degradaciones silenciosas. Otorgar permisos y verificar que desaparecen los avisos.
2. **Autoarranque por confirmación (modo por defecto):** emparejar intercomunicador HFP, configurar disparador en modo notificación, cerrar la app y asegurarse de que no hay sesión/servicio activo; conectar el intercomunicador → aparece notificación de confirmación; tocarla → se abre JumpVoice e inicia sesión activa; verificar `dumpsys audio` con dispositivo de comunicación `TYPE_BLUETOOTH_SCO`, modo `MODE_IN_COMMUNICATION` y `isSpeakerphoneOn=false`/dispositivo no altavoz. Desconectar el intercomunicador durante la sesión → sesión detenida, micrófono silenciado, notificación de detención, sin fallback al altavoz, estado desarmado; reconectar no inicia automáticamente (vuelve a notificar).
3. **Manos libres armado:** desde la app visible activar el switch de manos libres, confirmar el diálogo de notificación persistente y coste de batería; verificar notificación persistente con acción Desarmar y que el micrófono no se captura mientras está armado (sin indicador de micrófono activo en el sistema). Conectar el intercomunicador → la sesión inicia automáticamente y se selecciona SCO; verificar indicador de micrófono. Desconectar → sesión detenida, micrófono silenciado, notificación armada permanece, sin altavoz. Tocar Desarmar → desaparece la notificación y el servicio se detiene.
4. **Reinicio y rearme:** con manos libres armado, reiniciar el teléfono sin abrir JumpVoice; verificar que NO se inicia servicio de micrófono ni sesión, solo aparece notificación normal de recordatorio. Abrir la app una vez con el teléfono visible → el servicio armado persistent vuelve a iniciarse (sin excepción de FGS en Android 14/15); conectar el intercomunicador → inicia sesión automáticamente.
5. **Restricciones Android 14/15:** intentar armar manos libres con la app en segundo plano (desde ADB o lanzando el receptor sin actividad visible) → no debe iniciar FGS de micrófono ni crashear; solo se permite desde actividad visible o desde una acción de notificación que abre la actividad. Verificar en logcat ausencia de `ForegroundServiceStartNotAllowedException` y de `SecurityException` de permisos.
6. **SCO/dispositivo de comunicación:** con intercomunicador HFP conectado, verificar en API 29/30 que la ruta legacy llama `startBluetoothSco`/selecciona SCO y en API 31+ que `communicationDevice` es `TYPE_BLUETOOTH_SCO`. Forzar desconexión del perfil HFP o apagar el intercomunicador durante la sesión → la sesión se detiene y se silencia el micrófono; nunca se selecciona `TYPE_BUILTIN_SPEAKER` ni `isSpeakerphoneOn=true`. Repetir con la app viniendo de una sesión manual.
7. **Wi‑Fi Direct (2, 3 y 4 nodos):** con todos los nodos en el mismo grupo, verificar que el nodo con `NodeId` menor queda group owner y los demás se unen como clientes al mismo grupo; `dumpsys wifi` debe mostrar como máximo una pertenencia P2P activa por nodo. Verificar que solo se descubre el servicio con la etiqueta rotatoria actual, que un teléfono con otra invitación no descubre el grupo y que al cambiar la etiqueta (esperar 5 minutos o avanzar reloj de prueba) el descubrimiento sigue funcionando. Verificar enlaces estables y reconexión tras desactivar y reactivar Wi‑Fi.
8. **BLE L2CAP CoC:** con 2–4 nodos, verificar anuncio y descubrimiento, que solo el nodo con prefijo de `NodeId` menor inicia la conexión, que se forma un único enlace por par y que los bytes fluyen en ambos sentidos; verificar que un teléfono con otra invitación no descubre el servicio y que el anuncio/escaneo se reinicia al rotar la etiqueta. Bajo carga, confirmar que la cola acotada aplica backpressure (sin OOM ni crashes) y que el router del núcleo no reenvía múltiples streams por BLE saturado.
9. **Multi‑salto forzado A→B→C y 4 nodos:** con 3 teléfonos en cadena forzada A→B→C (override de transporte del núcleo) verificar voz de A a C y de C a A; desconectar B y verificar detención/recalculo de rutas y que la sesión sigue si quedan pares alcanzables. Repetir con 4 nodos y con mezcla Wi‑Fi Direct/BLE.
10. **Soak de 30 minutos:** ejecutar 2–4 dispositivos con sesión de audio activa durante 30 minutos; registrar latencia percibida/medida, cortes, CPU, memoria y batería; verificar que no hay leaks, que sobreviven cambios de enlace y que las notificaciones/acciones siguen respondiendo. Guardar resultados junto con `logcat` y `dumpsys`.
11. **No miembros y seguridad:** intentar unirse con una invitación alterada o desde un dispositivo sin la clave → el descubrimiento no debe encontrar el grupo y el handshake debe rechazar cualquier intento; verificar que las notificaciones y logs no contienen claves de grupo ni el código completo de invitación.

## Cobertura del plan y autocontrol

- **Cobertura del spec:** ciclo de vida de sesión y FGS (Tareas 6–8); dos modos de autoarranque, visible-only, recordatorio tras reinicio y desconexión sin altavoz (Tareas 3, 6, 8, 10, 11, checklist 2–6); disparadores Bluetooth por dispositivo y acciones unirse al último/crear grupo (Tareas 2, 6, 9); enrutado SCO/communication-device por versión (Tarea 4); Wi‑Fi Direct con un grupo por nodo y GO determinista (Tarea 7); BLE L2CAP CoC con descubrimiento, etiqueta rotatoria y backpressure (Tarea 7); permisos por versión y explicaciones (Tareas 1, 8, 9, 10); pruebas JVM/Robolectric, emulador API 29/34/35 sin Firebase, laboratorio físico self-hosted 2–4 teléfonos y checklist manual (Tareas 10–11 y checklist); reutilización de UniFFI sin lógica de mesh/audio en Kotlin (Tareas 5–7).
- **Sin placeholders:** todos los pasos con código muestran implementación o tests concretos, rutas exactas y comandos con resultado esperado; no hay TBD/TODO ni “similar a Tarea N”.
- **Consistencia de tipos:** `SessionCore`, `LinkIo`, `LinkKind`, `TransportAdapter`, `SessionEvent`/`SessionEffect`, `SessionController`, `ServiceControl`, `NotificationSink`, `RuntimePermissions`, `TriggerRepository` y `GroupProvider` usan los mismos nombres y firmas a lo largo de las tareas; los tests de cada tarea consumen exactamente las interfaces producidas por tareas anteriores.
- **Riesgos conocidos y límites de v1:** el runner físico requiere teléfonos e intercomunicadores reales conectados y permisos otorgados por ADB; el contrato UniFFI de sesión debe estar expuesto por los Planes 3–5 antes de compilar `UniffiSessionCoreFactory`; en v1 el grupo guardado es único (`SettingsStore`), por lo que `JOIN_LAST_GROUP` resuelve el grupo guardado actual y `targetGroupId` debe coincidir con él; la etiqueta BLE usa prefijo de 8 bytes de `NodeId` para desempate de iniciador (colisión 2⁻⁶⁴, documentada); la disponibilidad de Wi‑Fi Direct concurrente y el comportamiento de SCO varían por hardware y se validan en el checklist físico.
