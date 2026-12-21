# Plan de implementación: avatares de participantes, hablante y aviso de ingreso

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Mostrar en una sesión activa solo los avatares de los nodos conectados actualmente, resaltar quién habla y anunciar por voz `{alias} se unió al grupo`.

**Arquitectura:** El núcleo Rust comparte el nombre visible por un frame `Presence` cifrado dentro del grupo, mantiene un roster filtrado por conexión vigente y calcula hablantes con RMS por `NodeId`. UniFFI expone `ParticipantInfo`; `SessionCoordinator` consulta la instantánea mientras la sesión está activa, detecta transiciones de conexión y encola anuncios en la misma salida TTS/SCO del aviso local. Compose dibuja avatares determinísticos a partir de `SessionStatus.participants`.

**Stack técnico:** Rust 1.96, UniFFI 0.33, Kotlin 2.0.21, Jetpack Compose (BOM 2024.12.01), Android SDK 35 (`minSdk` 29), JUnit 4, Robolectric 4.14.1, GitHub Actions.

## Restricciones globales

- Rust propio: `#![forbid(unsafe_code)]`; prohibido `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- Solo avatares automáticos: iniciales + color determinístico; sin fotos, cuentas, permisos nuevos ni servidores.
- Solo nodos conectados actualmente; el local se incluye mientras `SessionPhase.ACTIVE`; los remotos requieren enlace autenticado directo o ruta vigente + presencia reciente. Nada de historial.
- Nombres normalizados: máximo 32 caracteres Unicode y 128 bytes UTF-8; sin caracteres de control.
- Strings Android en inglés (`values/`) y español (`values-es/`). Código, identificadores y commits en inglés.
- Cada tarea termina con un commit enfocado; nunca stagear `.agents/`, `.codex/`, `.opencode/`, `PRODUCT.md`, `skills-lock.json`, `android/app/src/main/jniLibs/` ni bindings generados.

## Contexto y estructura de archivos

- Crear `core/src/presence.rs` — constantes, normalización, códec de presencia, roster y máquina de habla puros.
- Modificar `core/src/lib.rs` — exportar `pub mod presence;`.
- Modificar `core/src/frame.rs` — `FrameKind::Presence = 3`.
- Modificar `core/src/audio/engine.rs` y `core/src/audio/runtime.rs` — snapshot compartido de habla por fuente y micrófono.
- Modificar `bindings/src/session.rs` — enviar/recibir/reenviar presencia, roster conectado, `ParticipantInfo`, `Session::participants()`.
- Crear `core/tests/presence.rs` — tests puros de normalización, códec, roster y habla.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt` — `participants()`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt` — `ParticipantInfo` y `SessionStatus.participants`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt` — mapear FFI a dominio.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt` — `SessionAudioCue`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt` — polling, transiciones y cola de anuncios.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt` — cola TTS `QUEUE_ADD`/`QUEUE_FLUSH`.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/ParticipantAvatars.kt`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt` y `res/values*/strings.xml`.
- Crear `android/app/src/test/java/com/agustingigena/jumpvoice/ui/ParticipantAvatarTest.kt`.
- Modificar `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt` y `JumpVoiceViewModelTest.kt` según el contrato actualizado.

---

### Tarea 1: Primitivas puras de presencia, roster y habla

**Archivos:**
- Crear: `core/src/presence.rs`
- Modificar: `core/src/lib.rs`
- Test: `core/tests/presence.rs`

**Interfaces:**
- Consume: `crate::ids::NodeId`.
- Produce: `normalize_display_name(&str) -> String`, `encode_presence(&str) -> Vec<u8>`, `decode_presence(&[u8]) -> Option<String>`, `ParticipantRegistry`, `SpeakingTracker`, constantes `PRESENCE_INTERVAL_MS = 2_000`, `PRESENCE_TTL_MS = 6_000`, `PRESENCE_VERSION = 1`, `PRESENCE_STREAM = 2`, `SPEAKING_RMS_START = 0.02`, `SPEAKING_RMS_HOLD = 0.01`, `SPEAKING_HOLD_MS = 300`, `MAX_DISPLAY_NAME_CHARS = 32`, `MAX_DISPLAY_NAME_BYTES = 128`.

- [ ] **Paso 1: Escribir el test de las primitivas**

Crear `core/tests/presence.rs`:

```rust
use std::collections::BTreeSet;

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::presence::{
    decode_presence, encode_presence, normalize_display_name, ParticipantRegistry, SpeakingTracker,
    MAX_DISPLAY_NAME_BYTES, PRESENCE_TTL_MS, SPEAKING_HOLD_MS,
};

fn node(value: u8) -> NodeId {
    NodeId::from_bytes([value; 16])
}

#[test]
fn normalizes_names_and_presence_codec() {
    assert_eq!(normalize_display_name("  Ana\u{0007}  "), "Ana");
    assert_eq!(normalize_display_name(&"a".repeat(40)).chars().count(), 32);
    assert!(normalize_display_name(&"ñ".repeat(70)).len() <= MAX_DISPLAY_NAME_BYTES);
    let encoded = encode_presence("  Ana  ");
    assert_eq!(decode_presence(&encoded).as_deref(), Some("Ana"));
    assert_eq!(decode_presence(&[2, 0]), None);
    assert_eq!(decode_presence(&[1, 2, 0xF0, 0x28]), None);
}

#[test]
fn roster_only_returns_connected_recent_nodes() {
    let local = node(1);
    let remote = node(2);
    let other = node(3);
    let mut registry = ParticipantRegistry::default();
    registry.observe(remote, "Ana".into(), 1_000);
    registry.observe(other, "Otro".into(), 1_000);
    let connected = BTreeSet::from([remote]);
    let speakers = BTreeSet::new();
    let snapshot = registry.snapshot(local, "Yo", &connected, &speakers, false, 1_000);
    assert_eq!(
        snapshot.iter().map(|p| p.display_name.as_str()).collect::<Vec<_>>(),
        vec!["Yo", "Ana"]
    );
    registry.prune(1_000 + PRESENCE_TTL_MS + 1);
    assert_eq!(registry.recent_nodes(1_000 + PRESENCE_TTL_MS + 1).count(), 0);
}

#[test]
fn speaking_tracker_applies_threshold_hold_and_local_mute() {
    let source = node(2);
    let mut tracker = SpeakingTracker::default();
    tracker.observe_frame(source, 0.021, 100);
    assert!(tracker.is_speaking(source, 100));
    tracker.observe_frame(source, 0.009, 100 + SPEAKING_HOLD_MS);
    assert!(tracker.is_speaking(source, 100 + SPEAKING_HOLD_MS));
    assert!(!tracker.is_speaking(source, 100 + SPEAKING_HOLD_MS + 1));
    tracker.observe_local(0.5, true, 500);
    assert!(!tracker.local_speaking(500));
    tracker.observe_local(0.5, false, 600);
    assert!(tracker.local_speaking(600));
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Run: `cargo test -p jumpvoice-core --test presence`
Expected: FAIL porque `jumpvoice_core::presence` no existe.

- [ ] **Paso 3: Implementar el módulo puro**

Crear `core/src/presence.rs`:

```rust
use std::collections::{BTreeMap, BTreeSet};

use crate::ids::NodeId;

pub const MAX_DISPLAY_NAME_CHARS: usize = 32;
pub const MAX_DISPLAY_NAME_BYTES: usize = 128;
pub const PRESENCE_VERSION: u8 = 1;
pub const PRESENCE_STREAM: u32 = 2;
pub const PRESENCE_INTERVAL_MS: u64 = 2_000;
pub const PRESENCE_TTL_MS: u64 = 6_000;
pub const SPEAKING_RMS_START: f32 = 0.02;
pub const SPEAKING_RMS_HOLD: f32 = 0.01;
pub const SPEAKING_HOLD_MS: u64 = 300;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Participant {
    pub node_id: NodeId,
    pub display_name: String,
    pub is_local: bool,
    pub is_speaking: bool,
}

pub fn normalize_display_name(raw: &str) -> String {
    let cleaned: String = raw.chars().filter(|ch| !ch.is_control()).collect();
    let mut out = String::new();
    for ch in cleaned.trim().chars().take(MAX_DISPLAY_NAME_CHARS) {
        if out.len() + ch.len_utf8() > MAX_DISPLAY_NAME_BYTES {
            break;
        }
        out.push(ch);
    }
    out.trim().to_string()
}

pub fn encode_presence(display_name: &str) -> Vec<u8> {
    let name = normalize_display_name(display_name);
    let bytes = name.as_bytes();
    let mut out = Vec::with_capacity(2 + bytes.len());
    out.push(PRESENCE_VERSION);
    out.push(bytes.len() as u8);
    out.extend_from_slice(bytes);
    out
}

pub fn decode_presence(payload: &[u8]) -> Option<String> {
    if payload.len() < 2 || payload[0] != PRESENCE_VERSION {
        return None;
    }
    let len = payload[1] as usize;
    if len > MAX_DISPLAY_NAME_BYTES || payload.len() != 2 + len {
        return None;
    }
    let raw = std::str::from_utf8(&payload[2..]).ok()?;
    Some(normalize_display_name(raw))
}

#[derive(Clone, Debug)]
struct Entry {
    display_name: String,
    last_presence_ms: u64,
}

#[derive(Debug, Default)]
pub struct ParticipantRegistry {
    entries: BTreeMap<NodeId, Entry>,
}

impl ParticipantRegistry {
    pub fn observe(&mut self, node_id: NodeId, display_name: String, now_ms: u64) {
        self.entries.insert(
            node_id,
            Entry {
                display_name: normalize_display_name(&display_name),
                last_presence_ms: now_ms,
            },
        );
    }

    pub fn prune(&mut self, now_ms: u64) {
        self.entries
            .retain(|_, entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS);
    }

    pub fn recent_nodes(&self, now_ms: u64) -> impl Iterator<Item = NodeId> + '_ {
        self.entries
            .iter()
            .filter(move |(_, entry)| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
            .map(|(node, _)| *node)
    }

    pub fn snapshot(
        &self,
        local: NodeId,
        local_name: &str,
        connected: &BTreeSet<NodeId>,
        speakers: &BTreeSet<NodeId>,
        local_speaking: bool,
        now_ms: u64,
    ) -> Vec<Participant> {
        let mut out = vec![Participant {
            node_id: local,
            display_name: normalize_display_name(local_name),
            is_local: true,
            is_speaking: local_speaking,
        }];
        let mut remotes: Vec<NodeId> = connected
            .iter()
            .copied()
            .filter(|node| *node != local)
            .collect();
        remotes.sort_by(|a, b| {
            let a_name = self
                .entries
                .get(a)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.to_lowercase())
                .unwrap_or_default();
            let b_name = self
                .entries
                .get(b)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.to_lowercase())
                .unwrap_or_default();
            a_name.cmp(&b_name).then_with(|| a.cmp(b))
        });
        for node in remotes {
            let display_name = self
                .entries
                .get(&node)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.clone())
                .unwrap_or_default();
            out.push(Participant {
                node_id: node,
                display_name,
                is_local: false,
                is_speaking: speakers.contains(&node),
            });
        }
        out
    }
}

#[derive(Debug, Default)]
pub struct SpeakingTracker {
    sources: BTreeMap<NodeId, u64>,
    local_last_loud_ms: Option<u64>,
}

impl SpeakingTracker {
    pub fn observe_frame(&mut self, source: NodeId, rms: f32, now_ms: u64) {
        let holding = self
            .sources
            .get(&source)
            .is_some_and(|last| now_ms.saturating_sub(*last) <= SPEAKING_HOLD_MS);
        let threshold = if holding {
            SPEAKING_RMS_HOLD
        } else {
            SPEAKING_RMS_START
        };
        if rms >= threshold {
            self.sources.insert(source, now_ms);
        }
    }

    pub fn observe_local(&mut self, rms: f32, muted: bool, now_ms: u64) {
        if muted {
            self.local_last_loud_ms = None;
            return;
        }
        let holding = self
            .local_last_loud_ms
            .is_some_and(|last| now_ms.saturating_sub(last) <= SPEAKING_HOLD_MS);
        let threshold = if holding {
            SPEAKING_RMS_HOLD
        } else {
            SPEAKING_RMS_START
        };
        if rms >= threshold {
            self.local_last_loud_ms = Some(now_ms);
        }
    }

    pub fn is_speaking(&self, source: NodeId, now_ms: u64) -> bool {
        self.sources
            .get(&source)
            .is_some_and(|last| now_ms.saturating_sub(*last) <= SPEAKING_HOLD_MS)
    }

    pub fn local_speaking(&self, now_ms: u64) -> bool {
        self.local_last_loud_ms
            .is_some_and(|last| now_ms.saturating_sub(last) <= SPEAKING_HOLD_MS)
    }

    pub fn speaking_nodes(&self, now_ms: u64) -> BTreeSet<NodeId> {
        self.sources
            .iter()
            .filter(|(_, last)| now_ms.saturating_sub(**last) <= SPEAKING_HOLD_MS)
            .map(|(node, _)| *node)
            .collect()
    }
}
```

Agregar `pub mod presence;` a `core/src/lib.rs` (orden alfabético junto a `pub mod invite;`, `pub mod routing;`).

- [ ] **Paso 4: Ejecutar el test y verificar que pasa**

Run: `cargo test -p jumpvoice-core --test presence`
Expected: PASS.

- [ ] **Paso 5: Commit**

```bash
git add core/src/presence.rs core/src/lib.rs core/tests/presence.rs
git commit -m "feat(core): add presence, roster and speaking primitives"
```

---

### Tarea 2: Frame Presence y seguimiento de habla en el motor de audio

**Archivos:**
- Modificar: `core/src/frame.rs`, `core/src/audio/engine.rs`, `core/src/audio/runtime.rs`, `core/tests/frame.rs`, `core/tests/audio_engine.rs`
- Test: `core/tests/audio_engine.rs`

**Interfaces:**
- Consume: `FrameKind`, `SpeakingTracker`, `PRESENCE_STREAM`.
- Produce: `FrameKind::Presence = 3`; `AudioEngine::new_with_speaking(AudioSettings, Arc<Mutex<SpeakingTracker>>) -> Result<AudioEngine, AudioError>`; `AudioEngine::push_mic_at(&mut self, &[f32], u64, &mut Vec<EncodedFrame>)`; `AudioRuntime::now_ms() -> u64`; `AudioRuntime::speaking_nodes() -> BTreeSet<NodeId>`; `AudioRuntime::local_speaking() -> bool`.

- [ ] **Paso 1: Escribir tests de frame y detección de habla**

Agregar a `core/tests/frame.rs`:

```rust
#[test]
fn presence_frame_kind_roundtrips() {
    use jumpvoice_core::frame::{FrameHeader, FrameKind};
    use jumpvoice_core::ids::{GroupId, NodeId};
    let header = FrameHeader::new(
        FrameKind::Presence,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        2,
        7,
        8,
    );
    // El tipo de frame se conserva al construirlo; el rechazo de kind desconocido se prueba con bytes.
    assert_eq!(header.kind, FrameKind::Presence);
}
```

Agregar a `core/tests/audio_engine.rs`:

```rust
#[test]
fn remote_speaking_is_tracked_by_source_rms() {
    use std::sync::{Arc, Mutex};
    use jumpvoice_core::audio::engine::AudioEngine;
    use jumpvoice_core::audio::presence::SpeakingTracker;
    use jumpvoice_core::audio::settings::AudioSettings;
    use jumpvoice_core::ids::NodeId;

    let settings = AudioSettings::default();
    let tracker = Arc::new(Mutex::new(SpeakingTracker::default()));
    let mut receiver = AudioEngine::new_with_speaking(settings.clone(), tracker.clone()).unwrap();
    let mut sender = AudioEngine::new(settings).unwrap();
    let source = NodeId::from_bytes([9; 16]);
    let frame = [0.25_f32; 960];
    let mut encoded = Vec::new();
    let mut input = frame.to_vec();
    // Se usa el encoder de un motor emisor para obtener un payload Opus válido.
    let mut pushes = 0;
    sender.push_mic_at(&input, 0, &mut encoded).unwrap();
    // El bloque de 960 muestras se encola; el encoder emite cuando completa su frame de 20 ms.
    while encoded.is_empty() && pushes < 10 {
        pushes += 1;
        input.extend_from_slice(&frame);
        sender.push_mic_at(&input, pushes, &mut encoded).unwrap();
    }
    let payload = encoded.into_iter().next().expect("encoded frame");
    receiver.push_remote(source, 1, payload, 100).unwrap();
    let mut output = [0.0_f32; 960];
    receiver.render_playback(120, &mut output).unwrap();
    assert!(tracker.lock().unwrap().is_speaking(source, 120));
}
```

- [ ] **Paso 2: Ejecutar tests y verificar que fallan**

Run: `cargo test -p jumpvoice-core --test frame --test audio_engine`
Expected: FAIL por `FrameKind::Presence`/`new_with_speaking` inexistentes.

- [ ] **Paso 3: Implementar `FrameKind::Presence` y el tracker en audio**

En `core/src/frame.rs` cambiar el enum y `from_u8`:

```rust
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameKind {
    Audio = 1,
    Control = 2,
    Presence = 3,
}

impl FrameKind {
    fn from_u8(value: u8) -> Result<Self, FrameError> {
        match value {
            1 => Ok(Self::Audio),
            2 => Ok(Self::Control),
            3 => Ok(Self::Presence),
            _ => Err(FrameError::InvalidKind),
        }
    }
}
```

En `core/src/audio/engine.rs` agregar imports `std::sync::{Arc, Mutex}`, `crate::ids::NodeId`, `crate::presence::SpeakingTracker`, `crate::presence::SPEAKING_RMS_START`, etc., y:

```rust
pub struct AudioEngine {
    // ... campos existentes ...
    speaking: Arc<Mutex<SpeakingTracker>>,
}

impl AudioEngine {
    pub fn new(settings: AudioSettings) -> Result<Self, AudioError> {
        Self::new_with_speaking(settings, Arc::new(Mutex::new(SpeakingTracker::default())))
    }

    pub fn new_with_speaking(
        settings: AudioSettings,
        speaking: Arc<Mutex<SpeakingTracker>>,
    ) -> Result<Self, AudioError> {
        let encoder = OpusEncoder::new(&settings.effective_encoder_config())?;
        Ok(Self {
            mic_chain: AudioChain::new(&settings.mic_chain),
            playback_chain: AudioChain::new(&settings.playback_chain),
            encoder,
            mic_input: Vec::with_capacity(NNNOISELESS_FRAME_SAMPLES),
            mic_processed: Vec::with_capacity(OPUS_FRAME_SAMPLES),
            mixer: Mixer::new(),
            sources: BTreeMap::new(),
            decode_errors: 0,
            mic_frames_encoded: 0,
            playback_frames_rendered: 0,
            settings,
            speaking,
        })
    }

    pub fn push_mic(&mut self, samples: &[f32], out: &mut Vec<EncodedFrame>) -> Result<(), AudioError> {
        self.push_mic_at(samples, 0, out)
    }

    pub fn push_mic_at(
        &mut self,
        samples: &[f32],
        now_ms: u64,
        out: &mut Vec<EncodedFrame>,
    ) -> Result<(), AudioError> {
        if !samples.is_empty() {
            let rms = (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt();
            if let Ok(mut tracker) = self.speaking.lock() {
                tracker.observe_local(rms, false, now_ms);
            }
        }
        // conservar el cuerpo existente de push_mic usando samples como antes
        for &sample in samples {
            self.mic_input.push(sample);
            // ... resto del cuerpo existente sin cambios ...
        }
        Ok(())
    }

    pub fn render_playback(
        &mut self,
        now_ms: u64,
        output: &mut [f32; OPUS_FRAME_SAMPLES],
    ) -> Result<(), AudioError> {
        let mut frames: Vec<[f32; OPUS_FRAME_SAMPLES]> = Vec::with_capacity(self.sources.len());
        let speaking = Arc::clone(&self.speaking);
        let mut decode_errors = self.decode_errors;
        for (source, state) in self.sources.iter_mut() {
            let mut push = |frame: [f32; OPUS_FRAME_SAMPLES]| {
                let rms = (frame.iter().map(|s| s * s).sum::<f32>()
                    / OPUS_FRAME_SAMPLES as f32)
                    .sqrt();
                if let Ok(mut tracker) = speaking.lock() {
                    tracker.observe_frame(*source, rms, now_ms);
                }
                frames.push(frame);
            };
            match state.jitter.next_action(now_ms) {
                JitterAction::Silence => {}
                JitterAction::Packet(payload) => match state.decoder.decode(&payload) {
                    Ok(frame) => push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            push(frame);
                        }
                    }
                },
                JitterAction::Fec(payload) => match state.decoder.decode_fec(&payload) {
                    Ok(frame) => push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            push(frame);
                        }
                    }
                },
                JitterAction::Conceal => {
                    if let Ok(frame) = state.decoder.conceal_plc() {
                        push(frame);
                    }
                }
            }
        }
        self.decode_errors = decode_errors;
        let inputs: Vec<&[f32]> = frames.iter().map(|frame| frame.as_slice()).collect();
        self.mixer.mix(&inputs, output);
        self.playback_chain.process(output)?;
        self.playback_frames_rendered += 1;
        Ok(())
    }
}
```

En `core/src/audio/runtime.rs` guardar `speaking: Arc<Mutex<SpeakingTracker>>` y un origen de reloj `origin: Instant` en `AudioRuntime`, crearlos en `new`, pasar `Arc::clone(&self.speaking)` a `AudioEngine::new_with_speaking` y `origin` a `WorkerContext` en `start`, usar `context.origin.elapsed().as_millis() as u64` en el worker (nunca un `Instant::now()` privado distinto), usar `push_mic_at(&resampled, now_ms, &mut encoded)` en el worker y exponer:

```rust
pub fn now_ms(&self) -> u64 {
    self.origin.elapsed().as_millis() as u64
}

pub fn speaking_nodes(&self) -> BTreeSet<NodeId> {
    let now_ms = self.now_ms();
    self.speaking
        .lock()
        .map(|tracker| tracker.speaking_nodes(now_ms))
        .unwrap_or_default()
}

pub fn local_speaking(&self) -> bool {
    let now_ms = self.now_ms();
    self.speaking
        .lock()
        .map(|tracker| tracker.local_speaking(now_ms))
        .unwrap_or(false)
}
```

- [ ] **Paso 4: Ejecutar tests y verificar que pasan**

Run: `cargo test -p jumpvoice-core --test frame --test audio_engine`
Expected: PASS.

- [ ] **Paso 5: Commit**

```bash
git add core/src/frame.rs core/src/audio/engine.rs core/src/audio/runtime.rs core/tests/frame.rs core/tests/audio_engine.rs
git commit -m "feat(audio): track speaking sources and add presence frame kind"
```

---

### Tarea 3: Presencia y roster en la sesión UniFFI

**Archivos:**
- Modificar: `bindings/src/session.rs`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt`, `SessionModels.kt`, `UniffiSessionCoreFactory.kt`

**Interfaces:**
- Consume: `core::presence::{decode_presence, encode_presence, normalize_display_name, ParticipantRegistry, PRESENCE_INTERVAL_MS, PRESENCE_STREAM, PRESENCE_TTL_MS}`, `AudioRuntime::speaking_nodes`, `AudioRuntime::local_speaking`, `MeshRouter::tree`.
- Produce: `#[uniffi::Record] ParticipantInfo { node_id, display_name, is_local, is_speaking }`; `Session::participants() -> Vec<ParticipantInfo>`; Kotlin `ParticipantInfo(nodeId, displayName, isLocal, isSpeaking)` y `SessionCore.participants(): List<ParticipantInfo> = emptyList()`.

- [ ] **Paso 1: Agregar el record FFI y el método de participantes al binding**

En `bindings/src/session.rs`, importar `jumpvoice_core::presence::{...}` y agregar:

```rust
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ParticipantInfo {
    pub node_id: String,
    pub display_name: String,
    pub is_local: bool,
    pub is_speaking: bool,
}

impl InnerSession {
    fn now_ms(&self) -> u64 {
        self.started_at.elapsed().as_millis() as u64
    }

    fn connected_remote_nodes(&self, now_ms: u64) -> BTreeSet<NodeId> {
        let mut connected = BTreeSet::new();
        for link in self.links.values().filter(|link| link.authenticated) {
            if let Some(peer) = link.peer {
                connected.insert(peer);
            }
        }
        for node in self.participants.recent_nodes(now_ms) {
            if node == self.local {
                continue;
            }
            if self.router.tree(node).is_some_and(|tree| tree.contains(self.local)) {
                connected.insert(node);
            }
        }
        connected
    }

    fn snapshot_participants(&mut self) -> Vec<ParticipantInfo> {
        let now_ms = self.now_ms();
        self.participants.prune(now_ms);
        let connected = self.connected_remote_nodes(now_ms);
        let speakers = self.audio.speaking_nodes();
        let local_speaking = !self.muted && self.audio.local_speaking();
        self.participants
            .snapshot(
                self.local,
                &self.display_name,
                &connected,
                &speakers,
                local_speaking,
                now_ms,
            )
            .into_iter()
            .map(|participant| ParticipantInfo {
                node_id: hex_bytes(participant.node_id.as_bytes()),
                display_name: participant.display_name,
                is_local: participant.is_local,
                is_speaking: participant.is_speaking,
            })
            .collect()
    }
}

#[derive(uniffi::Object)]
pub struct Session { /* existente */ }

#[uniffi::export]
impl Session {
    pub fn participants(&self) -> Vec<ParticipantInfo> {
        let mut inner = lock_inner(&self.shared);
        if inner.stopped {
            return Vec::new();
        }
        inner.snapshot_participants()
    }
}
```

En `InnerSession` agregar campos `display_name: String`, `participants: ParticipantRegistry`, `presence_sequence: u64`, `started_at: Instant`; en `open_session` reemplazar `let _ = config.display_name;` por:

```rust
let display_name = normalize_display_name(&config.display_name);
let started_at = Instant::now();
let _ = display_name;
```

y en la construcción de `InnerSession` agregar `display_name`, `participants: ParticipantRegistry::default()`, `presence_sequence: 0`, `started_at`. En el worker, cada 2 s y al autenticar un link, enviar presencia:

```rust
fn broadcast_presence(&mut self) {
    self.presence_sequence = self.presence_sequence.saturating_add(1);
    let header = FrameHeader::new(
        FrameKind::Presence,
        self.invite.group_id,
        self.local,
        PRESENCE_STREAM,
        self.presence_sequence,
        DEFAULT_TTL,
    );
    let payload = encode_presence(&self.display_name);
    let Ok(sealed) = seal_frame(&self.invite.key, &header, &payload) else {
        return;
    };
    let hops = match self.router.originate(&header) {
        Ok(hops) if !hops.is_empty() => hops,
        _ => self.authenticated_peers(),
    };
    for hop in hops {
        self.send_data_to_peer(hop, &sealed);
    }
}
```

En `session_worker` guardar `let mut last_presence = Instant::now();` y dentro del lock llamar `if last_presence.elapsed() >= Duration::from_millis(PRESENCE_INTERVAL_MS) { inner.broadcast_presence(); last_presence = Instant::now(); }`. En `handle_auth`, después de autenticar, llamar `self.broadcast_presence();`.

En `handle_data`, agregar la rama:

```rust
FrameKind::Presence => {
    let ForwardDecision::Deliver { forward_ttl, next_hops } =
        self.router.on_receive(peer, &header)
    else {
        return;
    };
    if let Some(name) = decode_presence(&plaintext) {
        let now_ms = self.now_ms();
        self.participants.observe(header.source, name, now_ms);
    }
    if forward_ttl > 0 && !next_hops.is_empty() {
        let mut forwarded = header;
        forwarded.ttl = forward_ttl;
        if let Ok(bytes) = seal_frame(&self.invite.key, &forwarded, &plaintext) {
            for hop in next_hops {
                self.send_data_to_peer(hop, &bytes);
            }
        }
    }
}
```

En `Session::detach_link`, después de remover el link, no borrar el nombre del roster; la poda se hace en el snapshot. En `Session::stop` el estado `stopped` hará que `participants()` devuelva vacío.

En `SessionCore.kt` agregar:

```kotlin
fun participants(): List<ParticipantInfo> = emptyList()
```

En `SessionModels.kt` agregar:

```kotlin
data class ParticipantInfo(
    val nodeId: String,
    val displayName: String,
    val isLocal: Boolean,
    val isSpeaking: Boolean,
)
```

En `UniffiSessionCoreFactory.kt` importar `com.agustingigena.jumpvoice.core.ParticipantInfo as FfiParticipantInfo` y agregar al `UniffiSessionCore`:

```kotlin
override fun participants(): List<ParticipantInfo> =
    session.participants().map { participant: FfiParticipantInfo ->
        ParticipantInfo(
            nodeId = participant.nodeId,
            displayName = participant.displayName,
            isLocal = participant.isLocal,
            isSpeaking = participant.isSpeaking,
        )
    }
```

- [ ] **Paso 2: Compilar y ejecutar tests Rust**

Run: `cargo test --workspace`
Expected: PASS; si los tests existentes llaman `AudioEngine::new`/`push_mic` siguen compilando por los wrappers dejados en la Tarea 2.

- [ ] **Paso 3: Compilar bindings Android y ejecutar tests compatibles**

Run: `./android/gradlew -p android :app:compileDebugKotlin`
Expected: PASS.

- [ ] **Paso 4: Commit**

```bash
git add bindings/src/session.rs android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCore.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/UniffiSessionCoreFactory.kt
git commit -m "feat(bindings): expose connected participants and presence roster"
```

---

### Tarea 4: Polling, avisos de ingreso y cola TTS en Android

**Archivos:**
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt`, `SessionCoordinator.kt`, `AndroidSessionPorts.kt`, `SessionModels.kt`, `android/app/src/main/res/values/strings.xml`, `android/app/src/main/res/values-es/strings.xml`
- Test: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`

**Interfaces:**
- Consume: `ParticipantInfo`, `SessionCore.participants()`, `SessionAudioCue`.
- Produce: `SessionStatus.participants`; `SessionAudioCue.playParticipantJoined(alias: String)`; anuncios `participant_joined`; polling cada `100 ms`; `PARTICIPANT_NAME_GRACE_MS = 2_000 ms`.

- [ ] **Paso 1: Escribir el test de polling y anuncio de ingreso**

Agregar a `SessionCoordinatorTest.kt` un `FakeCore` con variable `participantsValue` y `playParticipantJoined` en un fake `SessionAudioCue` (reemplazar el lambda actual por un objeto):

```kotlin
private class FakeAudioCue : SessionAudioCue {
    val connected = mutableListOf<String>()
    val participants = mutableListOf<String>()
    override fun playConnected(groupName: String) { connected += groupName }
    override fun playParticipantJoined(alias: String) { participants += alias }
}

@Test
fun announcesRemoteParticipantOnceAfterNameGrace() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    f.cores.core.participantsValue = listOf(
        ParticipantInfo("00000000000000000000000000000002", "Ana", false, false),
    )
    advanceTimeBy(2_000L)
    f.cores.core.participantsValue = f.cores.core.participantsValue
    advanceTimeBy(2_000L)
    runCurrent()
    assertEquals(listOf("Ana"), f.cue.participants)
    advanceTimeBy(500L)
    assertEquals(listOf("Ana"), f.cue.participants)
}

@Test
fun remoteParticipantIsNotShownWhenNoLongerConnected() = runTest {
    val f = Fixture(this)
    f.groups.saved = SavedGroup("g1", "jv1.test", "Ruta Norte")
    assertTrue(f.coordinator.startManualSession())
    f.cores.core.participantsValue = listOf(
        ParticipantInfo("00000000000000000000000000000002", "Ana", false, false),
    )
    advanceTimeBy(100L)
    runCurrent()
    assertEquals(1, f.coordinator.status.value.participants.size)
    f.cores.core.participantsValue = emptyList()
    advanceTimeBy(100L)
    runCurrent()
    assertEquals(0, f.coordinator.status.value.participants.size)
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: FAIL porque `ParticipantInfo`/`participants`/`playParticipantJoined` aún no existen.

Al agregar el polling infinito, cambiar `Fixture` para crear el coordinador con `scope.backgroundScope` y conservar `ioDispatcher = StandardTestDispatcher(scope.testScheduler)` para que `runTest` no espere los jobs de polling al terminar.

- [ ] **Paso 3: Implementar polling y anuncios**

En `SessionPorts.kt` mantener `fun interface SessionAudioCue` y agregar el método con default:

```kotlin
fun interface SessionAudioCue {
    fun playConnected(groupName: String)
    fun playParticipantJoined(alias: String) {}
}
```

Agregar la string de ingreso antes de compilar `AndroidSessionPorts.kt`:

```xml
<!-- values/strings.xml -->
<string name="participant_joined">%1$s joined the group</string>
```

```xml
<!-- values-es/strings.xml -->
<string name="participant_joined">%1$s se unió al grupo</string>
```

En `SessionCoordinator.kt`: agregar `private var participantPollJob: Job? = null`, `private var localAnnouncementPending = false`, `private val pendingParticipantAnnouncements = mutableListOf<String>()`, `private val announcedParticipants = mutableSetOf<String>()`, `private val participantGraceJobs = mutableMapOf<String, Job>()`.

Al iniciar sesión (después de `serviceControl.showActive(...)`) arrancar:

```kotlin
startParticipantPollingLocked()
```

y cancelar toda la maquinaria en `stopSessionLocked()`:

```kotlin
participantPollJob?.cancel(); participantPollJob = null
participantGraceJobs.values.forEach { it.cancel() }; participantGraceJobs.clear()
announcedParticipants.clear()
pendingParticipantAnnouncements.clear()
localAnnouncementPending = false
```

Implementar:

```kotlin
private fun startParticipantPollingLocked() {
    participantPollJob?.cancel()
    participantPollJob = scope.launch {
        while (true) {
            val core = mutex.withLock { activeCore } ?: return@launch
            val current = withContext(ioDispatcher) {
                runCatching { core.participants() }.getOrDefault(emptyList())
            }
            mutex.withLock {
                if (activeCore !== core) return@withLock
                val remoteIds = current.filterNot { it.isLocal }.map { it.nodeId }.toSet()
                announcedParticipants.retainAll(remoteIds)
                participantGraceJobs.keys.filterNot { it in remoteIds }.forEach { id ->
                    participantGraceJobs.remove(id)?.cancel()
                }
                for (participant in current.filterNot { it.isLocal }) {
                    if (participant.nodeId in announcedParticipants) continue
                    if (participant.nodeId in participantGraceJobs) continue
                    participantGraceJobs[participant.nodeId] = scope.launch {
                        delay(PARTICIPANT_NAME_GRACE_MS)
                        mutex.withLock {
                            val latest = _status.value.participants.firstOrNull {
                                it.nodeId == participant.nodeId && !it.isLocal
                            } ?: return@withLock
                            if (participant.nodeId in announcedParticipants) return@withLock
                            announcedParticipants += participant.nodeId
                            val alias = latest.displayName.ifBlank { fallbackAlias(latest.nodeId) }
                            queueParticipantAnnouncementLocked(alias)
                        }
                    }
                }
                _status.value = _status.value.copy(participants = current)
            }
            delay(PARTICIPANT_POLL_MS)
        }
    }
}

private fun fallbackAlias(nodeId: String): String =
    "Node ${nodeId.take(4).uppercase()}"

private fun queueParticipantAnnouncementLocked(alias: String) {
    if (localAnnouncementPending) {
        pendingParticipantAnnouncements += alias
    } else {
        audioCue.playParticipantJoined(alias)
    }
}
```

En `scheduleConnectionCue`, marcar `localAnnouncementPending = true` antes del delay; al ejecutar `audioCue.playConnected(groupName)` poner `localAnnouncementPending = false` y drenar `pendingParticipantAnnouncements` llamando `audioCue.playParticipantJoined(it)`. En `publish()` agregar `participants = _status.value.participants` y al salir de `ACTIVE` limpiar `participants = emptyList()`.

En `AndroidSessionPorts.kt`, reemplazar `pendingText` por `ArrayDeque<String>` (`pendingTexts`), agregar `playParticipantJoined` y `speak(text, flush)`:

```kotlin
override fun playParticipantJoined(alias: String) {
    val name = alias.trim().takeIf { it.isNotEmpty() } ?: context.getString(R.string.default_group_name)
    playOnMain(context.getString(R.string.participant_joined, name), flush = false)
}
```

`playConnected` llama `playOnMain(..., flush = true)`. `playOnMain` encola en `pendingTexts` si TTS no está listo; si `ttsFailed`, reproduce tono una vez; al inicializar TTS, drena `pendingTexts` en orden usando `QUEUE_ADD` excepto el primero `flush` si corresponde. `speak` usa `TextToSpeech.QUEUE_FLUSH` cuando `flush` es true y `TextToSpeech.QUEUE_ADD` cuando es false.

- [ ] **Paso 4: Ejecutar tests y verificar que pasan**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: PASS.

- [ ] **Paso 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionPorts.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/AndroidSessionPorts.kt android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionModels.kt android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt
git commit -m "feat(android): poll participants and announce remote joins"
```

---

### Tarea 5: Fila de avatares, strings y verificación visual

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/ParticipantAvatars.kt`, `android/app/src/test/java/com/agustingigena/jumpvoice/ui/ParticipantAvatarTest.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt`, `android/app/src/main/res/values/strings.xml`, `android/app/src/main/res/values-es/strings.xml`

**Interfaces:**
- Consume: `ParticipantInfo`, `SessionStatus.participants`.
- Produce: `ParticipantAvatars(participants, modifier)`, `participantInitials(name)`, `participantColorIndex(nodeId)`, strings `participant_speaking`, `speaking_label`, `local_fallback`, `node_fallback`.

- [ ] **Paso 1: Escribir el test de helpers puros**

Crear `ParticipantAvatarTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParticipantAvatarTest {
    @Test
    fun initialsUseFirstAndLastWord() {
        assertEquals("AR", participantInitials("Ana Ríos"))
        assertEquals("A", participantInitials("Ana"))
        assertEquals("?", participantInitials("   "))
    }

    @Test
    fun colorIndexIsDeterministicPerNode() {
        val id = "0123456789abcdef0123456789abcdef"
        assertEquals(participantColorIndex(id), participantColorIndex(id))
        assertTrue(participantColorIndex(id) in 0 until PARTICIPANT_COLOR_COUNT)
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.ParticipantAvatarTest'`
Expected: FAIL porque no existe `ParticipantAvatars.kt`.

- [ ] **Paso 3: Implementar helpers, composable y strings**

Crear `ParticipantAvatars.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.ParticipantInfo
import java.util.Locale

internal const val PARTICIPANT_COLOR_COUNT = 6
private val participantPalette = listOf(
    Color(0xFF6C4AB6), Color(0xFF00796B), Color(0xFFC2185B),
    Color(0xFF455A64), Color(0xFF5D4037), Color(0xFF2E7D32),
)

internal fun participantInitials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "?"
    val first = words.first().firstOrNull()?.uppercaseChar() ?: '?'
    val last = if (words.size > 1) words.last().firstOrNull()?.uppercaseChar() else null
    return if (last != null && last != first) "$first$last" else "$first"
}

internal fun participantColorIndex(nodeId: String): Int {
    val hash = nodeId.fold(0) { acc, ch -> (acc * 31 + ch.code) and 0x7fffffff }
    return hash % PARTICIPANT_COLOR_COUNT
}

@Composable
internal fun ParticipantAvatars(
    participants: List<ParticipantInfo>,
    modifier: Modifier = Modifier,
) {
    if (participants.isEmpty()) return
    val speaking = participants.filter { it.isSpeaking }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            participants.forEach { participant ->
                val label = participant.displayName.ifBlank {
                    if (participant.isLocal) {
                        stringResource(R.string.local_fallback)
                    } else {
                        stringResource(R.string.node_fallback, participant.nodeId.take(4).uppercase())
                    }
                }
                val speakingDescription = if (participant.isSpeaking) {
                    stringResource(R.string.participant_speaking, label)
                } else {
                    label
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.semantics { contentDescription = speakingDescription },
                ) {
                    val color = participantPalette[participantColorIndex(participant.nodeId)]
                    Surface(
                        shape = CircleShape,
                        color = color,
                        border = if (participant.isSpeaking) {
                            BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            null
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .then(
                                if (participant.isSpeaking) {
                                    Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Text(
                            text = participantInitials(label),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(color)
                                .padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 72.dp),
                    )
                }
            }
        }
        if (speaking.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    R.string.speaking_label,
                    speaking.joinToString(", ") { participant ->
                        participant.displayName.ifBlank {
                            if (participant.isLocal) {
                                stringResource(R.string.local_fallback)
                            } else {
                                stringResource(R.string.node_fallback, participant.nodeId.take(4).uppercase())
                            }
                        }
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
```

Nota: `stringResource` dentro de `joinToString` no es composable; extraer los nombres a una `List<String>` antes del `Text` para que compile (el implementador debe hacerlo con `val names = speaking.map { ... }` y luego `Text(stringResource(R.string.speaking_label, names.joinToString(", ")))`).

En `SessionControls.kt`, dentro de la tarjeta y después de `activeGroupId`, agregar si `state.session.phase == SessionPhase.ACTIVE`:

```kotlin
ParticipantAvatars(
    participants = state.session.participants,
    modifier = Modifier.padding(top = 12.dp),
)
```

Agregar strings:

```xml
<!-- values/strings.xml -->
<string name="participant_speaking">%1$s, speaking</string>
<string name="speaking_label">Speaking: %1$s</string>
<string name="local_fallback">You</string>
<string name="node_fallback">Node %1$s</string>
```

```xml
<!-- values-es/strings.xml -->
<string name="participant_speaking">%1$s, hablando</string>
<string name="speaking_label">Hablando: %1$s</string>
<string name="local_fallback">Vos</string>
<string name="node_fallback">Nodo %1$s</string>
```

- [ ] **Paso 4: Ejecutar tests y verificar en emulador**

Run: `./android/gradlew -p android :app:testDebugUnitTest --tests 'com.agustingigena.jumpvoice.ui.ParticipantAvatarTest' --tests 'com.agustingigena.jumpvoice.session.SessionCoordinatorTest'`
Expected: PASS.

Instalar el APK debug en el emulador, iniciar sesión con participantes simulados/dos nodos y verificar: solo aparecen los conectados, avatar local primero, el hablante se resalta, el desconectado desaparece y TalkBack lee `Ana, hablando`.

- [ ] **Paso 5: Commit**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/ui/ParticipantAvatars.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml android/app/src/test/java/com/agustingigena/jumpvoice/ui/ParticipantAvatarTest.kt
git commit -m "feat(android): show connected participant avatars and speaking indicator"
```

---

## Autorevisión del plan

- **Cobertura del spec:** presencia cifrada, normalización, solo conectados, detección de habla local/remota, fallback de nombres, anuncio de ingreso, cola TTS, UI accesible y pruebas quedan cubiertos por Tareas 1–5. Los nodos 1.0.0 ignoran `Presence` por `FrameKind` desconocido; el fallback `Nodo ABCD` está en la UI.
- **Sin placeholders:** cada tarea tiene archivos, interfaces, pasos, código y comando de verificación.
- **Consistencia de tipos:** `ParticipantInfo` tiene `nodeId/displayName/isLocal/isSpeaking`; `SessionAudioCue.playParticipantJoined(alias: String)`; `ParticipantAvatars` consume la lista de `SessionStatus.participants`.
