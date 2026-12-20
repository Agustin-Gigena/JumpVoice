# Plan de implementación: transporte P2P por internet sin servidor

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Implementar en el núcleo Rust de JumpVoice un transporte peer‑to‑peer por internet sin servidor intermedio: WebRTC Sans‑I/O con `str0m`, candidatos `host`/`srflx` mediante STUN público, intercambio SDP manual autenticado con la clave del grupo, canales de datos SCTP no fiable/sin orden para audio y fiable/ordenado para control, sockets UDP, interfaz `InternetLink`, estados de conexión, reconexión con backoff y pruebas deterministas/integración en Linux.

**Arquitectura:** El módulo `core::internet` separa cuatro piezas: códecs puros y autenticados de señalización y STUN, un motor WebRTC Sans‑I/O (`WebRtcEngine`) que no toca sockets y recibe tiempo/paquetes explícitos, y un adaptador `UdpInternetLink` que maneja un `UdpSocket` no bloqueante y el bucle de `poll`. `WebRtcEngine` usa `str0m` para SDP/ICE/DTLS/SCTP, autentica los códigos de oferta/respuesta con HMAC‑SHA256 usando `GroupKey`, completa el handshake existente (`Hello`/`auth_tag`/`verify_peer`) sobre el canal fiable y entrega a routing frames AEAD opacos con un límite de `MAX_FRAME_BYTES`. No hay TURN, audio ni UI en este plan.

**Stack técnico:** Rust 2021, `str0m` Sans‑I/O (línea `0.33` si está publicada y es compatible; al redactar, última estable disponible `0.26.0`, fijada en `Cargo.lock`), feature `rust-crypto` para evitar cripto nativa problemática en Android, `std::net::UdpSocket`, STUN Binding RFC 5389 implementado en el propio crate, HMAC‑SHA256/base64/getrandom ya presentes en `jumpvoice-core`, `cargo-ndk`/`adb` solo para el spike físico, GitHub Actions existente.

## Restricciones globales

- El núcleo Rust es independiente de la plataforma y compartido con la futura app iOS; este plan no agrega código Android/Kotlin ni UI.
- Todos los crates Rust propios usan `#![forbid(unsafe_code)]`; en `core/src` y `core/tests` está prohibido: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`. La CI de Plan 1 hace el grep correspondiente.
- Sin FFI escrito a mano; los bindings UniFFI siguen aislados en `bindings/`.
- Android 10+ (API 29+) es el piso de la app; v1 valida 2–4 nodos. No hay cuentas, backend de la app ni relay TURN. Si ICE no logra ruta directa, el enlace por internet se informa como no disponible; nunca se cae en silencio a un relay.
- Internet P2P usa `str0m` como stack WebRTC Sans‑I/O. No se usa TURN. Solo se aceptan candidatos `host` y `srflx`; cualquier SDP con `typ relay` se rechaza explícitamente.
- La señalización remota es manual (código copiable o QR generado en la capa Android); este plan produce códigos de texto de una línea. El emparejamiento se autentica con la clave de grupo y los códigos expiran.
- Los frames del mesh (`frame::seal_frame`/`open_frame`, `MAX_FRAME_BYTES = 2048`) se transportan opacos; el transporte no los descifra ni cambia su formato. Canal no fiable/sin orden para frames de audio y canal fiable/ordenado para frames de control.
- El handshake de enlace reutiliza `handshake::{Hello, auth_tag, verify_peer}` y `PROTOCOL_VERSION`; no se modifica el formato existente de `Hello`.
- Specs y planes se escriben solo en español; código, identificadores, comentarios, mensajes de commit, issues y PRs van en inglés.
- Cada tarea termina con un commit enfocado. Stagear solo los archivos listados en esa tarea. Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/`, `android/app/src/main/jniLibs/` ni el Kotlin generado por UniFFI.
- Las pruebas de integración con UDP real se marcan para Linux; los tests del motor usan una red virtual determinista con tiempo explícito, sin `sleep`.
- `str0m` no está probado en CI en Android/iOS: la Tarea 1 es un spike temprano go/no‑go en dispositivo Android físico antes de construir el resto. Si falla, se detiene la implementación y se conserva `InternetLink` como interfaz para un adaptador WebRTC de plataforma.

## Secuencia y dependencias

Este documento es el Plan 5 de la secuencia definida en Plan 1. Las Tareas 1–8 son secuenciales: la Tarea 1 (spike) es un gate; las Tareas 2–4 producen contratos/códecs puros; la Tarea 5 produce el handshake de enlace; la Tarea 6 integra `str0m`; la Tarea 7 agrega sockets UDP; la Tarea 8 cierra reconexión, fallos explícitos y verificación final. No se implementa audio, routing, UI/Android ni bindings nuevos.

## Estructura de archivos

- Modificar `core/Cargo.toml` — dependencia `str0m`.
- Crear `core/examples/str0m_spike.rs` — binario de spike host/Android (autotest loopback con DataChannel).
- Crear `scripts/spike-str0m-android.sh` — compilar con `cargo ndk`, push por `adb` y ejecutar el autotest en dispositivo.
- Crear `docs/superpowers/notes/2026-12-20-str0m-android-spike.md` — resultado go/no‑go del spike (modelo, API Android, versión de `str0m`, salida).
- Modificar `core/src/lib.rs` — exportar `pub mod internet;`.
- Crear `core/src/internet/mod.rs` — configuración común, constantes por defecto y reexports.
- Crear `core/src/internet/error.rs` — `InternetError`.
- Crear `core/src/internet/link.rs` — `LinkState`, `DeliveryClass`, `LinkEvent`, `LinkIdentity`, trait `InternetLink`.
- Crear `core/src/internet/reconnect.rs` — `BackoffConfig`, `Backoff`, `ReconnectController`.
- Crear `core/src/internet/signal.rs` — códigos de oferta/respuesta SDP autenticados.
- Crear `core/src/internet/stun.rs` — cliente STUN Binding mínimo y descubrimiento `srflx`.
- Crear `core/src/internet/auth.rs` — handshake de enlace sobre el canal de control.
- Crear `core/src/internet/engine.rs` — `WebRtcEngine` Sans‑I/O con `str0m`.
- Crear `core/src/internet/udp.rs` — `UdpInternetLink`, socket no bloqueante y bucle de poll.
- Crear `core/tests/internet_link.rs` — tests de contrato/backoff/configuración.
- Crear `core/tests/internet_signal.rs` — tests de códigos de señalización.
- Crear `core/tests/internet_stun.rs` — tests de STUN y servidor falso local.
- Crear `core/tests/internet_auth.rs` — tests de handshake de enlace.
- Crear `core/tests/support/mod.rs` — red virtual determinista para motores WebRTC.
- Crear `core/tests/internet_engine.rs` — tests deterministas de `WebRtcEngine` y frames.
- Crear `core/tests/internet_udp.rs` — integración Linux con UDP real, STUN falso y frames AEAD.
- Crear `core/tests/internet_reconnect.rs` — reconexión, fallos explícitos, ausencia de TURN.

---

### Tarea 1: Spike temprano de `str0m` en Android físico y fijación de dependencia

**Archivos:**
- Modificar: `core/Cargo.toml`, `Cargo.lock`
- Crear: `core/examples/str0m_spike.rs`
- Crear: `scripts/spike-str0m-android.sh`
- Crear: `docs/superpowers/notes/2026-12-20-str0m-android-spike.md`

**Interfaces:**
- Consume: nada del resto de este plan.
- Produce: dependencia `str0m` resuelta y fijada; decisión go/no‑go documentada; binario `str0m_spike` con `--self-test`.

- [ ] **Paso 1: Verificar la versión publicada de `str0m` y fijar la dependencia**

Ejecutar `cargo search str0m --limit 5` y registrar la versión estable más reciente. El pedido exige la línea `0.33` o una estable compatible; al redactar este plan el registro devuelve `0.26.0` y no existe `0.33.0`, por lo que la base verificada es `0.26`. Si al ejecutar ya existe una `0.33.x` estable, usarla y adaptar únicamente la API de `engine.rs`/spike en la Tarea 6. Agregar a `core/Cargo.toml`:

```toml
str0m = { version = "0.26", default-features = false, features = ["rust-crypto"] }
```

No habilitar `default` (evita `examples` y `aws-lc-rs`); `rust-crypto` mantiene la compilación cruzada Android sin OpenSSL/BoringSSL nativo. Confirmar que `Cargo.lock` registra una sola versión de `str0m` y que `cargo tree -p jumpvoice-core -e features | rg str0m` muestra `rust-crypto` y no `aws-lc-rs`.

- [ ] **Paso 2: Crear el autotest loopback de DataChannel**

Crear `core/examples/str0m_spike.rs` con dos instancias `Rtc` unidas por dos `UdpSocket` loopback no bloqueantes (`127.0.0.1:0`), sin red externa:

1. Cada `Rtc` se crea con `Rtc::builder().set_stats_interval(None).build(Instant::now())` y recibe su `Candidate::host(socket.local_addr()?, "udp")`.
2. La instancia oferente agrega un canal con `ChannelConfig { label: "spike-control".into(), ordered: true, reliability: Reliability::Reliable, ..Default::default() }`, hace `sdp_api().apply()` y obtiene `offer`/`pending`; la respondente hace `sdp_api().accept_offer(offer)`; la oferente aplica `accept_answer(pending, answer)`. Se usa `to_sdp_string()`/`from_sdp_string()` para no depender de JSON.
3. El bucle de cada lado respeta el invariante de mutación única de `str0m`: después de cada mutación (`handle_input`, `Channel::write`, SDP) drena `poll_output()` hasta `Output::Timeout`, envía cada `Output::Transmit` por su socket y procesa `Output::Event`.
4. Al recibir `Event::ChannelOpen` en el oferente, escribe `b"spike-ping"` con `channel.write(true, ...)`; al recibir `Event::ChannelData` en la respondente con ese payload, imprime exactamente `str0m self-test passed` y sale con código 0. Si pasan 5 segundos sin completar, imprime `str0m self-test failed: timeout` y sale con código 1.
5. Aceptar el argumento `--self-test`; sin argumentos, imprimir uso y salir con código 2.

El ejemplo solo usa API pública de `str0m`; no usa `unsafe` ni crates nuevos.

- [ ] **Paso 3: Verificar el autotest en el host**

Ejecutar:

```bash
cargo run -p jumpvoice-core --example str0m_spike -- --self-test
```

Esperado: salida `str0m self-test passed` y código 0 en menos de 5 segundos. Si falla por diferencias de API entre la versión fijada y lo esperado, corregir el ejemplo y volver a ejecutar antes de continuar.

- [ ] **Paso 4: Crear el script de spike Android y ejecutarlo en un dispositivo físico**

Crear `scripts/spike-str0m-android.sh` con `set -euo pipefail`, `cd` a la raíz del repo y:

```bash
cargo ndk -t arm64-v8a build --release -p jumpvoice-core --example str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} push \
  target/aarch64-linux-android/release/examples/str0m_spike /data/local/tmp/str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} shell chmod +x /data/local/tmp/str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} shell /data/local/tmp/str0m_spike --self-test
```

Ejecutar `bash scripts/spike-str0m-android.sh` con un teléfono Android 10+ `arm64-v8a` conectado por USB y depuración USB habilitada. Esperado: `str0m self-test passed` en el dispositivo; sin crashes ni `SIGILL`/`SIGSEGV`. Verificar también que el binario no depende de `libssl`/`libcrypto` del host con `file` y, si existe, `llvm-readelf -d` sobre el ejemplo.

- [ ] **Paso 5: Documentar el resultado go/no-go**

Crear `docs/superpowers/notes/2026-12-20-str0m-android-spike.md` en español con: fecha, modelo y versión Android/API del dispositivo, ABI, versión exacta de `str0m` y features, comandos ejecutados, salida de `--self-test`, y decisión explícita `GO` o `NO-GO`. Si es `NO-GO`, documentar el fallo y detenerse: no ejecutar las Tareas 2–8 hasta resolverlo; la interfaz `InternetLink` de la Tarea 2 queda como contrato para un adaptador WebRTC de plataforma.

- [ ] **Paso 6: Commit de la Tarea 1**

```bash
git add core/Cargo.toml Cargo.lock core/examples/str0m_spike.rs scripts/spike-str0m-android.sh docs/superpowers/notes/2026-12-20-str0m-android-spike.md
git commit -m "feat(core): spike str0m data channels on Android"
```

No stagear `target/` ni archivos de `.agents/`/`.scratch/`.

---

### Tarea 2: Contrato `InternetLink`, errores, configuración y backoff

**Archivos:**
- Modificar: `core/src/lib.rs`
- Crear: `core/src/internet/mod.rs`
- Crear: `core/src/internet/error.rs`
- Crear: `core/src/internet/link.rs`
- Crear: `core/src/internet/reconnect.rs`
- Crear: `core/tests/internet_link.rs`

**Interfaces:**
- Consume: `crate::ids::{GroupId, NodeId}`, `crate::frame::MAX_FRAME_BYTES`, `crate::PROTOCOL_VERSION`.
- Produce:
  - `LinkState { Connecting, Connected, Reconnecting, Unavailable, Closed }`
  - `DeliveryClass { UnreliableAudio, ReliableControl }`
  - `LinkEvent { StateChanged(LinkState), Frame { delivery: DeliveryClass, bytes: Vec<u8> }, FrameDropped(DeliveryClass), ReconnectScheduled { attempt: u32, delay: Duration }, Failed(InternetError) }`
  - `LinkIdentity { pub group_id: GroupId, pub node_id: NodeId }`
  - `trait InternetLink { fn node_id(&self) -> NodeId; fn state(&self) -> LinkState; fn poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError>; fn send_frame(&mut self, now: Instant, delivery: DeliveryClass, bytes: &[u8]) -> Result<(), InternetError>; fn next_timeout(&self) -> Option<Instant>; fn close(&mut self, now: Instant); }`
  - `InternetError` (todas las variantes listadas abajo, `Clone + Debug + PartialEq + Eq`)
  - `InternetConfig { stun_servers: Vec<String>, stun_attempts: u8, stun_attempt_timeout: Duration, signaling_ttl: Duration, handshake_timeout: Duration, reconnect: BackoffConfig }` con `Default`
  - `BackoffConfig { initial: Duration, max: Duration, multiplier: u32, max_attempts: u32 }`
  - `Backoff::{new, next_delay, reset, stop, attempts}`
  - Constante `DEFAULT_STUN_SERVERS: [&str; 2]`.

- [ ] **Paso 1: Escribir los tests de contrato que fallan**

Crear `core/tests/internet_link.rs`:

```rust
#![forbid(unsafe_code)]

use std::time::Duration;

use jumpvoice_core::internet::link::{DeliveryClass, LinkState};
use jumpvoice_core::internet::reconnect::{Backoff, BackoffConfig};
use jumpvoice_core::internet::{InternetConfig, DEFAULT_STUN_SERVERS};

fn config() -> BackoffConfig {
    BackoffConfig {
        initial: Duration::from_millis(500),
        max: Duration::from_secs(5),
        multiplier: 2,
        max_attempts: 4,
    }
}

#[test]
fn backoff_grows_exponentially_and_caps() {
    let mut backoff = Backoff::new(config());

    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(1000)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(2000)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_secs(4)));
    assert_eq!(backoff.next_delay(), None);
    assert_eq!(backoff.attempts(), 4);
}

#[test]
fn backoff_reset_and_stop_are_explicit() {
    let mut backoff = Backoff::new(config());
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));

    backoff.reset();
    assert_eq!(backoff.attempts(), 0);
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));

    backoff.stop();
    assert_eq!(backoff.next_delay(), None);
    assert_eq!(backoff.attempts(), 1);
}

#[test]
fn default_config_is_explicit_about_no_turn_and_public_stun() {
    let cfg = InternetConfig::default();
    assert_eq!(cfg.stun_servers.len(), DEFAULT_STUN_SERVERS.len());
    assert_eq!(cfg.signaling_ttl, Duration::from_secs(600));
    assert_eq!(cfg.handshake_timeout, Duration::from_secs(15));
    assert_eq!(cfg.reconnect.max_attempts, 6);
    assert_eq!(DeliveryClass::UnreliableAudio, DeliveryClass::UnreliableAudio);
    assert_eq!(LinkState::Connecting, LinkState::Connecting);
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_link`

Esperado: FALLA al compilar porque `jumpvoice_core::internet` no existe.

- [ ] **Paso 3: Implementar módulo, errores, contrato y backoff**

En `core/src/lib.rs` agregar `pub mod internet;` manteniendo `#![forbid(unsafe_code)]` y `#![deny(clippy::mem_forget)]`.

Crear `core/src/internet/error.rs` con:

```rust
#[derive(Clone, Debug, PartialEq, Eq, thiserror::Error)]
pub enum InternetError {
    #[error("io error: {0}")]
    Io(String),
    #[error("stun discovery failed")]
    StunUnavailable,
    #[error("invalid signaling code")]
    InvalidSignaling,
    #[error("signaling code expired")]
    SignalingExpired,
    #[error("signaling group mismatch")]
    GroupMismatch,
    #[error("signaling is for a different exchange")]
    ExchangeMismatch,
    #[error("relay candidates are not supported")]
    RelayNotSupported,
    #[error("sdp negotiation failed: {0}")]
    Sdp(String),
    #[error("link protocol error: {0}")]
    Protocol(String),
    #[error("message exceeds maximum frame size")]
    FrameTooLarge,
    #[error("link is not connected")]
    NotConnected,
    #[error("channel is backpressured")]
    Backpressure,
    #[error("link handshake failed")]
    HandshakeFailed,
    #[error("no direct route available")]
    NoDirectRoute,
    #[error("peer closed the link")]
    PeerClosed,
    #[error("link is closed")]
    Closed,
}
```

Ningún error incluye claves, nonces ni SDP completo.

Crear `core/src/internet/link.rs`:

```rust
use std::net::SocketAddr;
use std::time::{Duration, Instant};

use crate::ids::{GroupId, NodeId};

use super::error::InternetError;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LinkState {
    Connecting,
    Connected,
    Reconnecting,
    Unavailable,
    Closed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DeliveryClass {
    UnreliableAudio,
    ReliableControl,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum LinkEvent {
    StateChanged(LinkState),
    Frame {
        delivery: DeliveryClass,
        bytes: Vec<u8>,
    },
    FrameDropped(DeliveryClass),
    ReconnectScheduled { attempt: u32, delay: Duration },
    Failed(InternetError),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkIdentity {
    pub group_id: GroupId,
    pub node_id: NodeId,
}

pub trait InternetLink {
    fn node_id(&self) -> NodeId;
    fn state(&self) -> LinkState;
    fn poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError>;
    fn send_frame(
        &mut self,
        now: Instant,
        delivery: DeliveryClass,
        bytes: &[u8],
    ) -> Result<(), InternetError>;
    fn next_timeout(&self) -> Option<Instant>;
    fn close(&mut self, now: Instant);
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OutboundDatagram {
    pub destination: SocketAddr,
    pub contents: Vec<u8>,
}
```

`OutboundDatagram` queda en `link.rs` para no filtrar tipos de `str0m`.

Crear `core/src/internet/reconnect.rs` con `BackoffConfig::default()` (`initial` 500 ms, `max` 30 s, `multiplier` 2, `max_attempts` 6) y `Backoff` acumulando `attempts` y el próximo retardo. `next_delay()` devuelve `None` si `stopped` o `attempts >= max_attempts`; si no, devuelve el retardo actual, incrementa `attempts`, y actualiza el próximo retardo a `min(delay * multiplier, max)` (usar `Duration::saturating_mul`/`min`). `stop()` fija `stopped = true`; `reset()` deja `attempts = 0` y el retardo inicial.

Crear `core/src/internet/mod.rs`:

```rust
pub mod error;
pub mod link;
pub mod reconnect;

use std::time::Duration;

use crate::frame::MAX_FRAME_BYTES;

pub use error::InternetError;
pub use link::{
    DeliveryClass, InternetLink, LinkEvent, LinkIdentity, LinkState, OutboundDatagram,
};
pub use reconnect::{Backoff, BackoffConfig};

pub const DEFAULT_STUN_SERVERS: [&str; 2] =
    ["stun.cloudflare.com:3478", "stun.l.google.com:19302"];
pub const SIGNALING_TTL: Duration = Duration::from_secs(600);
pub const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);
pub const STUN_ATTEMPTS: u8 = 3;
pub const STUN_ATTEMPT_TIMEOUT: Duration = Duration::from_millis(500);

#[derive(Clone, Debug)]
pub struct InternetConfig {
    pub stun_servers: Vec<String>,
    pub stun_attempts: u8,
    pub stun_attempt_timeout: Duration,
    pub signaling_ttl: Duration,
    pub handshake_timeout: Duration,
    pub reconnect: BackoffConfig,
}

impl Default for InternetConfig {
    fn default() -> Self {
        Self {
            stun_servers: DEFAULT_STUN_SERVERS.iter().map(|s| s.to_string()).collect(),
            stun_attempts: STUN_ATTEMPTS,
            stun_attempt_timeout: STUN_ATTEMPT_TIMEOUT,
            signaling_ttl: SIGNALING_TTL,
            handshake_timeout: HANDSHAKE_TIMEOUT,
            reconnect: BackoffConfig::default(),
        }
    }
}

// Keep this near the config so every transport path has one size limit.
pub const MAX_INTERNET_FRAME_BYTES: usize = MAX_FRAME_BYTES;
```

- [ ] **Paso 4: Formatear, testear y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_link
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 3 tests; Clippy sin warnings.

- [ ] **Paso 5: Commit de la Tarea 2**

```bash
git add core/src/lib.rs core/src/internet/mod.rs core/src/internet/error.rs core/src/internet/link.rs core/src/internet/reconnect.rs core/tests/internet_link.rs
git commit -m "feat(core): add internet link contract and backoff"
```

---

### Tarea 3: Códigos manuales SDP/ICE autenticados con la clave del grupo

**Archivos:**
- Crear: `core/src/internet/signal.rs`
- Modificar: `core/src/internet/mod.rs` (exportar `signal`)
- Crear: `core/tests/internet_signal.rs`

**Interfaces:**
- Consume: `GroupId`, `NodeId`, `GroupKey`; `hmac`, `sha2`, `base64`, `getrandom` ya en `core/Cargo.toml`; `InternetError`.
- Produce:
  - `const OFFER_PREFIX: &str = "jvo1";`
  - `const ANSWER_PREFIX: &str = "jva1";`
  - `const MAX_SDP_BYTES: usize = 4096;`
  - `const MAX_SIGNALING_CODE_BYTES: usize = 8192;`
  - `enum SignalKind { Offer, Answer }`
  - `struct SignalingMessage { pub kind: SignalKind, pub group_id: GroupId, pub from: NodeId, pub exchange_id: [u8; 16], pub expires_at_unix: u64, pub sdp: String }`
  - `fn new_exchange_id() -> Result<[u8; 16], InternetError>`
  - `fn encode_signaling(key: &GroupKey, message: &SignalingMessage) -> Result<String, InternetError>`
  - `fn decode_signaling(key: &GroupKey, code: &str, expected_kind: SignalKind, expected_group: GroupId, now_unix: u64) -> Result<SignalingMessage, InternetError>`
  - `fn validate_sdp(sdp: &str) -> Result<(), InternetError>` (pública para pruebas y para el motor).

- [ ] **Paso 1: Escribir los tests de señalización que fallan**

Crear `core/tests/internet_signal.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::signal::{
    decode_signaling, encode_signaling, new_exchange_id, validate_sdp, SignalKind,
    SignalingMessage, MAX_SDP_BYTES,
};
use jumpvoice_core::internet::InternetError;
use jumpvoice_core::invite::GroupKey;

const NOW: u64 = 1_800_000_000;

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn message(kind: SignalKind) -> SignalingMessage {
    SignalingMessage {
        kind,
        group_id: GroupId::from_bytes([1; 16]),
        from: NodeId::from_bytes([2; 16]),
        exchange_id: [3; 16],
        expires_at_unix: NOW + 600,
        sdp: "v=0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n".to_string(),
    }
}

#[test]
fn offer_and_answer_round_trip_with_prefixes() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    assert!(offer.starts_with("jvo1."));
    assert_eq!(offer.lines().count(), 1);

    let decoded = decode_signaling(
        &key(),
        &offer,
        SignalKind::Offer,
        GroupId::from_bytes([1; 16]),
        NOW,
    )
    .unwrap();
    assert_eq!(decoded, message(SignalKind::Offer));

    let answer = encode_signaling(&key(), &message(SignalKind::Answer)).unwrap();
    assert!(answer.starts_with("jva1."));
    assert_eq!(
        decode_signaling(
            &key(),
            &answer,
            SignalKind::Answer,
            GroupId::from_bytes([1; 16]),
            NOW
        )
        .unwrap(),
        message(SignalKind::Answer)
    );
}

#[test]
fn wrong_key_tampering_and_wrong_group_are_rejected() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    let wrong_key = GroupKey::from_bytes([9; 32]);

    assert_eq!(
        decode_signaling(
            &wrong_key,
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );

    let mut tampered = offer.clone().into_bytes();
    let mid = tampered.len() / 2;
    tampered[mid] = if tampered[mid] == b'A' { b'B' } else { b'A' };
    let tampered = String::from_utf8(tampered).unwrap();
    assert_eq!(
        decode_signaling(
            &key(),
            &tampered,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );

    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([4; 16]),
            NOW
        ),
        Err(InternetError::GroupMismatch)
    );
}

#[test]
fn expired_and_wrong_kind_codes_are_rejected() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW + 600
        ),
        Err(InternetError::SignalingExpired)
    );
    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Answer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );
}

#[test]
fn exchange_ids_are_fresh_and_limits_hold() {
    let a = new_exchange_id().unwrap();
    let b = new_exchange_id().unwrap();
    assert_ne!(a, b);

    let mut too_big = message(SignalKind::Offer);
    too_big.sdp = "x".repeat(MAX_SDP_BYTES + 1);
    assert_eq!(
        encode_signaling(&key(), &too_big),
        Err(InternetError::InvalidSignaling)
    );
}

#[test]
fn relay_candidates_are_rejected_explicitly() {
    let sdp = "v=0\r\n\
a=candidate:1 1 udp 2122260223 10.0.0.2 5000 typ host\r\n\
a=candidate:2 1 udp 1686052607 203.0.113.5 5000 typ srflx raddr 10.0.0.2 rport 5000\r\n\
a=candidate:3 1 udp 41885439 198.51.100.9 3478 typ relay raddr 203.0.113.5 rport 5000\r\n";
    assert_eq!(validate_sdp(sdp), Err(InternetError::RelayNotSupported));

    let no_relay = "v=0\r\n\
a=candidate:1 1 udp 2122260223 10.0.0.2 5000 typ host\r\n\
a=candidate:2 1 udp 1686052607 203.0.113.5 5000 typ srflx raddr 10.0.0.2 rport 5000\r\n";
    validate_sdp(no_relay).unwrap();
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_signal`

Esperado: FALLA al compilar porque `jumpvoice_core::internet::signal` no existe.

- [ ] **Paso 3: Implementar el códec autenticado**

Crear `core/src/internet/signal.rs`. Formato exacto del payload antes de base64url:

```text
group_id[16] | from[16] | exchange_id[16] | expires_at_unix u64 big-endian | sdp_len u16 big-endian | sdp_utf8[sdp_len]
```

Código final: `"{prefix}.{base64url_nopad(payload)}.{base64url_nopad(tag)}"`, donde `tag = HMAC-SHA256(key, prefix_bytes || payload)` y `prefix` es `jvo1` para oferta o `jva1` para respuesta. Reglas de `encode_signaling` y `decode_signaling`:

1. `encode_signaling`: validar `sdp.len() <= MAX_SDP_BYTES`, `sdp` UTF‑8 sin NUL, `validate_sdp`, usar el prefijo de `message.kind`; serializar; firmar; devolver string ASCII de una línea. Si excede `MAX_SIGNALING_CODE_BYTES`, `Err(InvalidSignaling)`.
2. `decode_signaling`: rechazar `code.len() > MAX_SIGNALING_CODE_BYTES`; exigir exactamente tres partes separadas por `.`; exigir que la primera parte sea el prefijo de `expected_kind` (`InvalidSignaling` en caso contrario); decodificar payload y tag con `URL_SAFE_NO_PAD`; exigir tag de 32 bytes; recalcular HMAC sobre `prefix.as_bytes() || payload` y verificar con `Mac::verify_slice` (comparación en tiempo constante). Cualquier fallo de decodificación/firma devuelve `InvalidSignaling` antes de parsear campos.
3. Con la firma válida: parsear longitudes exactas (`payload.len() >= 58`, `sdp_len` coincide con el resto, UTF‑8 válido); extraer `group_id`, `from`, `exchange_id`, `expires_at_unix` y `sdp`; si `message.kind != expected_kind` o `now_unix >= expires_at_unix` devolver `SignalingExpired`/`InvalidSignaling`; si `group_id != expected_group` devolver `GroupMismatch`; llamar `validate_sdp`; devolver el mensaje.
4. `validate_sdp(sdp)`: rechazar vacío, más de `MAX_SDP_BYTES` bytes, NUL, y cualquier línea `a=candidate:` cuyo token posterior a `typ ` sea distinto de `host` o `srflx`; si es `relay` devolver `RelayNotSupported`, si es otro tipo devolver `InvalidSignaling`. No reinterpretar ni modificar el SDP.
5. `new_exchange_id`: 16 bytes de `getrandom::getrandom`, mapeando fallo a `InternetError::Io("random source failed".into())`.

Exportar `pub mod signal;` en `core/src/internet/mod.rs`.

- [ ] **Paso 4: Formatear, testear y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_signal
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 5 tests; Clippy sin warnings.

- [ ] **Paso 5: Commit de la Tarea 3**

```bash
git add core/src/internet/signal.rs core/src/internet/mod.rs core/tests/internet_signal.rs
git commit -m "feat(core): add authenticated manual SDP signaling codes"
```

---

### Tarea 4: Descubrimiento `host`/`srflx` con STUN público

**Archivos:**
- Crear: `core/src/internet/stun.rs`
- Modificar: `core/src/internet/mod.rs` (exportar `stun` y `DEFAULT_STUN_SERVERS` ya definido)
- Crear: `core/tests/internet_stun.rs`

**Interfaces:**
- Consume: `InternetConfig`, `InternetError`, `DEFAULT_STUN_SERVERS`, `getrandom`.
- Produce:
  - `struct DiscoveredSocket { pub socket: UdpSocket, pub local_addr: SocketAddr, pub srflx_addr: SocketAddr }`
  - `fn encode_binding_request(transaction_id: [u8; 12]) -> [u8; 20]`
  - `fn decode_binding_response(packet: &[u8], transaction_id: &[u8; 12]) -> Result<SocketAddr, InternetError>`
  - `fn bind_and_discover(server: &str, config: &InternetConfig) -> Result<DiscoveredSocket, InternetError>`
  - `fn bind_and_discover_any(config: &InternetConfig) -> Result<DiscoveredSocket, InternetError>`

- [ ] **Paso 1: Escribir los tests de STUN que fallan**

Crear `core/tests/internet_stun.rs` con un servidor STUN falso en loopback. El servidor lee un Binding Request, valida tipo `0x0001` y cookie mágica, y responde con tipo `0x0101`, el mismo transaction ID y un atributo `XOR-MAPPED-ADDRESS` que, por defecto, codifica la dirección `source` del cliente (así el candidato `srflx` queda en loopback y sirve para integrar con UDP real). El helper del test construye la respuesta a mano (sin usar el código de producción para no tautologizar el codec).

```rust
#![forbid(unsafe_code)]

use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::thread;
use std::time::Duration;

use jumpvoice_core::internet::stun::{
    bind_and_discover, decode_binding_response, encode_binding_request,
};
use jumpvoice_core::internet::{InternetConfig, InternetError};

fn xor_mapped_v4(addr: SocketAddr) -> [u8; 8] {
    let ip = match addr.ip() {
        IpAddr::V4(ip) => ip.octets(),
        IpAddr::V6(_) => panic!("test helper expects v4"),
    };
    let port = addr.port() ^ 0x2112;
    let ip = [
        ip[0] ^ 0x21,
        ip[1] ^ 0x12,
        ip[2] ^ 0xA4,
        ip[3] ^ 0x42,
    ];
    [
        0x00, 0x20, 0x00, 0x08, 0x00, 0x01,
        (port >> 8) as u8, port as u8,
        ip[0], ip[1], ip[2], ip[3],
    ]
}

fn spawn_fake_stun(reply: bool) -> (SocketAddr, thread::JoinHandle<()>) {
    let server = UdpSocket::bind("127.0.0.1:0").unwrap();
    let addr = server.local_addr().unwrap();
    let handle = thread::spawn(move || {
        let mut buf = [0u8; 128];
        let (n, source) = server.recv_from(&mut buf).unwrap();
        if !reply || n < 20 || buf[0..2] != [0x00, 0x01] {
            return;
        }
        let mut response = Vec::new();
        response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
        response.extend_from_slice(&buf[4..20]);
        response.extend_from_slice(&xor_mapped_v4(source));
        server.send_to(&response, source).unwrap();
    });
    (addr, handle)
}

#[test]
fn codec_encodes_request_and_decodes_xor_mapped_address() {
    let tid = [9u8; 12];
    let request = encode_binding_request(tid);
    assert_eq!(request[0..2], [0x00, 0x01]);
    assert_eq!(&request[4..8], &[0x21, 0x12, 0xA4, 0x42]);
    assert_eq!(&request[8..20], &tid);

    let mapped = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(203, 0, 113, 5)), 40000);
    let mut response = Vec::new();
    response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
    response.extend_from_slice(&[0x21, 0x12, 0xA4, 0x42]);
    response.extend_from_slice(&tid);
    response.extend_from_slice(&xor_mapped_v4(mapped));
    assert_eq!(decode_binding_response(&response, &tid), Ok(mapped));
    assert_eq!(
        decode_binding_response(&response, &[8u8; 12]),
        Err(InternetError::StunUnavailable)
    );
}

#[test]
fn discover_returns_host_socket_and_srflx_address() {
    let (server, handle) = spawn_fake_stun(true);
    let mut cfg = InternetConfig::default();
    cfg.stun_attempts = 2;
    cfg.stun_attempt_timeout = Duration::from_millis(300);

    let discovered = bind_and_discover(&server.to_string(), &cfg).unwrap();
    assert_eq!(discovered.local_addr.ip(), IpAddr::V4(Ipv4Addr::LOCALHOST));
    assert_eq!(discovered.srflx_addr, discovered.local_addr);
    assert!(discovered.socket.local_addr().is_ok());
    handle.join().unwrap();
}

#[test]
fn missing_stun_response_fails_explicitly() {
    let (server, handle) = spawn_fake_stun(false);
    let mut cfg = InternetConfig::default();
    cfg.stun_attempts = 1;
    cfg.stun_attempt_timeout = Duration::from_millis(100);

    assert_eq!(
        bind_and_discover(&server.to_string(), &cfg).unwrap_err(),
        InternetError::StunUnavailable
    );
    handle.join().unwrap();
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_stun`

Esperado: FALLA al compilar porque `jumpvoice_core::internet::stun` no existe.

- [ ] **Paso 3: Implementar el cliente STUN RFC 5389 mínimo**

Crear `core/src/internet/stun.rs`:

1. `encode_binding_request`: bytes `[0x00, 0x01, 0x00, 0x00]` + cookie `0x2112A442` big-endian + 12 bytes de `transaction_id` = 20 bytes. `transaction_id` se genera con `getrandom::getrandom` en `bind_and_discover`.
2. `decode_binding_response`: exigir `packet.len() >= 20`, tipo exacto `0x0101`, cookie mágica y transaction ID igual; leer `message_length = u16` de bytes 2..4; exigir `message_length % 4 == 0` y `packet.len() == 20 + message_length`; recorrer atributos TLV con padding a múltiplo de 4 dentro de límites; buscar tipo `0x0020` (`XOR-MAPPED-ADDRESS`); validar longitud 8 (IPv4) o 20 (IPv6), byte reservado 0, familia 1/2; des‑XOR del puerto con los 16 bits altos de la cookie y de la IP con la cookie (IPv4) o cookie+transaction ID (IPv6); devolver `SocketAddr`. Cualquier malformación/no coincidencia -> `Err(InternetError::StunUnavailable)`.
3. `bind_and_discover(server, config)`:
   - resolver `server.to_socket_addrs()`; si falla o está vacío -> `StunUnavailable`; usar la primera dirección con soporte IPv4/IPv6 según su familia.
   - crear un socket sonda `UdpSocket::bind` en `0.0.0.0:0`/`[::]:0`, `connect(remote)`, obtener `local_ip = probe.local_addr()?.ip()`, descartar la sonda. Esto obtiene la IP de la interfaz de salida sin dependencias externas.
   - bindear el socket real a `SocketAddr::new(local_ip, 0)`; guardar `local_addr`.
   - para cada intento en `1..=config.stun_attempts.max(1)`: fijar `set_read_timeout(Some(config.stun_attempt_timeout))`; generar transaction ID; enviar `encode_binding_request` con `send_to(remote)`; recibir en bucle hasta que venza el timeout: si `decode_binding_response` devuelve `Ok(addr)` con el transaction ID actual, devolver `DiscoveredSocket { socket, local_addr, srflx_addr: addr }`; ignorar paquetes ajenos/malformados y seguir leyendo; en `WouldBlock`/`TimedOut` pasar al siguiente intento; otros errores de E/S -> `InternetError::Io(e.to_string())`.
   - si se agotan intentos -> `Err(InternetError::StunUnavailable)` sin caer a candidato solo `host`.
4. `bind_and_discover_any(config)`: iterar `config.stun_servers` en orden, devolver el primer `Ok`; si todos fallan devolver `StunUnavailable`; nunca consultar TURN.
5. Exportar `pub mod stun;` en `mod.rs`. Añadir prueba de IPv6 en el codec usando un paquete sintético con `xor_mapped_v6` (la misma lógica de atributo con longitud 20, familia 2 y XOR con cookie+txid) para cubrir la rama IPv6.

- [ ] **Paso 4: Formatear, testear y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_stun
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan al menos 4 tests (incluido IPv6); Clippy sin warnings.

- [ ] **Paso 5: Commit de la Tarea 4**

```bash
git add core/src/internet/stun.rs core/src/internet/mod.rs core/tests/internet_stun.rs
git commit -m "feat(core): discover host and srflx candidates via public STUN"
```

---

### Tarea 5: Handshake de enlace sobre el canal de control

**Archivos:**
- Crear: `core/src/internet/auth.rs`
- Modificar: `core/src/internet/mod.rs` (exportar `auth`)
- Crear: `core/tests/internet_auth.rs`

**Interfaces:**
- Consume: `handshake::{Hello, auth_tag, verify_peer}`, `GroupId`, `NodeId`, `GroupKey`, `PROTOCOL_VERSION`, `InternetError`.
- Produce:
  - `enum AuthRole { Initiator, Responder }`
  - `enum AuthAction { SendProof(Vec<u8>), Authenticated, Application(Vec<u8>), Ignore }`
  - `struct LinkAuth`
  - `LinkAuth::new(role: AuthRole, key: GroupKey, group_id: GroupId, node_id: NodeId) -> Result<Self, InternetError>`
  - `LinkAuth::hello_payload(&self) -> Vec<u8>`
  - `LinkAuth::handle_control(&mut self, payload: &[u8]) -> Result<AuthAction, InternetError>`
  - `LinkAuth::is_authenticated(&self) -> bool`
  - `LinkAuth::peer_node_id(&self) -> Option<NodeId>`

- [ ] **Paso 1: Escribir los tests de handshake de enlace que fallan**

Crear `core/tests/internet_auth.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::auth::{AuthAction, AuthRole, LinkAuth};
use jumpvoice_core::internet::InternetError;
use jumpvoice_core::invite::GroupKey;

fn auth(role: AuthRole, node: [u8; 16]) -> LinkAuth {
    LinkAuth::new(
        role,
        GroupKey::from_bytes([7; 32]),
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes(node),
    )
    .unwrap()
}

#[test]
fn both_sides_exchange_hello_and_proof_and_authenticate() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);

    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    assert_eq!(hello_i.len(), 66);
    assert_eq!(hello_i[0], 1);

    let proof_r = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };
    assert_eq!(proof_r.len(), 33);
    assert_eq!(proof_r[0], 2);

    let proof_i = match initiator.handle_control(&hello_r).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };

    assert_eq!(
        responder.handle_control(&proof_i).unwrap(),
        AuthAction::Authenticated
    );
    assert_eq!(
        initiator.handle_control(&proof_r).unwrap(),
        AuthAction::Authenticated
    );
    assert!(initiator.is_authenticated());
    assert!(responder.is_authenticated());
    assert_eq!(initiator.peer_node_id(), Some(NodeId::from_bytes([3; 16])));
    assert_eq!(responder.peer_node_id(), Some(NodeId::from_bytes([2; 16])));
}

#[test]
fn tampered_proof_and_wrong_key_fail() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);
    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    let mut proof = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };
    let _ = initiator.handle_control(&hello_r).unwrap();
    proof[1] ^= 0x01;
    assert_eq!(
        initiator.handle_control(&proof),
        Err(InternetError::HandshakeFailed)
    );

    let mut wrong = LinkAuth::new(
        AuthRole::Initiator,
        GroupKey::from_bytes([9; 32]),
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
    )
    .unwrap();
    let mut good = auth(AuthRole::Responder, [3; 16]);
    let hello_good = good.hello_payload();
    let proof_good = match good.handle_control(&wrong.hello_payload()).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    let _ = wrong.handle_control(&hello_good).unwrap();
    assert_eq!(
        wrong.handle_control(&proof_good),
        Err(InternetError::HandshakeFailed)
    );
}

#[test]
fn application_payloads_are_opaque_after_authentication() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);
    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    let proof_r = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    let proof_i = match initiator.handle_control(&hello_r).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    responder.handle_control(&proof_i).unwrap();
    initiator.handle_control(&proof_r).unwrap();

    assert_eq!(
        initiator.handle_control(&[1u8, 2, 3]).unwrap(),
        AuthAction::Application(vec![1, 2, 3])
    );
    assert_eq!(
        responder.handle_control(&[]).unwrap(),
        AuthAction::Application(vec![])
    );
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_auth`

Esperado: FALLA al compilar porque `jumpvoice_core::internet::auth` no existe.

- [ ] **Paso 3: Implementar el handshake de enlace reutilizando `handshake`**

Crear `core/src/internet/auth.rs`. Formato de mensajes en el canal de control (antes de autenticar):

```text
Hello: [1][version u8][group_id 16][node_id 16][nonce 32]       -> 66 bytes
Proof: [2][auth_tag 32]                                         -> 33 bytes
```

Implementación:

1. `LinkAuth::new` valida que `role` y los IDs no cambian; crea `Hello::new(group_id, node_id)`; si falla la fuente aleatoria -> `HandshakeFailed`. Guarda `key`, `role`, `local_hello`, `peer_hello: Option<Hello>`, `authenticated = false`.
2. `hello_payload()` devuelve exactamente el formato anterior con `PROTOCOL_VERSION`, `group_id`, `node_id`, `nonce`.
3. `handle_control(payload)`:
   - Si `authenticated` es true, devuelve `AuthAction::Application(payload.to_vec())` sin interpretar bytes (los frames AEAD del mesh pueden empezar con cualquier valor).
   - Si `payload` está vacío -> `HandshakeFailed`.
   - Tipo 1: exigir `payload.len() == 66`; parsear `Hello { version, group_id, node_id, nonce }` con longitudes exactas; rechazar un segundo Hello (`HandshakeFailed`); guardar `peer_hello`; construir `(initiator_hello, responder_hello)` según `role` (si `Initiator`: local, peer; si `Responder`: peer, local); llamar `auth_tag(&key, &initiator, &responder).map_err(|_| HandshakeFailed)`; devolver `SendProof([2] + tag)`.
   - Tipo 2: exigir `payload.len() == 33`; exigir `peer_hello` presente; tomar `tag: [u8; 32]` de `payload[1..]`; construir el par ordenado por rol; llamar `verify_peer(&key, &initiator, &responder, &tag).map_err(|_| HandshakeFailed)`; si ok marcar `authenticated = true` y devolver `Authenticated`.
   - Cualquier otro tipo o longitud -> `HandshakeFailed`.
4. `peer_node_id()` devuelve `peer_hello.map(|h| h.node_id)`.
5. No se serializa `Hello` con JSON ni se agrega nombre visible: el formato actual de `handshake::Hello` es la fuente de verdad. `derive_link_key` queda disponible para la capa de sesión/routing; este transporte no la usa porque los frames del mesh se cifran con AEAD de grupo.
6. Exportar `pub mod auth;` en `mod.rs`.

- [ ] **Paso 4: Formatear, testear y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_auth
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 3 tests; Clippy sin warnings.

- [ ] **Paso 5: Commit de la Tarea 5**

```bash
git add core/src/internet/auth.rs core/src/internet/mod.rs core/tests/internet_auth.rs
git commit -m "feat(core): authenticate internet links over the control channel"
```

---

### Tarea 6: Motor WebRTC Sans‑I/O con `str0m`, oferta/respuesta, DTLS/SCTP y red virtual determinista

**Archivos:**
- Crear: `core/src/internet/engine.rs`
- Modificar: `core/src/internet/mod.rs` (exportar `engine`)
- Crear: `core/tests/support/mod.rs`
- Crear: `core/tests/internet_engine.rs`

**Interfaces:**
- Consume: `str0m::{Rtc, Candidate, Input, Output, Event, IceConnectionState, RtcError}`, `str0m::change::{SdpOffer, SdpAnswer}`, `str0m::channel::{ChannelConfig, ChannelData, ChannelId, Reliability}`, `str0m::net::{Receive, Protocol}`; `signal`; `stun` no se usa en el motor; `auth::{AuthRole, AuthAction, LinkAuth}`; `frame::{FrameKind, FrameHeader, MAX_FRAME_BYTES}` (solo límites/tests); `LinkIdentity`, `LinkState`, `DeliveryClass`, `LinkEvent`, `OutboundDatagram`, `InternetConfig`, `InternetError`.
- Produce:
  - `struct OfferEngine { pub code: String, pub engine: WebRtcEngine, pub output: EngineOutput }`
  - `struct AnswerEngine { pub code: String, pub engine: WebRtcEngine, pub output: EngineOutput }`
  - `struct EngineOutput { pub transmits: Vec<OutboundDatagram>, pub events: Vec<LinkEvent>, pub timeout: Option<Instant> }`
  - `WebRtcEngine::create_offer(now: Instant, now_unix: u64, group_key: GroupKey, identity: LinkIdentity, local: SocketAddr, srflx: SocketAddr, config: &InternetConfig) -> Result<OfferEngine, InternetError>`
  - `WebRtcEngine::accept_offer(now: Instant, now_unix: u64, group_key: GroupKey, identity: LinkIdentity, local: SocketAddr, srflx: SocketAddr, code: &str, config: &InternetConfig) -> Result<AnswerEngine, InternetError>`
  - `WebRtcEngine::accept_answer(&mut self, now: Instant, now_unix: u64, code: &str) -> Result<EngineOutput, InternetError>`
  - `WebRtcEngine::handle_datagram(&mut self, now: Instant, source: SocketAddr, local: SocketAddr, bytes: &[u8]) -> EngineOutput`
  - `WebRtcEngine::handle_timeout(&mut self, now: Instant) -> EngineOutput`
  - `WebRtcEngine::send_frame(&mut self, now: Instant, delivery: DeliveryClass, bytes: &[u8]) -> Result<EngineOutput, InternetError>`
  - `WebRtcEngine::state(&self) -> LinkState`
  - `WebRtcEngine::next_timeout(&self) -> Option<Instant>`
  - `WebRtcEngine::close(&mut self, now: Instant) -> EngineOutput`
  - `WebRtcEngine::node_id(&self) -> NodeId`

- [ ] **Paso 1: Escribir la red virtual y los tests de motor que fallan**

Crear `core/tests/support/mod.rs` con una red virtual determinista:

```rust
#![forbid(unsafe_code)]

use std::net::SocketAddr;
use std::time::Instant;

use jumpvoice_core::internet::engine::{EngineOutput, WebRtcEngine};

pub struct VirtualNet {
    endpoints: Vec<(Vec<SocketAddr>, SocketAddr)>,
    queue: Vec<(SocketAddr, SocketAddr, Vec<u8>)>, // source, destination, payload
    pub now: Instant,
    pub drop_all: bool,
    pub reverse_order: bool,
}

impl VirtualNet {
    pub fn new(now: Instant) -> Self {
        Self {
            endpoints: Vec::new(),
            queue: Vec::new(),
            now,
            drop_all: false,
            reverse_order: false,
        }
    }

    pub fn attach(&mut self, local: SocketAddr, srflx: SocketAddr) {
        self.endpoints.push((vec![local, srflx], local));
    }

    pub fn enqueue(&mut self, from: SocketAddr, output: EngineOutput) {
        if self.drop_all {
            return;
        }
        for datagram in output.transmits {
            self.queue.push((from, datagram.destination, datagram.contents));
        }
    }

    pub fn deliver_once(&mut self, engines: &mut [(&mut WebRtcEngine, SocketAddr)]) {
        let batch: Vec<_> = if self.reverse_order {
            self.queue.drain(..).rev().collect()
        } else {
            self.queue.drain(..).collect()
        };
        for (source, destination, payload) in batch {
            for (engine, local) in engines.iter_mut() {
                let matches = self.endpoints.iter().any(|(addrs, own)| {
                    *own == *local && addrs.contains(&destination)
                });
                if matches {
                    let out = engine.handle_datagram(self.now, source, *local, &payload);
                    self.enqueue(*local, out);
                    break;
                }
            }
        }
    }
}
```

El helper puede simplificarse durante la implementación siempre que conserve: tiempo explícito, entrega única, capacidad de descartar todo el tráfico, invertir el orden y mapear `local`/`srflx` al motor receptor. No usar `sleep` ni sockets reales en este test.

Crear `core/tests/internet_engine.rs` con tests:

```rust
#![forbid(unsafe_code)]

mod support;

use std::net::SocketAddr;
use std::time::{Duration, Instant};

use jumpvoice_core::frame::{open_frame, seal_frame, FrameHeader, FrameKind, ReplayWindow};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::engine::WebRtcEngine;
use jumpvoice_core::internet::{
    DeliveryClass, InternetConfig, InternetError, LinkEvent, LinkIdentity, LinkState,
};
use jumpvoice_core::invite::GroupKey;
use support::VirtualNet;

const GROUP: GroupId = GroupId::from_bytes([1; 16]);
const A: NodeId = NodeId::from_bytes([2; 16]);
const B: NodeId = NodeId::from_bytes([3; 16]);

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn config() -> InternetConfig {
    let mut cfg = InternetConfig::default();
    cfg.handshake_timeout = Duration::from_secs(5);
    cfg
}

fn identity(node: NodeId) -> LinkIdentity {
    LinkIdentity { group_id: GROUP, node_id: node }
}

fn connect_pair() -> (WebRtcEngine, WebRtcEngine, SocketAddr, SocketAddr, VirtualNet) {
    let now = Instant::now();
    let local_a: SocketAddr = "10.0.0.1:5000".parse().unwrap();
    let srflx_a: SocketAddr = "203.0.113.1:5000".parse().unwrap();
    let local_b: SocketAddr = "10.0.0.2:6000".parse().unwrap();
    let srflx_b: SocketAddr = "203.0.113.2:6000".parse().unwrap();

    let offer = WebRtcEngine::create_offer(
        now, 1_800_000_000, key(), identity(A), local_a, srflx_a, &config(),
    ).unwrap();
    let answer = WebRtcEngine::accept_offer(
        now, 1_800_000_000, key(), identity(B), local_b, srflx_b, &offer.code, &config(),
    ).unwrap();
    let mut a = offer.engine;
    let mut b = answer.engine;
    let offer_output = offer.output;
    let answer_output = answer.output;
    let answer_applied = a.accept_answer(now, 1_800_000_000, &answer.code).unwrap();

    let mut net = VirtualNet::new(now);
    net.attach(local_a, srflx_a);
    net.attach(local_b, srflx_b);
    net.enqueue(local_a, offer_output);
    net.enqueue(local_b, answer_output);
    net.enqueue(local_a, answer_applied);
    (a, b, local_a, local_b, net)
}

fn drive_until_connected(
    a: &mut WebRtcEngine,
    b: &mut WebRtcEngine,
    local_a: SocketAddr,
    local_b: SocketAddr,
    net: &mut VirtualNet,
) -> (Vec<LinkEvent>, Vec<LinkEvent>) {
    let mut events_a = Vec::new();
    let mut events_b = Vec::new();
    for _ in 0..200 {
        net.deliver_once(&mut [(a, local_a), (b, local_b)]);
        events_a.extend(a.handle_timeout(net.now).events);
        events_b.extend(b.handle_timeout(net.now).events);
        if a.state() == LinkState::Connected && b.state() == LinkState::Connected {
            return (events_a, events_b);
        }
        net.now += Duration::from_millis(20);
    }
    panic!("engines did not connect: a={:?} b={:?}", a.state(), b.state());
}

#[test]
fn offer_and_answer_authenticate_and_connect_over_virtual_net() {
    let (mut a, mut b, la, lb, mut net) = connect_pair();
    let (ea, eb) = drive_until_connected(&mut a, &mut b, la, lb, &mut net);
    assert!(ea.contains(&LinkEvent::StateChanged(LinkState::Connected)));
    assert!(eb.contains(&LinkEvent::StateChanged(LinkState::Connected)));
}

#[test]
fn wrong_key_and_wrong_answer_exchange_are_rejected() {
    let now = Instant::now();
    let la: SocketAddr = "10.0.0.1:5000".parse().unwrap();
    let sa: SocketAddr = "203.0.113.1:5000".parse().unwrap();
    let lb: SocketAddr = "10.0.0.2:6000".parse().unwrap();
    let sb: SocketAddr = "203.0.113.2:6000".parse().unwrap();
    let offer = WebRtcEngine::create_offer(
        now, 1_800_000_000, key(), identity(A), la, sa, &config(),
    ).unwrap();

    assert_eq!(
        WebRtcEngine::accept_offer(
            now, 1_800_000_000, GroupKey::from_bytes([9; 32]), identity(B), lb, sb,
            &offer.code, &config(),
        ).err(),
        Some(InternetError::InvalidSignaling)
    );

    let wrong = WebRtcEngine::accept_offer(
        now, 1_800_000_000, key(), identity(B), lb, sb, &offer.code, &config(),
    ).unwrap();
    let mut a = offer.engine;
    let mut other_offer = WebRtcEngine::create_offer(
        now, 1_800_000_000, key(), identity(A), la, sa, &config(),
    ).unwrap();
    assert_eq!(
        other_offer.engine.accept_answer(now, 1_800_000_000, &wrong.code).err(),
        Some(InternetError::ExchangeMismatch)
    );
}

#[test]
fn frames_cross_audio_and_control_channels_and_replay_is_rejected() {
    let (mut a, mut b, la, lb, mut net) = connect_pair();
    drive_until_connected(&mut a, &mut b, la, lb, &mut net);

    let control_header = FrameHeader::new(FrameKind::Control, GROUP, A, 1, 10, 4);
    let control = seal_frame(&key(), &control_header, b"control").unwrap();
    let audio_header = FrameHeader::new(FrameKind::Audio, GROUP, A, 2, 0, 4);
    let audio = seal_frame(&key(), &audio_header, b"opus-20ms").unwrap();

    let out_a = a.send_frame(net.now, DeliveryClass::ReliableControl, &control).unwrap();
    net.enqueue(la, out_a);
    let out_b = a.send_frame(net.now, DeliveryClass::UnreliableAudio, &audio).unwrap();
    net.enqueue(la, out_b);

    let mut events_b = Vec::new();
    for _ in 0..20 {
        net.deliver_once(&mut [(&mut a, la), (&mut b, lb)]);
        events_b.extend(b.handle_timeout(net.now).events);
        if events_b.iter().filter(|e| matches!(e, LinkEvent::Frame { .. })).count() >= 2 {
            break;
        }
        net.now += Duration::from_millis(10);
    }

    let frames: Vec<_> = events_b
        .iter()
        .filter_map(|e| match e {
            LinkEvent::Frame { delivery, bytes } => Some((*delivery, bytes.clone())),
            _ => None,
        })
        .collect();
    assert_eq!(frames.len(), 2);
    let (_, opened_control) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::ReliableControl)
        .map(|(_, b)| open_frame(&key(), b).unwrap())
        .unwrap();
    assert_eq!(opened_control, b"control".to_vec());

    let (_, opened_audio) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::UnreliableAudio)
        .map(|(_, b)| open_frame(&key(), b).unwrap())
        .unwrap();
    assert_eq!(opened_audio, b"opus-20ms".to_vec());

    let mut replay = ReplayWindow::new();
    assert!(replay.accept(0));
    assert!(!replay.accept(0));
    assert_eq!(
        a.send_frame(net.now, DeliveryClass::ReliableControl, &vec![0u8; 2049]),
        Err(InternetError::FrameTooLarge)
    );
}

#[test]
fn dropped_network_fails_explicitly_without_relay() {
    let (mut a, mut b, la, lb, mut net) = connect_pair();
    net.drop_all = true;
    let mut events_a = Vec::new();
    for _ in 0..300 {
        events_a.extend(a.handle_timeout(net.now).events);
        let _ = b.handle_timeout(net.now);
        if a.state() == LinkState::Unavailable {
            break;
        }
        net.now += Duration::from_millis(20);
    }
    assert_eq!(a.state(), LinkState::Unavailable);
    assert!(events_a.contains(&LinkEvent::Failed(InternetError::NoDirectRoute)));
}
```

- [ ] **Paso 3: Ejecutar los tests y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test internet_engine`

Esperado: FALLA al compilar porque `jumpvoice_core::internet::engine` no existe.

- [ ] **Paso 4: Implementar `WebRtcEngine` Sans‑I/O**

Crear `core/src/internet/engine.rs` con esta estructura:

1. Constantes internas `AUDIO_LABEL = "jv-audio"`, `CONTROL_LABEL = "jv-control"`. `ChannelConfig` del audio: `ordered: false`, `reliability: Reliability::MaxRetransmits { retransmits: 0 }`, `negotiated: None`; del control: `ordered: true`, `reliability: Reliability::Reliable`, `negotiated: None`. Ambos son binarios al escribir (`channel.write(true, bytes)`). Solo el oferente crea los dos canales con `SdpApi::add_channel_with_config`; la respondente los descubre por `Event::ChannelOpen(id, label)`. Si llega un label desconocido o duplicado, fallar con `Protocol("unexpected channel")`.
2. `WebRtcEngine` guarda `rtc: Rtc`, `identity`, `key`, `role`, `auth: LinkAuth`, `pending: Option<SdpPendingOffer>`, `pending_exchange: Option<[u8;16]>`, `channels: ChannelSet { audio: Option<ChannelId>, control: Option<ChannelId> }`, `state: LinkState`, `timeout: Option<Instant>`, `deadline: Instant`, `config: InternetConfig`, `closed_emitted: bool`.
3. Helper de drenado que respeta el invariante de mutación única de `str0m`: después de **cada** mutación (`add_local_candidate`, `SdpApi::apply/accept_offer/accept_answer`, `handle_input`, `Channel::write`, `close`) llamar a `drain(now, output)` que ejecuta `rtc.poll_output()` hasta `Output::Timeout(t)`; convierte `Output::Transmit(t)` en `OutboundDatagram { destination: t.destination, contents: t.contents }`; registra `t` como `timeout`; procesa `Output::Event` con `handle_event`. `handle_event` puede escribir el Hello/Proof de `LinkAuth` en el canal de control; según la documentación de `str0m`, las mutaciones hechas dentro del drenado son válidas y el bucle sigue drenando hasta `Timeout`. No dejar ninguna mutación sin drenar.
4. `create_offer`: construir `Rtc` con `Rtc::builder().set_stats_interval(None).build(now)`; agregar `Candidate::host(local, "udp")` y `Candidate::server_reflexive(srflx, local, "udp")` (mapear errores a `Sdp`), drenando después de cada `add_local_candidate`; abrir los dos canales con `SdpApi::add_channel_with_config`; `let (offer, pending) = api.apply().ok_or(...)`. Generar `exchange_id = new_exchange_id()?`; construir `SignalingMessage { kind: Offer, group_id, from: node_id, exchange_id, expires_at_unix: now_unix.saturating_add(config.signaling_ttl.as_secs()), sdp: offer.to_sdp_string() }`; `encode_signaling(&key, &message)?`; crear `LinkAuth` con `AuthRole::Initiator`; estado inicial `Connecting`, deadline `now + config.handshake_timeout`; drenar la mutación; devolver `OfferEngine { code, engine, output }`.
5. `accept_offer`: `decode_signaling(&key, code, SignalKind::Offer, identity.group_id, now_unix)?`; crear `Rtc` y agregar candidatos locales; `accept_offer(SdpOffer::from_sdp_string(&msg.sdp).map_err(...)?)` drenando después; crear `LinkAuth` con `AuthRole::Responder`; construir `SignalingMessage` de tipo `Answer` con el **mismo** `exchange_id` y `from = identity.node_id`, `expires_at = now_unix + ttl`; `encode_signaling`; estado `Connecting`, deadline; drenar; devolver `AnswerEngine`.
6. `accept_answer`: exigir `pending` presente; `decode_signaling(&key, code, SignalKind::Answer, identity.group_id, now_unix)?`; exigir `msg.exchange_id == pending_exchange` (`ExchangeMismatch`); `SdpAnswer::from_sdp_string`; `sdp_api().accept_answer(pending, answer)`; limpiar pending; drenar y devolver `EngineOutput`.
7. `handle_datagram`: construir `Receive::new(Protocol::Udp, source, local, bytes)`; si el datagrama no se puede parsear, ignorar y devolver `EngineOutput` vacío; si `Receive` es válido, `rtc.handle_input(Input::Receive(now, receive))`; si devuelve error, ignorar ese datagrama (un peer malicioso no debe tumbar el hilo); drenar y devolver. `handle_timeout`: si `state == Connecting` y `now >= deadline`, marcar estado `Unavailable`, desconectar el `Rtc` y devolver un `EngineOutput` con `[StateChanged(Unavailable), Failed(NoDirectRoute)]`; si no, `handle_input(Input::Timeout(now))` y drenar.
8. `handle_event`:
   - `Event::ChannelOpen(id, label)`: asignar a `channels.audio`/`control` por label; si ambos están presentes y aún no se envió Hello, escribir `auth.hello_payload()` en el canal de control con `write(true, ...)` y drenar.
   - `Event::ChannelData(data)`: si `!data.binary`, emitir `FrameDropped(delivery)` y seguir; si `data.id == control`: llamar `auth.handle_control(&data.data)`: `SendProof(bytes)` -> escribir en control; `Authenticated` -> estado `Connected`, `LinkEvent::StateChanged(Connected)`, resetear deadline; `Application(bytes)` -> si `bytes.len() <= MAX_FRAME_BYTES` emitir `LinkEvent::Frame { delivery: ReliableControl, bytes }`, si no `FrameDropped`; error de auth -> `fail(HandshakeFailed)` y `rtc.close()`. Si `data.id == audio`: si autenticado y `data.data.len() <= MAX_FRAME_BYTES`, emitir `Frame { delivery: UnreliableAudio, bytes: data.data }`; si no autenticado o demasiado grande, `FrameDropped(UnreliableAudio)`.
   - `Event::IceConnectionStateChange(Connected | Completed)`: si `state == Reconnecting`, no forzar Connected hasta verificar canales/auth; str0m ya tiene DTLS; si `auth.is_authenticated()` y canales abiertos, estado `Connected` (para recuperación); si `Connecting`, mantener. `Disconnected`: si `state == Connected`, estado `Reconnecting`, emitir `StateChanged(Reconnecting)` (la Tarea 8 agrega backoff). `New|Checking`: sin transición.
   - `Event::Closed` o `Event::ChannelClose(_)`: estado `Unavailable`, emitir `StateChanged(Unavailable)` y `Failed(PeerClosed)` una sola vez; marcar `closed_emitted`.
   - Otros eventos (`PeerStats`, `Media*`, `Rtp*`, `RawPacket`, etc.): ignorar.
9. `send_frame`: si `state != Connected` -> `Err(NotConnected)`; si `bytes.len() > MAX_FRAME_BYTES` -> `Err(FrameTooLarge)`; seleccionar `channel_id` por `DeliveryClass`; obtener `rtc.channel(id)` -> `NotConnected` si falta; `channel.write(true, bytes)`; si `Ok(false)` -> `Err(Backpressure)`; si `Err` -> `Err(Io(...))`; drenar y devolver `EngineOutput`. No bloquear ni hacer reintentos: el llamador decide dropear audio o reintentar control.
10. `close`: si ya `Closed`, devolver output vacío; `rtc.close()` (ignorar error), drenar, estado `Closed`, emitir `StateChanged(Closed)` una vez; `next_timeout` devuelve `min(timeout, deadline si Connecting)`.
11. `state()` devuelve el estado; `node_id()` devuelve `identity.node_id`.
12. Exportar `pub mod engine;` en `mod.rs`. No exponer tipos de `str0m` en `engine` público (solo `OutboundDatagram`, `EngineOutput`, `OfferEngine`, `AnswerEngine`).

- [ ] **Paso 5: Formatear, testear y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_engine
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 4 tests; `test_internet_engine` conecta ambos motores sin sockets y valida frames AEAD, límite 2048 y fallo `NoDirectRoute`.

- [ ] **Paso 6: Commit de la Tarea 6**

```bash
git add core/src/internet/engine.rs core/src/internet/mod.rs core/tests/support/mod.rs core/tests/internet_engine.rs
git commit -m "feat(core): add Sans-IO WebRTC engine with data channels"
```

---

### Tarea 7: Socket UDP no bloqueante, bucle de poll e integración Linux

**Archivos:**
- Crear: `core/src/internet/udp.rs`
- Modificar: `core/src/internet/mod.rs` (exportar `udp`)
- Crear: `core/tests/internet_udp.rs`

**Interfaces:**
- Consume: `stun::bind_and_discover_any`, `engine::{WebRtcEngine, OfferEngine, AnswerEngine, EngineOutput}`, `signal`, `InternetConfig`, `InternetLink`, `DeliveryClass`, `LinkIdentity`, `LinkEvent`, `LinkState`, `NodeId`, `GroupKey`, `MAX_INTERNET_FRAME_BYTES`.
- Produce:
  - `struct StartedOffer { pub code: String, pub link: UdpInternetLink }`
  - `struct StartedAnswer { pub code: String, pub link: UdpInternetLink }`
  - `UdpInternetLink::start_offer(now: Instant, now_unix: u64, config: &InternetConfig, group_key: GroupKey, identity: LinkIdentity) -> Result<StartedOffer, InternetError>`
  - `UdpInternetLink::accept_offer(now: Instant, now_unix: u64, config: &InternetConfig, group_key: GroupKey, identity: LinkIdentity, offer_code: &str) -> Result<StartedAnswer, InternetError>`
  - `UdpInternetLink::accept_answer(&mut self, now: Instant, now_unix: u64, answer_code: &str) -> Result<(), InternetError>`
  - `UdpInternetLink::poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError>`
  - `UdpInternetLink::send_frame(&mut self, now: Instant, delivery: DeliveryClass, bytes: &[u8]) -> Result<(), InternetError>`
  - `UdpInternetLink::next_timeout(&self) -> Option<Instant>`
  - `UdpInternetLink::state(&self) -> LinkState`
  - `UdpInternetLink::local_addr(&self) -> SocketAddr`
  - `UdpInternetLink::close(&mut self, now: Instant)`
  - `impl InternetLink for UdpInternetLink`
  - Reexports `pub use udp::{StartedAnswer, StartedOffer, UdpInternetLink};` y `pub use signal::{SignalKind, SignalingMessage};` en `mod.rs` si se necesitan desde la capa de sesión.

- [ ] **Paso 1: Escribir el test de integración Linux que falla**

Crear `core/tests/internet_udp.rs` con `#![cfg(target_os = "linux")]` y `#![forbid(unsafe_code)]`. Reutilizar el servidor STUN falso de la Tarea 4 (puede copiarse el helper en este archivo, que responde con la dirección `source` del cliente). Test principal:

```rust
#![cfg(target_os = "linux")]
#![forbid(unsafe_code)]

use std::net::{IpAddr, SocketAddr, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};

use jumpvoice_core::frame::{open_frame, seal_frame, FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::udp::UdpInternetLink;
use jumpvoice_core::internet::{
    DeliveryClass, InternetConfig, InternetError, LinkEvent, LinkIdentity, LinkState,
};
use jumpvoice_core::invite::GroupKey;

fn xor_mapped_v4(addr: SocketAddr) -> [u8; 8] {
    let ip = match addr.ip() {
        IpAddr::V4(ip) => ip.octets(),
        IpAddr::V6(_) => panic!("test helper expects v4"),
    };
    let port = addr.port() ^ 0x2112;
    let ip = [ip[0] ^ 0x21, ip[1] ^ 0x12, ip[2] ^ 0xA4, ip[3] ^ 0x42];
    [
        0x00, 0x20, 0x00, 0x08, 0x00, 0x01,
        (port >> 8) as u8, port as u8,
        ip[0], ip[1], ip[2], ip[3],
    ]
}

fn spawn_fake_stun(reply: bool) -> (SocketAddr, thread::JoinHandle<()>) {
    let server = UdpSocket::bind("127.0.0.1:0").unwrap();
    let addr = server.local_addr().unwrap();
    let handle = thread::spawn(move || {
        let mut buf = [0u8; 128];
        let (n, source) = server.recv_from(&mut buf).unwrap();
        if !reply || n < 20 || buf[0..2] != [0x00, 0x01] {
            return;
        }
        let mut response = Vec::new();
        response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
        response.extend_from_slice(&buf[4..20]);
        response.extend_from_slice(&xor_mapped_v4(source));
        server.send_to(&response, source).unwrap();
    });
    (addr, handle)
}

fn config(server: SocketAddr) -> InternetConfig {
    let mut cfg = InternetConfig::default();
    cfg.stun_servers = vec![server.to_string()];
    cfg.stun_attempts = 2;
    cfg.stun_attempt_timeout = Duration::from_millis(200);
    cfg.handshake_timeout = Duration::from_secs(5);
    cfg
}

#[test]
fn two_udp_links_connect_exchange_frames_and_close() {
    let (server, handle) = spawn_fake_stun(true);
    let cfg = config(server);
    let key = GroupKey::from_bytes([7; 32]);
    let group = GroupId::from_bytes([1; 16]);
    let a_identity = LinkIdentity { group_id: group, node_id: NodeId::from_bytes([2; 16]) };
    let b_identity = LinkIdentity { group_id: group, node_id: NodeId::from_bytes([3; 16]) };
    let now = Instant::now();
    let now_unix = 1_800_000_000;

    let offer = UdpInternetLink::start_offer(now, now_unix, &cfg, key, a_identity).unwrap();
    let answer = UdpInternetLink::accept_offer(
        now, now_unix, &cfg, key, b_identity, &offer.code,
    ).unwrap();
    let mut a = offer.link;
    let mut b = answer.link;
    a.accept_answer(now, now_unix, &answer.code).unwrap();

    let deadline = Instant::now() + Duration::from_secs(5);
    let mut events_a = Vec::new();
    let mut events_b = Vec::new();
    while Instant::now() < deadline {
        events_a.extend(a.poll(Instant::now()).unwrap());
        events_b.extend(b.poll(Instant::now()).unwrap());
        if a.state() == LinkState::Connected && b.state() == LinkState::Connected {
            break;
        }
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(a.state(), LinkState::Connected);
    assert_eq!(b.state(), LinkState::Connected);

    let control_header = FrameHeader::new(FrameKind::Control, group, a_identity.node_id, 1, 10, 4);
    let control = seal_frame(&key, &control_header, b"control").unwrap();
    a.send_frame(Instant::now(), DeliveryClass::ReliableControl, &control).unwrap();

    let audio_header = FrameHeader::new(FrameKind::Audio, group, a_identity.node_id, 2, 0, 4);
    let audio = seal_frame(&key, &audio_header, b"opus-20ms").unwrap();
    a.send_frame(Instant::now(), DeliveryClass::UnreliableAudio, &audio).unwrap();

    let deadline = Instant::now() + Duration::from_secs(5);
    let mut frames = Vec::new();
    while Instant::now() < deadline && frames.len() < 2 {
        events_b.extend(b.poll(Instant::now()).unwrap());
        frames = events_b
            .iter()
            .filter_map(|e| match e {
                LinkEvent::Frame { delivery, bytes } => Some((*delivery, bytes.clone())),
                _ => None,
            })
            .collect();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(frames.len(), 2);
    let (_, opened) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::ReliableControl)
        .map(|(_, bytes)| open_frame(&key, bytes).unwrap())
        .unwrap();
    assert_eq!(opened, b"control".to_vec());
    assert_eq!(
        a.send_frame(Instant::now(), DeliveryClass::ReliableControl, &vec![0u8; 2049]),
        Err(InternetError::FrameTooLarge)
    );

    a.close(Instant::now());
    b.close(Instant::now());
    assert_eq!(a.state(), LinkState::Closed);
    assert_eq!(b.state(), LinkState::Closed);
    handle.join().unwrap();
}

#[test]
fn stun_failure_is_explicit_and_codes_have_no_relay() {
    let (server, handle) = spawn_fake_stun(false);
    let cfg = config(server);
    let key = GroupKey::from_bytes([7; 32]);
    let identity = LinkIdentity {
        group_id: GroupId::from_bytes([1; 16]),
        node_id: NodeId::from_bytes([2; 16]),
    };
    let result = UdpInternetLink::start_offer(
        Instant::now(), 1_800_000_000, &cfg, key, identity,
    );
    assert_eq!(result.err(), Some(InternetError::StunUnavailable));
    handle.join().unwrap();

    let (server, handle) = spawn_fake_stun(true);
    let cfg = config(server);
    let offer = UdpInternetLink::start_offer(
        Instant::now(), 1_800_000_000, &cfg, key, identity,
    ).unwrap();
    let decoded = jumpvoice_core::internet::signal::decode_signaling(
        &key,
        &offer.code,
        jumpvoice_core::internet::signal::SignalKind::Offer,
        identity.group_id,
        1_800_000_000,
    ).unwrap();
    assert!(decoded.sdp.contains("typ host"));
    assert!(decoded.sdp.contains("typ srflx"));
    assert!(!decoded.sdp.contains("typ relay"));
    handle.join().unwrap();
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_udp`

Esperado: FALLA al compilar porque `jumpvoice_core::internet::udp` no existe.

- [ ] **Paso 3: Implementar `UdpInternetLink` y el bucle de poll**

Crear `core/src/internet/udp.rs`:

1. Estructura `UdpInternetLink { socket: UdpSocket, local_addr: SocketAddr, engine: WebRtcEngine, pending_events: VecDeque<LinkEvent>, pending_timeout: Option<Instant> }`.
2. `start_offer`:
   - `let discovered = bind_and_discover_any(config)?;`
   - `discovered.socket.set_nonblocking(true).map_err(io)?;`
   - `let OfferEngine { code, engine, output } = WebRtcEngine::create_offer(now, now_unix, group_key, identity, discovered.local_addr, discovered.srflx_addr, config)?;`
   - construir el link y llamar `flush_output(now, output)?` para enviar los `transmits` que existan (normalmente ninguno) y encolar eventos; devolver `StartedOffer { code, link }`.
3. `accept_offer`: igual pero con `bind_and_discover_any`, `set_nonblocking`, `WebRtcEngine::accept_offer(..., &offer_code, ...)`; devolver `StartedAnswer { code, link }`.
4. `accept_answer(&mut self, now, now_unix, answer_code)`: `let output = self.engine.accept_answer(now, now_unix, answer_code)?; self.flush_output(now, output)`; devolver `Ok(())`.
5. `poll(&mut self, now)`:
   - bucle de lectura no bloqueante: `let mut buf = [0u8; 2048];` llamar `socket.recv_from(&mut buf)`: en `Ok((n, source))` llamar `engine.handle_datagram(now, source, local_addr, &buf[..n])` y `flush_output(now, output)?`; en `WouldBlock` salir del bucle; en otro error devolver `Err(InternetError::Io(e.to_string()))`.
   - llamar `engine.handle_timeout(now)` y `flush_output(now, output)?`.
   - devolver `Ok(self.pending_events.drain(..).collect())`. `pending_timeout` se actualiza con `output.timeout` y `next_timeout()` devuelve el mínimo del motor/pendiente.
6. `flush_output(&mut self, now, output)`: para cada `OutboundDatagram` llamar `socket.send_to(&datagram.contents, datagram.destination)`: si `WouldBlock` devolver `Err(InternetError::Backpressure)`, si otro error devolver `Err(InternetError::Io(...))`; encolar `output.events` en `pending_events`; actualizar `pending_timeout = min(pending_timeout, output.timeout)` y `let _ = now` si no se usa (evitar warning reorganizando parámetros). No reintentar ni ocultar errores de envío.
7. `send_frame(&mut self, now, delivery, bytes)`: llamar `engine.send_frame(now, delivery, bytes)?`, `flush_output(now, output)?`, devolver `Ok(())`; no encolar el frame en el link: el motor ya lo escribió en SCTP y `flush_output` manda los datagramas DTLS resultantes.
8. `close(&mut self, now)`: `let output = self.engine.close(now);` intentar `flush_output(now, output)` ignorando errores de envío (el socket puede estar cerrado); vaciar `pending_timeout`; el socket se libera al hacer drop.
9. `impl InternetLink for UdpInternetLink`: delegar `node_id`, `state`, `poll`, `send_frame`, `next_timeout`, `close`.
10. Exportar `pub mod udp;` y los tipos públicos en `mod.rs`. Añadir `Documentation` breve solo en comentarios de código en inglés si hace falta; no hay `unsafe`.

- [ ] **Paso 4: Formatear, ejecutar integración Linux y lintear**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test internet_udp -- --nocapture
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan los 2 tests de integración Linux (loopback UDP real + STUN falso + frames AEAD + fallo STUN explícito); Clippy sin warnings. En un host sin IPv6 loopback, los candidatos IPv4 loopback siguen funcionando; no requerir red externa.

- [ ] **Paso 5: Commit de la Tarea 7**

```bash
git add core/src/internet/udp.rs core/src/internet/mod.rs core/tests/internet_udp.rs
git commit -m "feat(core): drive str0m over nonblocking UDP sockets"
```

---

### Tarea 8: Reconexión con backoff, fallos explícitos, verificación final y contrato para routing

**Archivos:**
- Modificar: `core/src/internet/reconnect.rs` (agregar `ReconnectController`)
- Modificar: `core/src/internet/engine.rs` (integrar controlador de reconexión y fallos)
- Modificar: `core/src/internet/mod.rs` (reexportar `ReconnectController` y helpers de señalización que necesite la sesión)
- Crear: `core/tests/internet_reconnect.rs`

**Interfaces:**
- Consume: `BackoffConfig`, `Backoff`, `LinkState`, `LinkEvent`, `InternetError`, `ConnectionState` de `str0m::IceConnectionState`, `engine::WebRtcEngine`, `signal`.
- Produce:
  - `struct ReconnectController`
  - `ReconnectController::new(config: BackoffConfig) -> Self`
  - `ReconnectController::state(&self) -> LinkState`
  - `ReconnectController::on_connected(&mut self, now: Instant) -> Vec<LinkEvent>`
  - `ReconnectController::on_disconnected(&mut self, now: Instant) -> Vec<LinkEvent>`
  - `ReconnectController::poll_timeout(&mut self, now: Instant) -> Option<Vec<LinkEvent>>`
  - `ReconnectController::next_deadline(&self) -> Option<Instant>`
  - `ReconnectController::close(&mut self) -> Vec<LinkEvent>`
  - `ReconnectController::force_unavailable(&mut self) -> Vec<LinkEvent>`
  - `ReconnectController::force_unavailable_with(&mut self, reason: InternetError) -> Vec<LinkEvent>`
  - Reexports en `internet/mod.rs`: `ReconnectController`, `SignalKind`, `SignalingMessage`, `start_offer`/`accept_offer` types ya reexportados.

- [ ] **Paso 1: Escribir los tests de reconexión y fallos explícitos que fallan**

Crear `core/tests/internet_reconnect.rs`:

```rust
#![forbid(unsafe_code)]

use std::time::{Duration, Instant};

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::reconnect::{BackoffConfig, ReconnectController};
use jumpvoice_core::internet::{
    InternetError, LinkEvent, LinkIdentity, LinkState,
};
use jumpvoice_core::invite::GroupKey;

fn backoff_config() -> BackoffConfig {
    BackoffConfig {
        initial: Duration::from_millis(500),
        max: Duration::from_secs(4),
        multiplier: 2,
        max_attempts: 3,
    }
}

#[test]
fn awkward_disconnect_schedules_exponential_retries_then_unavailable() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    assert_eq!(controller.state(), LinkState::Connecting);

    let events = controller.on_connected(start);
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Connected)]);
    assert_eq!(controller.state(), LinkState::Connected);

    let events = controller.on_disconnected(start);
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Reconnecting),
            LinkEvent::ReconnectScheduled { attempt: 1, delay: Duration::from_millis(500) },
        ]
    );
    assert_eq!(controller.next_deadline(), Some(start + Duration::from_millis(500)));
    assert!(controller.poll_timeout(start).is_none());

    let events = controller.poll_timeout(start + Duration::from_millis(500)).unwrap();
    assert_eq!(
        events,
        vec![LinkEvent::ReconnectScheduled { attempt: 2, delay: Duration::from_millis(1000) }]
    );

    let events = controller.poll_timeout(start + Duration::from_millis(1500)).unwrap();
    assert_eq!(
        events,
        vec![LinkEvent::ReconnectScheduled { attempt: 3, delay: Duration::from_millis(2000) }]
    );

    let events = controller.poll_timeout(start + Duration::from_millis(3500)).unwrap();
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Unavailable),
            LinkEvent::Failed(InternetError::NoDirectRoute),
        ]
    );
    assert_eq!(controller.state(), LinkState::Unavailable);
    assert_eq!(controller.next_deadline(), None);
    assert!(controller.poll_timeout(start + Duration::from_secs(60)).is_none());
}

#[test]
fn reconnecting_resets_backoff_and_close_stops_retries() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    controller.on_connected(start);
    let _ = controller.on_disconnected(start);
    let events = controller.on_connected(start + Duration::from_millis(250));
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Connected)]);
    assert_eq!(controller.next_deadline(), None);

    let events = controller.on_disconnected(start + Duration::from_millis(300));
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Reconnecting),
            LinkEvent::ReconnectScheduled { attempt: 1, delay: Duration::from_millis(500) },
        ]
    );
    let events = controller.close();
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Closed)]);
    assert_eq!(controller.state(), LinkState::Closed);
    assert!(controller.poll_timeout(start + Duration::from_secs(60)).is_none());
}

#[test]
fn explicit_failures_are_reported_once() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    controller.on_connected(start);
    let events = controller.force_unavailable();
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Unavailable),
            LinkEvent::Failed(InternetError::NoDirectRoute),
        ]
    );
    assert!(controller.force_unavailable().is_empty());
    assert_eq!(controller.state(), LinkState::Unavailable);
}

#[test]
fn invalid_key_is_rejected_before_any_engine() {
    let key = GroupKey::from_bytes([7; 32]);
    let wrong = GroupKey::from_bytes([9; 32]);
    let group = GroupId::from_bytes([1; 16]);
    let node = NodeId::from_bytes([2; 16]);
    // This test pins the error class used by the signaling decoder and engine.
    let message = jumpvoice_core::internet::signal::SignalingMessage {
        kind: jumpvoice_core::internet::signal::SignalKind::Offer,
        group_id: group,
        from: node,
        exchange_id: [3; 16],
        expires_at_unix: 1_800_000_600,
        sdp: "v=0\r\n".to_string(),
    };
    let code = jumpvoice_core::internet::signal::encode_signaling(&key, &message).unwrap();
    assert_eq!(
        jumpvoice_core::internet::signal::decode_signaling(
            &wrong,
            &code,
            jumpvoice_core::internet::signal::SignalKind::Offer,
            group,
            1_800_000_000,
        ),
        Err(InternetError::InvalidSignaling)
    );
    let _ = LinkIdentity { group_id: group, node_id: node };
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test internet_reconnect`

Esperado: FALLA al compilar porque `ReconnectController` no existe.

- [ ] **Paso 3: Implementar `ReconnectController` e integrarlo en el motor**

En `core/src/internet/reconnect.rs` agregar `ReconnectController` con estado `LinkState::Connecting` inicial, `Backoff`, `deadline: Option<Instant>`, `closed_emitted` y `unavailable_emitted`:

1. `on_connected(now)`: si el estado actual no es `Connected`, `backoff.reset()`, `deadline = None`, estado `Connected`, devolver `[StateChanged(Connected)]`; si ya estaba `Connected`, devolver vacío. Registrar `now` no es necesario salvo para depuración; no agregar campos sin uso.
2. `on_disconnected(now)`: si estado es `Closed`/`Unavailable` o `Reconnecting`, no hacer nada; si estado es `Connected`, estado `Reconnecting`, `let delay = backoff.next_delay()`; si `Some(delay)` fijar `deadline = Some(now + delay)`, devolver `[StateChanged(Reconnecting), ReconnectScheduled { attempt: backoff.attempts(), delay }]`; si `None`, estado `Unavailable`, devolver `[StateChanged(Unavailable), Failed(NoDirectRoute)]`. Si estado es `Connecting`, no cambiar (el deadline de handshake sigue mandando).
3. `poll_timeout(now)`: si estado no es `Reconnecting` o `deadline > now`, devolver `None`; si `backoff.next_delay()` es `Some(delay)`, fijar `deadline = Some(now + delay)` y devolver `Some([ReconnectScheduled { attempt: backoff.attempts(), delay }])`; si `None`, estado `Unavailable`, `deadline = None`, devolver `Some([StateChanged(Unavailable), Failed(NoDirectRoute)])`.
4. `force_unavailable_with(reason)`: si `Unavailable` o `Closed`, vacío; si no, estado `Unavailable`, `deadline = None`, devolver `[StateChanged(Unavailable), Failed(reason)]`; usar una bandera para no duplicar el evento si ya se emitió. `force_unavailable()` delega en `force_unavailable_with(InternetError::NoDirectRoute)`.
5. `close()`: si estado `Closed`, vacío; estado `Closed`, `deadline = None`, `backoff.stop()`, devolver `[StateChanged(Closed)]`.
6. `next_deadline()` devuelve `deadline` solo si estado es `Reconnecting`.
7. `state()` devuelve el estado.

Integrar en `WebRtcEngine`:

1. Reemplazar el campo `state` directo por `controller: ReconnectController` creado con `config.reconnect.clone()` (o mantener `state` sincronizado con `controller.state()`), y usar `controller.state()` en `state()`, `accept_answer`, `send_frame`, `close` y `next_timeout()`.
2. En `handle_event`:
   - `Event::IceConnectionStateChange(IceConnectionState::Connected | Completed)`: si `state == Reconnecting` y `auth.is_authenticated()` y ambos canales abiertos, extender la salida con `controller.on_connected(now)` (los eventos de estado se agregan al `EngineOutput` actual) y drenar; si `state == Reconnecting` pero el peer aún no reestableció handshake, no forzar `Connected`.
   - `Event::IceConnectionStateChange(IceConnectionState::Disconnected)`: extender la salida con `controller.on_disconnected(now)` si el motor ya estaba `Connected`; los eventos `ReconnectScheduled` salen en `EngineOutput.events` y `next_timeout()` incluye `controller.next_deadline()`.
   - `Event::Closed` / `Event::ChannelClose(_)`: si no está cerrado, extender con `controller.force_unavailable_with(InternetError::PeerClosed)` para emitir `Failed(PeerClosed)` una sola vez; `force_unavailable()` es el alias con `NoDirectRoute` que usan los tests.
3. En `handle_timeout(now)`:
   - primero drenar `rtc.handle_input(Input::Timeout(now))` para permitir recuperación de ICE;
   - luego, si `controller.state() == Reconnecting`, llamar `controller.poll_timeout(now)`: si devuelve eventos, agregarlos al `EngineOutput`; si el controlador pasa a `Unavailable`, `rtc.disconnect()` y no procesar más;
   - si `controller.state() == Connecting` y `now >= deadline`, llamar `controller.force_unavailable_with(NoDirectRoute)` y drenar/desconectar; no reintentar con TURN.
4. En `send_frame`: `NotConnected` si `state != Connected`; el resto igual que Tarea 6. En `accept_answer` y `create_offer`/`accept_offer`, inicializar el controlador y deadline; no cambiar el contrato de códigos.
5. En `next_timeout()`: devolver el mínimo entre `self.timeout`, `deadline` de handshake cuando `Connecting`, y `controller.next_deadline()` cuando `Reconnecting`.
6. `close(now)`: si ya `Closed`, vacío; `rtc.close()`, drenar, estado vía `controller.close()`, emitir `StateChanged(Closed)` una sola vez; `send_frame` posterior `NotConnected`.

- [ ] **Paso 4: Agregar test de aceptación sin TURN/relay en SDP**

En `core/tests/internet_reconnect.rs` agregar un test que cree un motor oferente y verifique que el SDP decodificado no contiene `typ relay` ni `TURN`; además que `decode_signaling`/`validate_sdp` rechacen un SDP con `a=candidate:... typ relay ...` con `Err(RelayNotSupported)`. Mantener `#![forbid(unsafe_code)]`.

- [ ] **Paso 5: Ejecutar toda la verificación Rust y comprobar el gate físico**

Ejecutar desde la raíz:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests; then
  echo "FAIL: forbidden API found"
  exit 1
else
  echo "PASS: no forbidden APIs"
fi
```

Esperado: formato y Clippy con código 0; todos los tests del workspace pasan, incluidos `internet_link`, `internet_signal`, `internet_stun`, `internet_auth`, `internet_engine`, `internet_udp` (Linux) e `internet_reconnect`; `PASS: no forbidden APIs`.

Repetir la compilación física del spike si se tocó `core/Cargo.toml` o la versión de `str0m`:

```bash
cargo run -p jumpvoice-core --example str0m_spike -- --self-test
bash scripts/spike-str0m-android.sh
```

Esperado: `str0m self-test passed` en host y dispositivo físico. En un dispositivo físico, opcionalmente comprobar con dos teléfonos en la misma LAN que el código de oferta/respuesta producido por `UdpInternetLink` (expuesto por un binario de prueba o el binding de Plan 6) conecta y transfiere frames; si la red del laboratorio bloquea STUN/UDP, el resultado esperado es `StunUnavailable`/`NoDirectRoute` explícito y nunca un fallback TURN.

- [ ] **Paso 6: Commit de la Tarea 8**

```bash
git add core/src/internet/reconnect.rs core/src/internet/engine.rs core/src/internet/mod.rs core/tests/internet_reconnect.rs
git commit -m "feat(core): supervise internet reconnect and explicit failures"
```

---

## Cobertura del plan

Este plan implementa el transporte P2P por internet del spec: `str0m` Sans‑I/O con SDP/ICE/DTLS/canales SCTP, candidatos `host` y `srflx` mediante STUN público, intercambio manual SDP oferta/respuesta autenticado con la clave de grupo y expiración, rechazo explícito de relay/TURN, canal no fiable/sin orden para frames de audio y fiable/ordenado para control, handshake de enlace con `handshake::Hello`/`auth_tag`/`verify_peer`, sockets UDP con bucle de `poll`, interfaz `InternetLink`, estados y reconexión con backoff, y pruebas deterministas con red virtual más integración Linux con UDP real. No incluye audio, UI Android, routing multi‑salto ni bindings; la capa de sesión/routing consume `InternetLink` y los frames AEAD de `frame.rs` sin conocer `str0m`.

**Criterios de aceptación del plan:**
- `str0m` compila con `rust-crypto` y el spike `--self-test` pasa en host y en un dispositivo Android 10+ físico antes de continuar.
- Los códigos de oferta/respuesta usan HMAC‑SHA256 con `GroupKey`, expiran, rechazan clave/ID de grupo incorrectos, manipulación y candidatos `typ relay`; nunca se genera ni acepta un candidato TURN.
- Un par de motores conecta por red virtual determinista y un par de `UdpInternetLink` conecta por UDP real loopback con STUN falso; ambos completan el handshake y transportan frames sellados con `frame::seal_frame` respetando `MAX_FRAME_BYTES`.
- El canal de control es fiable/ordenado y el de audio no fiable/sin orden; un frame demasiado grande o un datagrama inválido no rompe el enlace.
- La pérdida de ruta informa `LinkState::Unavailable` y `Failed(NoDirectRoute)` explícitamente; la reconexión respeta `Backoff` exponencial y al cerrar se detienen los reintentos.
- `cargo fmt --check`, Clippy, la suite completa y el grep de APIs prohibidas pasan sin `unsafe` en código propio.
