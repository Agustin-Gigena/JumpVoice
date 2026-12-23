# Sesión sola, reintento de transportes y verificación de enlaces Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Mantener una sesión activa aunque el nodo esté solo, reintentar transportes superiores cada 30 s sin cortar el enlace actual y exigir verificación bidireccional/periódica antes de contar un enlace como conectado.

**Architecture:** La app Android reemplaza el fallback único por un supervisor de transportes con un portador activo y candidatos breves; la política de prioridades/tiempos vive en un objeto puro `TransportPolicy`. La verificación de enlaces vive en el binding Rust (`bindings/src/link_verify.rs` + `bindings/src/session.rs`) para cubrir Wi‑Fi Direct, BLE L2CAP e Internet por igual, y expone `verified_link_kinds()` hacia Kotlin mediante `SessionCore.verifiedTransports()`.

**Tech Stack:** Rust 1.96, UniFFI, kotlinx-coroutines-test, Kotlin Android, JUnit 4, Jetpack Compose strings.

## Global Constraints

- Android minSdk 29; no bumpear versión ni publicar release en este plan.
- No agregar dependencias Gradle ni crates nuevas.
- Spec: `docs/superpowers/specs/2026-12-23-solo-node-transport-retries-design.md`.
- La verificación de enlaces vive en `bindings/`; `core/` no cambia.
- `WIFI_DIRECT > BLE_L2CAP > INTERNET`; un solo portador activo; candidatos superiores se prueban sin cortar el portador actual.
- Verificación inicial: `VERIFY`/`VERIFY_ACK` con nonce de 16 bytes en ambos sentidos tras `HELLO`/`AUTH`.
- Verificación periódica: cada 5 s; 2 intervalos consecutivos sin ACK marcan el enlace como caído.
- Solo los enlaces verificados cuentan como conectados, se anuncian y transportan audio.
- Sin TTS, notificaciones ni `postSessionFailure` por sondeo/reintento en espera.
- Textos en inglés y español; specs y planes en español; commits Conventional Commits.

---

### Task 1: Máquina pura de verificación de enlaces en Rust

**Files:**
- Create: `bindings/src/link_verify.rs`
- Modify: `bindings/src/lib.rs` (agregar `mod link_verify;`)
- Test: tests embebidos en `bindings/src/link_verify.rs`

**Interfaces:**
- Consumes: nada de Android ni de audio.
- Produces:
  - `LinkVerifier::new(now_ms: u64, nonce: [u8; 16]) -> (LinkVerifier, VerifyAction)`
  - `LinkVerifier::tick(now_ms: u64, next_nonce: [u8; 16]) -> Option<VerifyAction>`
  - `LinkVerifier::on_verify(nonce: [u8; 16]) -> VerifyAction`
  - `LinkVerifier::on_verify_ack(nonce: [u8; 16]) -> bool`
  - `LinkVerifier::is_verified() -> bool`
  - `const VERIFY_INTERVAL_MS: u64 = 5_000;`
  - `const MAX_MISSED_VERIFICATIONS: u8 = 2;`

- [ ] **Step 1: Escribir los tests de la máquina de verificación**

Crear `bindings/src/link_verify.rs` con los tests y el esqueleto vacío de tipos:

```rust
#[cfg(test)]
mod tests {
    use super::*;

    fn nonce(value: u8) -> [u8; VERIFY_NONCE_LEN] {
        [value; VERIFY_NONCE_LEN]
    }

    #[test]
    fn initial_verification_requires_peer_request_and_own_ack() {
        let (mut verifier, action) = LinkVerifier::new(0, nonce(1));
        assert!(matches!(action, VerifyAction::SendChallenge(n) if n == nonce(1)));
        assert!(!verifier.is_verified());

        assert_eq!(verifier.on_verify(nonce(2)), VerifyAction::SendAck(nonce(2)));
        assert!(!verifier.is_verified());

        assert!(verifier.on_verify_ack(nonce(1)));
        assert!(verifier.is_verified());
    }

    #[test]
    fn wrong_ack_is_ignored() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        assert_eq!(verifier.on_verify(nonce(2)), VerifyAction::SendAck(nonce(2)));

        assert!(!verifier.on_verify_ack(nonce(9)));
        assert!(!verifier.is_verified());
    }

    #[test]
    fn valid_ack_resets_missed_counter_and_periodic_tick_uses_new_nonce() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        verifier.on_verify(nonce(2));
        assert!(verifier.on_verify_ack(nonce(1)));
        assert!(verifier.is_verified());

        assert_eq!(verifier.tick(4_999, nonce(3)), None);
        assert_eq!(
            verifier.tick(5_000, nonce(3)),
            Some(VerifyAction::SendChallenge(nonce(3)))
        );
        assert!(verifier.on_verify_ack(nonce(3)));
        assert_eq!(
            verifier.tick(10_000, nonce(4)),
            Some(VerifyAction::SendChallenge(nonce(4)))
        );
    }

    #[test]
    fn two_consecutive_missed_intervals_fail_the_link() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        verifier.on_verify(nonce(2));
        assert!(verifier.on_verify_ack(nonce(1)));

        assert_eq!(
            verifier.tick(5_000, nonce(3)),
            Some(VerifyAction::SendChallenge(nonce(3)))
        );
        assert_eq!(
            verifier.tick(10_000, nonce(4)),
            Some(VerifyAction::SendChallenge(nonce(4)))
        );
        assert_eq!(verifier.tick(15_000, nonce(5)), Some(VerifyAction::Failed));
        assert!(!verifier.is_verified());
    }
}
```

- [ ] **Step 2: Ejecutar el test para verificar que falla**

Run: `cargo test -p jumpvoice-bindings link_verify -- --nocapture`
Expected: FAIL por tipos `LinkVerifier` / `VerifyAction` no definidos.

- [ ] **Step 3: Implementar la máquina pura**

En `bindings/src/link_verify.rs`, arriba del módulo de tests:

```rust
pub const VERIFY_NONCE_LEN: usize = 16;
pub const VERIFY_INTERVAL_MS: u64 = 5_000;
pub const MAX_MISSED_VERIFICATIONS: u8 = 2;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum VerifyAction {
    SendAck([u8; VERIFY_NONCE_LEN]),
    SendChallenge([u8; VERIFY_NONCE_LEN]),
    Failed,
}

#[derive(Clone, Debug)]
pub struct LinkVerifier {
    pending: Option<[u8; VERIFY_NONCE_LEN]>,
    last_attempt_ms: u64,
    peer_reached: bool,
    own_ack: bool,
    verified: bool,
    missed: u8,
}

impl LinkVerifier {
    pub fn new(now_ms: u64, nonce: [u8; VERIFY_NONCE_LEN]) -> (Self, VerifyAction) {
        let verifier = Self {
            pending: Some(nonce),
            last_attempt_ms: now_ms,
            peer_reached: false,
            own_ack: false,
            verified: false,
            missed: 0,
        };
        (verifier, VerifyAction::SendChallenge(nonce))
    }

    pub fn is_verified(&self) -> bool {
        self.verified
    }

    pub fn on_verify(&mut self, nonce: [u8; VERIFY_NONCE_LEN]) -> VerifyAction {
        self.peer_reached = true;
        self.update_verified();
        VerifyAction::SendAck(nonce)
    }

    pub fn on_verify_ack(&mut self, nonce: [u8; VERIFY_NONCE_LEN]) -> bool {
        if self.pending != Some(nonce) {
            return false;
        }
        self.pending = None;
        self.own_ack = true;
        self.missed = 0;
        self.update_verified();
        true
    }

    pub fn tick(
        &mut self,
        now_ms: u64,
        next_nonce: [u8; VERIFY_NONCE_LEN],
    ) -> Option<VerifyAction> {
        if now_ms.saturating_sub(self.last_attempt_ms) < VERIFY_INTERVAL_MS {
            return None;
        }
        if self.pending.is_some() {
            self.missed = self.missed.saturating_add(1);
            if self.missed >= MAX_MISSED_VERIFICATIONS {
                self.verified = false;
                self.pending = None;
                return Some(VerifyAction::Failed);
            }
        }
        self.pending = Some(next_nonce);
        self.last_attempt_ms = now_ms;
        Some(VerifyAction::SendChallenge(next_nonce))
    }

    fn update_verified(&mut self) {
        if self.peer_reached && self.own_ack {
            self.verified = true;
        }
    }
}
```

Modificar `bindings/src/lib.rs` para declarar `mod link_verify;` con `pub mod link_verify;`.

- [ ] **Step 4: Ejecutar los tests y verificar verde**

Run: `cargo test -p jumpvoice-bindings link_verify -- --nocapture`
Expected: 4 tests PASS.

- [ ] **Step 5: Commit**

```bash
git add bindings/src/link_verify.rs bindings/src/lib.rs
git commit -m "feat(bindings): add link verification state machine"
```

---

### Task 2: Política pura de transportes en Android

**Files:**
- Create: `android/app/src/main/java/com/agustingigena/jumpvoice/session/TransportPolicy.kt`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportPolicyTest.kt`

**Interfaces:**
- Consumes: `ConnectionTransport`, `LinkKind`.
- Produces:
  - `TransportPolicy.ORDER: List<ConnectionTransport>`
  - `TransportPolicy.lowerThan(carrier: ConnectionTransport?): ConnectionTransport?`
  - `TransportPolicy.higherThan(carrier: ConnectionTransport?): List<ConnectionTransport>`
  - `TransportPolicy.highest(transports: Set<ConnectionTransport>): ConnectionTransport?`
  - `TransportPolicy.probeWindowMs(kind: LinkKind): Long`
  - `TransportPolicy.initialDeadlineMs(transport: ConnectionTransport): Long?`
  - `TransportPolicy.retryDue(elapsedMs: Long, lastProbeRoundStartMs: Long?): Boolean`

- [ ] **Step 1: Escribir el test de la política**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportPolicyTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPolicyTest {
    @Test
    fun orderIsWifiThenBluetoothThenInternet() {
        assertEquals(
            listOf(
                ConnectionTransport.WIFI_DIRECT,
                ConnectionTransport.BLE_L2CAP,
                ConnectionTransport.INTERNET,
            ),
            TransportPolicy.ORDER,
        )
    }

    @Test
    fun lowerAndHigherTransportSelectionFollowsOrder() {
        assertNull(TransportPolicy.lowerThan(ConnectionTransport.INTERNET))
        assertEquals(ConnectionTransport.BLE_L2CAP, TransportPolicy.lowerThan(ConnectionTransport.WIFI_DIRECT))
        assertEquals(ConnectionTransport.INTERNET, TransportPolicy.lowerThan(ConnectionTransport.BLE_L2CAP))
        assertEquals(
            listOf(ConnectionTransport.WIFI_DIRECT, ConnectionTransport.BLE_L2CAP),
            TransportPolicy.higherThan(ConnectionTransport.INTERNET),
        )
        assertEquals(listOf(ConnectionTransport.WIFI_DIRECT), TransportPolicy.higherThan(ConnectionTransport.BLE_L2CAP))
        assertTrue(TransportPolicy.higherThan(ConnectionTransport.WIFI_DIRECT).isEmpty())
    }

    @Test
    fun highestVerifiedTransportWins() {
        assertEquals(
            ConnectionTransport.WIFI_DIRECT,
            TransportPolicy.highest(
                setOf(ConnectionTransport.INTERNET, ConnectionTransport.WIFI_DIRECT),
            ),
        )
        assertEquals(
            ConnectionTransport.BLE_L2CAP,
            TransportPolicy.highest(
                setOf(ConnectionTransport.INTERNET, ConnectionTransport.BLE_L2CAP),
            ),
        )
    }

    @Test
    fun probeWindowsAndRetryCadenceMatchSpec() {
        assertEquals(8_000L, TransportPolicy.probeWindowMs(LinkKind.WIFI_DIRECT))
        assertEquals(7_000L, TransportPolicy.probeWindowMs(LinkKind.BLE_L2CAP))
        assertEquals(8_000L, TransportPolicy.initialDeadlineMs(ConnectionTransport.WIFI_DIRECT))
        assertEquals(15_000L, TransportPolicy.initialDeadlineMs(ConnectionTransport.BLE_L2CAP))
        assertNull(TransportPolicy.initialDeadlineMs(ConnectionTransport.INTERNET))
        assertFalse(TransportPolicy.retryDue(29_999L, 0L))
        assertTrue(TransportPolicy.retryDue(30_000L, 0L))
        assertTrue(TransportPolicy.retryDue(30_000L, null))
    }
}
```

- [ ] **Step 2: Ejecutar el test para verificar que falla**

Run: `./gradlew :app:testPlayDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.TransportPolicyTest'`
Expected: FAIL por `TransportPolicy` no definido.

- [ ] **Step 3: Implementar la política pura**

Crear `TransportPolicy.kt`:

```kotlin
package com.agustingigena.jumpvoice.session

internal object TransportPolicy {
    val ORDER = listOf(
        ConnectionTransport.WIFI_DIRECT,
        ConnectionTransport.BLE_L2CAP,
        ConnectionTransport.INTERNET,
    )

    const val INITIAL_BLE_GRACE_MS = 8_000L
    const val INITIAL_INTERNET_FALLBACK_MS = 15_000L
    const val RETRY_INTERVAL_MS = 30_000L
    const val WIFI_PROBE_MS = 8_000L
    const val BLE_PROBE_MS = 7_000L

    fun lowerThan(carrier: ConnectionTransport?): ConnectionTransport? {
        val index = carrier?.let(ORDER::indexOf) ?: -1
        return ORDER.getOrNull(index + 1)
    }

    fun higherThan(carrier: ConnectionTransport?): List<ConnectionTransport> =
        if (carrier == null) ORDER else ORDER.take(ORDER.indexOf(carrier))

    fun highest(transports: Set<ConnectionTransport>): ConnectionTransport? =
        ORDER.firstOrNull { it in transports }

    fun probeWindowMs(kind: LinkKind): Long = when (kind) {
        LinkKind.WIFI_DIRECT -> WIFI_PROBE_MS
        LinkKind.BLE_L2CAP -> BLE_PROBE_MS
    }

    fun initialDeadlineMs(transport: ConnectionTransport): Long? = when (transport) {
        ConnectionTransport.WIFI_DIRECT -> INITIAL_BLE_GRACE_MS
        ConnectionTransport.BLE_L2CAP -> INITIAL_INTERNET_FALLBACK_MS
        ConnectionTransport.INTERNET -> null
    }

    fun retryDue(elapsedMs: Long, lastProbeRoundStartMs: Long?): Boolean =
        lastProbeRoundStartMs == null || elapsedMs - lastProbeRoundStartMs >= RETRY_INTERVAL_MS
}
```

- [ ] **Step 4: Ejecutar el test y verificar verde**

Run: `./gradlew :app:testPlayDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.TransportPolicyTest'`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/TransportPolicy.kt \
  android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportPolicyTest.kt
git commit -m "feat(android): add pure transport policy"
```

---

### Task 3: Integrar `VERIFY`/`VERIFY_ACK` en el protocolo de sesión Rust

**Files:**
- Modify: `bindings/src/session.rs`
- Uses: `bindings/src/link_verify.rs`

**Interfaces:**
- Consumes: `LinkVerifier`, `VerifyAction`, `VERIFY_NONCE_LEN`.
- Produces:
  - Paquetes `PACKET_VERIFY = 4`, `PACKET_VERIFY_ACK = 5` con payload de 16 bytes.
  - `Session::verified_link_kinds() -> Vec<LinkKind>` (reemplaza `authenticated_link_kinds`).
  - `LinkState.verify: Option<LinkVerifier>` y `LinkState::verified()`.

- [ ] **Step 1: Agregar tipos de paquete y estado de verificación**

En `bindings/src/session.rs`:

```rust
use crate::link_verify::{LinkVerifier, VerifyAction, VERIFY_NONCE_LEN};
const PACKET_VERIFY: u8 = 4;
const PACKET_VERIFY_ACK: u8 = 5;
```

Agregar el helper:

```rust
fn random_verify_nonce() -> Option<[u8; VERIFY_NONCE_LEN]> {
    let mut nonce = [0u8; VERIFY_NONCE_LEN];
    getrandom::getrandom(&mut nonce).ok()?;
    Some(nonce)
}
```

En `struct LinkState` agregar:

```rust
verify: Option<LinkVerifier>,
```

Inicializar `verify: None` en `attach_link` y `install_internet`. Agregar:

```rust
impl LinkState {
    fn verified(&self) -> bool {
        self.authenticated
            && self
                .verify
                .as_ref()
                .is_some_and(LinkVerifier::is_verified)
    }
}
```

- [ ] **Step 2: Exigir verificación antes de contar el enlace**

Reemplazar `authenticated_link_kinds` por:

```rust
pub fn verified_link_kinds(&self) -> Vec<LinkKind> {
    let inner = lock_inner(&self.shared);
    let mut kinds = Vec::new();
    for link in inner.links.values().filter(|link| link.verified()) {
        if !kinds.contains(&link.kind) {
            kinds.push(link.kind);
        }
    }
    kinds
}
```

Cambiar todos los filtros de presencia/topología/audio/envío (`broadcast_local_advertisement`, `flood_advertisement`, `send_data_to_peer`, `authenticated_peers`, `connected_remote_nodes`) de `.filter(|link| link.authenticated)` a `.filter(|link| link.verified())`. En `remove_link`, eliminar el participante solo si `removed.verified()` y no queda otro enlace verificado para ese peer; cambiar `remove_link` para devolver `Option<LinkIo>` y actualizar `detach_link`/`close_internet`/`tick_link_verifications` para usar ese resultado.

- [ ] **Step 3: Iniciar y procesar la verificación**

En `handle_auth`, después de `link.authenticated = true`:

```rust
let Some(local_hello) = self.links.get(&link_id).map(|link| link.local_hello) else { return; };
let Some(nonce) = random_verify_nonce() else { return; };
let (verifier, action) = LinkVerifier::new(self.now_ms(), nonce);
if let Some(link) = self.links.get_mut(&link_id) {
    link.verify = Some(verifier);
}
if let VerifyAction::SendChallenge(nonce) = action {
    self.send_verify_packet(link_id, PACKET_VERIFY, nonce);
}
```

Eliminar de `handle_auth` los `broadcast_local_advertisement()` y `broadcast_presence()` inmediatos: se harán al completar la verificación.

Agregar helpers:

```rust
fn send_verify_packet(&mut self, link_id: i64, packet_type: u8, nonce: [u8; VERIFY_NONCE_LEN]) {
    let mut packet = vec![packet_type];
    packet.extend_from_slice(&nonce);
    self.send_packet(link_id, &packet);
}

fn handle_verify(&mut self, link_id: i64, payload: &[u8]) {
    if payload.len() != VERIFY_NONCE_LEN {
        return;
    }
    let Some(link) = self.links.get(&link_id) else { return; };
    if !link.authenticated {
        return;
    }
    let mut nonce = [0u8; VERIFY_NONCE_LEN];
    nonce.copy_from_slice(payload);
    let action = self.links.get_mut(&link_id).and_then(|link| {
        link.verify.as_mut().map(|verifier| {
            let was_verified = verifier.is_verified();
            let action = verifier.on_verify(nonce);
            (action, was_verified, verifier.is_verified())
        })
    });
    let Some((action, was_verified, now_verified)) = action else { return; };
    if let VerifyAction::SendAck(ack) = action {
        self.send_verify_packet(link_id, PACKET_VERIFY_ACK, ack);
    }
    if !was_verified && now_verified {
        self.broadcast_local_advertisement();
        self.broadcast_presence();
    }
}

fn handle_verify_ack(&mut self, link_id: i64, payload: &[u8]) {
    if payload.len() != VERIFY_NONCE_LEN {
        return;
    }
    let Some(link) = self.links.get(&link_id) else { return; };
    if !link.authenticated {
        return;
    }
    let mut nonce = [0u8; VERIFY_NONCE_LEN];
    nonce.copy_from_slice(payload);
    let became_verified = self.links.get_mut(&link_id).is_some_and(|link| {
        link.verify.as_mut().is_some_and(|verifier| {
            let was_verified = verifier.is_verified();
            verifier.on_verify_ack(nonce) && !was_verified && verifier.is_verified()
        })
    });
    if became_verified {
        self.broadcast_local_advertisement();
        self.broadcast_presence();
    }
}
```

En `process_packet` agregar los dos brazos:

```rust
PACKET_VERIFY => self.handle_verify(link_id, &packet[1..]),
PACKET_VERIFY_ACK => self.handle_verify_ack(link_id, &packet[1..]),
```

- [ ] **Step 4: Tick periódico y cierre por fallos**

Agregar a `InnerSession`:

```rust
fn tick_link_verifications(&mut self, now_ms: u64) -> Vec<LinkIo> {
    let mut challenges = Vec::new();
    let mut failed = Vec::new();
    let ids: Vec<i64> = self
        .links
        .iter()
        .filter(|(_, link)| link.authenticated)
        .map(|(id, _)| *id)
        .collect();
    for id in ids {
        let Some(nonce) = random_verify_nonce() else { continue; };
        let action = self
            .links
            .get_mut(&id)
            .and_then(|link| link.verify.as_mut())
            .and_then(|verifier| verifier.tick(now_ms, nonce));
        match action {
            Some(VerifyAction::SendChallenge(nonce)) => challenges.push((id, nonce)),
            Some(VerifyAction::Failed) => failed.push(id),
            _ => {}
        }
    }
    for (id, nonce) in challenges {
        self.send_verify_packet(id, PACKET_VERIFY, nonce);
    }
    let mut closed = Vec::new();
    for id in failed {
        let Some(io) = self.remove_link(id) else { continue; };
        if matches!(io, LinkIo::Internet) {
            if let Some(mut bridge) = self.internet.take() {
                if bridge.link_id == id {
                    bridge.link.close(Instant::now());
                } else {
                    self.internet = Some(bridge);
                }
            }
        } else {
            closed.push(io);
        }
    }
    if !closed.is_empty() || !failed.is_empty() {
        self.broadcast_local_advertisement();
    }
    closed
}
```

En `session_worker`, dentro del bloque de lock:

```rust
let close_ios = inner.tick_link_verifications(inner.now_ms());
```

y fuera del lock, después del bloque:

```rust
for io in close_ios {
    match io {
        LinkIo::Callback(callback) => callback.close(),
        LinkIo::Internet => {}
    }
}
```

Nota: `tick_link_verifications` debe llamarse en cada iteración del worker (10 ms); la propia máquina impone 5 s. Si se cierra un enlace `Internet`, cerrar el puente y no devolver `LinkIo` al exterior.

- [ ] **Step 5: Actualizar tests existentes y compilar Rust**

Ajustar cualquier test que use `authenticated_link_kinds` (debe pasar a `verified_link_kinds`). Ejecutar:

```bash
cargo test -p jumpvoice-bindings
cargo clippy --workspace --all-targets -- -D warnings
```

Expected: todos los tests y clippy PASS.

- [ ] **Step 6: Commit**

```bash
git add bindings/src/session.rs
git commit -m "feat(bindings): require bidirectional verified links"
```

---

### Task 4: Exponer transportes verificados hacia Android

 **Files:**
 - Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`
 - Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt`
 - Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt` (lectura de transportes verificados)
 - Modify: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt` (FakeCore)
 - Modify: `android/app/src/test/java/com/agustingigena/jumpvoice/session/InternetPairingTest.kt` (si aplica default)

**Interfaces:**
- Consumes: `Session::verified_link_kinds()` del binding.
- Produces:
  - `SessionCore.verifiedTransports(): Set<ConnectionTransport> = emptySet()` (reemplaza `connectedLinkKinds()`).

- [ ] **Step 1: Cambiar la interfaz Kotlin**

En `SessionCore.kt` eliminar:

```kotlin
fun connectedLinkKinds(): Set<LinkKind> = emptySet()
```

Agregar:

```kotlin
fun verifiedTransports(): Set<ConnectionTransport> = emptySet()
```

- [ ] **Step 2: Mapear la API UniFFI**

En `UniffiSessionCoreFactory.kt`, cambiar la implementación:

```kotlin
override fun verifiedTransports(): Set<ConnectionTransport> =
    session.verifiedLinkKinds().mapNotNull { kind ->
        when (kind) {
            FfiLinkKind.WIFI_DIRECT -> ConnectionTransport.WIFI_DIRECT
            FfiLinkKind.BLE_L2CAP -> ConnectionTransport.BLE_L2CAP
            FfiLinkKind.INTERNET -> ConnectionTransport.INTERNET
        }
    }.toSet()
```

- [ ] **Step 3: Actualizar fakes y usos en tests**

En `FakeCore` de `SessionCoordinatorTest.kt` reemplazar:

```kotlin
var connectedKinds: Set<LinkKind> = emptySet()
...
override fun connectedLinkKinds() = connectedKinds
```

por:

```kotlin
var verifiedTransportValues: Set<ConnectionTransport> = emptySet()
...
override fun verifiedTransports() = verifiedTransportValues
```

 Reemplazar en los tests `f.cores.core.connectedKinds = setOf(LinkKind.WIFI_DIRECT)` por `f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.WIFI_DIRECT)`, y análogamente BLE/Internet. En `InternetPairingTest`, si `PairingCore` no implementa el método, el default vacío alcanza; no agregar override.

En `SessionCoordinator.kt`, dentro de `runTransportFallback`, cambiar la lectura de enlaces a la nueva API para mantener el proyecto compilando antes del supervisor (Task 5):

```kotlin
val verified = withContext(ioDispatcher) {
    runCatching { core.verifiedTransports() }.getOrDefault(emptySet())
}
val internetState = withContext(ioDispatcher) {
    runCatching { core.internetState() }.getOrDefault("none")
}
val connectedSnapshot = verified
val localConnected = verified.any {
    it == ConnectionTransport.WIFI_DIRECT || it == ConnectionTransport.BLE_L2CAP
}
val internetActive = internetState != "none"
```

 Usar `localConnected` e `internetActive` en el resto de `runTransportFallback`; eliminar la referencia a `core.connectedLinkKinds()`. En los tests que verifican que Internet está conectado, usar `verifiedTransportValues = setOf(ConnectionTransport.INTERNET)` además de mantener `internetStateValue` cuando el test necesite simular `internetState`. Actualizar `statusPublishesConnectedTransportsFromCore` y `localLinkConnectedBeforeTimeoutSkipsBluetoothAndInternet` para usar `verifiedTransportValues` con los transportes verificados esperados.

- [ ] **Step 4: Compilar y correr tests de sesión**

Run:

```bash
./gradlew :app:testPlayDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest' --tests 'com.agustingigena.jumpvoice.session.InternetPairingTest'
```

 Expected: BUILD SUCCESSFUL. Los tests de fallback todavía usan la lógica de una sola pasada; Task 5 los reescribe.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt \
  android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt \
  android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt
git commit -m "feat(android): use verified transports from session core"
```

---

### Task 5: Supervisor de transportes con espera, sondeos y promoción

**Files:**
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt`
- Modify: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`

**Interfaces:**
- Consumes: `TransportPolicy`, `SessionCore.verifiedTransports()`, `InternetPairing`, `SessionAudioCue`.
- Produces: supervisor de 250 ms con:
  - estado inicial Wi‑Fi Direct → Bluetooth (8 s) → Internet (15 s);
  - sondeo de candidatos cada 30 s;
  - promoción solo con enlace verificado;
  - limpieza de adaptadores y emparejamiento de Internet;
  - estado `ACTIVE` sin error cuando no hay pares.

- [ ] **Step 1: Reemplazar el estado de fallback del coordinador**

En `SessionCoordinator.kt` reemplazar flags y listas:

```kotlin
private var transportSupervisorJob: Job? = null
private val adapters = mutableMapOf<LinkKind, TransportAdapter>()
private var baseTransport: ConnectionTransport? = null
private var probeTransport: ConnectionTransport? = null
private var probeStartedMs = 0L
private var transportElapsedMs = 0L
private var lastProbeRoundStartMs: Long? = 0L
private var carrierVerified = false
private var lastInternetAttemptMs: Long? = null
```

Mantener `transportStates`, `connectedTransports`, `internetPairing` y `participantPollJob`.

- [ ] **Step 2: Implementar inicio, tick y parada de adaptadores**

Reemplazar `startTransportsLocked`, `startLocalTransportLocked`, `runTransportFallback`, `maybeStartBleFallbackLocked` y `startInternetFallback` por:

```kotlin
private fun startTransportsLocked(core: SessionCore) {
    transportStates.clear()
    connectedTransports = emptySet()
    internetPairing?.close()
    internetPairing = null
    adapters.clear()
    baseTransport = ConnectionTransport.WIFI_DIRECT
    probeTransport = null
    probeStartedMs = 0L
    transportElapsedMs = 0L
    lastProbeRoundStartMs = 0L
    carrierVerified = false
    lastInternetAttemptMs = null
    startLocalTransportLocked(core, LinkKind.WIFI_DIRECT)
    transportSupervisorJob?.cancel()
    transportSupervisorJob = scope.launch { runTransportSupervisor(core) }
}

private fun startLocalTransportLocked(core: SessionCore, kind: LinkKind): Boolean {
    if (adapters[kind] != null) return true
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
    adapters[kind] = adapter
    return try {
        adapter.start(core) { state ->
            scope.launch {
                mutex.withLock {
                    if (adapters[kind] !== adapter) return@withLock
                    transportStates[kind] = state
                    publish()
                }
            }
        }
        true
    } catch (error: Exception) {
        diag("transport ${kind.name} start error=${error.javaClass.name}")
        transportStates[kind] = TransportState.UNAVAILABLE
        adapters.remove(kind)?.let { runCatching { it.stop() } }
        false
    }
}

private fun stopLocalTransportLocked(kind: LinkKind) {
    adapters.remove(kind)?.let { adapter ->
        runCatching { adapter.stop() }
    }
    transportStates[kind] = TransportState.STOPPED
    publish()
}

private fun stopLocalTransportForLocked(transport: ConnectionTransport) {
    when (transport) {
        ConnectionTransport.WIFI_DIRECT -> stopLocalTransportLocked(LinkKind.WIFI_DIRECT)
        ConnectionTransport.BLE_L2CAP -> stopLocalTransportLocked(LinkKind.BLE_L2CAP)
        ConnectionTransport.INTERNET -> {
            internetPairing?.close()
            internetPairing = null
        }
    }
}

private suspend fun ensureInternetLocked(core: SessionCore) {
    val state = withContext(ioDispatcher) {
        runCatching { core.internetState() }.getOrDefault("none")
    }
    if (state in setOf("connecting", "reconnecting", "connected") && internetPairing != null) return
    val code = withContext(ioDispatcher) {
        runCatching {
            if (state in setOf("connecting", "reconnecting", "connected")) return@runCatching null
            core.startInternetOffer()
        }.getOrNull()
    } ?: return
    mutex.withLock {
        if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
        internetPairing?.close()
        internetPairing = InternetPairing(
            core = core,
            signalClient = pairingSignalClient,
            initialOfferCode = code,
        ).also { it.start() }
    }
}
```

`runTransportSupervisor`:

```kotlin
private suspend fun runTransportSupervisor(core: SessionCore) {
    while (true) {
        val verified = withContext(ioDispatcher) {
            runCatching { core.verifiedTransports() }.getOrDefault(emptySet())
        }
        var needInternet = false
        mutex.withLock {
            if (activeCore !== core || machine.state.phase != SessionPhase.ACTIVE) return@withLock
            if (connectedTransports != verified) {
                connectedTransports = verified
                publish()
            }
            val verifiedCarrier = TransportPolicy.highest(verified)
            if (verifiedCarrier != null) {
                if (!carrierVerified || baseTransport != verifiedCarrier || probeTransport != null) {
                    promoteLocked(verifiedCarrier)
                }
                stepProbeLocked(core)
            } else if (carrierVerified) {
                val lost = baseTransport
                carrierVerified = false
                probeTransport?.let { stopLocalTransportForLocked(it) }
                probeTransport = null
                lost?.let { stopLocalTransportForLocked(it) }
                val next = TransportPolicy.lowerThan(lost)
                baseTransport = next
                lastProbeRoundStartMs = transportElapsedMs
                if (next != null) {
                    if (next == ConnectionTransport.INTERNET) {
                        lastInternetAttemptMs = null
                        needInternet = true
                        lastInternetAttemptMs = transportElapsedMs
                    } else {
                        startLocalTransportLocked(core, next.toLinkKind())
                    }
                }
            } else {
                stepInitialFallbackLocked(core)
                stepProbeLocked(core)
                if (shouldAttemptInternet()) {
                    needInternet = true
                    lastInternetAttemptMs = transportElapsedMs
                }
            }
        }
        if (needInternet) {
            ensureInternetLocked(core)
        }
        delay(FALLBACK_POLL_MS)
        transportElapsedMs += FALLBACK_POLL_MS
    }
}

private fun ConnectionTransport.toLinkKind(): LinkKind = when (this) {
    ConnectionTransport.WIFI_DIRECT -> LinkKind.WIFI_DIRECT
    ConnectionTransport.BLE_L2CAP -> LinkKind.BLE_L2CAP
    ConnectionTransport.INTERNET -> error("Internet is not a local adapter")
}

private fun promoteLocked(carrier: ConnectionTransport) {
    val previous = baseTransport
    if (previous != null && previous != carrier) {
        stopLocalTransportForLocked(previous)
    }
    probeTransport?.let { if (it != carrier) stopLocalTransportForLocked(it) }
    probeTransport = null
    baseTransport = carrier
    carrierVerified = true
    _status.value = _status.value.copy(transportFallback = null)
    publish()
}

private fun stepInitialFallbackLocked(core: SessionCore) {
    val current = baseTransport ?: return
    if (current == ConnectionTransport.INTERNET) return
    val kind = current.toLinkKind()
    val deadline = TransportPolicy.initialDeadlineMs(current) ?: return
    val unavailable = adapters[kind] == null &&
        transportStates[kind] in setOf(TransportState.PERMISSION_DENIED, TransportState.UNAVAILABLE)
    if (transportElapsedMs < deadline && !unavailable) return
    stopLocalTransportForLocked(current)
    val next = TransportPolicy.lowerThan(current) ?: return
    baseTransport = next
    if (next != ConnectionTransport.INTERNET) {
        startLocalTransportLocked(core, next.toLinkKind())
    } else {
        lastInternetAttemptMs = null
    }
    publish()
}

private fun shouldAttemptInternet(): Boolean =
    baseTransport == ConnectionTransport.INTERNET &&
        TransportPolicy.retryDue(transportElapsedMs, lastInternetAttemptMs)

private fun stepProbeLocked(core: SessionCore) {
    val base = baseTransport ?: return
    if (probeTransport == null) {
        if (!TransportPolicy.retryDue(transportElapsedMs, lastProbeRoundStartMs)) return
        val candidates = TransportPolicy.higherThan(base)
        if (candidates.isEmpty()) {
            lastProbeRoundStartMs = transportElapsedMs
            return
        }
        lastProbeRoundStartMs = transportElapsedMs
        startNextProbeLocked(core, candidates, 0)
        return
    }
    val probe = probeTransport ?: return
    val kind = probe.toLinkKind()
    if (transportElapsedMs - probeStartedMs < TransportPolicy.probeWindowMs(kind)) return
    stopLocalTransportForLocked(probe)
    probeTransport = null
    val nextCandidates = TransportPolicy.higherThan(base)
    val probeIndex = nextCandidates.indexOf(probe)
    if (probeIndex >= 0) {
        startNextProbeLocked(core, nextCandidates, probeIndex + 1)
    }
    if (probeTransport == null) {
        publish()
    }
}

private fun startNextProbeLocked(
    core: SessionCore,
    candidates: List<ConnectionTransport>,
    startIndex: Int,
) {
    var index = startIndex
    while (index < candidates.size) {
        val candidate = candidates[index++]
        if (candidate == baseTransport) continue
        if (candidate == ConnectionTransport.INTERNET) continue
        if (startLocalTransportLocked(core, candidate.toLinkKind())) {
            probeTransport = candidate
            probeStartedMs = transportElapsedMs
            publish()
            return
        }
    }
    probeTransport = null
    publish()
}
```

Ajustar `startSessionLocked` para que después de `startTransportsLocked(core)` no se llame a lógica vieja de fallback. En `stopSessionLocked` cancelar `transportSupervisorJob`, cerrar `internetPairing`, detener todos los adaptadores del mapa y limpiar `baseTransport`/`probeTransport`/`carrierVerified`/`lastProbeRoundStartMs`.

Eliminar `bleFallbackStarted`, `internetFallbackTriggered`, `LOCAL_BLE_GRACE_MS` e `LOCAL_INTERNET_FALLBACK_MS` si quedan sin uso. Mantener `FALLBACK_POLL_MS = 250L`.

- [ ] **Step 3: Reescribir los tests de fallback del coordinador**

En `SessionCoordinatorTest.kt` actualizar `FakeTransportFactory` para registrar inicios y paradas por tipo:

```kotlin
private class FakeTransportFactory : TransportFactory {
    val adapters = mutableListOf<TransportAdapter>()
    val startedKinds = mutableListOf<LinkKind>()
    val stoppedKinds = mutableListOf<LinkKind>()
    override fun create(kind: LinkKind): TransportAdapter {
        val adapter = object : TransportAdapter {
            override val kind = kind
            var started = false
            var stopped = false
            override fun start(core: SessionCore, onState: (TransportState) -> Unit) {
                started = true
                startedKinds += kind
                onState(TransportState.ACTIVE)
            }
            override fun stop() {
                stopped = true
                stoppedKinds += kind
            }
        }
        adapters += adapter
        return adapter
    }
}
```

Reemplazar los tests viejos de fallback por estos casos, usando `advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS + FALLBACK_POLL_MS)` y `runCurrent()`:

```kotlin
@Test
fun soloSessionStaysActiveWithoutPeersOrFailure() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(120_000L)
    runCurrent()
    assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
    assertTrue(f.coordinator.status.value.connectedTransports.isEmpty())
    assertTrue(f.notifications.events.none { it.startsWith("stopped:") })
    assertFalse(f.notifications.events.any { it.contains("START_FAILED") })
}

@Test
fun initialSoloSequenceUsesOneCarrierAtATime() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    runCurrent()
    assertEquals(listOf(LinkKind.WIFI_DIRECT), f.transports.startedKinds)
    advanceTimeBy(LOCAL_BLE_GRACE_MS + FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), f.transports.startedKinds)
    assertEquals(listOf(LinkKind.WIFI_DIRECT), f.transports.stoppedKinds)
    advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS - LOCAL_BLE_GRACE_MS + FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(1, f.cores.core.internetOffers)
    assertEquals(listOf(LinkKind.WIFI_DIRECT, LinkKind.BLE_L2CAP), f.transports.stoppedKinds)
    assertTrue(f.coordinator.status.value.connectedTransports.isEmpty())
}

@Test
fun internetCarrierProbesWifiWithoutStoppingInternet() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(30_000L + FALLBACK_POLL_MS)
    runCurrent()
    assertTrue(LinkKind.WIFI_DIRECT in f.transports.startedKinds)
    assertEquals(setOf(ConnectionTransport.INTERNET), f.coordinator.status.value.connectedTransports)
    assertFalse(LinkKind.BLE_L2CAP in f.transports.startedKinds)
}

@Test
fun verifiedWifiCandidatePromotesAndStopsInternet() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(30_000L + FALLBACK_POLL_MS)
    runCurrent()
    f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.WIFI_DIRECT)
    advanceTimeBy(FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(setOf(ConnectionTransport.WIFI_DIRECT), f.coordinator.status.value.connectedTransports)
    assertTrue(LinkKind.WIFI_DIRECT in f.transports.startedKinds)
    assertEquals(ConnectionTransport.WIFI_DIRECT, TransportPolicy.highest(f.coordinator.status.value.connectedTransports))
    assertEquals(null, f.coordinator.status.value.transportFallback)
}

@Test
fun unverifiedProbeIsStoppedAfterWindowAndKeepsInternet() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    f.cores.core.verifiedTransportValues = setOf(ConnectionTransport.INTERNET)
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(30_000L + TransportPolicy.WIFI_PROBE_MS + FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(setOf(ConnectionTransport.INTERNET), f.coordinator.status.value.connectedTransports)
    assertTrue(LinkKind.WIFI_DIRECT in f.transports.stoppedKinds)
}

@Test
fun internetOfferFailureIsRetriedOnNextCycleWithoutStoppingSession() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    f.cores.core.failInternetOffer = true
    assertTrue(f.coordinator.startManualSession())
    advanceTimeBy(LOCAL_INTERNET_FALLBACK_MS + FALLBACK_POLL_MS)
    runCurrent()
    assertEquals(1, f.cores.core.internetOffers)
    assertEquals(SessionPhase.ACTIVE, f.coordinator.status.value.phase)
    f.cores.core.failInternetOffer = false
    advanceTimeBy(30_000L)
    runCurrent()
    assertEquals(2, f.cores.core.internetOffers)
}
```

Modificar `FakeCore.startInternetOffer` existente para agregar `var failInternetOffer = false` y fallar cuando corresponda:

```kotlin
var failInternetOffer = false
override fun startInternetOffer(): String {
    internetOffers += 1
    if (failInternetOffer) error("internet unavailable")
    return "offer-code"
}
```

Actualizar los demás tests que usan `connectedKinds`/`internetStateValue` para usar `verifiedTransportValues` cuando prueben transportes conectados. En particular, `statusPublishesConnectedTransportsFromCore` debe usar un conjunto verificado (`setOf(ConnectionTransport.WIFI_DIRECT)`), y los tests que solo verifican que Internet no se pisa por fallback deben marcar `ConnectionTransport.INTERNET` como verificado.

- [ ] **Step 4: Ejecutar los tests del coordinador y la política**

Run:

```bash
./gradlew :app:testPlayDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest' --tests 'com.agustingigena.jumpvoice.session.TransportPolicyTest'
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt \
  android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt
git commit -m "feat(android): supervise transports with solo waiting and upgrades"
```

---

### Task 6: Estado de espera en UI, guías y verificación final

**Files:**
- Modify: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt`
- Modify: `android/app/src/main/res/values/strings.xml`
- Modify: `android/app/src/main/res/values-es/strings.xml`
- Modify: `docs/en/user-guide.md`
- Modify: `docs/es/user-guide.md`

**Interfaces:**
- Consumes: `SessionStatus.phase` y `SessionStatus.connectedTransports`.
- Produces: texto `connection_status_waiting` en inglés/español y documentación de espera/reintento/verificación.

- [ ] **Step 1: Agregar strings y cambiar el texto de estado**

En `android/app/src/main/res/values/strings.xml` agregar:

```xml
<string name="connection_status_waiting">Waiting for teammates…</string>
```

En `android/app/src/main/res/values-es/strings.xml` agregar:

```xml
<string name="connection_status_waiting">Esperando compañeros…</string>
```

En `SessionControls.kt`, cambiar la llamada para pasar también si hay transportes:

```kotlin
if (state.session.phase == SessionPhase.ACTIVE) {
    Text(
        text = connectionStatusText(state.session.connectedTransports),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
```

y cambiar la función:

```kotlin
@Composable
private fun connectionStatusText(transports: Set<ConnectionTransport>): String {
    if (transports.isEmpty()) {
        return stringResource(R.string.connection_status_waiting)
    }
    val labels = mapOf(
        ConnectionTransport.WIFI_DIRECT to stringResource(R.string.transport_wifi_direct),
        ConnectionTransport.BLE_L2CAP to stringResource(R.string.transport_bluetooth),
        ConnectionTransport.INTERNET to stringResource(R.string.transport_internet),
    )
    val names = ConnectionTransport.entries.filter { it in transports }.map { labels.getValue(it) }
    return stringResource(R.string.connection_status_connected, names.joinToString(" + "))
}
```

- [ ] **Step 2: Actualizar guías de usuario**

En `docs/en/user-guide.md` y `docs/es/user-guide.md`, en la sección de inicio de sesión o solución de problemas, agregar un párrafo equivalente a:

```markdown
If you are the only participant, the session stays active and shows
“Waiting for teammates…”. JumpVoice keeps trying Wi‑Fi Direct, Bluetooth and
Internet P2P silently, retrying higher-priority transports every 30 seconds.
A link is only shown as connected after both devices verify it with
bidirectional verification packets and periodic ping/ack checks.
```

```markdown
Si sos el único participante, la sesión sigue activa y muestra
“Esperando compañeros…”. JumpVoice sigue probando Wi‑Fi Direct, Bluetooth e
Internet P2P en silencio y reintenta los transportes de mayor prioridad cada
30 segundos. Un enlace solo se muestra como conectado después de que ambos
dispositivos lo verifican con paquetes bidireccionales y ping/ack periódicos.
```

- [ ] **Step 3: Verificación final de todo el cambio**

Run:

```bash
cargo fmt --all -- --check
cargo test -p jumpvoice-bindings
./gradlew :app:testPlayDebugUnitTest
./gradlew :app:assemblePlayDebug
```

Expected: todos los comandos terminan sin errores. Si `cargo fmt` reporta cambios, ejecutar `cargo fmt --all` y volver a correr los tests.

- [ ] **Step 4: Commit final**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt \
  android/app/src/main/res/values/strings.xml \
  android/app/src/main/res/values-es/strings.xml \
  docs/en/user-guide.md docs/es/user-guide.md
git commit -m "feat(android): show waiting state for solo sessions"
```
