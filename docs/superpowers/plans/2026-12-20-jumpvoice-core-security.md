# Plan de implementación: base de seguridad del núcleo de JumpVoice

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Construir el primer corte portable del núcleo Rust: invitaciones de grupo seguras, handshake autenticado entre pares y frames de mesh cifrados de extremo a extremo con protección anti‑replay, respaldado por tests y CI.

**Arquitectura:** Un workspace de Cargo con un crate independiente de plataforma, `core`, dividido por responsabilidad (`ids`, `invite`, `handshake`, `frame`). Este plan no incluye transporte, audio, Android ni UI. Los planes siguientes añaden routing/simulación, internet P2P, audio, Android y release sobre estas interfaces.

**Stack técnico:** Rust 2021, Cargo, RustCrypto (`chacha20poly1305`, `hkdf`, `hmac`, `sha2`), `base64`, `getrandom`, `thiserror`, GitHub Actions, Clippy, rustfmt.

## Restricciones globales

- Android 10+ (API 29+) es el piso de la app; en este plan no hay módulo Android.
- La versión 1 apunta a 2–4 nodos, solo audio full‑duplex, multi‑salto, sin cuentas, sin backend de la app y sin TURN.
- El núcleo compartido es Rust y luego servirá a Android e iOS. Android es Kotlin/Compose; iOS será SwiftUI en el futuro. El audio procesa internamente a 48 kHz con `cpal`, `nnnoiseless` y Opus; internet P2P usa `str0m`; los transportes locales son Wi‑Fi Direct y BLE L2CAP.
- Todos los crates Rust propios usan `#![forbid(unsafe_code)]`.
- Prohibido en código propio: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts`, `Vec::from_raw_parts`.
- Sin FFI escrito a mano ni código de punteros crudos en código propio. El pegamento generado por UniFFI y los internals auditados de dependencias quedan aislados en un futuro crate `bindings/`.
- La CI verifica formato, Clippy, tests y APIs de memoria prohibidas. Los jobs de emulador Android, laboratorio de dispositivos y runner físico self‑hosted pertenecen a planes posteriores; no se usa Firebase Test Lab.
- Documentación: el `README.md` visual de GitHub se mantiene en inglés; los specs y planes se escriben solo en español. Código, identificadores, comentarios, commits, issues y PRs van en inglés.
- La app es gratuita con anuncios mínimos y premium único de 5 USD; la licencia es source‑available. Esas superficies de producto se implementan en planes posteriores.
- Nunca stagear ni commitear `.agents/`, `skills-lock.json` ni `.scratch/`. Son datos locales de herramientas/issues.
- Cada tarea termina con un commit enfocado. Stagear solo los archivos listados en esa tarea.

## Secuencia de planes

El spec es demasiado grande para un solo plan de implementación. Cada plan siguiente produce software testeable de forma independiente; este documento es el Plan 1.

1. **Base de seguridad del núcleo** (este plan): workspace/CI, IDs de grupo, invitaciones, handshake/claves de enlace, frames AEAD, protección anti‑replay.
2. **Shell Android, bindings UniFFI y pipeline de APK**: proyecto Gradle/Compose, integración del núcleo Rust, onboarding, grupos/invitaciones, ajustes, permisos, persistencia y APK debug instalable.
3. **Routing mesh y simulación**: topología link‑state, árboles de caminos mínimos, reenvío, caché de duplicados, tests con red virtual.
4. **Motor de audio**: E/S con `cpal`, cadenas DSP, `nnnoiseless`, Opus, búferes de jitter, mezcla, presets y búfer de dispositivo configurable.
5. **Internet P2P**: spike de `str0m`, sockets UDP, STUN público `srflx`, señalización manual SDP/ICE, canal no fiable para audio y canal fiable para control.
6. **Sesión Android, autoarranque y transportes locales**: servicio en primer plano y autoarranque, disparadores Bluetooth y enrutado SCO, Wi‑Fi Direct, BLE L2CAP; CI de emulador y laboratorio físico self‑hosted.
7. **Monetización, licencia, documentación y release**: anuncios mínimos, Google Play Billing, donaciones, licencia source‑available, README visual en inglés, docs en español, CI/laboratorio y gates de Play.

## Estructura de archivos

- Crear `Cargo.toml` — manifiesto del workspace.
- Crear `core/Cargo.toml` — paquete `jumpvoice-core` y dependencias.
- Crear `core/src/lib.rs` — lints de seguridad, exportación de módulos y versión de protocolo.
- Crear `core/src/ids.rs` — `GroupId`, `NodeId`.
- Crear `core/src/invite.rs` — `GroupKey`, `Invite`, codificación y parseo del código de invitación.
- Crear `core/src/handshake.rs` — transcript del handshake, prueba HMAC y clave de enlace HKDF.
- Crear `core/src/frame.rs` — cabecera de frame, sellado/apertura AEAD y ventana anti‑replay.
- Crear `core/tests/invite.rs`, `core/tests/handshake.rs`, `core/tests/frame.rs` — tests de integración.
- Crear `.github/workflows/ci.yml` — CI de Rust más comprobación de APIs prohibidas.

---

### Tarea 1: Workspace, controles de seguridad, IDs de grupo y códec de invitaciones

**Archivos:**
- Crear: `Cargo.toml`
- Crear: `core/Cargo.toml`
- Crear: `core/src/lib.rs`
- Crear: `core/src/ids.rs`
- Crear: `core/src/invite.rs`
- Crear: `core/tests/invite.rs`
- Crear: `.github/workflows/ci.yml`

**Interfaces:**
- Consume: nada.
- Produce: `GroupId::from_bytes([u8; 16])`, `GroupId::as_bytes() -> &[u8; 16]`; `NodeId::from_bytes([u8; 16])`, `NodeId::as_bytes() -> &[u8; 16]`; `GroupKey::from_bytes([u8; 32])`, `GroupKey::as_bytes() -> &[u8; 32]`, `GroupKey::generate() -> Result<Self, InviteError>`; `Invite { group_id: GroupId, key: GroupKey }`, `Invite::new(GroupId, GroupKey)`, `Invite::generate() -> Result<Self, InviteError>`, `Invite::to_code() -> String`, `Invite::parse(&str) -> Result<Self, InviteError>`, `InviteError`.

- [ ] **Paso 1: Escribir los tests de invitación que fallan y el esqueleto del crate**

Crear `Cargo.toml`:

```toml
[workspace]
resolver = "2"
members = ["core"]
```

Crear `core/Cargo.toml`:

```toml
[package]
name = "jumpvoice-core"
version = "0.1.0"
edition = "2021"
publish = false

[dependencies]
base64 = "0.22"
chacha20poly1305 = "0.10"
getrandom = "0.2"
hkdf = "0.12"
hmac = "0.12"
sha2 = "0.10"
thiserror = "1"
```

Crear `core/src/lib.rs`:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub const PROTOCOL_VERSION: u8 = 1;
```

Crear `core/tests/invite.rs`:

```rust
#![forbid(unsafe_code)]

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use jumpvoice_core::ids::GroupId;
use jumpvoice_core::invite::{GroupKey, Invite, InviteError};

#[test]
fn invite_round_trips() {
    let invite = Invite::new(
        GroupId::from_bytes([7; 16]),
        GroupKey::from_bytes([9; 32]),
    );
    let code = invite.to_code();

    assert!(code.starts_with("jv1."));
    assert_eq!(Invite::parse(&code).unwrap(), invite);
}

#[test]
fn generated_invites_are_unique() {
    let first = Invite::generate().unwrap();
    let second = Invite::generate().unwrap();

    assert_ne!(first.group_id, second.group_id);
    assert_ne!(first.key, second.key);
}

#[test]
fn rejects_unknown_prefix_and_version() {
    assert_eq!(
        Invite::parse("xx1.AAAA.AAAA").unwrap_err(),
        InviteError::InvalidPrefix
    );
    assert_eq!(
        Invite::parse("jv2.AAAA.AAAA").unwrap_err(),
        InviteError::UnsupportedVersion
    );
}

#[test]
fn rejects_wrong_part_lengths() {
    let wrong_group = format!(
        "jv1.{}.{}",
        URL_SAFE_NO_PAD.encode([0u8; 15]),
        URL_SAFE_NO_PAD.encode([0u8; 32])
    );
    assert_eq!(
        Invite::parse(&wrong_group).unwrap_err(),
        InviteError::InvalidGroupIdLength
    );

    let wrong_key = format!(
        "jv1.{}.{}",
        URL_SAFE_NO_PAD.encode([0u8; 16]),
        URL_SAFE_NO_PAD.encode([0u8; 31])
    );
    assert_eq!(
        Invite::parse(&wrong_key).unwrap_err(),
        InviteError::InvalidKeyLength
    );
}

#[test]
fn rejects_bad_base64() {
    assert_eq!(
        Invite::parse("jv1.@@@.@@@").unwrap_err(),
        InviteError::InvalidEncoding
    );
}
```

- [ ] **Paso 2: Ejecutar el test de invitación y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test invite`

Esperado: FALLA al compilar, con imports sin resolver para `jumpvoice_core::ids` y `jumpvoice_core::invite`.

- [ ] **Paso 3: Implementar IDs de grupo, códec de invitación, lints de seguridad y CI**

Crear `core/src/ids.rs`:

```rust
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct GroupId([u8; 16]);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct NodeId([u8; 16]);

impl GroupId {
    pub const fn from_bytes(bytes: [u8; 16]) -> Self {
        Self(bytes)
    }

    pub const fn as_bytes(&self) -> &[u8; 16] {
        &self.0
    }
}

impl NodeId {
    pub const fn from_bytes(bytes: [u8; 16]) -> Self {
        Self(bytes)
    }

    pub const fn as_bytes(&self) -> &[u8; 16] {
        &self.0
    }
}
```

Crear `core/src/invite.rs`:

```rust
use std::fmt;

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};

use crate::ids::GroupId;

const INVITE_PREFIX: &str = "jv1";

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct GroupKey([u8; 32]);

impl GroupKey {
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    pub const fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    pub fn generate() -> Result<Self, InviteError> {
        let mut bytes = [0u8; 32];
        getrandom::getrandom(&mut bytes).map_err(|_| InviteError::RandomSource)?;
        Ok(Self(bytes))
    }
}

impl fmt::Debug for GroupKey {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("GroupKey(<redacted>)")
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Invite {
    pub group_id: GroupId,
    pub key: GroupKey,
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum InviteError {
    #[error("invalid invite prefix")]
    InvalidPrefix,
    #[error("unsupported invite version")]
    UnsupportedVersion,
    #[error("invalid invite encoding")]
    InvalidEncoding,
    #[error("invalid group id length")]
    InvalidGroupIdLength,
    #[error("invalid group key length")]
    InvalidKeyLength,
    #[error("random source failed")]
    RandomSource,
}

impl Invite {
    pub const fn new(group_id: GroupId, key: GroupKey) -> Self {
        Self { group_id, key }
    }

    pub fn generate() -> Result<Self, InviteError> {
        let mut group_bytes = [0u8; 16];
        let mut key_bytes = [0u8; 32];
        getrandom::getrandom(&mut group_bytes).map_err(|_| InviteError::RandomSource)?;
        getrandom::getrandom(&mut key_bytes).map_err(|_| InviteError::RandomSource)?;
        Ok(Self {
            group_id: GroupId::from_bytes(group_bytes),
            key: GroupKey::from_bytes(key_bytes),
        })
    }

    pub fn to_code(&self) -> String {
        format!(
            "{INVITE_PREFIX}.{}.{}",
            URL_SAFE_NO_PAD.encode(self.group_id.as_bytes()),
            URL_SAFE_NO_PAD.encode(self.key.as_bytes())
        )
    }

    pub fn parse(code: &str) -> Result<Self, InviteError> {
        let mut parts = code.split('.');
        let prefix = parts.next().ok_or(InviteError::InvalidPrefix)?;
        let group_part = parts.next().ok_or(InviteError::InvalidPrefix)?;
        let key_part = parts.next().ok_or(InviteError::InvalidPrefix)?;
        if parts.next().is_some() {
            return Err(InviteError::InvalidPrefix);
        }

        if prefix != INVITE_PREFIX {
            return if prefix.starts_with("jv") {
                Err(InviteError::UnsupportedVersion)
            } else {
                Err(InviteError::InvalidPrefix)
            };
        }

        let group_bytes = URL_SAFE_NO_PAD
            .decode(group_part)
            .map_err(|_| InviteError::InvalidEncoding)?;
        let group_arr: [u8; 16] = group_bytes
            .as_slice()
            .try_into()
            .map_err(|_| InviteError::InvalidGroupIdLength)?;

        let key_bytes = URL_SAFE_NO_PAD
            .decode(key_part)
            .map_err(|_| InviteError::InvalidEncoding)?;
        let key_arr: [u8; 32] = key_bytes
            .as_slice()
            .try_into()
            .map_err(|_| InviteError::InvalidKeyLength)?;

        Ok(Self {
            group_id: GroupId::from_bytes(group_arr),
            key: GroupKey::from_bytes(key_arr),
        })
    }
}
```

Reemplazar `core/src/lib.rs` por:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod ids;
pub mod invite;

pub const PROTOCOL_VERSION: u8 = 1;
```

Crear `.github/workflows/ci.yml`:

```yaml
name: CI

on:
  push:
    branches: [main]
  pull_request:

jobs:
  rust:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: dtolnay/rust-toolchain@stable
        with:
          components: rustfmt, clippy
      - run: cargo fmt --all -- --check
      - run: cargo clippy --workspace --all-targets -- -D warnings
      - run: cargo test --workspace
      - name: Reject forbidden memory APIs
        run: |
          if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests; then
            echo "Forbidden API found in project code"
            exit 1
          fi
```

- [ ] **Paso 4: Formatear, ejecutar el test de invitación y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test invite
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 5 tests (uno por función de test); Clippy termina con código 0 y sin warnings.

- [ ] **Paso 5: Commit de la Tarea 1**

```bash
git add Cargo.toml core/Cargo.toml core/src/lib.rs core/src/ids.rs core/src/invite.rs core/tests/invite.rs .github/workflows/ci.yml
git commit -m "feat(core): add group ids and invite codec"
```

No agregar `.agents/`, `skills-lock.json` ni `.scratch/`.

---

### Tarea 2: Handshake autenticado y derivación de clave de enlace

**Archivos:**
- Crear: `core/src/handshake.rs`
- Modificar: `core/src/lib.rs` (agregar `pub mod handshake;`)
- Crear: `core/tests/handshake.rs`

**Interfaces:**
- Consume: `GroupId`, `NodeId`, `GroupKey`, `PROTOCOL_VERSION`.
- Produce: `Hello { version: u8, group_id: GroupId, node_id: NodeId, nonce: [u8; 32] }`, `Hello::new(GroupId, NodeId) -> Result<Hello, HandshakeError>`, `HandshakeError`, `auth_tag(&GroupKey, &Hello, &Hello) -> Result<[u8; 32], HandshakeError>`, `verify_peer(&GroupKey, &Hello, &Hello, &[u8; 32]) -> Result<(), HandshakeError>`, `derive_link_key(&GroupKey, &Hello, &Hello) -> Result<[u8; 32], HandshakeError>`. El primer argumento `Hello` es siempre el iniciador y el segundo es siempre el respondedor.

- [ ] **Paso 1: Escribir los tests de handshake que fallan**

Crear `core/tests/handshake.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::handshake::{
    auth_tag, derive_link_key, verify_peer, HandshakeError, Hello,
};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::invite::GroupKey;
use jumpvoice_core::PROTOCOL_VERSION;

fn hello(group: [u8; 16], node: [u8; 16], nonce: [u8; 32]) -> Hello {
    Hello {
        version: PROTOCOL_VERSION,
        group_id: GroupId::from_bytes(group),
        node_id: NodeId::from_bytes(node),
        nonce,
    }
}

fn key() -> GroupKey {
    GroupKey::from_bytes([42; 32])
}

#[test]
fn both_sides_derive_the_same_key_and_verify_the_tag() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let group_key = key();

    let tag = auth_tag(&group_key, &initiator, &responder).unwrap();
    verify_peer(&group_key, &initiator, &responder, &tag).unwrap();

    let initiator_key = derive_link_key(&group_key, &initiator, &responder).unwrap();
    let responder_key = derive_link_key(&group_key, &initiator, &responder).unwrap();
    assert_eq!(initiator_key, responder_key);
}

#[test]
fn wrong_group_key_is_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let tag = auth_tag(&key(), &initiator, &responder).unwrap();
    let attacker_key = GroupKey::from_bytes([99; 32]);

    assert_eq!(
        verify_peer(&attacker_key, &initiator, &responder, &tag),
        Err(HandshakeError::InvalidProof)
    );
    assert_ne!(
        derive_link_key(&key(), &initiator, &responder).unwrap(),
        derive_link_key(&attacker_key, &initiator, &responder).unwrap()
    );
}

#[test]
fn tampered_hello_is_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let tag = auth_tag(&key(), &initiator, &responder).unwrap();
    let mut tampered = responder;
    tampered.nonce[0] ^= 0x01;

    assert_eq!(
        verify_peer(&key(), &initiator, &tampered, &tag),
        Err(HandshakeError::InvalidProof)
    );
    assert_ne!(
        derive_link_key(&key(), &initiator, &responder).unwrap(),
        derive_link_key(&key(), &initiator, &tampered).unwrap()
    );
}

#[test]
fn version_and_group_mismatch_are_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);

    let mut wrong_version = initiator;
    wrong_version.version = PROTOCOL_VERSION + 1;
    assert_eq!(
        auth_tag(&key(), &wrong_version, &responder),
        Err(HandshakeError::UnsupportedVersion)
    );

    let wrong_group = hello([9; 16], [4; 16], [5; 32]);
    assert_eq!(
        auth_tag(&key(), &initiator, &wrong_group),
        Err(HandshakeError::GroupMismatch)
    );
}

#[test]
fn tag_depends_on_role_order() {
    let first = hello([1; 16], [2; 16], [3; 32]);
    let second = hello([1; 16], [4; 16], [5; 32]);

    assert_ne!(
        auth_tag(&key(), &first, &second).unwrap(),
        auth_tag(&key(), &second, &first).unwrap()
    );
}

#[test]
fn hello_new_uses_fresh_nonces() {
    let first = Hello::new(GroupId::from_bytes([1; 16]), NodeId::from_bytes([2; 16])).unwrap();
    let second = Hello::new(GroupId::from_bytes([1; 16]), NodeId::from_bytes([2; 16])).unwrap();

    assert_ne!(first.nonce, second.nonce);
}
```

- [ ] **Paso 2: Ejecutar el test de handshake y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test handshake`

Esperado: FALLA al compilar porque `jumpvoice_core::handshake` no existe.

- [ ] **Paso 3: Implementar el módulo de handshake**

Crear `core/src/handshake.rs`:

```rust
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use sha2::Sha256;

use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;
use crate::PROTOCOL_VERSION;

type HmacSha256 = Hmac<Sha256>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Hello {
    pub version: u8,
    pub group_id: GroupId,
    pub node_id: NodeId,
    pub nonce: [u8; 32],
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum HandshakeError {
    #[error("unsupported protocol version")]
    UnsupportedVersion,
    #[error("group id mismatch")]
    GroupMismatch,
    #[error("invalid handshake proof")]
    InvalidProof,
    #[error("random source failed")]
    RandomSource,
    #[error("key derivation failed")]
    KeyDerivation,
}

impl Hello {
    pub fn new(group_id: GroupId, node_id: NodeId) -> Result<Self, HandshakeError> {
        let mut nonce = [0u8; 32];
        getrandom::getrandom(&mut nonce).map_err(|_| HandshakeError::RandomSource)?;
        Ok(Self {
            version: PROTOCOL_VERSION,
            group_id,
            node_id,
            nonce,
        })
    }
}

fn validate_pair(initiator: &Hello, responder: &Hello) -> Result<(), HandshakeError> {
    if initiator.version != PROTOCOL_VERSION || responder.version != PROTOCOL_VERSION {
        return Err(HandshakeError::UnsupportedVersion);
    }
    if initiator.group_id != responder.group_id {
        return Err(HandshakeError::GroupMismatch);
    }
    Ok(())
}

fn transcript(initiator: &Hello, responder: &Hello) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(22 + 16 * 2 + 32 * 2);
    bytes.extend_from_slice(b"jumpvoice-handshake-v1");
    bytes.extend_from_slice(initiator.group_id.as_bytes());
    bytes.extend_from_slice(initiator.node_id.as_bytes());
    bytes.extend_from_slice(&initiator.nonce);
    bytes.extend_from_slice(responder.node_id.as_bytes());
    bytes.extend_from_slice(&responder.nonce);
    bytes
}

pub fn auth_tag(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
) -> Result<[u8; 32], HandshakeError> {
    validate_pair(initiator, responder)?;
    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| HandshakeError::InvalidProof)?;
    mac.update(&transcript(initiator, responder));
    let mut tag = [0u8; 32];
    tag.copy_from_slice(&mac.finalize().into_bytes());
    Ok(tag)
}

pub fn verify_peer(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
    tag: &[u8; 32],
) -> Result<(), HandshakeError> {
    validate_pair(initiator, responder)?;
    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| HandshakeError::InvalidProof)?;
    mac.update(&transcript(initiator, responder));
    mac.verify_slice(tag)
        .map_err(|_| HandshakeError::InvalidProof)
}

pub fn derive_link_key(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
) -> Result<[u8; 32], HandshakeError> {
    validate_pair(initiator, responder)?;
    let hkdf = Hkdf::<Sha256>::new(Some(initiator.group_id.as_bytes()), key.as_bytes());
    let mut out = [0u8; 32];
    hkdf.expand(&transcript(initiator, responder), &mut out)
        .map_err(|_| HandshakeError::KeyDerivation)?;
    Ok(out)
}
```

Modificar `core/src/lib.rs` para agregar el módulo:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod handshake;
pub mod ids;
pub mod invite;

pub const PROTOCOL_VERSION: u8 = 1;
```

- [ ] **Paso 4: Ejecutar los tests de handshake y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test handshake
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 6 tests; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 2**

```bash
git add core/src/handshake.rs core/src/lib.rs core/tests/handshake.rs
git commit -m "feat(core): authenticate peers and derive link keys"
```

---

### Tarea 3: Frames de mesh cifrados y protección anti‑replay

**Archivos:**
- Crear: `core/src/frame.rs`
- Modificar: `core/src/lib.rs` (agregar `pub mod frame;`)
- Crear: `core/tests/frame.rs`

**Interfaces:**
- Consume: `GroupId`, `NodeId`, `GroupKey`, `PROTOCOL_VERSION`.
- Produce: `FrameKind { Audio, Control }`, `FrameHeader { version, kind, group_id, source, stream, seq, ttl }`, `FrameHeader::new(FrameKind, GroupId, NodeId, u32, u64, u8) -> FrameHeader`, `FrameError`, `seal_frame(&GroupKey, &FrameHeader, &[u8]) -> Result<Vec<u8>, FrameError>`, `open_frame(&GroupKey, &[u8]) -> Result<(FrameHeader, Vec<u8>), FrameError>`, `ReplayWindow::new()`, `ReplayWindow::accept(u64) -> bool`, `MAX_FRAME_BYTES`.

- [ ] **Paso 1: Escribir los tests de frames que fallan**

Crear `core/tests/frame.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::frame::{
    open_frame, seal_frame, FrameError, FrameHeader, FrameKind, ReplayWindow, MAX_FRAME_BYTES,
};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::invite::GroupKey;

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn header(seq: u64) -> FrameHeader {
    FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        9,
        seq,
        4,
    )
}

#[test]
fn frame_round_trips() {
    let header = header(10);
    let sealed = seal_frame(&key(), &header, b"opus-frame").unwrap();
    let (decoded_header, plaintext) = open_frame(&key(), &sealed).unwrap();

    assert_eq!(decoded_header, header);
    assert_eq!(plaintext, b"opus-frame".to_vec());
}

#[test]
fn tampered_header_and_ciphertext_are_rejected() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();

    let mut header_tamper = sealed.clone();
    header_tamper[2] ^= 0x01;
    assert_eq!(open_frame(&key(), &header_tamper), Err(FrameError::Crypto));

    let mut body_tamper = sealed;
    let last = body_tamper.len() - 1;
    body_tamper[last] ^= 0x01;
    assert_eq!(open_frame(&key(), &body_tamper), Err(FrameError::Crypto));
}

#[test]
fn wrong_key_is_rejected() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();
    let wrong_key = GroupKey::from_bytes([8; 32]);

    assert_eq!(open_frame(&wrong_key, &sealed), Err(FrameError::Crypto));
}

#[test]
fn size_limits_are_enforced() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();
    assert_eq!(open_frame(&key(), &sealed[..10]), Err(FrameError::TooShort));
    assert_eq!(
        open_frame(&key(), &vec![0u8; MAX_FRAME_BYTES + 1]),
        Err(FrameError::TooLarge)
    );
    assert_eq!(
        seal_frame(&key(), &header(1), &vec![0u8; MAX_FRAME_BYTES]),
        Err(FrameError::TooLarge)
    );
}

#[test]
fn nonces_are_fresh() {
    let header = header(1);
    let first = seal_frame(&key(), &header, b"payload").unwrap();
    let second = seal_frame(&key(), &header, b"payload").unwrap();

    assert_ne!(first, second);
    assert_eq!(open_frame(&key(), &first).unwrap().1, b"payload".to_vec());
    assert_eq!(open_frame(&key(), &second).unwrap().1, b"payload".to_vec());
}

#[test]
fn replay_window_tracks_sequence_numbers() {
    let mut window = ReplayWindow::new();
    assert!(window.accept(0));
    assert!(!window.accept(0));
    assert!(window.accept(5));
    assert!(window.accept(4));
    assert!(!window.accept(4));
    assert!(window.accept(3));
    assert!(window.accept(70));
    assert!(!window.accept(6));
    assert!(window.accept(7));
    assert!(!window.accept(7));
}
```

- [ ] **Paso 2: Ejecutar el test de frames y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test frame`

Esperado: FALLA al compilar porque `jumpvoice_core::frame` no existe.

- [ ] **Paso 3: Implementar frames, AEAD y protección anti‑replay**

Crear `core/src/frame.rs`:

```rust
use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};

use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;
use crate::PROTOCOL_VERSION;

pub const MAX_FRAME_BYTES: usize = 2048;

const HEADER_LEN: usize = 47;
const NONCE_LEN: usize = 12;
const TAG_LEN: usize = 16;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameKind {
    Audio = 1,
    Control = 2,
}

impl FrameKind {
    fn from_u8(value: u8) -> Result<Self, FrameError> {
        match value {
            1 => Ok(Self::Audio),
            2 => Ok(Self::Control),
            _ => Err(FrameError::InvalidKind),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FrameHeader {
    pub version: u8,
    pub kind: FrameKind,
    pub group_id: GroupId,
    pub source: NodeId,
    pub stream: u32,
    pub seq: u64,
    pub ttl: u8,
}

impl FrameHeader {
    pub fn new(
        kind: FrameKind,
        group_id: GroupId,
        source: NodeId,
        stream: u32,
        seq: u64,
        ttl: u8,
    ) -> Self {
        Self {
            version: PROTOCOL_VERSION,
            kind,
            group_id,
            source,
            stream,
            seq,
            ttl,
        }
    }

    fn encode(&self, out: &mut Vec<u8>) {
        out.push(self.version);
        out.push(self.kind as u8);
        out.extend_from_slice(self.group_id.as_bytes());
        out.extend_from_slice(self.source.as_bytes());
        out.extend_from_slice(&self.stream.to_be_bytes());
        out.extend_from_slice(&self.seq.to_be_bytes());
        out.push(self.ttl);
    }

    fn decode(bytes: &[u8]) -> Result<Self, FrameError> {
        if bytes.len() != HEADER_LEN {
            return Err(FrameError::InvalidLength);
        }
        let version = bytes[0];
        let kind = FrameKind::from_u8(bytes[1])?;
        let group_id = GroupId::from_bytes(
            bytes[2..18]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let source = NodeId::from_bytes(
            bytes[18..34]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let stream = u32::from_be_bytes(
            bytes[34..38]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let seq = u64::from_be_bytes(
            bytes[38..46]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let ttl = bytes[46];
        Ok(Self {
            version,
            kind,
            group_id,
            source,
            stream,
            seq,
            ttl,
        })
    }
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum FrameError {
    #[error("frame is too short")]
    TooShort,
    #[error("frame exceeds maximum size")]
    TooLarge,
    #[error("unsupported frame version")]
    UnsupportedVersion,
    #[error("invalid frame kind")]
    InvalidKind,
    #[error("invalid frame length")]
    InvalidLength,
    #[error("frame authentication failed")]
    Crypto,
}

pub fn seal_frame(
    key: &GroupKey,
    header: &FrameHeader,
    plaintext: &[u8],
) -> Result<Vec<u8>, FrameError> {
    let total = HEADER_LEN + NONCE_LEN + plaintext.len() + TAG_LEN;
    if total > MAX_FRAME_BYTES {
        return Err(FrameError::TooLarge);
    }

    let cipher = ChaCha20Poly1305::new(Key::from_slice(key.as_bytes()));
    let mut nonce_bytes = [0u8; NONCE_LEN];
    getrandom::getrandom(&mut nonce_bytes).map_err(|_| FrameError::Crypto)?;
    let nonce = Nonce::from_slice(&nonce_bytes);

    let mut header_bytes = Vec::with_capacity(HEADER_LEN);
    header.encode(&mut header_bytes);
    let ciphertext = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad: &header_bytes,
            },
        )
        .map_err(|_| FrameError::Crypto)?;

    let mut out = Vec::with_capacity(total);
    out.extend_from_slice(&header_bytes);
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ciphertext);
    Ok(out)
}

pub fn open_frame(
    key: &GroupKey,
    bytes: &[u8],
) -> Result<(FrameHeader, Vec<u8>), FrameError> {
    if bytes.len() < HEADER_LEN + NONCE_LEN + TAG_LEN {
        return Err(FrameError::TooShort);
    }
    if bytes.len() > MAX_FRAME_BYTES {
        return Err(FrameError::TooLarge);
    }

    let header = FrameHeader::decode(&bytes[..HEADER_LEN])?;
    if header.version != PROTOCOL_VERSION {
        return Err(FrameError::UnsupportedVersion);
    }

    let cipher = ChaCha20Poly1305::new(Key::from_slice(key.as_bytes()));
    let nonce = Nonce::from_slice(&bytes[HEADER_LEN..HEADER_LEN + NONCE_LEN]);
    let plaintext = cipher
        .decrypt(
            nonce,
            Payload {
                msg: &bytes[HEADER_LEN + NONCE_LEN..],
                aad: &bytes[..HEADER_LEN],
            },
        )
        .map_err(|_| FrameError::Crypto)?;

    Ok((header, plaintext))
}

#[derive(Debug, Default)]
pub struct ReplayWindow {
    highest: Option<u64>,
    seen: u64,
}

impl ReplayWindow {
    const WINDOW: u64 = 64;

    pub fn new() -> Self {
        Self::default()
    }

    pub fn accept(&mut self, seq: u64) -> bool {
        match self.highest {
            None => {
                self.highest = Some(seq);
                self.seen = 1;
                true
            }
            Some(highest) if seq > highest => {
                let shift = seq - highest;
                if shift >= Self::WINDOW {
                    self.seen = 1;
                } else {
                    self.seen = (self.seen << shift) | 1;
                }
                self.highest = Some(seq);
                true
            }
            Some(highest) => {
                let age = highest - seq;
                if age >= Self::WINDOW {
                    return false;
                }
                let bit = 1u64 << age;
                if self.seen & bit != 0 {
                    false
                } else {
                    self.seen |= bit;
                    true
                }
            }
        }
    }
}
```

Modificar `core/src/lib.rs` para agregar el módulo de frames:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod frame;
pub mod handshake;
pub mod ids;
pub mod invite;

pub const PROTOCOL_VERSION: u8 = 1;
```

- [ ] **Paso 4: Ejecutar los tests de frames, la suite completa y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test frame
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 6 tests de frames; pasan todos los tests del workspace; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 3**

```bash
git add core/src/frame.rs core/src/lib.rs core/tests/frame.rs
git commit -m "feat(core): add encrypted mesh frames and replay protection"
```

---

## Verificación final

Ejecutar desde la raíz del repositorio:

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

Esperado: el chequeo de formato termina con código 0; Clippy termina con código 0; pasan 17 tests en el workspace; `PASS: no forbidden APIs`.

## Cobertura del plan

Este plan implementa las reglas de seguridad de Rust, el formato de invitación de grupo, el handshake/autenticación, la derivación de clave de enlace, los frames AEAD del mesh y la protección anti‑replay. El shell Android, los bindings UniFFI y el pipeline de APK son el Plan 2; routing/reenvío y simulación son el Plan 3; audio es el Plan 4; internet P2P con str0m es el Plan 5; sesión Android, autoarranque y transportes locales son el Plan 6; anuncios, Play Billing, licencia, README y gates de release son el Plan 7. Ningún requisito del spec queda afuera: cada uno está asignado a un plan.
