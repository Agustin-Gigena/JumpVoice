# Plan de implementación: fallback automático de transportes

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento. Ejecutar después del plan `2026-12-20-participant-avatars-speaking-indicator.md`, que deja `SessionStatus.participants` y la cola de anuncios TTS en `SessionCoordinator`.

**Objetivo:** Reemplazar el selector de transporte preferido por una cadena fija Wi‑Fi Direct → Bluetooth LE L2CAP → Internet P2P, con avisos por voz y texto cuando se haga fallback y apertura automática de Internet P2P con oferta lista para compartir si no hay enlace local.

**Arquitectura:** El router Rust ya prioriza Wi‑Fi Direct sobre Bluetooth y Bluetooth sobre Internet mediante `TransportCosts`. Se elimina `TransportPreference` de ajustes, `SessionCoordinator` orquesta los adaptadores locales en orden y consulta `connectedLinkKinds()` del núcleo; si no hay enlaces locales tras los timeouts, llama una vez a `startInternetOffer()` y publica un evento de apertura de `InternetScreen`. Los avisos comparten la cola TTS/SCO y el estado visible de la sesión.

**Stack técnico:** Rust 1.96, UniFFI 0.33, Kotlin 2.0.21, Jetpack Compose (BOM 2024.12.01), Android SDK 35 (`minSdk` 29), JUnit 4, Robolectric 4.14.1, GitHub Actions.

## Restricciones globales

- Rust propio: `#![forbid(unsafe_code)]`; prohibido `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- Orden fijo de fallback: Wi‑Fi Direct → Bluetooth LE L2CAP → Internet P2P; sin selector de preferencia por el usuario.
- Mientras la sesión está activa, mostrar un estado visible de conexión derivado de los transportes autenticados: `Conectado · Wi‑Fi Direct`, `Conectado · Bluetooth`, `Conectado · Internet P2P` (o la combinación conectada) y `Conectando…` si todavía no hay ninguno.
- Internet P2P no usa servidor de señalización ni TURN: la oferta/respuesta se intercambia por QR/código.
- Strings Android en inglés (`values/`) y español (`values-es/`); código y commits en inglés.
- No stagear `.agents/`, `.codex/`, `.opencode/`, `PRODUCT.md`, `skills-lock.json`, `android/app/src/main/jniLibs/` ni bindings generados.

## Estructura de archivos

- Eliminar `android/app/src/main/java/com/agustingigena/jumpvoice/data/TransportPreference.kt`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt`, `AppContainer.kt`, `ui/JumpVoiceViewModel.kt`, `session/SessionPorts.kt`, `session/SessionModels.kt`, `session/SessionCoordinator.kt`, `ui/SettingsScreen.kt`, `ui/JumpVoiceApp.kt`, `ui/InternetScreen.kt`, `ui/SessionControls.kt`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`, `UniffiSessionCoreFactory.kt` y `bindings/src/session.rs`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt`.
- Modificar `android/app/src/main/res/values/strings.xml` y `android/app/src/main/res/values-es/strings.xml`.
- Modificar tests `SessionCoordinatorTest.kt`, `SessionAndroidComponentsTest.kt` y `JumpVoiceViewModelTest.kt` para el contrato de `SessionCore`/`SessionAudioCue`.

---

### Tarea 1: Eliminar la preferencia y mostrar la tarjeta informativa

**Archivos:**
- Eliminar: `android/app/src/main/java/com/agustingigena/jumpvoice/data/TransportPreference.kt`
- Modificar: `SettingsStore.kt`, `AppContainer.kt`, `SessionPorts.kt`, `SessionCoordinator.kt`, `JumpVoiceViewModel.kt`, `SettingsScreen.kt`, `values/strings.xml`, `values-es/strings.xml`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportFallbackOrderTest.kt`

**Interfaces:**
- Consume: `LinkKind`, `SessionPreferences`, `SettingsStore`.
- Produce: `internal val LOCAL_TRANSPORT_ORDER = listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)`; `SettingsScreen` sin `TransportPreference`; strings `transport_automatic_title`/`transport_automatic_desc`.

- [ ] **Paso 1: Escribir test del orden fijo**

Crear `TransportFallbackOrderTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportFallbackOrderTest {
    @Test
    fun localTransportsUseWifiThenBluetooth() {
        assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), LOCAL_TRANSPORT_ORDER)
    }
}
```

- [ ] **Paso 2: Ejecutar test y verificar que falla**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.TransportFallbackOrderTest'`
Expected: FAIL porque `LOCAL_TRANSPORT_ORDER` no existe.

- [ ] **Paso 3: Eliminar la preferencia y dejar el orden fijo**

Borrar `TransportPreference.kt`. En `SettingsStore.kt` eliminar `transportPreference` de `StoredSettings`, la lectura de `Keys.TRANSPORT_PREFERENCE`, `setTransportPreference` y la constante de clave; el valor viejo del DataStore queda ignorado. En `AppContainer.kt` eliminar la asignación `transportPreference = settings.transportPreference`. En `SessionPorts.kt` eliminar el campo de `SessionPreferences`. En `JumpVoiceViewModel.kt` eliminar `transportPreference` de `AppState` y el método `setTransportPreference`. En `SessionCoordinator.kt` quitar el parámetro de `startTransportsLocked` y usar:

```kotlin
internal val LOCAL_TRANSPORT_ORDER = listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP)
```

En `SettingsScreen.kt` reemplazar el bloque de radios por:

```kotlin
Text(
    text = stringResource(R.string.transport_automatic_title),
    style = MaterialTheme.typography.titleLarge,
)
Spacer(Modifier.height(8.dp))
Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = stringResource(R.string.transport_automatic_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
```

Eliminar `TransportPreference.entries.forEach`, `TransportOption`, `transportTitle` y `transportDescription`; quitar imports sin usar.

Strings nuevas:

```xml
<!-- values/strings.xml -->
<string name="transport_automatic_title">Automatic connection</string>
<string name="transport_automatic_desc">Wi‑Fi Direct → Bluetooth → Internet P2P</string>
```

```xml
<!-- values-es/strings.xml -->
<string name="transport_automatic_title">Conexión automática</string>
<string name="transport_automatic_desc">Wi‑Fi Direct → Bluetooth → Internet P2P</string>
```

- [ ] **Paso 4: Ejecutar tests y verificar**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.TransportFallbackOrderTest'`
Expected: PASS; `./android/gradlew -p android :app:compileDebugKotlin` sin referencias a `TransportPreference`.

- [ ] **Paso 5: Commit**

```bash
git add -A android/app/src/main/java/com/agustingigena/jumpvoice/data android/app/src/main/java/com/agustingigena/jumpvoice/session android/app/src/main/java/com/agustingigena/jumpvoice/ui android/app/src/main/res android/app/src/main/java/com/agustingigena/jumpvoice/AppContainer.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportFallbackOrderTest.kt
git commit -m "refactor(android): replace transport preference with fixed fallback order"
```

---

### Tarea 2: Consulta FFI de enlaces autenticados

**Archivos:**
- Modificar: `bindings/src/session.rs`, `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`, `UniffiSessionCoreFactory.kt`
- Test: actualizar fakes de tests Kotlin que implementan `SessionCore`.

**Interfaces:**
- Consume: `InnerSession.links`, `LinkKind`.
- Produce: `Session::authenticated_link_kinds() -> Vec<LinkKind>`; Kotlin `SessionCore.connectedLinkKinds(): Set<LinkKind> = emptySet()`.

- [ ] **Paso 1: Agregar la consulta al binding**

En `bindings/src/session.rs` agregar al bloque `#[uniffi::export] impl Session`:

```rust
pub fn authenticated_link_kinds(&self) -> Vec<LinkKind> {
    let inner = lock_inner(&self.shared);
    let mut kinds = Vec::new();
    for link in inner.links.values().filter(|link| link.authenticated) {
        if !kinds.contains(&link.kind) {
            kinds.push(link.kind);
        }
    }
    kinds
}
```

- [ ] **Paso 2: Exponer en Kotlin**

En `SessionCore.kt` agregar:

```kotlin
fun connectedLinkKinds(): Set<LinkKind> = emptySet()
```

En `UniffiSessionCoreFactory.kt` importar `com.agustingigena.jumpvoice.core.LinkKind as FfiLinkKind` si no está y agregar a `UniffiSessionCore`:

```kotlin
override fun connectedLinkKinds(): Set<LinkKind> =
    session.authenticatedLinkKinds().mapNotNull { kind ->
        when (kind) {
            FfiLinkKind.WIFI_DIRECT -> LinkKind.WIFI_DIRECT
            FfiLinkKind.BLE_L2CAP -> LinkKind.BLE_L2CAP
            FfiLinkKind.INTERNET -> null
        }
    }.toSet()
```

- [ ] **Paso 3: Compilar y verificar**

Run: `cargo test --workspace` y `./android/gradlew -p android :app:compileDebugKotlin`
Expected: PASS; los fakes de tests compilan gracias al método por defecto.

- [ ] **Paso 4: Commit**

```bash
git add bindings/src/session.rs android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt
git commit -m "feat(bindings): expose authenticated link kinds to Android"
```

---

### Tarea 3: Coordinador con cadena de fallback, oferta automática y avisos

**Archivos:**
- Modificar: `session/SessionCoordinator.kt`, `session/SessionModels.kt`, `session/SessionPorts.kt`, `session/AndroidSessionPorts.kt`, `session/AndroidSessionComponentsTest.kt`/`SessionCoordinatorTest.kt`

**Interfaces:**
- Consume: `SessionCore.connectedLinkKinds()`, `startInternetOffer()`, `SessionAudioCue`, `LOCAL_TRANSPORT_ORDER`.
- Produce: `SessionStatus.transportFallback: TransportFallback?`, `SessionStatus.internetFallbackOffer: String?`, `SessionStatus.connectedTransports: Set<ConnectionTransport>`; `SessionAudioCue.playTransportFallback(fallback: TransportFallback) {}`; `SessionCoordinator` con `fallbackJob`.

- [ ] **Paso 1: Escribir tests de fallback con tiempo virtual**

En `SessionCoordinatorTest.kt`, hacer que `FakeCore` tenga `var connectedKinds: Set<LinkKind> = emptySet()`, `var internetStateValue = "none"`, `override fun connectedLinkKinds() = connectedKinds` y `override fun internetState() = internetStateValue`; agregar un fake de audio con `fallbackEvents = mutableListOf<TransportFallback>()`. Cambiar el `Fixture` para crear el coordinador con `backgroundScope` (no `TestScope`) y usar `StandardTestDispatcher(testScheduler)` para que los loops de polling no bloqueen `advanceUntilIdle()` de otros tests. Agregar:

```kotlin
@Test
fun fallbackStartsBluetoothAfterGraceWithoutLocalLink() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(LOCAL_BLE_GRACE_MS)
    runCurrent()
    assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), f.transports.startedKinds)
    assertEquals(listOf(TransportFallback.TO_BLUETOOTH), f.cue.fallbackEvents)
}

@Test
fun statusPublishesConnectedTransportsFromCore() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    f.cores.core.connectedKinds = setOf(LinkKind.WIFI_DIRECT)
    f.cores.core.internetStateValue = "connected"
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(
        setOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.INTERNET),
        f.coordinator.status.value.connectedTransports,
    )
}

@Test
fun fallbackOpensInternetOnceAndQueuesTextOffer() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS)
    runCurrent()
    assertEquals(1, f.cores.core.internetOffers)
    assertEquals(TransportFallback.TO_INTERNET, f.coordinator.status.value.transportFallback)
    assertNotNull(f.coordinator.status.value.internetFallbackOffer)
}
```

Agregar también tests con `connectedKinds = setOf(LinkKind.WIFI_DIRECT)` antes del timeout (no Bluetooth ni Internet) y con `WIFI_DIRECT` denegado (Bluetooth inmediato). El helper `advanceTimeBy` debe avanzar el scheduler virtual; no usar `advanceUntilIdle()` después de una sesión activa porque los jobs de polling son continuos.

- [ ] **Paso 2: Ejecutar tests y verificar que fallan**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: FAIL por `TransportFallback` y timers inexistentes.

- [ ] **Paso 3: Implementar el coordinador**

En `SessionModels.kt` agregar:

```kotlin
enum class TransportFallback { TO_BLUETOOTH, TO_INTERNET }
enum class ConnectionTransport { WIFI_DIRECT, BLE_L2CAP, INTERNET }
```

y ampliar `SessionStatus`:

```kotlin
val transportFallback: TransportFallback? = null,
val internetFallbackOffer: String? = null,
val connectedTransports: Set<ConnectionTransport> = emptySet(),
```

En `SessionPorts.kt` (si no vino del plan de avatares) convertir `SessionAudioCue` en interfaz y agregar:

```kotlin
fun playTransportFallback(fallback: TransportFallback) {}
```

En `SessionCoordinator.kt` constantes y estado:

```kotlin
private const val FALLBACK_POLL_MS = 250L
private const val LOCAL_BLE_GRACE_MS = 8_000L
private const val LOCAL_INTERNET_FALLBACK_MS = 15_000L
private var transportFallbackJob: Job? = null
private var bleFallbackStarted = false
private var internetFallbackStarted = false
private var internetFallbackTriggered = false
private var connectedTransports: Set<ConnectionTransport> = emptySet()
```

Reemplazar `startTransportsLocked` por:

```kotlin
private fun startTransportsLocked(core: SessionCore) {
    transportStates.clear()
    connectedTransports = emptySet()
    bleFallbackStarted = false
    internetFallbackStarted = false
    internetFallbackTriggered = false
    startLocalTransportLocked(core, LinkKind.WIFI_DIRECT)
    transportFallbackJob?.cancel()
    transportFallbackJob = scope.launch { runTransportFallback(core) }
}

private fun startLocalTransportLocked(core: SessionCore, kind: LinkKind): Boolean {
    val capability = if (kind == LinkKind.WIFI_DIRECT) Capability.WIFI_DIRECT else Capability.BLE_L2CAP
    if (!runtimePermissions.isGranted(capability)) {
        transportStates[kind] = TransportState.PERMISSION_DENIED
        return false
    }
    val adapter = transportFactory.create(kind)
    if (adapter == null) {
        transportStates[kind] = TransportState.UNAVAILABLE
        return false
    }
    transportStates[kind] = TransportState.STARTING
    adapters += adapter
    return try {
        adapter.start(core) { state ->
            scope.launch {
                mutex.withLock {
                    transportStates[kind] = state
                    if (state == TransportState.UNAVAILABLE || state == TransportState.PERMISSION_DENIED) {
                        maybeStartBleFallbackLocked(core)
                    }
                    publish()
                }
            }
        }
        true
    } catch (error: Exception) {
        diag("transport ${kind.name} start error=${error.javaClass.name}")
        transportStates[kind] = TransportState.UNAVAILABLE
        false
    }
}

private suspend fun runTransportFallback(core: SessionCore) {
    var elapsed = 0L
    while (true) {
        val connected = withContext(ioDispatcher) {
            runCatching { core.connectedLinkKinds() }.getOrDefault(emptySet())
        }
        val internetConnected = withContext(ioDispatcher) {
            runCatching { core.internetState() == "connected" }.getOrDefault(false)
        }
        val connectedSnapshot = buildSet {
            if (LinkKind.WIFI_DIRECT in connected) add(ConnectionTransport.WIFI_DIRECT)
            if (LinkKind.BLE_L2CAP in connected) add(ConnectionTransport.BLE_L2CAP)
            if (internetConnected) add(ConnectionTransport.INTERNET)
        }
        val localConnected = connected.any { it == LinkKind.WIFI_DIRECT || it == LinkKind.BLE_L2CAP }
        val anyConnected = localConnected || internetConnected
        var startInternet = false
        mutex.withLock {
            if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
            if (connectedTransports != connectedSnapshot) {
                connectedTransports = connectedSnapshot
                publish()
            }
            if (!anyConnected) {
                val wifiState = transportStates[LinkKind.WIFI_DIRECT]
                maybeStartBleFallbackLocked(
                    core,
                    force = wifiState == TransportState.PERMISSION_DENIED ||
                        wifiState == TransportState.UNAVAILABLE ||
                        elapsed >= LOCAL_BLE_GRACE_MS,
                )
                if (elapsed >= LOCAL_INTERNET_FALLBACK_MS && !internetFallbackTriggered) {
                    internetFallbackTriggered = true
                    startInternet = true
                }
            }
        }
        if (startInternet) {
            startInternetFallback(core)
        }
        delay(FALLBACK_POLL_MS)
        elapsed += FALLBACK_POLL_MS
    }
}

private fun maybeStartBleFallbackLocked(core: SessionCore, force: Boolean = true) {
    if (bleFallbackStarted || activeCore !== core) return
    if (!force) return
    bleFallbackStarted = true
    val started = startLocalTransportLocked(core, LinkKind.BLE_L2CAP)
    if (started) {
        announceLocked { audioCue.playTransportFallback(TransportFallback.TO_BLUETOOTH) }
    }
    publish()
}

private suspend fun startInternetFallback(core: SessionCore) {
    val code = withContext(ioDispatcher) {
        runCatching { core.startInternetOffer() }.getOrNull()
    } ?: return
    mutex.withLock {
        if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
        _status.value = _status.value.copy(
            transportFallback = TransportFallback.TO_INTERNET,
            internetFallbackOffer = code,
        )
        announceLocked { audioCue.playTransportFallback(TransportFallback.TO_INTERNET) }
    }
}
```

Para la cola compartida, reemplazar la cola específica de participantes por `private val queuedAnnouncements = ArrayDeque<() -> Unit>()` y usar:

```kotlin
private fun announceLocked(action: () -> Unit) {
    if (localAnnouncementPending) queuedAnnouncements.addLast(action) else action()
}
```

En `scheduleConnectionCue`, al ejecutar el aviso local: `audioCue.playConnected(groupName)`, `localAnnouncementPending = false`, y drenar `queuedAnnouncements.removeFirst()()` en orden. Los avisos de participantes y fallback usan `announceLocked { ... }`.

En `stopSessionLocked()` cancelar `transportFallbackJob`, resetear flags, `connectedTransports = emptySet()` y limpiar `queuedAnnouncements`; en `publish()` conservar `participants`, `connectedTransports` y `transportFallback`/`internetFallbackOffer` actuales según estado activo.

En `AndroidSessionPorts.kt` implementar `playTransportFallback`:

```kotlin
override fun playTransportFallback(fallback: TransportFallback) {
    val text = when (fallback) {
        TransportFallback.TO_BLUETOOTH -> context.getString(R.string.fallback_to_bluetooth)
        TransportFallback.TO_INTERNET -> context.getString(R.string.fallback_to_internet)
    }
    Log.i("JumpVoiceCue", "playTransportFallback fallback=$fallback")
    mainHandler.post { playOnMain(text, flush = false) }
}
```

- [ ] **Paso 4: Ejecutar tests y verificar**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: PASS.

- [ ] **Paso 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt
git commit -m "feat(android): add automatic transport fallback and notifications"
```

---

### Tarea 4: UI de aviso, oferta automática y strings finales

**Archivos:**
- Modificar: `ui/JumpVoiceViewModel.kt`, `ui/JumpVoiceApp.kt`, `ui/SessionControls.kt`, `ui/InternetScreen.kt`, `res/values/strings.xml`, `res/values-es/strings.xml`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt`

**Interfaces:**
- Consume: `SessionStatus.transportFallback`, `internetFallbackOffer`, `connectedTransports`, `SessionPhase`.
- Produce: `AppState.transportNotice: String?`, `AppState.openInternetP2p: Boolean`, `consumeInternetFallbackOpen()`; strings de fallback y estado de conexión; navegación a `InternetScreen`.

- [ ] **Paso 1: Agregar strings y camino de navegación**

Agregar a `values/strings.xml`:

```xml
<string name="fallback_to_bluetooth">No Wi-Fi Direct link. Trying Bluetooth.</string>
<string name="fallback_to_internet">No local connection. Opening Internet P2P.</string>
<string name="connection_status_connected">Connected · %1$s</string>
<string name="connection_status_connecting">Connecting…</string>
```

Agregar a `values-es/strings.xml`:

```xml
<string name="fallback_to_bluetooth">Sin enlace Wi‑Fi Direct. Probando Bluetooth.</string>
<string name="fallback_to_internet">Sin conexión local. Abriendo Internet P2P.</string>
<string name="connection_status_connected">Conectado · %1$s</string>
<string name="connection_status_connecting">Conectando…</string>
```

En `JumpVoiceViewModel.kt`, dentro del collector de `sessionController.status`, mapear:

```kotlin
val fallbackNotice = when (status.transportFallback) {
    TransportFallback.TO_BLUETOOTH -> app.getString(R.string.fallback_to_bluetooth)
    TransportFallback.TO_INTERNET -> app.getString(R.string.fallback_to_internet)
    null -> null
}
```

guardar `transportNotice = fallbackNotice`; si `status.internetFallbackOffer != null` y es un código nuevo, actualizar `internetOfferCode = status.internetFallbackOffer` y `openInternetP2p = true`. Al detener sesión, limpiar `transportNotice = null`, `openInternetP2p = false` y la oferta. Agregar `fun consumeInternetFallbackOpen() { _state.update { it.copy(openInternetP2p = false) } }` (o método análogo en el ViewModel).

En `JumpVoiceApp.kt`, observar:

```kotlin
LaunchedEffect(state.openInternetP2p) {
    if (state.openInternetP2p) {
        viewModel.consumeInternetFallbackOpen()
        route = "internet"
    }
}
```

Asegurarse de que la ruta `internet` se pueda abrir desde este efecto sin perder el `internetOfferCode` ya cargado.

En `SessionControls.kt`, dentro de la tarjeta y cuando `state.session.phase == SessionPhase.ACTIVE`, mostrar debajo de `activeGroupId` el estado de conexión:

```kotlin
if (state.session.phase == SessionPhase.ACTIVE) {
    Text(
        text = connectionStatusText(state.session.connectedTransports),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
```

Agregar el helper al final de `SessionControls.kt`:

```kotlin
@Composable
private fun connectionStatusText(transports: Set<ConnectionTransport>): String {
    val labels = mapOf(
        ConnectionTransport.WIFI_DIRECT to stringResource(R.string.transport_wifi_direct),
        ConnectionTransport.BLE_L2CAP to stringResource(R.string.transport_bluetooth),
        ConnectionTransport.INTERNET to stringResource(R.string.transport_internet),
    )
    val names = ConnectionTransport.entries.filter { it in transports }.map { labels.getValue(it) }
    return if (names.isEmpty()) {
        stringResource(R.string.connection_status_connecting)
    } else {
        stringResource(R.string.connection_status_connected, names.joinToString(" + "))
    }
}
```

Importar `com.agustingigena.jumpvoice.session.ConnectionTransport` en `SessionControls.kt`.

También mostrar el aviso de texto debajo de los controles/participantes:

```kotlin
state.transportNotice?.let { notice ->
    Spacer(Modifier.height(8.dp))
    Text(
        text = notice,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
```

En `InternetScreen.kt`, mostrar el mismo aviso si `state.transportNotice != null` cerca del estado de Internet y conservar el código/QR generado.

- [ ] **Paso 2: Agregar test de ViewModel para aviso y evento de apertura**

En `JumpVoiceViewModelTest.kt`, agregar un caso con un `SessionController` falso que emita `SessionStatus(phase = ACTIVE, transportFallback = TransportFallback.TO_INTERNET, internetFallbackOffer = "offer-code", connectedTransports = setOf(ConnectionTransport.INTERNET))` y verificar:

```kotlin
assertEquals("Sin conexión local. Abriendo Internet P2P.", viewModel.state.value.transportNotice)
assertTrue(viewModel.state.value.openInternetP2p)
assertEquals("offer-code", viewModel.state.value.internetOfferCode)
assertEquals(setOf(ConnectionTransport.INTERNET), viewModel.state.value.session.connectedTransports)
viewModel.consumeInternetFallbackOpen()
assertFalse(viewModel.state.value.openInternetP2p)
```

En `TransportFallbackOrderTest.kt`, agregar un test del orden de presentación de transportes conectados:

```kotlin
@Test
fun connectedTransportOrderIsWifiThenBluetoothThenInternet() {
    assertEquals(
        listOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.BLE_L2CAP, ConnectionTransport.INTERNET),
        ConnectionTransport.entries,
    )
}
```

- [ ] **Paso 3: Ejecutar tests y verificación en emulador**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.JumpVoiceViewModelTest' --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: PASS.

Instalar el APK debug en el emulador y verificar: Ajustes muestra la tarjeta informativa sin radios; con una sesión activa sin pares locales y tras el timeout se abre Internet P2P una vez con oferta/QR visible; el aviso de fallback aparece en texto y el log `JumpVoiceCue` registra la locución; en la tarjeta de sesión se ve `Conectado · Wi‑Fi Direct`/`Bluetooth`/`Internet P2P` según el enlace autenticado, o `Conectando…` mientras no hay ninguno.

- [ ] **Paso 4: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModel.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/InternetScreen.kt android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml android/app/src/test/java/com/agustingigena/jumpvoice/ui/JumpVoiceViewModelTest.kt android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportFallbackOrderTest.kt
git commit -m "feat(android): show transport fallback notices and connection status"
```

---

## Autorevisión del plan

- **Cobertura del spec:** se elimina la preferencia y los radios, se conserva la prioridad del router, se arranca Wi‑Fi Direct antes que Bluetooth, se abre Internet P2P una vez tras el timeout sin enlaces locales, se avisa por voz y texto, y se conserva el flujo manual de Internet. Las pruebas cubren timings, permisos, ausencia de fallback cuando hay enlace local y encolado de avisos.
- **Sin placeholders:** cada tarea incluye archivos, interfaces, pasos, código y comandos de test.
- **Consistencia de tipos:** `TransportFallback` se define en `SessionModels.kt`; `SessionAudioCue.playTransportFallback` recibe ese enum; `connectedLinkKinds()` devuelve `Set<LinkKind>` y `LOCAL_TRANSPORT_ORDER` contiene `LinkKind.WIFI_DIRECT` y `LinkKind.BLE_L2CAP`.
- **Prerrequisito:** este plan asume ejecutado antes el plan de avatares para compartir `SessionStatus.participants`, la cola de anuncios TTS y la interfaz `SessionAudioCue`.
