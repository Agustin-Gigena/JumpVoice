# Plan de implementación: motor de audio portable de JumpVoice

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Construir el motor de audio portable del núcleo Rust compartido (`jumpvoice-core`): E/S de dispositivo con `cpal` a 48 kHz mediante su API segura, remuestreo en los bordes de tasa del dispositivo, cadenas DSP de micrófono y reproducción con orden fijo, codificación/decodificación Opus mono de 20 ms con ocultación de pérdidas, búfer de jitter automático por fuente, mezcla con headroom y limitador, presets Latencia/Balanceado/Calidad, búfer de dispositivo configurable y latencia extra de 0–200 ms, respaldado por tests unitarios, de DSP y de loopback.

**Arquitectura:** El crate `core` suma un módulo `audio` independiente de la plataforma. `AudioEngine` es un motor determinista y testeable sin hardware que procesa bloques de 48 kHz: cadena de micrófono → Opus; paquetes remotos → búfer de jitter por fuente → decodificación/PLC → mezcla → cadena de reproducción. La capa `device` es un shell delgado sobre `cpal` (AAudio en Android y CoreAudio en Apple) cuyos callbacks solo copian muestras entre anillos SPSC de `rtrb` y el formato del dispositivo; un hilo trabajador (`AudioRuntime`) remuestrea los bordes, ejecuta `AudioEngine` y publica diagnósticos. El crate `bindings` expone los tipos y un handle UniFFI para que los planes de sesión Android los consuman; este plan no agrega UI ni lógica de sesión.

**Stack técnico:** Rust 1.96, `cpal` 0.18.2 (backend AAudio en Android y CoreAudio en Apple, con la feature `realtime` para pedir modo de baja latencia en AAudio), `opus` 0.4.0 con `opusic-sys` 0.7 embebido vía CMake, `nnnoiseless` 0.5.2 sin features por defecto, `rtrb` 0.4.1, `thiserror`, UniFFI 0.33, Cargo, Clippy, rustfmt y GitHub Actions.

## Restricciones globales

- Android 10+ (API 29+) es el piso de la app; este plan no toca Kotlin/Compose ni declaraciones de manifiesto.
- La versión 1 apunta a 2–4 nodos, solo audio full‑duplex multi‑salto, sin cuentas, sin backend de la app y sin relay TURN.
- El núcleo Rust es portable y lo compartirá una futura app iOS; la lógica de audio no contiene `cfg` de plataforma salvo lo que aísla `cpal` dentro de `audio/device.rs`.
- Procesamiento interno fijo a 48 kHz monocanal; los bordes remuestrean desde/hacia la tasa del dispositivo.
- Códec Opus mediante wrapper seguro (`opus`), tramas mono de 20 ms; supresión de ruido opcional con `nnnoiseless` en tramas de 10 ms a 48 kHz.
- Orden fijo de procesadores en ambas cadenas: ganancia de entrada → supresión de ruido opcional → puerta de ruido → EQ paramétrico → compresor → limitador. No hay constructor de cadena libre en v1.
- Los callbacks de audio no asignan memoria, no bloquean en locks, no hacen E/S de archivo/red y no escriben logs; usan búferes preasignados y anillos SPSC sin locks (`rtrb`).
- Todos los crates Rust propios usan `#![forbid(unsafe_code)]`. En código propio están prohibidos: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- Sin FFI escrito a mano ni punteros crudos en código propio. UniFFI es el único mecanismo de binding; el pegamento generado queda aislado en `bindings/` y en el Kotlin generado. Los internals de `cpal`, `opus`/`opusic-sys`, `nnnoiseless` y `rtrb` son dependencias auditadas y no se editan.
- El búfer de jitter es automático y por fuente (no configurable por el usuario). El búfer del dispositivo es configurable en 5–100 ms y se limita a lo que la plataforma informa como viable. Los presets son Latencia, Balanceado (por defecto) y Calidad. La latencia extra para calidad va de 0 a 200 ms.
- No hay garantía dura de milisegundos: SCO Bluetooth, la planificación de Android y el dispositivo de audio dominan la latencia total. La medición en hardware objetivo queda para el plan de sesión/laboratorio de dispositivos.
- La supresión de ruido y la puerta de ruido están desactivadas por defecto en reproducción y siguen disponibles; el limitador está activo por defecto con techo de −1 dBFS.
- Cambiar parámetros de las cadenas o el preset surte efecto sin reiniciar la sesión. Cambiar el tamaño del búfer del dispositivo requiere reabrir el stream (el runtime lo informa explícitamente); no reinicia la sesión por sí mismo.
- La E/S de audio usa únicamente la API segura de `cpal`; no se escribe FFI propio para AAudio ni CoreAudio. Si `cpal` no alcanza algún ajuste de latencia, se valida y se documenta sobre la API segura antes de considerar alternativas seguras.
- El spec y los planes se escriben en español; código, identificadores, comentarios, commits e issues van en inglés. El `README.md` visual de GitHub será el único documento en inglés.
- Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/` ni `.superpowers/`. Cada tarea termina con un commit enfocado que stagea solo los archivos listados en esa tarea.
- Fuera de alcance de este plan: UI Compose, servicio en primer plano, `AudioManager`/SCO de Android, adaptadores de transporte, routing mesh, internet P2P, anuncios/billing y app iOS. Las interfaces del handle UniFFI se definen para que los planes posteriores las consuman.

## Estructura de archivos

- Modificar `core/Cargo.toml` — agregar dependencias de audio (`cpal`, `opus`, `nnnoiseless`, `rtrb`).
- Modificar `core/src/lib.rs` — declarar `pub mod audio;`.
- Crear `core/src/audio/mod.rs` — constantes (48 kHz, 20 ms, 960/480 muestras, límites) y `AudioError`.
- Crear `core/src/audio/settings.rs` — presets, parámetros de cadena, `AudioSettings`, validación y configuraciones efectivas de encoder/jitter.
- Crear `core/src/audio/dsp/` — `mod.rs`, `gain.rs`, `denoise.rs`, `gate.rs`, `eq.rs`, `compressor.rs`, `limiter.rs`, `chain.rs`.
- Crear `core/src/audio/resample.rs` — remuestreador FIR sinc en streaming para los bordes del dispositivo.
- Crear `core/src/audio/opus.rs` — wrapper seguro de Opus (20 ms mono), PLC y FEC.
- Crear `core/src/audio/jitter.rs` — búfer de jitter automático por fuente y decisiones de decodificación.
- Crear `core/src/audio/mixer.rs` — mezcla de fuentes activas con headroom suavizado.
- Crear `core/src/audio/engine.rs` — `AudioEngine` determinista (micrófono, red, reproducción) y estadísticas.
- Crear `core/src/audio/device.rs` — apertura de streams `cpal`, capacidades, conversión de formato y anillos.
- Crear `core/src/audio/runtime.rs` — `AudioRuntime` en hilo trabajador, comandos, remuestreo de bordes y diagnósticos.
- Crear `core/tests/audio_settings.rs`, `audio_dsp.rs`, `audio_resample.rs`, `audio_codec.rs`, `audio_jitter.rs`, `audio_mixer.rs`, `audio_engine.rs`, `audio_device.rs`.
- Modificar `bindings/src/lib.rs` — agregar variante de error de audio y declarar `pub mod audio;`.
- Crear `bindings/src/audio.rs` — registros/enum UniFFI, conversiones y `AudioEngineHandle`.
- Crear `bindings/tests/audio_api.rs` — tests de la API UniFFI sin abrir hardware.
- Modificar `scripts/build-android.sh` — exportar `ANDROID_NDK_HOME` para la compilación CMake de `opusic-sys` y `cpal` en Android.
- Modificar `.github/workflows/ci.yml` — instalar `libasound2-dev` para compilar `cpal` en Linux y extender el chequeo de APIs prohibidas a `bindings/`.

---

### Tarea 1: Dependencias, módulo de audio, presets y validación de ajustes

**Archivos:**
- Modificar: `core/Cargo.toml`
- Modificar: `core/src/lib.rs`
- Crear: `core/src/audio/mod.rs`
- Crear: `core/src/audio/settings.rs`
- Crear: `core/tests/audio_settings.rs`
- Modificar: `.github/workflows/ci.yml`

**Interfaces:**
- Consume: nada del núcleo (el módulo se agrega al crate `jumpvoice-core` existente).
- Produce: constantes `INTERNAL_SAMPLE_RATE`, `OPUS_FRAME_MS`, `OPUS_FRAME_SAMPLES`, `NNNOISELESS_FRAME_SAMPLES`, `MAX_OPUS_PACKET_BYTES`, `MIN_DEVICE_BUFFER_MS`, `MAX_DEVICE_BUFFER_MS`, `MAX_EXTRA_LATENCY_MS`, `MAX_EQ_BANDS`; `AudioError`; `AudioPreset { Latency, Balanced, Quality }` con `Default = Balanced` y `AudioPreset::config() -> PresetConfig`; `PresetConfig`, `EncoderConfig`, `JitterConfig`; parámetros `GainParams`, `NoiseSuppressionParams`, `GateParams`, `EqBand`, `EqParams`, `CompressorParams`, `LimiterParams`, `ChainParams`; `AudioSettings { preset, device_buffer_ms, extra_latency_ms, mic_chain, playback_chain }` con `Default`, `validate() -> Result<(), AudioError>`, `effective_encoder_config() -> EncoderConfig` y `effective_jitter_config() -> JitterConfig`.

- [ ] **Paso 1: Escribir los tests de ajustes y presets que fallan**

Crear `core/tests/audio_settings.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::settings::{AudioPreset, AudioSettings, EqBand};
use jumpvoice_core::audio::{AudioError, MAX_EQ_BANDS};

#[test]
fn default_audio_settings_are_balanced_and_neutral_except_limiter() {
    let settings = AudioSettings::default();
    assert_eq!(settings.preset, AudioPreset::Balanced);
    assert_eq!(settings.device_buffer_ms, 20);
    assert_eq!(settings.extra_latency_ms, 0);
    settings.validate().unwrap();
    assert!(!settings.playback_chain.noise_suppression.enabled);
    assert!(!settings.playback_chain.gate.enabled);
    assert!(settings.playback_chain.limiter.enabled);
    assert!(settings.playback_chain.limiter.ceiling_db < 0.0);
    assert!(!settings.mic_chain.noise_suppression.enabled);
}

#[test]
fn presets_define_encoder_and_jitter_profiles() {
    let latency = AudioPreset::Latency.config();
    let balanced = AudioPreset::Balanced.config();
    let quality = AudioPreset::Quality.config();

    assert!(!latency.opus_inband_fec);
    assert!(balanced.opus_inband_fec);
    assert!(quality.opus_inband_fec);
    assert!(latency.opus_complexity < balanced.opus_complexity);
    assert!(balanced.opus_complexity < quality.opus_complexity);
    assert!(latency.jitter_initial_ms < balanced.jitter_initial_ms);
    assert!(balanced.jitter_initial_ms < quality.jitter_initial_ms);
    assert!(latency.jitter_max_ms < balanced.jitter_max_ms);
    assert!(balanced.jitter_max_ms < quality.jitter_max_ms);
}

#[test]
fn extra_latency_is_bounded_and_adds_jitter_margin() {
    let mut settings = AudioSettings::default();
    settings.preset = AudioPreset::Latency;
    settings.extra_latency_ms = 20;
    settings.validate().unwrap();

    let encoder = settings.effective_encoder_config();
    let jitter = settings.effective_jitter_config();
    assert!(encoder.inband_fec);
    assert_eq!(encoder.packet_loss_percent, 10);
    assert_eq!(jitter.initial_ms, 40);
    assert_eq!(jitter.max_ms, 120);
    assert!(jitter.fec_enabled);

    settings.extra_latency_ms = 201;
    assert!(matches!(
        settings.validate(),
        Err(AudioError::InvalidSettings(_))
    ));
}

#[test]
fn validation_rejects_out_of_range_parameters() {
    let mut settings = AudioSettings::default();
    settings.device_buffer_ms = 4;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.device_buffer_ms = 101;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.mic_chain.eq.bands.push(EqBand {
        frequency_hz: 10.0,
        q: 1.0,
        gain_db: 0.0,
    });
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.compressor.ratio = 0.5;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.limiter.ceiling_db = 1.0;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.eq.bands = vec![
        EqBand {
            frequency_hz: 1_000.0,
            q: 1.0,
            gain_db: 0.0,
        };
        MAX_EQ_BANDS + 1
    ];
    assert!(settings.validate().is_err());
}
```

- [ ] **Paso 2: Ejecutar los tests y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_settings`

Esperado: FALLA al compilar porque `jumpvoice_core::audio` no existe.

- [ ] **Paso 3: Agregar dependencias, módulo, configuración, validación y CI**

Modificar `core/Cargo.toml` para que el bloque `[dependencies]` quede así:

```toml
[dependencies]
base64 = "0.22"
chacha20poly1305 = "0.10"
cpal = { version = "0.18.2", features = ["realtime"] }
getrandom = "0.2"
hkdf = "0.12"
hmac = "0.12"
nnnoiseless = { version = "0.5.2", default-features = false }
opus = "0.4.0"
rtrb = "0.4.1"
sha2 = "0.10"
thiserror = "1"
```

Modificar `core/src/lib.rs` agregando `pub mod audio;`:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod audio;
pub mod frame;
pub mod handshake;
pub mod ids;
pub mod invite;

pub const PROTOCOL_VERSION: u8 = 1;
```

Crear `core/src/audio/mod.rs`:

```rust
pub mod settings;

use thiserror::Error;

pub const INTERNAL_SAMPLE_RATE: u32 = 48_000;
pub const OPUS_FRAME_MS: u32 = 20;
pub const OPUS_FRAME_SAMPLES: usize =
    (INTERNAL_SAMPLE_RATE as usize * OPUS_FRAME_MS as usize) / 1000;
pub const NNNOISELESS_FRAME_SAMPLES: usize = 480;
pub const MAX_OPUS_PACKET_BYTES: usize = 1280;
pub const MIN_DEVICE_BUFFER_MS: u32 = 5;
pub const MAX_DEVICE_BUFFER_MS: u32 = 100;
pub const MAX_EXTRA_LATENCY_MS: u32 = 200;
pub const MAX_EQ_BANDS: usize = 6;

#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum AudioError {
    #[error("invalid audio settings: {0}")]
    InvalidSettings(String),
    #[error("audio block length must be a multiple of 480 samples")]
    InvalidBlockLength,
    #[error("invalid opus packet")]
    InvalidPacket,
    #[error("audio device error: {0}")]
    Device(String),
    #[error("unsupported audio configuration: {0}")]
    UnsupportedConfig(String),
    #[error("opus codec error: {0}")]
    Codec(String),
    #[error("audio runtime is not running")]
    NotRunning,
    #[error("audio runtime is already running")]
    AlreadyRunning,
    #[error("audio worker stopped")]
    WorkerStopped,
}
```

Crear `core/src/audio/settings.rs`:

```rust
use crate::audio::{
    AudioError, MAX_DEVICE_BUFFER_MS, MAX_EQ_BANDS, MAX_EXTRA_LATENCY_MS, MIN_DEVICE_BUFFER_MS,
};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum AudioPreset {
    Latency,
    #[default]
    Balanced,
    Quality,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PresetConfig {
    pub opus_complexity: i32,
    pub opus_bitrate_bps: i32,
    pub opus_inband_fec: bool,
    pub opus_packet_loss_percent: i32,
    pub jitter_initial_ms: u32,
    pub jitter_max_ms: u32,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct EncoderConfig {
    pub complexity: i32,
    pub bitrate_bps: i32,
    pub inband_fec: bool,
    pub packet_loss_percent: i32,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct JitterConfig {
    pub initial_ms: u32,
    pub max_ms: u32,
    pub fec_enabled: bool,
}

impl AudioPreset {
    pub fn config(self) -> PresetConfig {
        match self {
            Self::Latency => PresetConfig {
                opus_complexity: 3,
                opus_bitrate_bps: 24_000,
                opus_inband_fec: false,
                opus_packet_loss_percent: 5,
                jitter_initial_ms: 20,
                jitter_max_ms: 100,
            },
            Self::Balanced => PresetConfig {
                opus_complexity: 6,
                opus_bitrate_bps: 32_000,
                opus_inband_fec: true,
                opus_packet_loss_percent: 10,
                jitter_initial_ms: 40,
                jitter_max_ms: 200,
            },
            Self::Quality => PresetConfig {
                opus_complexity: 10,
                opus_bitrate_bps: 48_000,
                opus_inband_fec: true,
                opus_packet_loss_percent: 10,
                jitter_initial_ms: 60,
                jitter_max_ms: 300,
            },
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct GainParams {
    pub gain_db: f32,
}

impl Default for GainParams {
    fn default() -> Self {
        Self { gain_db: 0.0 }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct NoiseSuppressionParams {
    pub enabled: bool,
}

impl Default for NoiseSuppressionParams {
    fn default() -> Self {
        Self { enabled: false }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct GateParams {
    pub enabled: bool,
    pub threshold_db: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
}

impl Default for GateParams {
    fn default() -> Self {
        Self {
            enabled: false,
            threshold_db: -45.0,
            attack_ms: 2.0,
            release_ms: 100.0,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct EqBand {
    pub frequency_hz: f32,
    pub q: f32,
    pub gain_db: f32,
}

#[derive(Clone, Debug, PartialEq)]
pub struct EqParams {
    pub enabled: bool,
    pub bands: Vec<EqBand>,
}

impl Default for EqParams {
    fn default() -> Self {
        Self {
            enabled: true,
            bands: vec![
                EqBand {
                    frequency_hz: 250.0,
                    q: 1.0,
                    gain_db: 0.0,
                },
                EqBand {
                    frequency_hz: 1_000.0,
                    q: 1.0,
                    gain_db: 0.0,
                },
                EqBand {
                    frequency_hz: 3_000.0,
                    q: 1.0,
                    gain_db: 0.0,
                },
            ],
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct CompressorParams {
    pub enabled: bool,
    pub threshold_db: f32,
    pub ratio: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
    pub makeup_db: f32,
}

impl Default for CompressorParams {
    fn default() -> Self {
        Self {
            enabled: false,
            threshold_db: -18.0,
            ratio: 3.0,
            attack_ms: 10.0,
            release_ms: 120.0,
            makeup_db: 0.0,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct LimiterParams {
    pub enabled: bool,
    pub ceiling_db: f32,
    pub release_ms: f32,
}

impl Default for LimiterParams {
    fn default() -> Self {
        Self {
            enabled: true,
            ceiling_db: -1.0,
            release_ms: 50.0,
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct ChainParams {
    pub gain: GainParams,
    pub noise_suppression: NoiseSuppressionParams,
    pub gate: GateParams,
    pub eq: EqParams,
    pub compressor: CompressorParams,
    pub limiter: LimiterParams,
}

impl Default for ChainParams {
    fn default() -> Self {
        Self {
            gain: GainParams::default(),
            noise_suppression: NoiseSuppressionParams::default(),
            gate: GateParams::default(),
            eq: EqParams::default(),
            compressor: CompressorParams::default(),
            limiter: LimiterParams::default(),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct AudioSettings {
    pub preset: AudioPreset,
    pub device_buffer_ms: u32,
    pub extra_latency_ms: u32,
    pub mic_chain: ChainParams,
    pub playback_chain: ChainParams,
}

impl Default for AudioSettings {
    fn default() -> Self {
        Self {
            preset: AudioPreset::default(),
            device_buffer_ms: 20,
            extra_latency_ms: 0,
            mic_chain: ChainParams::default(),
            playback_chain: ChainParams::default(),
        }
    }
}

impl AudioSettings {
    pub fn validate(&self) -> Result<(), AudioError> {
        if !(MIN_DEVICE_BUFFER_MS..=MAX_DEVICE_BUFFER_MS).contains(&self.device_buffer_ms) {
            return Err(AudioError::InvalidSettings(
                "device_buffer_ms out of range".to_string(),
            ));
        }
        if self.extra_latency_ms > MAX_EXTRA_LATENCY_MS {
            return Err(AudioError::InvalidSettings(
                "extra_latency_ms out of range".to_string(),
            ));
        }
        validate_chain(&self.mic_chain, "mic_chain")?;
        validate_chain(&self.playback_chain, "playback_chain")?;
        Ok(())
    }

    pub fn effective_encoder_config(&self) -> EncoderConfig {
        let base = self.preset.config();
        let boost_fec = self.extra_latency_ms >= 20;
        EncoderConfig {
            complexity: base.opus_complexity,
            bitrate_bps: base.opus_bitrate_bps,
            inband_fec: base.opus_inband_fec || boost_fec,
            packet_loss_percent: if boost_fec {
                base.opus_packet_loss_percent.max(10)
            } else {
                base.opus_packet_loss_percent
            },
        }
    }

    pub fn effective_jitter_config(&self) -> JitterConfig {
        let base = self.preset.config();
        let encoder = self.effective_encoder_config();
        JitterConfig {
            initial_ms: base.jitter_initial_ms.saturating_add(self.extra_latency_ms),
            max_ms: base.jitter_max_ms.saturating_add(self.extra_latency_ms),
            fec_enabled: encoder.inband_fec,
        }
    }
}

fn check_range(value: f32, min: f32, max: f32, field: &str) -> Result<(), AudioError> {
    if value.is_finite() && (min..=max).contains(&value) {
        Ok(())
    } else {
        Err(AudioError::InvalidSettings(format!("{field} out of range")))
    }
}

fn validate_chain(params: &ChainParams, prefix: &str) -> Result<(), AudioError> {
    check_range(
        params.gain.gain_db,
        -60.0,
        24.0,
        &format!("{prefix}.gain.gain_db"),
    )?;
    check_range(
        params.gate.threshold_db,
        -80.0,
        0.0,
        &format!("{prefix}.gate.threshold_db"),
    )?;
    check_range(
        params.gate.attack_ms,
        0.5,
        100.0,
        &format!("{prefix}.gate.attack_ms"),
    )?;
    check_range(
        params.gate.release_ms,
        5.0,
        1_000.0,
        &format!("{prefix}.gate.release_ms"),
    )?;
    if params.eq.bands.len() > MAX_EQ_BANDS {
        return Err(AudioError::InvalidSettings(format!(
            "{prefix}.eq.bands exceeds maximum"
        )));
    }
    for band in &params.eq.bands {
        check_range(
            band.frequency_hz,
            20.0,
            20_000.0,
            &format!("{prefix}.eq.frequency_hz"),
        )?;
        check_range(band.q, 0.1, 10.0, &format!("{prefix}.eq.q"))?;
        check_range(band.gain_db, -24.0, 24.0, &format!("{prefix}.eq.gain_db"))?;
    }
    check_range(
        params.compressor.threshold_db,
        -60.0,
        0.0,
        &format!("{prefix}.compressor.threshold_db"),
    )?;
    check_range(
        params.compressor.ratio,
        1.0,
        20.0,
        &format!("{prefix}.compressor.ratio"),
    )?;
    check_range(
        params.compressor.attack_ms,
        1.0,
        100.0,
        &format!("{prefix}.compressor.attack_ms"),
    )?;
    check_range(
        params.compressor.release_ms,
        10.0,
        1_000.0,
        &format!("{prefix}.compressor.release_ms"),
    )?;
    check_range(
        params.compressor.makeup_db,
        -12.0,
        24.0,
        &format!("{prefix}.compressor.makeup_db"),
    )?;
    check_range(
        params.limiter.ceiling_db,
        -12.0,
        0.0,
        &format!("{prefix}.limiter.ceiling_db"),
    )?;
    check_range(
        params.limiter.release_ms,
        5.0,
        1_000.0,
        &format!("{prefix}.limiter.release_ms"),
    )?;
    Ok(())
}
```

Modificar `.github/workflows/ci.yml` agregando el paso de dependencias de Linux antes de `cargo fmt` y dejando el chequeo de APIs prohibidas sin cambios por ahora:

```yaml
      - name: Install Linux audio build dependencies
        run: sudo apt-get update && sudo apt-get install -y libasound2-dev
```

- [ ] **Paso 4: Formatear, ejecutar los tests de ajustes y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_settings
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 4 tests de `audio_settings`; Clippy termina con código 0. La compilación de `opus`/`opusic-sys` puede tardar la primera vez porque compila libopus embebido con CMake.

- [ ] **Paso 5: Commit de la Tarea 1**

```bash
git add Cargo.lock core/Cargo.toml core/src/lib.rs core/src/audio/mod.rs core/src/audio/settings.rs core/tests/audio_settings.rs .github/workflows/ci.yml
git commit -m "feat(audio): add portable audio settings and presets"
```

No agregar `.agents/`, `skills-lock.json` ni `.scratch/`.

---

### Tarea 2: Cadena DSP fija de micrófono y reproducción

**Archivos:**
- Crear: `core/src/audio/dsp/mod.rs`, `gain.rs`, `denoise.rs`, `gate.rs`, `eq.rs`, `compressor.rs`, `limiter.rs`, `chain.rs`
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod dsp;`)
- Crear: `core/tests/audio_dsp.rs`

**Interfaces:**
- Consume: `AudioError`, `INTERNAL_SAMPLE_RATE`, `NNNOISELESS_FRAME_SAMPLES` y structs de `audio::settings` de la Tarea 1.
- Produce: `Gain::new(&GainParams)`, `NoiseSuppressor::new(&NoiseSuppressionParams)` + `process_480(&mut [f32; 480])`, `NoiseGate::new(&GateParams, u32)` + `process(&mut [f32])`, `ParametricEq::new(&EqParams, u32)` + `process(&mut [f32])`, `Compressor::new(&CompressorParams, u32)` + `process(&mut [f32])`, `Limiter::new(&LimiterParams, u32)` + `process(&mut [f32])`, `AudioChain::new(&ChainParams)` y `AudioChain::process(&mut [f32]) -> Result<(), AudioError>` con orden fijo ganancia → supresión de ruido → puerta → EQ → compresor → limitador. `AudioChain::process` exige bloques múltiplos de 480 muestras (10 ms a 48 kHz).

- [ ] **Paso 1: Escribir los tests de DSP y orden de cadena que fallan**

Crear `core/tests/audio_dsp.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::dsp::{
    AudioChain, Compressor, Gain, Limiter, NoiseGate, NoiseSuppressor, ParametricEq,
};
use jumpvoice_core::audio::settings::{
    ChainParams, CompressorParams, EqBand, EqParams, GainParams, GateParams, LimiterParams,
    NoiseSuppressionParams,
};
use jumpvoice_core::audio::{INTERNAL_SAMPLE_RATE, NNNOISELESS_FRAME_SAMPLES};

fn tone(len: usize, hz: f32, amplitude: f32) -> Vec<f32> {
    let sr = INTERNAL_SAMPLE_RATE as f32;
    (0..len)
        .map(|i| (2.0 * std::f32::consts::PI * hz * i as f32 / sr).sin() * amplitude)
        .collect()
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn gain_applies_decibels() {
    let mut block = vec![0.1_f32; 480];
    Gain::new(&GainParams { gain_db: 6.0 }).process(&mut block);
    let expected = 0.1 * 10f32.powf(6.0 / 20.0);
    assert!((block[0] - expected).abs() < 1e-4);
}

#[test]
fn noise_suppression_bypass_is_exact_when_disabled() {
    let mut block = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
    for (i, sample) in block.iter_mut().enumerate() {
        *sample = (i as f32 * 0.03).sin() * 0.2;
    }
    let original = block;
    let mut processor = NoiseSuppressor::new(&NoiseSuppressionParams { enabled: false });
    processor.process_480(&mut block);
    assert_eq!(block.map(f32::to_bits), original.map(f32::to_bits));
}

#[test]
fn noise_suppression_runs_10ms_frames_when_enabled() {
    let mut block = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
    for (i, sample) in block.iter_mut().enumerate() {
        *sample = (i as f32 * 0.05).sin() * 0.2;
    }
    let mut processor = NoiseSuppressor::new(&NoiseSuppressionParams { enabled: true });
    processor.process_480(&mut block);
    assert!(block.iter().all(|sample| sample.is_finite()));
}

#[test]
fn gate_attenuates_low_level_and_passes_high_level() {
    let params = GateParams {
        enabled: true,
        threshold_db: -30.0,
        attack_ms: 1.0,
        release_ms: 20.0,
    };

    let mut quiet = tone(4_800, 440.0, 0.001);
    NoiseGate::new(&params, INTERNAL_SAMPLE_RATE).process(&mut quiet);
    assert!(rms(&quiet[2_400..]) < 5.0e-4);

    let mut loud = tone(4_800, 440.0, 0.5);
    NoiseGate::new(&params, INTERNAL_SAMPLE_RATE).process(&mut loud);
    assert!(rms(&loud[2_400..]) > 0.3);
}

#[test]
fn parametric_eq_boosts_the_configured_band() {
    let mut band = tone(4_800, 1_000.0, 0.1);
    let params = EqParams {
        enabled: true,
        bands: vec![EqBand {
            frequency_hz: 1_000.0,
            q: 2.0,
            gain_db: 6.0,
        }],
    };
    ParametricEq::new(&params, INTERNAL_SAMPLE_RATE).process(&mut band);
    let reference = tone(4_800, 1_000.0, 0.1);
    let gain_db = 20.0 * (rms(&band[2_400..]) / rms(&reference[2_400..])).log10();
    assert!((gain_db - 6.0).abs() < 1.5, "gain_db={gain_db}");
}

#[test]
fn compressor_reduces_level_above_threshold() {
    let params = CompressorParams {
        enabled: true,
        threshold_db: -20.0,
        ratio: 4.0,
        attack_ms: 1.0,
        release_ms: 50.0,
        makeup_db: 0.0,
    };
    let mut block = vec![0.5_f32; 4_800];
    Compressor::new(&params, INTERNAL_SAMPLE_RATE).process(&mut block);
    let expected_db = -6.0206 - 20.0;
    let expected_gain_db = -expected_db * (1.0 - 1.0 / 4.0);
    let expected = 0.5 * 10f32.powf(expected_gain_db / 20.0);
    let last = block[block.len() - 1];
    assert!((last - expected).abs() < 0.01, "last={last} expected={expected}");
}

#[test]
fn limiter_caps_peaks_at_ceiling() {
    let params = LimiterParams {
        enabled: true,
        ceiling_db: -1.0,
        release_ms: 50.0,
    };
    let ceiling = 10f32.powf(params.ceiling_db / 20.0);
    let mut block = tone(4_800, 440.0, 2.0);
    Limiter::new(&params, INTERNAL_SAMPLE_RATE).process(&mut block);
    let peak = block.iter().fold(0.0_f32, |acc, sample| acc.max(sample.abs()));
    assert!(peak <= ceiling + 1e-5, "peak={peak} ceiling={ceiling}");
    assert!(peak > ceiling * 0.95);
}

#[test]
fn chain_matches_fixed_processor_order() {
    let params = ChainParams {
        gain: GainParams { gain_db: 3.0 },
        noise_suppression: NoiseSuppressionParams { enabled: true },
        gate: GateParams {
            enabled: true,
            threshold_db: -50.0,
            attack_ms: 1.0,
            release_ms: 20.0,
        },
        eq: EqParams {
            enabled: true,
            bands: vec![EqBand {
                frequency_hz: 1_000.0,
                q: 1.5,
                gain_db: 4.0,
            }],
        },
        compressor: CompressorParams {
            enabled: true,
            threshold_db: -24.0,
            ratio: 3.0,
            attack_ms: 5.0,
            release_ms: 80.0,
            makeup_db: 1.0,
        },
        limiter: LimiterParams {
            enabled: true,
            ceiling_db: -2.0,
            release_ms: 40.0,
        },
    };
    let input: Vec<f32> = (0..NNNOISELESS_FRAME_SAMPLES)
        .map(|i| (i as f32 * 0.07).sin() * 0.4)
        .collect();

    let mut chain_output = input.clone();
    AudioChain::new(&params).process(&mut chain_output).unwrap();

    let mut manual = input;
    Gain::new(&params.gain).process(&mut manual);
    let frame: &mut [f32; NNNOISELESS_FRAME_SAMPLES] = manual.as_mut_slice().try_into().unwrap();
    NoiseSuppressor::new(&params.noise_suppression).process_480(frame);
    NoiseGate::new(&params.gate, INTERNAL_SAMPLE_RATE).process(&mut manual);
    ParametricEq::new(&params.eq, INTERNAL_SAMPLE_RATE).process(&mut manual);
    Compressor::new(&params.compressor, INTERNAL_SAMPLE_RATE).process(&mut manual);
    Limiter::new(&params.limiter, INTERNAL_SAMPLE_RATE).process(&mut manual);

    for (a, b) in chain_output.iter().zip(manual.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn chain_rejects_blocks_that_are_not_multiples_of_10ms() {
    let mut block = vec![0.0_f32; 100];
    assert!(AudioChain::new(&ChainParams::default())
        .process(&mut block)
        .is_err());
}
```

- [ ] **Paso 2: Ejecutar los tests de DSP y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_dsp`

Esperado: FALLA al compilar porque `jumpvoice_core::audio::dsp` no existe.

- [ ] **Paso 3: Implementar los procesadores, la cadena y nnnoiseless**

Agregar `pub mod dsp;` a `core/src/audio/mod.rs` (junto a `pub mod settings;`).

Crear `core/src/audio/dsp/mod.rs`:

```rust
mod chain;
mod compressor;
mod denoise;
mod eq;
mod gain;
mod gate;
mod limiter;

pub use chain::AudioChain;
pub use compressor::Compressor;
pub use denoise::NoiseSuppressor;
pub use eq::ParametricEq;
pub use gain::Gain;
pub use gate::NoiseGate;
pub use limiter::Limiter;

pub(crate) fn smoothing_coefficient(ms: f32, sample_rate: u32) -> f32 {
    if ms <= 0.0 || sample_rate == 0 {
        0.0
    } else {
        (-1.0 / (ms * 0.001 * sample_rate as f32)).exp()
    }
}
```

Crear `core/src/audio/dsp/gain.rs`:

```rust
use crate::audio::settings::GainParams;

#[derive(Debug, Clone)]
pub struct Gain {
    linear: f32,
}

impl Gain {
    pub fn new(params: &GainParams) -> Self {
        Self {
            linear: 10f32.powf(params.gain_db / 20.0),
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if self.linear == 1.0 {
            return;
        }
        for sample in block {
            *sample *= self.linear;
        }
    }
}
```

Crear `core/src/audio/dsp/denoise.rs`:

```rust
use nnnoiseless::DenoiseState;

use crate::audio::NNNOISELESS_FRAME_SAMPLES;
use crate::audio::settings::NoiseSuppressionParams;

pub struct NoiseSuppressor {
    state: Option<Box<DenoiseState<'static>>>,
}

impl NoiseSuppressor {
    pub fn new(params: &NoiseSuppressionParams) -> Self {
        Self {
            state: if params.enabled {
                Some(DenoiseState::new())
            } else {
                None
            },
        }
    }

    pub fn process_480(&mut self, block: &mut [f32; NNNOISELESS_FRAME_SAMPLES]) {
        let Some(state) = self.state.as_mut() else {
            return;
        };
        let mut input = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
        for (dst, &src) in input.iter_mut().zip(block.iter()) {
            *dst = (src * 32_768.0).clamp(-32_768.0, 32_767.0);
        }
        let mut output = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
        let _ = state.process_frame(&mut output, &input);
        for (dst, &src) in block.iter_mut().zip(output.iter()) {
            *dst = src / 32_768.0;
        }
    }
}
```

Crear `core/src/audio/dsp/gate.rs`:

```rust
use crate::audio::dsp::smoothing_coefficient;
use crate::audio::settings::GateParams;

#[derive(Debug, Clone)]
pub struct NoiseGate {
    enabled: bool,
    threshold: f32,
    attack_coef: f32,
    release_coef: f32,
    envelope: f32,
    gain: f32,
}

impl NoiseGate {
    pub fn new(params: &GateParams, sample_rate: u32) -> Self {
        Self {
            enabled: params.enabled,
            threshold: 10f32.powf(params.threshold_db / 20.0),
            attack_coef: smoothing_coefficient(params.attack_ms, sample_rate),
            release_coef: smoothing_coefficient(params.release_ms, sample_rate),
            envelope: 0.0,
            gain: 1.0,
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if !self.enabled {
            return;
        }
        for sample in block {
            let level = sample.abs();
            let env_coef = if level > self.envelope {
                self.attack_coef
            } else {
                self.release_coef
            };
            self.envelope = level + env_coef * (self.envelope - level);
            let target = if self.envelope >= self.threshold {
                1.0
            } else {
                0.0
            };
            let gate_coef = if target > self.gain {
                self.attack_coef
            } else {
                self.release_coef
            };
            self.gain = target + gate_coef * (self.gain - target);
            *sample *= self.gain;
        }
    }
}
```

Crear `core/src/audio/dsp/eq.rs`:

```rust
use std::f32::consts::PI;

use crate::audio::settings::{EqBand, EqParams};

#[derive(Debug, Clone)]
struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1: f32,
    z2: f32,
}

impl Biquad {
    fn peaking(sample_rate: f32, band: &EqBand) -> Self {
        let a = 10f32.powf(band.gain_db / 40.0);
        let w0 = 2.0 * PI * band.frequency_hz / sample_rate;
        let alpha = w0.sin() / (2.0 * band.q);
        let cos_w0 = w0.cos();
        let a0 = 1.0 + alpha / a;
        Self {
            b0: (1.0 + alpha * a) / a0,
            b1: (-2.0 * cos_w0) / a0,
            b2: (1.0 - alpha * a) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha / a) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }
}

#[derive(Debug, Clone)]
pub struct ParametricEq {
    enabled: bool,
    bands: Vec<Biquad>,
}

impl ParametricEq {
    pub fn new(params: &EqParams, sample_rate: u32) -> Self {
        let bands = if params.enabled {
            params
                .bands
                .iter()
                .filter(|band| band.gain_db.abs() > 1e-4)
                .map(|band| Biquad::peaking(sample_rate as f32, band))
                .collect()
        } else {
            Vec::new()
        };
        Self {
            enabled: params.enabled,
            bands,
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if !self.enabled || self.bands.is_empty() {
            return;
        }
        for sample in block {
            let mut value = *sample;
            for band in &mut self.bands {
                value = band.process(value);
            }
            *sample = value;
        }
    }
}
```

Crear `core/src/audio/dsp/compressor.rs`:

```rust
use crate::audio::dsp::smoothing_coefficient;
use crate::audio::settings::CompressorParams;

#[derive(Debug, Clone)]
pub struct Compressor {
    enabled: bool,
    threshold_db: f32,
    compression_factor: f32,
    makeup_db: f32,
    attack_coef: f32,
    release_coef: f32,
    envelope: f32,
}

impl Compressor {
    pub fn new(params: &CompressorParams, sample_rate: u32) -> Self {
        Self {
            enabled: params.enabled,
            threshold_db: params.threshold_db,
            compression_factor: 1.0 - 1.0 / params.ratio,
            makeup_db: params.makeup_db,
            attack_coef: smoothing_coefficient(params.attack_ms, sample_rate),
            release_coef: smoothing_coefficient(params.release_ms, sample_rate),
            envelope: 0.0,
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if !self.enabled {
            return;
        }
        for sample in block {
            let level = sample.abs();
            let coef = if level > self.envelope {
                self.attack_coef
            } else {
                self.release_coef
            };
            self.envelope = level + coef * (self.envelope - level);
            let envelope_db = 20.0 * self.envelope.max(1e-9).log10();
            let over_db = (envelope_db - self.threshold_db).max(0.0);
            let gain_db = -over_db * self.compression_factor + self.makeup_db;
            *sample *= 10f32.powf(gain_db / 20.0);
        }
    }
}
```

Crear `core/src/audio/dsp/limiter.rs`:

```rust
use crate::audio::dsp::smoothing_coefficient;
use crate::audio::settings::LimiterParams;

#[derive(Debug, Clone)]
pub struct Limiter {
    enabled: bool,
    ceiling: f32,
    release_coef: f32,
    gain: f32,
}

impl Limiter {
    pub fn new(params: &LimiterParams, sample_rate: u32) -> Self {
        Self {
            enabled: params.enabled,
            ceiling: 10f32.powf(params.ceiling_db / 20.0),
            release_coef: smoothing_coefficient(params.release_ms, sample_rate),
            gain: 1.0,
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if !self.enabled {
            return;
        }
        for sample in block {
            let peak = sample.abs();
            let target = if peak > self.ceiling {
                self.ceiling / peak
            } else {
                1.0
            };
            if target < self.gain {
                self.gain = target;
            } else {
                self.gain = target + self.release_coef * (self.gain - target);
            }
            *sample *= self.gain;
        }
    }
}
```

Crear `core/src/audio/dsp/chain.rs`:

```rust
use crate::audio::dsp::{
    Compressor, Gain, Limiter, NoiseGate, NoiseSuppressor, ParametricEq,
};
use crate::audio::settings::ChainParams;
use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE, NNNOISELESS_FRAME_SAMPLES};

#[derive(Debug, Clone)]
pub struct AudioChain {
    gain: Gain,
    noise_suppression: NoiseSuppressor,
    gate: NoiseGate,
    eq: ParametricEq,
    compressor: Compressor,
    limiter: Limiter,
}

impl AudioChain {
    pub fn new(params: &ChainParams) -> Self {
        Self {
            gain: Gain::new(&params.gain),
            noise_suppression: NoiseSuppressor::new(&params.noise_suppression),
            gate: NoiseGate::new(&params.gate, INTERNAL_SAMPLE_RATE),
            eq: ParametricEq::new(&params.eq, INTERNAL_SAMPLE_RATE),
            compressor: Compressor::new(&params.compressor, INTERNAL_SAMPLE_RATE),
            limiter: Limiter::new(&params.limiter, INTERNAL_SAMPLE_RATE),
        }
    }

    pub fn process(&mut self, block: &mut [f32]) -> Result<(), AudioError> {
        if block.len() % NNNOISELESS_FRAME_SAMPLES != 0 {
            return Err(AudioError::InvalidBlockLength);
        }
        for chunk in block.chunks_exact_mut(NNNOISELESS_FRAME_SAMPLES) {
            self.gain.process(chunk);
            let frame: &mut [f32; NNNOISELESS_FRAME_SAMPLES] = chunk
                .try_into()
                .map_err(|_| AudioError::InvalidBlockLength)?;
            self.noise_suppression.process_480(frame);
            self.gate.process(chunk);
            self.eq.process(chunk);
            self.compressor.process(chunk);
            self.limiter.process(chunk);
        }
        Ok(())
    }
}
```

- [ ] **Paso 4: Formatear, ejecutar los tests de DSP y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_dsp
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 9 tests de `audio_dsp`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 2**

```bash
git add core/src/audio/mod.rs core/src/audio/dsp core/tests/audio_dsp.rs
git commit -m "feat(audio): add fixed-order microphone and playback DSP chains"
```

---

### Tarea 3: Remuestreador de streaming para los bordes de tasa del dispositivo

**Archivos:**
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod resample;`)
- Crear: `core/src/audio/resample.rs`
- Crear: `core/tests/audio_resample.rs`

**Interfaces:**
- Consume: `AudioError` de `audio`.
- Produce: `Resampler::new(input_rate: u32, output_rate: u32) -> Result<Resampler, AudioError>`, `Resampler::process(&mut self, input: &[f32], output: &mut Vec<f32>)`, `Resampler::reset()`, `Resampler::input_rate()`, `Resampler::output_rate()`. Es un FIR sinc con ventana de Hann, 48 taps y LUT de 512 posiciones fraccionarias, en streaming (no exige bloques fijos); en tasa igual es passthrough exacto. Se ejecuta en el hilo trabajador o en tests, nunca en callbacks de audio.

- [ ] **Paso 1: Escribir los tests de remuestreo que fallan**

Crear `core/tests/audio_resample.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::resample::Resampler;
use jumpvoice_core::audio::AudioError;

fn tone(len: usize, hz: f32, rate: u32) -> Vec<f32> {
    (0..len)
        .map(|i| (2.0 * std::f32::consts::PI * hz * i as f32 / rate as f32).sin())
        .collect()
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len().max(1) as f32).sqrt()
}

fn assert_sine(rate_in: u32, rate_out: u32, hz: f32) {
    let input = tone((rate_in as f32 * 0.5) as usize, hz, rate_in);
    let mut resampler = Resampler::new(rate_in, rate_out).unwrap();
    let mut output = Vec::new();
    for chunk in input.chunks(113) {
        let mut part = Vec::new();
        resampler.process(chunk, &mut part);
        output.extend_from_slice(&part);
    }
    let expected = input.len() as f32 * rate_out as f32 / rate_in as f32;
    let tolerance = 25.0 * rate_out as f32 / rate_in as f32 + 4.0;
    assert!(
        (output.len() as f32 - expected).abs() <= tolerance,
        "len={} expected={expected}",
        output.len()
    );
    let start = output.len() / 4;
    let end = output.len() * 3 / 4;
    let level = rms(&output[start..end]);
    assert!((level - 0.7071).abs() < 0.08, "rms={level}");
}

#[test]
fn same_rate_is_exact_passthrough_across_chunks() {
    let mut resampler = Resampler::new(48_000, 48_000).unwrap();
    let input: Vec<f32> = (0..2_000).map(|i| (i as f32 * 0.01).sin()).collect();
    let mut output = Vec::new();
    let mut collected = Vec::new();
    for chunk in input.chunks(137) {
        resampler.process(chunk, &mut output);
        collected.extend_from_slice(&output);
    }
    assert_eq!(collected.len(), input.len());
    for (a, b) in collected.iter().zip(input.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn upsamples_8k_to_48k_preserving_a_1khz_tone() {
    assert_sine(8_000, 48_000, 1_000.0);
}

#[test]
fn upsamples_16k_to_48k_preserving_a_1khz_tone() {
    assert_sine(16_000, 48_000, 1_000.0);
}

#[test]
fn downsamples_48k_to_16k_preserving_a_1khz_tone() {
    assert_sine(48_000, 16_000, 1_000.0);
}

#[test]
fn downsamples_48k_to_8k_preserving_a_1khz_tone() {
    assert_sine(48_000, 8_000, 1_000.0);
}

#[test]
fn resamples_44k1_to_48k_preserving_a_1khz_tone() {
    assert_sine(44_100, 48_000, 1_000.0);
}

#[test]
fn downsample_rejects_content_above_the_new_nyquist() {
    let input = tone(24_000, 10_000.0, 48_000);
    let mut resampler = Resampler::new(48_000, 8_000).unwrap();
    let mut output = Vec::new();
    resampler.process(&input, &mut output);
    let start = output.len() / 4;
    let end = output.len() * 3 / 4;
    assert!(rms(&output[start..end]) < 0.5);
}

#[test]
fn chunk_size_does_not_change_output_samples() {
    let input = tone(2_000, 440.0, 16_000);
    let mut one_shot = Resampler::new(16_000, 48_000).unwrap();
    let mut whole = Vec::new();
    one_shot.process(&input, &mut whole);

    let mut chunked = Resampler::new(16_000, 48_000).unwrap();
    let mut pieces = Vec::new();
    for chunk in input.chunks(37) {
        let mut part = Vec::new();
        chunked.process(chunk, &mut part);
        pieces.extend_from_slice(&part);
    }
    assert_eq!(whole.len(), pieces.len());
    for (a, b) in whole.iter().zip(pieces.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn rejects_zero_sample_rates() {
    assert!(matches!(
        Resampler::new(0, 48_000),
        Err(AudioError::UnsupportedConfig(_))
    ));
    assert!(matches!(
        Resampler::new(48_000, 0),
        Err(AudioError::UnsupportedConfig(_))
    ));
}
```

- [ ] **Paso 2: Ejecutar los tests de remuestreo y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_resample`

Esperado: FALLA al compilar porque `jumpvoice_core::audio::resample` no existe.

- [ ] **Paso 3: Implementar el remuestreador en streaming**

Agregar `pub mod resample;` a `core/src/audio/mod.rs`.

Crear `core/src/audio/resample.rs`:

```rust
use std::f32::consts::PI;

use crate::audio::AudioError;

const TAPS: usize = 48;
const HALF: usize = TAPS / 2;
const LUT_SIZE: usize = 512;

#[derive(Debug, Clone)]
pub struct Resampler {
    input_rate: u32,
    output_rate: u32,
    passthrough: bool,
    history: [f32; TAPS],
    weights: Vec<f32>,
    received: u64,
    next_output: u64,
}

impl Resampler {
    pub fn new(input_rate: u32, output_rate: u32) -> Result<Self, AudioError> {
        if input_rate == 0 || output_rate == 0 {
            return Err(AudioError::UnsupportedConfig(
                "sample rate must be positive".to_string(),
            ));
        }
        let passthrough = input_rate == output_rate;
        let weights = if passthrough {
            Vec::new()
        } else {
            let cutoff = if input_rate > output_rate {
                output_rate as f32 / input_rate as f32
            } else {
                1.0
            };
            build_weights(cutoff)
        };
        Ok(Self {
            input_rate,
            output_rate,
            passthrough,
            history: [0.0; TAPS],
            weights,
            received: 0,
            next_output: 0,
        })
    }

    pub fn input_rate(&self) -> u32 {
        self.input_rate
    }

    pub fn output_rate(&self) -> u32 {
        self.output_rate
    }

    pub fn reset(&mut self) {
        self.history = [0.0; TAPS];
        self.received = 0;
        self.next_output = 0;
    }

    pub fn process(&mut self, input: &[f32], output: &mut Vec<f32>) {
        output.clear();
        if self.passthrough {
            output.extend_from_slice(input);
            return;
        }
        let ratio = self.input_rate as f64 / self.output_rate as f64;
        for &sample in input {
            self.history.copy_within(1..TAPS, 0);
            self.history[TAPS - 1] = sample;
            self.received += 1;
            let newest = (self.received - 1) as i64;
            loop {
                let t = self.next_output as f64 * ratio;
                let base = t.floor() as i64;
                let frac = (t - base as f64) as f32;
                if base + HALF as i64 > newest {
                    break;
                }
                let pos_f = frac * LUT_SIZE as f32;
                let pos = (pos_f.floor() as usize).min(LUT_SIZE - 1);
                let alpha = pos_f - pos as f32;
                let w0 = pos * TAPS;
                let w1 = (pos + 1) * TAPS;
                let w0_slice = &self.weights[w0..w0 + TAPS];
                let w1_slice = &self.weights[w1..w1 + TAPS];
                let start_index = base - (HALF as i64 - 1);
                let mut acc = 0.0_f32;
                for (tap, (&low, &high)) in
                    w0_slice.iter().zip(w1_slice.iter()).enumerate()
                {
                    let abs_index = start_index + tap as i64;
                    if abs_index < 0 {
                        continue;
                    }
                    let age = newest - abs_index;
                    let history_index = (TAPS - 1) - age as usize;
                    let weight = low + alpha * (high - low);
                    acc += self.history[history_index] * weight;
                }
                output.push(acc);
                self.next_output += 1;
            }
        }
    }
}

fn build_weights(cutoff: f32) -> Vec<f32> {
    let mut weights = vec![0.0_f32; (LUT_SIZE + 1) * TAPS];
    for row in 0..=LUT_SIZE {
        let frac = row as f32 / LUT_SIZE as f32;
        let start = row * TAPS;
        let row_weights = &mut weights[start..start + TAPS];
        let mut sum = 0.0_f32;
        for (tap, weight) in row_weights.iter_mut().enumerate() {
            let offset = tap as f32 - (HALF as f32 - 1.0) - frac;
            let normalized = offset / HALF as f32;
            let window = if normalized.abs() <= 1.0 {
                0.5 * (1.0 + (PI * normalized).cos())
            } else {
                0.0
            };
            let sinc = if offset.abs() < 1e-6 {
                1.0
            } else {
                let x = PI * cutoff * offset;
                x.sin() / x
            };
            let value = cutoff * sinc * window;
            *weight = value;
            sum += value;
        }
        if sum != 0.0 {
            for weight in row_weights.iter_mut() {
                *weight /= sum;
            }
        }
    }
    weights
}
```

- [ ] **Paso 4: Formatear, ejecutar los tests de remuestreo y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_resample
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 9 tests de `audio_resample`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 3**

```bash
git add core/src/audio/mod.rs core/src/audio/resample.rs core/tests/audio_resample.rs
git commit -m "feat(audio): add streaming device edge resampler"
```

### Tarea 4: Wrapper seguro de Opus mono de 20 ms con PLC y FEC

**Archivos:**
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod opus;`)
- Crear: `core/src/audio/opus.rs`
- Crear: `core/tests/audio_codec.rs`

**Interfaces:**
- Consume: `AudioError`, `INTERNAL_SAMPLE_RATE`, `MAX_OPUS_PACKET_BYTES`, `OPUS_FRAME_SAMPLES` y `EncoderConfig` de la Tarea 1.
- Produce: `EncodedFrame { seq, payload }`; `OpusEncoder { new(&EncoderConfig) -> Result<Self, AudioError>, encode_frame(&[f32; 960]) -> Result<EncodedFrame, AudioError>, next_sequence() -> u64, set_next_sequence(u64) }`; `OpusDecoder { new() -> Result<Self, AudioError>, decode(&[u8]) -> Result<[f32; 960], AudioError>, decode_fec(&[u8]) -> Result<[f32; 960], AudioError>, conceal_plc() -> Result<[f32; 960], AudioError> }`. Todo pasa por el crate seguro `opus`; no hay FFI propio.

- [ ] **Paso 1: Escribir los tests de Opus que fallan**

Crear `core/tests/audio_codec.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::opus::{OpusDecoder, OpusEncoder};
use jumpvoice_core::audio::settings::{AudioPreset, AudioSettings};
use jumpvoice_core::audio::{MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES};

fn tone_frame(start_sample: u64, hz: f32, amplitude: f32) -> [f32; OPUS_FRAME_SAMPLES] {
    let mut frame = [0.0_f32; OPUS_FRAME_SAMPLES];
    for (index, sample) in frame.iter_mut().enumerate() {
        let t = (start_sample + index as u64) as f32 / 48_000.0;
        *sample = (2.0 * std::f32::consts::PI * hz * t).sin() * amplitude;
    }
    frame
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn encodes_and_decodes_20ms_mono_frames() {
    let config = AudioSettings::default().effective_encoder_config();
    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let mut frames = Vec::new();
    for index in 0..5_u64 {
        let pcm = tone_frame(index * OPUS_FRAME_SAMPLES as u64, 440.0, 0.3);
        frames.push(encoder.encode_frame(&pcm).unwrap());
    }

    assert_eq!(frames[0].seq, 0);
    assert_eq!(frames[4].seq, 4);
    assert!(frames.iter().all(|frame| {
        !frame.payload.is_empty()
            && frame.payload.len() <= MAX_OPUS_PACKET_BYTES
            && frame.payload.len() < 400
    }));

    let mut total_rms = 0.0_f32;
    for frame in &frames {
        let decoded = decoder.decode(&frame.payload).unwrap();
        assert!(decoded.iter().all(|sample| sample.is_finite()));
        total_rms += rms(&decoded);
    }
    let average_rms = total_rms / frames.len() as f32;
    assert!(
        (0.05..0.5).contains(&average_rms),
        "average_rms={average_rms}"
    );
}

#[test]
fn plc_conceals_a_missing_frame_and_decoding_continues() {
    let config = AudioSettings::default().effective_encoder_config();
    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let first = encoder
        .encode_frame(&tone_frame(0, 440.0, 0.3))
        .unwrap();
    decoder.decode(&first.payload).unwrap();

    let concealed = decoder.conceal_plc().unwrap();
    assert!(concealed.iter().all(|sample| sample.is_finite()));
    assert!(rms(&concealed) < 1.0);

    let next = encoder
        .encode_frame(&tone_frame(OPUS_FRAME_SAMPLES as u64, 440.0, 0.3))
        .unwrap();
    let decoded = decoder.decode(&next.payload).unwrap();
    assert!(decoded.iter().all(|sample| sample.is_finite()));
}

#[test]
fn fec_recovers_a_lost_frame_from_the_next_packet() {
    let mut settings = AudioSettings::default();
    settings.preset = AudioPreset::Quality;
    let config = settings.effective_encoder_config();
    assert!(config.inband_fec);

    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let mut frames = Vec::new();
    for index in 0..3_u64 {
        let pcm = tone_frame(index * OPUS_FRAME_SAMPLES as u64, 440.0, 0.3);
        frames.push(encoder.encode_frame(&pcm).unwrap());
    }

    decoder.decode(&frames[0].payload).unwrap();
    let recovered = decoder.decode_fec(&frames[2].payload).unwrap();
    assert!(recovered.iter().all(|sample| sample.is_finite()));
    let next = decoder.decode(&frames[2].payload).unwrap();
    assert!(next.iter().all(|sample| sample.is_finite()));
}

#[test]
fn rejects_empty_and_oversized_packets() {
    let mut decoder = OpusDecoder::new().unwrap();
    assert!(decoder.decode(&[]).is_err());
    assert!(decoder
        .decode(&vec![0_u8; MAX_OPUS_PACKET_BYTES + 1])
        .is_err());
    assert!(decoder.decode_fec(&[]).is_err());
}
```

- [ ] **Paso 2: Ejecutar los tests de Opus y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_codec`

Esperado: FALLA al compilar porque `jumpvoice_core::audio::opus` no existe.

- [ ] **Paso 3: Implementar el wrapper seguro de Opus**

Agregar `pub mod opus;` a `core/src/audio/mod.rs`.

Crear `core/src/audio/opus.rs`:

```rust
use opus::{Application, Bitrate, Channels, Decoder, Encoder, Signal};

use crate::audio::settings::EncoderConfig;
use crate::audio::{
    AudioError, INTERNAL_SAMPLE_RATE, MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES,
};

fn codec_error(error: opus::Error) -> AudioError {
    AudioError::Codec(error.to_string())
}

fn validate_payload(payload: &[u8]) -> Result<(), AudioError> {
    if payload.is_empty() || payload.len() > MAX_OPUS_PACKET_BYTES {
        Err(AudioError::InvalidPacket)
    } else {
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EncodedFrame {
    pub seq: u64,
    pub payload: Vec<u8>,
}

pub struct OpusEncoder {
    encoder: Encoder,
    output: [u8; MAX_OPUS_PACKET_BYTES],
    next_seq: u64,
}

impl OpusEncoder {
    pub fn new(config: &EncoderConfig) -> Result<Self, AudioError> {
        let mut encoder =
            Encoder::new(INTERNAL_SAMPLE_RATE, Channels::Mono, Application::Voip)
                .map_err(codec_error)?;
        encoder
            .set_complexity(config.complexity)
            .map_err(codec_error)?;
        encoder
            .set_bitrate(Bitrate::Bits(config.bitrate_bps))
            .map_err(codec_error)?;
        encoder.set_signal(Signal::Voice).map_err(codec_error)?;
        encoder.set_vbr(true).map_err(codec_error)?;
        encoder
            .set_inband_fec(config.inband_fec)
            .map_err(codec_error)?;
        encoder
            .set_packet_loss_perc(config.packet_loss_percent)
            .map_err(codec_error)?;
        encoder.set_dtx(false).map_err(codec_error)?;
        Ok(Self {
            encoder,
            output: [0_u8; MAX_OPUS_PACKET_BYTES],
            next_seq: 0,
        })
    }

    pub fn encode_frame(
        &mut self,
        pcm: &[f32; OPUS_FRAME_SAMPLES],
    ) -> Result<EncodedFrame, AudioError> {
        let len = self
            .encoder
            .encode_float(pcm, &mut self.output)
            .map_err(codec_error)?;
        if len == 0 || len > MAX_OPUS_PACKET_BYTES {
            return Err(AudioError::Codec(
                "invalid encoded opus packet length".to_string(),
            ));
        }
        let frame = EncodedFrame {
            seq: self.next_seq,
            payload: self.output[..len].to_vec(),
        };
        self.next_seq = self.next_seq.saturating_add(1);
        Ok(frame)
    }

    pub fn next_sequence(&self) -> u64 {
        self.next_seq
    }

    pub fn set_next_sequence(&mut self, seq: u64) {
        self.next_seq = seq;
    }
}

pub struct OpusDecoder {
    decoder: Decoder,
}

impl OpusDecoder {
    pub fn new() -> Result<Self, AudioError> {
        let decoder = Decoder::new(INTERNAL_SAMPLE_RATE, Channels::Mono).map_err(codec_error)?;
        Ok(Self { decoder })
    }

    pub fn decode(
        &mut self,
        payload: &[u8],
    ) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        validate_payload(payload)?;
        self.decode_with(payload, false)
    }

    pub fn decode_fec(
        &mut self,
        next_payload: &[u8],
    ) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        validate_payload(next_payload)?;
        self.decode_with(next_payload, true)
    }

    pub fn conceal_plc(&mut self) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        self.decode_with(&[], false)
    }

    fn decode_with(
        &mut self,
        payload: &[u8],
        fec: bool,
    ) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
        let decoded = self
            .decoder
            .decode_float(payload, &mut output, fec)
            .map_err(codec_error)?;
        if decoded != OPUS_FRAME_SAMPLES {
            return Err(AudioError::Codec(format!(
                "unexpected opus frame size {decoded}"
            )));
        }
        Ok(output)
    }
}
```

- [ ] **Paso 4: Formatear, ejecutar los tests de Opus y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_codec
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 4 tests de `audio_codec`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 4**

```bash
git add core/src/audio/mod.rs core/src/audio/opus.rs core/tests/audio_codec.rs
git commit -m "feat(audio): wrap opus encoding and packet loss concealment"
```

---

### Tarea 5: Búfer de jitter automático por fuente y mezcla con headroom

**Archivos:**
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod jitter;` y `pub mod mixer;`)
- Crear: `core/src/audio/jitter.rs`
- Crear: `core/src/audio/mixer.rs`
- Crear: `core/tests/audio_jitter.rs`
- Crear: `core/tests/audio_mixer.rs`

**Interfaces:**
- Consume: `AudioError`, `MAX_OPUS_PACKET_BYTES`, `OPUS_FRAME_SAMPLES`, `JitterConfig` de la Tarea 1.
- Produce: `JitterAction { Packet(Vec<u8>), Fec(Vec<u8>), Conceal, Silence }`; `JitterStats`; `JitterBuffer { new(JitterConfig), reconfigure(JitterConfig), push(seq, payload, now_ms) -> Result<(), AudioError>, next_action(now_ms) -> JitterAction, stats() -> JitterStats }` con profundidad automática por fuente (`initial_ms` base, crecimiento por jitter/llegancia tardía, decrecimiento lento tras 1 s estable, timeout de fuente a 500 ms, ventana de secuencia acotada). `Mixer { new(), mix(&[&[f32]], &mut [f32]) }` que suma fuentes activas con ganancia objetivo `1 / fuentes_activas` rampadada dentro de la trama de 960 muestras.

- [ ] **Paso 1: Escribir los tests de jitter y mezcla que fallan**

Crear `core/tests/audio_jitter.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::jitter::{JitterAction, JitterBuffer};
use jumpvoice_core::audio::settings::JitterConfig;
use jumpvoice_core::audio::{AudioError, MAX_OPUS_PACKET_BYTES};

fn config(initial_ms: u32, max_ms: u32, fec_enabled: bool) -> JitterConfig {
    JitterConfig {
        initial_ms,
        max_ms,
        fec_enabled,
    }
}

#[test]
fn starts_after_the_initial_jitter_delay() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(1, vec![1], 20).unwrap();
    buffer.push(2, vec![2], 40).unwrap();

    assert_eq!(buffer.next_action(0), JitterAction::Silence);
    assert_eq!(buffer.next_action(20), JitterAction::Silence);
    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Packet(vec![1]));
}

#[test]
fn reorders_packets_by_sequence_before_start() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(1, vec![1], 0).unwrap();
    buffer.push(0, vec![0], 20).unwrap();
    buffer.push(2, vec![2], 40).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Packet(vec![1]));
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
}

#[test]
fn conceals_missing_packets_and_advances_sequence() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(2, vec![2], 20).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
    assert_eq!(buffer.stats().concealed_frames, 1);
}

#[test]
fn uses_fec_from_the_next_packet_when_enabled() {
    let mut buffer = JitterBuffer::new(config(40, 200, true));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(2, vec![2], 20).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Fec(vec![2]));
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
    assert_eq!(buffer.stats().fec_frames, 1);
}

#[test]
fn drops_duplicates_and_late_packets() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(0, vec![0], 10).unwrap();
    assert_eq!(buffer.stats().duplicate_packets, 1);

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    buffer.push(0, vec![0], 60).unwrap();
    assert_eq!(buffer.stats().late_packets, 1);
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
}

#[test]
fn adaptive_target_grows_with_jitter_and_shrinks_when_stable() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    let mut now_ms = 0_u64;
    buffer.push(0, vec![0], now_ms).unwrap();
    for seq in 1..=20_u64 {
        now_ms += if seq % 2 == 0 { 20 } else { 60 };
        buffer.push(seq, vec![seq as u8], now_ms).unwrap();
    }
    let grown = buffer.stats().target_ms;
    assert!(grown > 60, "grown={grown}");

    for seq in 21..=300_u64 {
        now_ms += 20;
        buffer.push(seq, vec![seq as u8], now_ms).unwrap();
        let _ = buffer.next_action(now_ms);
    }
    let later = buffer.stats().target_ms;
    assert!(later < grown, "later={later} grown={grown}");
    assert!(later <= 60, "later={later}");
}

#[test]
fn times_out_an_inactive_source() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
    assert_eq!(buffer.next_action(600), JitterAction::Silence);
    assert!(!buffer.stats().active);
}

#[test]
fn rejects_empty_and_oversized_packets() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    assert!(matches!(
        buffer.push(0, Vec::new(), 0),
        Err(AudioError::InvalidPacket)
    ));
    assert!(matches!(
        buffer.push(0, vec![0; MAX_OPUS_PACKET_BYTES + 1], 0),
        Err(AudioError::InvalidPacket)
    ));
    assert_eq!(buffer.stats().buffered_packets, 0);
}
```

Crear `core/tests/audio_mixer.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::mixer::Mixer;
use jumpvoice_core::audio::OPUS_FRAME_SAMPLES;

#[test]
fn headroom_tracks_the_number_of_active_sources() {
    let mut mixer = Mixer::new();
    let a = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let b = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let mut output = vec![0.0_f32; OPUS_FRAME_SAMPLES];

    mixer.mix(&[&a, &b], &mut output);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);

    mixer.mix(&[&a], &mut output);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);
}

#[test]
fn gain_changes_ramp_within_a_frame() {
    let mut mixer = Mixer::new();
    let a = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let b = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let mut output = vec![0.0_f32; OPUS_FRAME_SAMPLES];

    mixer.mix(&[&a, &b], &mut output);
    mixer.mix(&[&a], &mut output);
    assert!(output[0] > 0.24 && output[0] < 0.26);
    assert!(output[1] > output[0]);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);
}

#[test]
fn empty_mix_outputs_silence() {
    let mut mixer = Mixer::new();
    let mut output = vec![1.0_f32; OPUS_FRAME_SAMPLES];
    mixer.mix(&[], &mut output);
    assert!(output.iter().all(|sample| *sample == 0.0));
}
```

- [ ] **Paso 2: Ejecutar los tests y verificar que fallan**

Ejecutar:

```bash
cargo test -p jumpvoice-core --test audio_jitter
cargo test -p jumpvoice-core --test audio_mixer
```

Esperado: FALLAN al compilar porque `jumpvoice_core::audio::jitter` y `jumpvoice_core::audio::mixer` no existen.

- [ ] **Paso 3: Implementar el búfer de jitter adaptativo y el mezclador**

Agregar `pub mod jitter;` y `pub mod mixer;` a `core/src/audio/mod.rs`.

Crear `core/src/audio/jitter.rs`:

```rust
use std::collections::BTreeMap;

use crate::audio::settings::JitterConfig;
use crate::audio::{AudioError, MAX_OPUS_PACKET_BYTES};

const SOURCE_TIMEOUT_MS: u64 = 500;
const SHRINK_INTERVAL_MS: u64 = 1_000;
const MAX_SEQ_AHEAD: u64 = 128;
const MAX_QUEUED_FRAMES: usize = 128;
const FRAME_MS: f32 = 20.0;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JitterAction {
    Packet(Vec<u8>),
    Fec(Vec<u8>),
    Conceal,
    Silence,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct JitterStats {
    pub target_ms: u32,
    pub jitter_ms: u32,
    pub decoded_frames: u64,
    pub concealed_frames: u64,
    pub fec_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub out_of_window_packets: u64,
    pub buffered_packets: u32,
    pub active: bool,
}

pub struct JitterBuffer {
    packets: BTreeMap<u64, Vec<u8>>,
    base_ms: f32,
    max_ms: f32,
    target_ms: f32,
    jitter_ewma_ms: f32,
    fec_enabled: bool,
    started: bool,
    next_seq: Option<u64>,
    first_arrival_ms: Option<u64>,
    start_at_ms: u64,
    last_receive_ms: u64,
    last_seq: Option<u64>,
    last_arrival_ms: u64,
    last_adjust_ms: u64,
    last_active: bool,
    decoded_frames: u64,
    concealed_frames: u64,
    fec_frames: u64,
    late_packets: u64,
    duplicate_packets: u64,
    out_of_window_packets: u64,
}

impl JitterBuffer {
    pub fn new(config: JitterConfig) -> Self {
        let base_ms = config.initial_ms.max(FRAME_MS as u32) as f32;
        let max_ms = config.max_ms.max(base_ms as u32) as f32;
        Self {
            packets: BTreeMap::new(),
            base_ms,
            max_ms,
            target_ms: base_ms,
            jitter_ewma_ms: 0.0,
            fec_enabled: config.fec_enabled,
            started: false,
            next_seq: None,
            first_arrival_ms: None,
            start_at_ms: 0,
            last_receive_ms: 0,
            last_seq: None,
            last_arrival_ms: 0,
            last_adjust_ms: 0,
            last_active: false,
            decoded_frames: 0,
            concealed_frames: 0,
            fec_frames: 0,
            late_packets: 0,
            duplicate_packets: 0,
            out_of_window_packets: 0,
        }
    }

    pub fn reconfigure(&mut self, config: JitterConfig) {
        let base_ms = config.initial_ms.max(FRAME_MS as u32);
        self.base_ms = base_ms as f32;
        self.max_ms = config.max_ms.max(base_ms) as f32;
        self.fec_enabled = config.fec_enabled;
        self.target_ms = self.target_ms.clamp(self.base_ms, self.max_ms);
        if !self.started {
            if let Some(first) = self.first_arrival_ms {
                self.start_at_ms = first.saturating_add(self.target_ms.round() as u64);
            }
        }
    }

    pub fn push(
        &mut self,
        seq: u64,
        payload: Vec<u8>,
        now_ms: u64,
    ) -> Result<(), AudioError> {
        if payload.is_empty() || payload.len() > MAX_OPUS_PACKET_BYTES {
            return Err(AudioError::InvalidPacket);
        }
        if let Some(next) = self.next_seq {
            if seq < next {
                self.late_packets += 1;
                self.note_late(now_ms);
                return Ok(());
            }
            if seq >= next.saturating_add(MAX_SEQ_AHEAD) {
                self.out_of_window_packets += 1;
                return Ok(());
            }
        } else if let Some(lowest) = self.packets.keys().next().copied() {
            if seq >= lowest.saturating_add(MAX_SEQ_AHEAD) {
                self.out_of_window_packets += 1;
                return Ok(());
            }
        }
        if self.packets.contains_key(&seq) {
            self.duplicate_packets += 1;
            return Ok(());
        }
        if self.packets.len() >= MAX_QUEUED_FRAMES {
            self.out_of_window_packets += 1;
            return Ok(());
        }
        if let Some(prev) = self.last_seq {
            if seq > prev {
                if seq == prev + 1 {
                    let delta = now_ms.saturating_sub(self.last_arrival_ms) as f32;
                    let deviation = (delta - FRAME_MS).abs();
                    self.jitter_ewma_ms = self.jitter_ewma_ms * 0.9 + deviation * 0.1;
                    self.adjust_target(now_ms);
                }
                self.last_seq = Some(seq);
                self.last_arrival_ms = now_ms;
            }
        } else {
            self.last_seq = Some(seq);
            self.last_arrival_ms = now_ms;
        }
        if self.first_arrival_ms.is_none() {
            self.first_arrival_ms = Some(now_ms);
            self.start_at_ms = now_ms.saturating_add(self.target_ms.round() as u64);
        }
        self.last_receive_ms = now_ms;
        self.packets.insert(seq, payload);
        Ok(())
    }

    pub fn next_action(&mut self, now_ms: u64) -> JitterAction {
        if !self.started {
            if self.packets.is_empty() || now_ms < self.start_at_ms {
                self.last_active = false;
                return JitterAction::Silence;
            }
            let Some(&lowest) = self.packets.keys().next() else {
                self.last_active = false;
                return JitterAction::Silence;
            };
            self.started = true;
            self.next_seq = Some(lowest);
            self.last_adjust_ms = now_ms;
        }
        if self.packets.is_empty()
            && now_ms.saturating_sub(self.last_receive_ms) > SOURCE_TIMEOUT_MS
        {
            self.started = false;
            self.next_seq = None;
            self.first_arrival_ms = None;
            self.last_seq = None;
            self.last_active = false;
            return JitterAction::Silence;
        }
        let next = self.next_seq.unwrap_or(0);
        if let Some(payload) = self.packets.remove(&next) {
            self.next_seq = Some(next.saturating_add(1));
            self.decoded_frames += 1;
            self.last_active = true;
            return JitterAction::Packet(payload);
        }
        if self.fec_enabled {
            if let Some(payload) = self.packets.get(&next.saturating_add(1)).cloned() {
                self.next_seq = Some(next.saturating_add(1));
                self.fec_frames += 1;
                self.last_active = true;
                return JitterAction::Fec(payload);
            }
        }
        self.next_seq = Some(next.saturating_add(1));
        self.concealed_frames += 1;
        self.last_active = true;
        JitterAction::Conceal
    }

    pub fn stats(&self) -> JitterStats {
        JitterStats {
            target_ms: self.target_ms.round() as u32,
            jitter_ms: self.jitter_ewma_ms.round() as u32,
            decoded_frames: self.decoded_frames,
            concealed_frames: self.concealed_frames,
            fec_frames: self.fec_frames,
            late_packets: self.late_packets,
            duplicate_packets: self.duplicate_packets,
            out_of_window_packets: self.out_of_window_packets,
            buffered_packets: self.packets.len() as u32,
            active: self.started && self.last_active,
        }
    }

    fn note_late(&mut self, now_ms: u64) {
        self.target_ms = (self.target_ms + FRAME_MS).min(self.max_ms);
        self.last_adjust_ms = now_ms;
    }

    fn adjust_target(&mut self, now_ms: u64) {
        let desired = (self.base_ms + 3.0 * self.jitter_ewma_ms).clamp(self.base_ms, self.max_ms);
        if desired > self.target_ms {
            self.target_ms = desired;
            self.last_adjust_ms = now_ms;
        } else if self.target_ms > desired
            && now_ms.saturating_sub(self.last_adjust_ms) >= SHRINK_INTERVAL_MS
        {
            self.target_ms = (self.target_ms - FRAME_MS).max(desired).max(self.base_ms);
            self.last_adjust_ms = now_ms;
        }
        if !self.started {
            if let Some(first) = self.first_arrival_ms {
                self.start_at_ms = first.saturating_add(self.target_ms.round() as u64);
            }
        }
    }
}
```

Crear `core/src/audio/mixer.rs`:

```rust
#[derive(Debug)]
pub struct Mixer {
    current_gain: f32,
}

impl Mixer {
    pub fn new() -> Self {
        Self { current_gain: 1.0 }
    }

    pub fn mix(&mut self, inputs: &[&[f32]], output: &mut [f32]) {
        let active = inputs.len();
        if active == 0 {
            output.fill(0.0);
            self.current_gain = 1.0;
            return;
        }
        let target_gain = 1.0 / active as f32;
        let start = self.current_gain;
        let len = output.len();
        if len == 0 {
            self.current_gain = target_gain;
            return;
        }
        for (index, sample) in output.iter_mut().enumerate() {
            let mix_gain = start + (target_gain - start) * (index as f32 + 1.0) / len as f32;
            let mut sum = 0.0_f32;
            for input in inputs {
                if let Some(value) = input.get(index) {
                    sum += *value;
                }
            }
            *sample = sum * mix_gain;
        }
        self.current_gain = target_gain;
    }
}

impl Default for Mixer {
    fn default() -> Self {
        Self::new()
    }
}
```

- [ ] **Paso 4: Formatear, ejecutar los tests de jitter/mezcla y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_jitter
cargo test -p jumpvoice-core --test audio_mixer
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 8 tests de `audio_jitter` y 3 tests de `audio_mixer`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 5**

```bash
git add core/src/audio/mod.rs core/src/audio/jitter.rs core/src/audio/mixer.rs core/tests/audio_jitter.rs core/tests/audio_mixer.rs
git commit -m "feat(audio): add adaptive per-source jitter buffer and headroom mixer"
```

### Tarea 6: Motor de audio portable y test de loopback extremo a extremo

**Archivos:**
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod engine;`)
- Crear: `core/src/audio/engine.rs`
- Crear: `core/tests/audio_engine.rs`

**Interfaces:**
- Consume: `AudioChain`, `GainParams`/`ChainParams` vía `AudioSettings`, `OpusEncoder`/`OpusDecoder`/`EncodedFrame`, `JitterBuffer`/`JitterAction`, `Mixer`, `AudioError`, `NNNOISELESS_FRAME_SAMPLES`, `OPUS_FRAME_SAMPLES` y `NodeId`.
- Produce: `AudioEngine { new(AudioSettings) -> Result<Self, AudioError>, update_settings(AudioSettings) -> Result<(), AudioError>, push_mic(&[f32], &mut Vec<EncodedFrame>) -> Result<(), AudioError>, push_remote(NodeId, u64, Vec<u8>, u64) -> Result<(), AudioError>, render_playback(u64, &mut [f32; 960]) -> Result<(), AudioError>, stats() -> EngineStats }` y `EngineStats` (PLC/FEC/decodificados/tardíos/duplicados/fuentes activas/jitter máximo/target máximo/errores de decodificación/frames de micrófono y reproducción). El motor no abre dispositivos; es el núcleo testeable offline.

- [ ] **Paso 1: Escribir los tests de loopback del motor que fallan**

Crear `core/tests/audio_engine.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::audio::engine::AudioEngine;
use jumpvoice_core::audio::opus::{EncodedFrame, OpusDecoder};
use jumpvoice_core::audio::settings::AudioSettings;
use jumpvoice_core::audio::{INTERNAL_SAMPLE_RATE, MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES};
use jumpvoice_core::ids::NodeId;

fn tone_chunk(len: usize, start_sample: u64, hz: f32, amplitude: f32) -> Vec<f32> {
    (0..len)
        .map(|index| {
            let t = (start_sample + index as u64) as f32 / INTERNAL_SAMPLE_RATE as f32;
            (2.0 * std::f32::consts::PI * hz * t).sin() * amplitude
        })
        .collect()
}

fn encode_tone(
    settings: AudioSettings,
    hz: f32,
    duration_ms: usize,
) -> (AudioEngine, Vec<EncodedFrame>) {
    let mut engine = AudioEngine::new(settings).unwrap();
    let mut frames = Vec::new();
    let mut start_sample = 0_u64;
    for _ in 0..(duration_ms / 10) {
        let chunk = tone_chunk(480, start_sample, hz, 0.3);
        engine.push_mic(&chunk, &mut frames).unwrap();
        start_sample += 480;
    }
    (engine, frames)
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn loopback_transports_voice_and_handles_reordering_and_loss() {
    let settings = AudioSettings::default();
    let (_sender, frames) = encode_tone(settings.clone(), 1_000.0, 1_000);
    assert!(frames.len() >= 40);

    let mut receiver = AudioEngine::new(settings).unwrap();
    let source = NodeId::from_bytes([7; 16]);
    let mut arrivals = Vec::new();
    for (index, frame) in frames.iter().enumerate() {
        if index == 10 {
            continue;
        }
        let mut arrive = 60 + index as u64 * 20;
        if index == 3 {
            arrive += 20;
        }
        if index == 4 {
            arrive = arrive.saturating_sub(20);
        }
        arrivals.push((arrive, frame.seq, frame.payload.clone()));
    }
    arrivals.sort_by_key(|entry| (entry.0, entry.1));

    let mut output = Vec::new();
    let mut cursor = 0_usize;
    for tick in 0..120_u64 {
        let now_ms = tick * 20;
        while cursor < arrivals.len() && arrivals[cursor].0 <= now_ms {
            let (_, seq, payload) = &arrivals[cursor];
            receiver
                .push_remote(source, *seq, payload.clone(), now_ms)
                .unwrap();
            cursor += 1;
        }
        let mut frame = [0.0_f32; OPUS_FRAME_SAMPLES];
        receiver.render_playback(now_ms, &mut frame).unwrap();
        output.extend_from_slice(&frame);
    }

    let stats = receiver.stats();
    assert!(stats.decoded_frames > 0);
    assert!(
        stats.plc_frames + stats.fec_frames >= 1,
        "stats={stats:?}"
    );
    assert!(stats.active_sources <= 1);
    assert!(output.iter().all(|sample| sample.is_finite()));
    let peak = output
        .iter()
        .fold(0.0_f32, |acc, sample| acc.max(sample.abs()));
    let ceiling = 10f32.powf(-1.0 / 20.0);
    assert!(peak > 0.01, "peak={peak}");
    assert!(peak <= ceiling + 1e-4, "peak={peak}");
    assert!(rms(&output) > 0.01);
}

#[test]
fn settings_update_applies_live_and_preserves_sequence() {
    let settings = AudioSettings::default();
    let (mut sender, first) = encode_tone(settings.clone(), 440.0, 200);
    assert!(!first.is_empty());
    let last_seq = first.last().unwrap().seq;

    let mut louder = settings;
    louder.mic_chain.gain.gain_db = 6.0;
    sender.update_settings(louder).unwrap();

    let mut second = Vec::new();
    let mut start_sample = 200 * 48;
    for _ in 0..10 {
        let chunk = tone_chunk(480, start_sample, 440.0, 0.3);
        sender.push_mic(&chunk, &mut second).unwrap();
        start_sample += 480;
    }
    assert!(!second.is_empty());
    assert_eq!(second[0].seq, last_seq + 1);

    let mut decoder_before = OpusDecoder::new().unwrap();
    let before = decoder_before.decode(&first.last().unwrap().payload).unwrap();
    let mut decoder_after = OpusDecoder::new().unwrap();
    let after = decoder_after.decode(&second[2].payload).unwrap();
    let ratio = rms(&after) / rms(&before);
    assert!(ratio > 1.4, "ratio={ratio}");
}

#[test]
fn extra_latency_delays_first_playback() {
    let base = AudioSettings::default();
    let (_sender, frames) = encode_tone(base.clone(), 440.0, 200);
    let first_audible_ms = |settings: AudioSettings| -> u64 {
        let mut engine = AudioEngine::new(settings).unwrap();
        let source = NodeId::from_bytes([9; 16]);
        for frame in &frames {
            engine
                .push_remote(source, frame.seq, frame.payload.clone(), 0)
                .unwrap();
        }
        for tick in 0..200_u64 {
            let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
            engine.render_playback(tick * 20, &mut output).unwrap();
            if output.iter().any(|sample| sample.abs() > 0.001) {
                return tick * 20;
            }
        }
        u64::MAX
    };

    let mut low = base.clone();
    low.extra_latency_ms = 0;
    let mut high = base;
    high.extra_latency_ms = 80;
    let low_start = first_audible_ms(low);
    let high_start = first_audible_ms(high);
    assert!(low_start < u64::MAX, "no audible output at 0 ms extra");
    assert!(low_start >= 40, "low_start={low_start}");
    assert!(high_start >= low_start + 60, "low={low_start} high={high_start}");
}

#[test]
fn rejects_oversized_remote_packets_before_they_reach_the_mixer() {
    let mut engine = AudioEngine::new(AudioSettings::default()).unwrap();
    let source = NodeId::from_bytes([5; 16]);
    let result = engine.push_remote(source, 0, vec![0_u8; MAX_OPUS_PACKET_BYTES + 1], 0);
    assert!(result.is_err());

    let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
    for tick in 0..10_u64 {
        engine.render_playback(tick * 20, &mut output).unwrap();
    }
    assert_eq!(engine.stats().decoded_frames, 0);
    assert!(output.iter().all(|sample| *sample == 0.0));
}
```

- [ ] **Paso 2: Ejecutar los tests del motor y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_engine`

Esperado: FALLA al compilar porque `jumpvoice_core::audio::engine` no existe.

- [ ] **Paso 3: Implementar `AudioEngine`**

Agregar `pub mod engine;` a `core/src/audio/mod.rs`.

Crear `core/src/audio/engine.rs`:

```rust
use std::collections::BTreeMap;

use crate::audio::dsp::AudioChain;
use crate::audio::jitter::{JitterAction, JitterBuffer};
use crate::audio::mixer::Mixer;
use crate::audio::opus::{EncodedFrame, OpusDecoder, OpusEncoder};
use crate::audio::settings::AudioSettings;
use crate::audio::{AudioError, NNNOISELESS_FRAME_SAMPLES, OPUS_FRAME_SAMPLES};
use crate::ids::NodeId;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct EngineStats {
    pub plc_frames: u64,
    pub fec_frames: u64,
    pub decoded_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub active_sources: u32,
    pub max_jitter_ms: u32,
    pub max_target_ms: u32,
    pub decode_errors: u64,
    pub mic_frames_encoded: u64,
    pub playback_frames_rendered: u64,
}

struct SourceState {
    jitter: JitterBuffer,
    decoder: OpusDecoder,
}

pub struct AudioEngine {
    settings: AudioSettings,
    mic_chain: AudioChain,
    playback_chain: AudioChain,
    encoder: OpusEncoder,
    mic_input: Vec<f32>,
    mic_processed: Vec<f32>,
    mixer: Mixer,
    sources: BTreeMap<NodeId, SourceState>,
    decode_errors: u64,
    mic_frames_encoded: u64,
    playback_frames_rendered: u64,
}

impl AudioEngine {
    pub fn new(settings: AudioSettings) -> Result<Self, AudioError> {
        settings.validate()?;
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
        })
    }

    pub fn update_settings(&mut self, settings: AudioSettings) -> Result<(), AudioError> {
        settings.validate()?;
        let next_seq = self.encoder.next_sequence();
        let mut encoder = OpusEncoder::new(&settings.effective_encoder_config())?;
        encoder.set_next_sequence(next_seq);
        let jitter_config = settings.effective_jitter_config();
        for state in self.sources.values_mut() {
            state.jitter.reconfigure(jitter_config);
        }
        self.mic_chain = AudioChain::new(&settings.mic_chain);
        self.playback_chain = AudioChain::new(&settings.playback_chain);
        self.encoder = encoder;
        self.settings = settings;
        Ok(())
    }

    pub fn push_mic(
        &mut self,
        samples_48k: &[f32],
        out: &mut Vec<EncodedFrame>,
    ) -> Result<(), AudioError> {
        for &sample in samples_48k {
            self.mic_input.push(sample);
            if self.mic_input.len() == NNNOISELESS_FRAME_SAMPLES {
                let mut chunk: [f32; NNNOISELESS_FRAME_SAMPLES] = self.mic_input[..]
                    .try_into()
                    .map_err(|_| AudioError::InvalidBlockLength)?;
                self.mic_input.clear();
                self.mic_chain.process(&mut chunk)?;
                self.mic_processed.extend_from_slice(&chunk);
                if self.mic_processed.len() == OPUS_FRAME_SAMPLES {
                    let frame: [f32; OPUS_FRAME_SAMPLES] = self.mic_processed[..]
                        .try_into()
                        .map_err(|_| AudioError::InvalidBlockLength)?;
                    self.mic_processed.clear();
                    let encoded = self.encoder.encode_frame(&frame)?;
                    self.mic_frames_encoded += 1;
                    out.push(encoded);
                }
            }
        }
        Ok(())
    }

    pub fn push_remote(
        &mut self,
        source: NodeId,
        seq: u64,
        payload: Vec<u8>,
        now_ms: u64,
    ) -> Result<(), AudioError> {
        if !self.sources.contains_key(&source) {
            let decoder = OpusDecoder::new()?;
            let jitter = JitterBuffer::new(self.settings.effective_jitter_config());
            self.sources.insert(source, SourceState { jitter, decoder });
        }
        let Some(state) = self.sources.get_mut(&source) else {
            return Err(AudioError::WorkerStopped);
        };
        state.jitter.push(seq, payload, now_ms)
    }

    pub fn render_playback(
        &mut self,
        now_ms: u64,
        output: &mut [f32; OPUS_FRAME_SAMPLES],
    ) -> Result<(), AudioError> {
        let mut frames: Vec<[f32; OPUS_FRAME_SAMPLES]> = Vec::with_capacity(self.sources.len());
        let mut decode_errors = self.decode_errors;
        for state in self.sources.values_mut() {
            match state.jitter.next_action(now_ms) {
                JitterAction::Silence => {}
                JitterAction::Packet(payload) => match state.decoder.decode(&payload) {
                    Ok(frame) => frames.push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            frames.push(frame);
                        }
                    }
                },
                JitterAction::Fec(payload) => match state.decoder.decode_fec(&payload) {
                    Ok(frame) => frames.push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            frames.push(frame);
                        }
                    }
                },
                JitterAction::Conceal => {
                    if let Ok(frame) = state.decoder.conceal_plc() {
                        frames.push(frame);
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

    pub fn stats(&self) -> EngineStats {
        let mut plc_frames = 0;
        let mut fec_frames = 0;
        let mut decoded_frames = 0;
        let mut late_packets = 0;
        let mut duplicate_packets = 0;
        let mut active_sources = 0;
        let mut max_jitter_ms = 0;
        let mut max_target_ms = 0;
        for state in self.sources.values() {
            let jitter = state.jitter.stats();
            plc_frames += jitter.concealed_frames;
            fec_frames += jitter.fec_frames;
            decoded_frames += jitter.decoded_frames;
            late_packets += jitter.late_packets;
            duplicate_packets += jitter.duplicate_packets;
            if jitter.active {
                active_sources += 1;
            }
            max_jitter_ms = max_jitter_ms.max(jitter.jitter_ms);
            max_target_ms = max_target_ms.max(jitter.target_ms);
        }
        EngineStats {
            plc_frames,
            fec_frames,
            decoded_frames,
            late_packets,
            duplicate_packets,
            active_sources,
            max_jitter_ms,
            max_target_ms,
            decode_errors: self.decode_errors,
            mic_frames_encoded: self.mic_frames_encoded,
            playback_frames_rendered: self.playback_frames_rendered,
        }
    }
}
```

- [ ] **Paso 4: Formatear, ejecutar los tests del motor y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_engine
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 4 tests de `audio_engine`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 6**

```bash
git add core/src/audio/mod.rs core/src/audio/engine.rs core/tests/audio_engine.rs
git commit -m "feat(audio): add portable audio engine with loopback coverage"
```

---

### Tarea 7: E/S de dispositivo con `cpal` y runtime en hilo trabajador

**Archivos:**
- Modificar: `core/src/audio/mod.rs` (agregar `pub mod device;` y `pub mod runtime;`)
- Crear: `core/src/audio/device.rs`
- Crear: `core/src/audio/runtime.rs`
- Crear: `core/tests/audio_device.rs`

**Interfaces:**
- Consume: `AudioEngine`/`EngineStats` de la Tarea 6, `Resampler` de la Tarea 3, `EncodedFrame` de la Tarea 4, `AudioSettings`/`AudioError` de la Tarea 1 y `NodeId`.
- Produce: `DeviceCapabilities`, `DeviceStreamInfo`, `DeviceStats`, `DeviceStreams::open(&AudioSettings)` y `DeviceStreams::play()` (los streams `cpal` no se inician hasta `play`), `device_buffer_frames(sample_rate, buffer_ms, SupportedBufferSize) -> Result<u32, AudioError>`, `query_device_capabilities() -> Result<DeviceCapabilities, AudioError>`, `AudioRuntime::{new(AudioSettings), start(), stop(), is_running(), update_settings(AudioSettings), push_remote(NodeId, u64, Vec<u8>), drain_encoded(), stats() -> AudioStatsSnapshot, device_failed()}`. Los callbacks de `cpal` solo copian muestras con anillos SPSC `rtrb` y contadores atómicos; el hilo trabajador remuestrea los bordes, ejecuta el motor y llena el anillo de reproducción con un colchón de `device_buffer_ms + 5 ms` (mínimo 10 ms). Cambiar `device_buffer_ms` con el runtime activo devuelve error explícito para reabrir el stream; los demás ajustes se aplican en vivo.

- [ ] **Paso 1: Escribir los tests de configuración de dispositivo y runtime que fallan**

Crear `core/tests/audio_device.rs`:

```rust
#![forbid(unsafe_code)]

use cpal::SupportedBufferSize;
use jumpvoice_core::audio::device::device_buffer_frames;
use jumpvoice_core::audio::runtime::AudioRuntime;
use jumpvoice_core::audio::settings::AudioSettings;
use jumpvoice_core::audio::AudioError;
use jumpvoice_core::ids::NodeId;

#[test]
fn device_buffer_frames_clamps_to_platform_range() {
    let range = SupportedBufferSize::Range {
        min: 480,
        max: 960,
    };
    assert_eq!(device_buffer_frames(48_000, 20, range).unwrap(), 960);
    assert_eq!(device_buffer_frames(48_000, 5, range).unwrap(), 480);
    assert_eq!(
        device_buffer_frames(16_000, 20, SupportedBufferSize::Unknown).unwrap(),
        320
    );
    assert!(device_buffer_frames(0, 20, SupportedBufferSize::Unknown).is_err());
    assert!(device_buffer_frames(
        48_000,
        20,
        SupportedBufferSize::Range {
            min: 960,
            max: 480
        }
    )
    .is_err());
}

#[test]
fn runtime_requires_valid_settings_and_rejects_remote_audio_while_stopped() {
    let mut invalid = AudioSettings::default();
    invalid.device_buffer_ms = 1;
    assert!(matches!(
        AudioRuntime::new(invalid),
        Err(AudioError::InvalidSettings(_))
    ));

    let mut runtime = AudioRuntime::new(AudioSettings::default()).unwrap();
    assert!(!runtime.is_running());
    assert!(!runtime.device_failed());
    assert!(matches!(
        runtime.push_remote(NodeId::from_bytes([1; 16]), 0, vec![1, 2, 3]),
        Err(AudioError::NotRunning)
    ));
    assert!(runtime.drain_encoded().is_empty());
    let stats = runtime.stats();
    assert_eq!(stats.active_sources, 0);
    assert_eq!(stats.underruns, 0);

    let mut updated = AudioSettings::default();
    updated.extra_latency_ms = 40;
    runtime.update_settings(updated).unwrap();

    let mut invalid = AudioSettings::default();
    invalid.extra_latency_ms = 201;
    assert!(runtime.update_settings(invalid).is_err());
}
```

- [ ] **Paso 2: Ejecutar los tests de dispositivo/runtime y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-core --test audio_device`

Esperado: FALLA al compilar porque `jumpvoice_core::audio::device` y `jumpvoice_core::audio::runtime` no existen.

- [ ] **Paso 3: Implementar `device.rs` y `runtime.rs`**

Agregar `pub mod device;` y `pub mod runtime;` a `core/src/audio/mod.rs`.

Crear `core/src/audio/device.rs`:

```rust
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{
    BufferSize, FromSample, Sample, SampleFormat, SizedSample, Stream, StreamConfig,
    SupportedBufferSize,
};

use crate::audio::settings::AudioSettings;
use crate::audio::{
    AudioError, MAX_DEVICE_BUFFER_MS, MIN_DEVICE_BUFFER_MS,
};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DeviceCapabilities {
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub input_channels: u16,
    pub output_channels: u16,
    pub min_buffer_ms: u32,
    pub max_buffer_ms: u32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DeviceStreamInfo {
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub input_channels: u16,
    pub output_channels: u16,
}

#[derive(Debug, Default)]
pub struct DeviceStats {
    pub capture_overruns: AtomicU64,
    pub playback_underruns: AtomicU64,
    pub playback_underrun_frames: AtomicU64,
    pub stream_errors: AtomicU64,
}

pub struct DeviceStreams {
    pub input: Stream,
    pub output: Stream,
    pub capture: rtrb::Consumer<f32>,
    pub playback: rtrb::Producer<f32>,
    pub info: DeviceStreamInfo,
    pub stats: Arc<DeviceStats>,
    pub failed: Arc<AtomicBool>,
}

impl DeviceStreams {
    pub fn open(settings: &AudioSettings) -> Result<Self, AudioError> {
        let host = cpal::default_host();
        let input_device = host
            .default_input_device()
            .ok_or_else(|| AudioError::Device("no default input device".to_string()))?;
        let output_device = host
            .default_output_device()
            .ok_or_else(|| AudioError::Device("no default output device".to_string()))?;
        let input_default = input_device.default_input_config().map_err(device_error)?;
        let output_default = output_device.default_output_config().map_err(device_error)?;

        let input_rate = input_default.sample_rate();
        let output_rate = output_default.sample_rate();
        let input_channels = input_default.channels();
        let output_channels = output_default.channels();
        let input_frames = device_buffer_frames(
            input_rate,
            settings.device_buffer_ms,
            *input_default.buffer_size(),
        )?;
        let output_frames = device_buffer_frames(
            output_rate,
            settings.device_buffer_ms,
            *output_default.buffer_size(),
        )?;
        let input_config = StreamConfig {
            channels: input_channels,
            sample_rate: input_rate,
            buffer_size: BufferSize::Fixed(input_frames),
        };
        let output_config = StreamConfig {
            channels: output_channels,
            sample_rate: output_rate,
            buffer_size: BufferSize::Fixed(output_frames),
        };

        let stats = Arc::new(DeviceStats::default());
        let failed = Arc::new(AtomicBool::new(false));
        let (capture_producer, capture_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(input_rate));
        let (playback_producer, playback_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(output_rate));

        let input = match input_default.sample_format() {
            SampleFormat::F32 => build_input_stream::<f32>(
                &input_device,
                input_config,
                input_channels,
                capture_producer,
                stats.clone(),
                failed.clone(),
            )?,
            SampleFormat::I16 => build_input_stream::<i16>(
                &input_device,
                input_config,
                input_channels,
                capture_producer,
                stats.clone(),
                failed.clone(),
            )?,
            other => {
                return Err(AudioError::UnsupportedConfig(format!(
                    "unsupported input sample format: {other:?}"
                )))
            }
        };
        let output = match output_default.sample_format() {
            SampleFormat::F32 => build_output_stream::<f32>(
                &output_device,
                output_config,
                output_channels,
                playback_consumer,
                stats.clone(),
                failed.clone(),
            )?,
            SampleFormat::I16 => build_output_stream::<i16>(
                &output_device,
                output_config,
                output_channels,
                playback_consumer,
                stats.clone(),
                failed.clone(),
            )?,
            other => {
                return Err(AudioError::UnsupportedConfig(format!(
                    "unsupported output sample format: {other:?}"
                )))
            }
        };

        Ok(Self {
            info: DeviceStreamInfo {
                input_sample_rate_hz: input_rate,
                output_sample_rate_hz: output_rate,
                input_channels,
                output_channels,
            },
            input,
            output,
            capture: capture_consumer,
            playback: playback_producer,
            stats,
            failed,
        })
    }

    pub fn play(&self) -> Result<(), AudioError> {
        self.input.play().map_err(device_error)?;
        self.output.play().map_err(device_error)
    }
}

pub fn device_buffer_frames(
    sample_rate: u32,
    buffer_ms: u32,
    supported: SupportedBufferSize,
) -> Result<u32, AudioError> {
    if sample_rate == 0 || buffer_ms == 0 {
        return Err(AudioError::UnsupportedConfig(
            "invalid device buffer".to_string(),
        ));
    }
    let requested = ((sample_rate as u64 * buffer_ms as u64) / 1000).max(1);
    let frames = match supported {
        SupportedBufferSize::Range { min, max } => {
            if max == 0 || min > max {
                return Err(AudioError::UnsupportedConfig(
                    "invalid platform buffer range".to_string(),
                ));
            }
            requested.clamp((min as u64).max(1), max as u64)
        }
        SupportedBufferSize::Unknown => requested,
    };
    u32::try_from(frames)
        .map_err(|_| AudioError::UnsupportedConfig("device buffer is too large".to_string()))
}

pub fn query_device_capabilities() -> Result<DeviceCapabilities, AudioError> {
    let host = cpal::default_host();
    let input_device = host
        .default_input_device()
        .ok_or_else(|| AudioError::Device("no default input device".to_string()))?;
    let output_device = host
        .default_output_device()
        .ok_or_else(|| AudioError::Device("no default output device".to_string()))?;
    let input_default = input_device.default_input_config().map_err(device_error)?;
    let output_default = output_device.default_output_config().map_err(device_error)?;
    let input_rate = input_default.sample_rate();
    let output_rate = output_default.sample_rate();
    let (input_min, input_max) =
        buffer_range_ms(input_rate, *input_default.buffer_size());
    let (output_min, output_max) =
        buffer_range_ms(output_rate, *output_default.buffer_size());
    let min_buffer_ms = input_min
        .max(output_min)
        .clamp(MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS);
    let max_buffer_ms = input_max
        .min(output_max)
        .clamp(min_buffer_ms, MAX_DEVICE_BUFFER_MS);
    Ok(DeviceCapabilities {
        input_sample_rate_hz: input_rate,
        output_sample_rate_hz: output_rate,
        input_channels: input_default.channels(),
        output_channels: output_default.channels(),
        min_buffer_ms,
        max_buffer_ms,
    })
}

pub(crate) fn ring_capacity(sample_rate: u32) -> usize {
    (sample_rate as usize).saturating_mul(2).max(4096)
}

fn buffer_range_ms(rate: u32, supported: SupportedBufferSize) -> (u32, u32) {
    match supported {
        SupportedBufferSize::Range { min, max } if rate > 0 && max > 0 => {
            let raw_min = ((min as u64 * 1000) / rate as u64) as u32;
            let raw_max = ((max as u64 * 1000) / rate as u64) as u32;
            let min_ms = raw_min.clamp(MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS);
            let max_ms = raw_max.clamp(min_ms, MAX_DEVICE_BUFFER_MS);
            (min_ms, max_ms)
        }
        _ => (MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS),
    }
}

fn device_error(error: cpal::Error) -> AudioError {
    AudioError::Device(error.to_string())
}

fn build_input_stream<T>(
    device: &cpal::Device,
    config: StreamConfig,
    channels: u16,
    mut producer: rtrb::Producer<f32>,
    stats: Arc<DeviceStats>,
    failed: Arc<AtomicBool>,
) -> Result<Stream, AudioError>
where
    T: SizedSample,
    f32: FromSample<T>,
{
    let callback_stats = stats.clone();
    let error_stats = stats;
    let error_failed = failed;
    device
        .build_input_stream::<T, _, _>(
            config,
            move |data: &[T], _: &cpal::InputCallbackInfo| {
                let channel_count = channels as usize;
                if channel_count == 0 {
                    return;
                }
                let mut overruns = 0_u64;
                for frame in data.chunks_exact(channel_count) {
                    let mut sum = 0.0_f32;
                    for sample in frame {
                        sum += (*sample).to_sample::<f32>();
                    }
                    if producer.push(sum / channel_count as f32).is_err() {
                        overruns += 1;
                    }
                }
                if overruns > 0 {
                    callback_stats
                        .capture_overruns
                        .fetch_add(overruns, Ordering::Relaxed);
                }
            },
            move |_error| {
                error_stats.stream_errors.fetch_add(1, Ordering::Relaxed);
                error_failed.store(true, Ordering::Relaxed);
            },
            None,
        )
        .map_err(device_error)
}

fn build_output_stream<T>(
    device: &cpal::Device,
    config: StreamConfig,
    channels: u16,
    mut consumer: rtrb::Consumer<f32>,
    stats: Arc<DeviceStats>,
    failed: Arc<AtomicBool>,
) -> Result<Stream, AudioError>
where
    T: SizedSample + FromSample<f32>,
{
    let callback_stats = stats.clone();
    let error_stats = stats;
    let error_failed = failed;
    device
        .build_output_stream::<T, _, _>(
            config,
            move |data: &mut [T], _: &cpal::OutputCallbackInfo| {
                let channel_count = channels as usize;
                if channel_count == 0 {
                    return;
                }
                let mut missing_frames = 0_u64;
                for frame in data.chunks_exact_mut(channel_count) {
                    let sample = match consumer.pop() {
                        Ok(sample) => sample,
                        Err(_) => {
                            missing_frames += 1;
                            0.0
                        }
                    };
                    let converted = sample.to_sample::<T>();
                    for slot in frame {
                        *slot = converted;
                    }
                }
                if missing_frames > 0 {
                    callback_stats
                        .playback_underrun_frames
                        .fetch_add(missing_frames, Ordering::Relaxed);
                    callback_stats
                        .playback_underruns
                        .fetch_add(1, Ordering::Relaxed);
                }
            },
            move |_error| {
                error_stats.stream_errors.fetch_add(1, Ordering::Relaxed);
                error_failed.store(true, Ordering::Relaxed);
            },
            None,
        )
        .map_err(device_error)
}
```

Crear `core/src/audio/runtime.rs`:

```rust
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, Sender, TryRecvError};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use cpal::traits::StreamTrait;
use cpal::Stream;

use crate::audio::device::{ring_capacity, DeviceStats, DeviceStreamInfo, DeviceStreams};
use crate::audio::engine::{AudioEngine, EngineStats};
use crate::audio::opus::EncodedFrame;
use crate::audio::resample::Resampler;
use crate::audio::settings::AudioSettings;
use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE, OPUS_FRAME_SAMPLES};
use crate::ids::NodeId;

pub enum WorkerCommand {
    Remote {
        source: NodeId,
        seq: u64,
        payload: Vec<u8>,
    },
    Settings(AudioSettings),
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct AudioStatsSnapshot {
    pub underruns: u64,
    pub overruns: u64,
    pub plc_frames: u64,
    pub fec_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub active_sources: u32,
    pub max_jitter_ms: u32,
    pub max_target_ms: u32,
    pub decode_errors: u64,
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub device_failed: bool,
}

pub struct AudioRuntime {
    settings: AudioSettings,
    running: bool,
    control_tx: Option<Sender<WorkerCommand>>,
    encoded_rx: Receiver<EncodedFrame>,
    input_stream: Option<Stream>,
    output_stream: Option<Stream>,
    worker: Option<JoinHandle<()>>,
    stop: Arc<AtomicBool>,
    engine_stats: Arc<Mutex<EngineStats>>,
    device_stats: Arc<DeviceStats>,
    device_failed: Arc<AtomicBool>,
    device_info: Option<DeviceStreamInfo>,
}

impl AudioRuntime {
    pub fn new(settings: AudioSettings) -> Result<Self, AudioError> {
        settings.validate()?;
        let (_tx, rx) = mpsc::channel();
        Ok(Self {
            settings,
            running: false,
            control_tx: None,
            encoded_rx: rx,
            input_stream: None,
            output_stream: None,
            worker: None,
            stop: Arc::new(AtomicBool::new(false)),
            engine_stats: Arc::new(Mutex::new(EngineStats::default())),
            device_stats: Arc::new(DeviceStats::default()),
            device_failed: Arc::new(AtomicBool::new(false)),
            device_info: None,
        })
    }

    pub fn start(&mut self) -> Result<(), AudioError> {
        if self.is_running() {
            return Err(AudioError::AlreadyRunning);
        }
        let streams = DeviceStreams::open(&self.settings)?;
        let DeviceStreams {
            input,
            output,
            capture,
            playback,
            info,
            stats: device_stats,
            failed: device_failed,
        } = streams;
        let engine = AudioEngine::new(self.settings.clone())?;
        let (control_tx, control_rx) = mpsc::channel::<WorkerCommand>();
        let (encoded_tx, encoded_rx) = mpsc::channel::<EncodedFrame>();
        let stop = Arc::new(AtomicBool::new(false));
        let worker_stop = stop.clone();
        let primed = Arc::new(AtomicBool::new(false));
        let worker_primed = primed.clone();
        let engine_stats = Arc::new(Mutex::new(EngineStats::default()));
        let worker_stats = engine_stats.clone();
        let worker_failed = device_failed.clone();
        let cushion_ms = self.settings.device_buffer_ms.saturating_add(5).max(10);
        let playback_capacity = ring_capacity(info.output_sample_rate_hz);
        let context = WorkerContext {
            engine,
            info,
            commands: control_rx,
            encoded_tx,
            capture,
            playback,
            playback_capacity,
            cushion_ms,
            primed: worker_primed,
            stop: worker_stop,
            stats: worker_stats,
        };
        let handle = thread::Builder::new()
            .name("jumpvoice-audio".to_string())
            .spawn(move || {
                if run_worker(context).is_err() {
                    worker_failed.store(true, Ordering::Relaxed);
                }
            })
            .map_err(|error| AudioError::Device(error.to_string()))?;

        let wait_start = Instant::now();
        while !primed.load(Ordering::Acquire)
            && !device_failed.load(Ordering::Relaxed)
            && wait_start.elapsed() < Duration::from_millis(200)
            && !handle.is_finished()
        {
            thread::sleep(Duration::from_millis(1));
        }
        if device_failed.load(Ordering::Relaxed) || handle.is_finished() {
            stop.store(true, Ordering::Relaxed);
            let _ = handle.join();
            return Err(AudioError::Device(
                "audio worker failed to start".to_string(),
            ));
        }
        let play_result = input
            .play()
            .and_then(|_| output.play())
            .map_err(device_error);
        if let Err(error) = play_result {
            stop.store(true, Ordering::Relaxed);
            let _ = handle.join();
            return Err(error);
        }
        self.running = true;
        self.control_tx = Some(control_tx);
        self.encoded_rx = encoded_rx;
        self.input_stream = Some(input);
        self.output_stream = Some(output);
        self.worker = Some(handle);
        self.stop = stop;
        self.engine_stats = engine_stats;
        self.device_stats = device_stats;
        self.device_failed = device_failed;
        self.device_info = Some(info);
        Ok(())
    }

    pub fn stop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        self.control_tx = None;
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
        self.input_stream = None;
        self.output_stream = None;
        self.running = false;
        self.device_info = None;
    }

    pub fn is_running(&self) -> bool {
        self.running
            && self
                .worker
                .as_ref()
                .is_some_and(|handle| !handle.is_finished())
    }

    pub fn update_settings(&mut self, settings: AudioSettings) -> Result<(), AudioError> {
        settings.validate()?;
        if self.is_running() {
            if settings.device_buffer_ms != self.settings.device_buffer_ms {
                return Err(AudioError::UnsupportedConfig(
                    "restart audio to change the device buffer".to_string(),
                ));
            }
            let control_tx = self.control_tx.as_ref().ok_or(AudioError::NotRunning)?;
            control_tx
                .send(WorkerCommand::Settings(settings.clone()))
                .map_err(|_| AudioError::WorkerStopped)?;
        }
        self.settings = settings;
        Ok(())
    }

    pub fn push_remote(&self, source: NodeId, seq: u64, payload: Vec<u8>) -> Result<(), AudioError> {
        if !self.is_running() {
            return Err(AudioError::NotRunning);
        }
        let control_tx = self.control_tx.as_ref().ok_or(AudioError::NotRunning)?;
        control_tx
            .send(WorkerCommand::Remote {
                source,
                seq,
                payload,
            })
            .map_err(|_| AudioError::WorkerStopped)
    }

    pub fn drain_encoded(&mut self) -> Vec<EncodedFrame> {
        let mut frames = Vec::new();
        while let Ok(frame) = self.encoded_rx.try_recv() {
            frames.push(frame);
        }
        frames
    }

    pub fn stats(&self) -> AudioStatsSnapshot {
        let engine = self
            .engine_stats
            .lock()
            .map(|guard| *guard)
            .unwrap_or_default();
        let info = self.device_info.unwrap_or_default();
        AudioStatsSnapshot {
            underruns: self.device_stats.playback_underruns.load(Ordering::Relaxed),
            overruns: self.device_stats.capture_overruns.load(Ordering::Relaxed),
            plc_frames: engine.plc_frames,
            fec_frames: engine.fec_frames,
            late_packets: engine.late_packets,
            duplicate_packets: engine.duplicate_packets,
            active_sources: engine.active_sources,
            max_jitter_ms: engine.max_jitter_ms,
            max_target_ms: engine.max_target_ms,
            decode_errors: engine.decode_errors,
            input_sample_rate_hz: info.input_sample_rate_hz,
            output_sample_rate_hz: info.output_sample_rate_hz,
            device_failed: self.device_failed.load(Ordering::Relaxed),
        }
    }

    pub fn device_failed(&self) -> bool {
        self.device_failed.load(Ordering::Relaxed)
    }
}

impl Drop for AudioRuntime {
    fn drop(&mut self) {
        self.stop();
    }
}

fn device_error(error: cpal::Error) -> AudioError {
    AudioError::Device(error.to_string())
}

struct WorkerContext {
    engine: AudioEngine,
    info: DeviceStreamInfo,
    commands: Receiver<WorkerCommand>,
    encoded_tx: Sender<EncodedFrame>,
    capture: rtrb::Consumer<f32>,
    playback: rtrb::Producer<f32>,
    playback_capacity: usize,
    cushion_ms: u32,
    primed: Arc<AtomicBool>,
    stop: Arc<AtomicBool>,
    stats: Arc<Mutex<EngineStats>>,
}

fn run_worker(mut context: WorkerContext) -> Result<(), AudioError> {
    let mut capture_resampler = Resampler::new(
        context.info.input_sample_rate_hz,
        INTERNAL_SAMPLE_RATE,
    )?;
    let mut playback_resampler = Resampler::new(
        INTERNAL_SAMPLE_RATE,
        context.info.output_sample_rate_hz,
    )?;
    let cushion_samples = (((context.info.output_sample_rate_hz as u64)
        * context.cushion_ms as u64)
        / 1000)
        .max(1) as usize;
    let mut captured = Vec::with_capacity(4096);
    let mut resampled = Vec::with_capacity(4096);
    let mut encoded = Vec::with_capacity(4);
    let mut rendered = [0.0_f32; OPUS_FRAME_SAMPLES];
    let mut device_out = Vec::with_capacity(4096);
    let start = Instant::now();

    loop {
        if context.stop.load(Ordering::Relaxed) {
            break;
        }
        let now_ms = start.elapsed().as_millis() as u64;
        loop {
            match context.commands.try_recv() {
                Ok(WorkerCommand::Remote {
                    source,
                    seq,
                    payload,
                }) => {
                    let _ = context.engine.push_remote(source, seq, payload, now_ms);
                }
                Ok(WorkerCommand::Settings(settings)) => {
                    context.engine.update_settings(settings)?;
                }
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => {
                    context.stop.store(true, Ordering::Relaxed);
                    break;
                }
            }
        }

        captured.clear();
        while let Ok(sample) = context.capture.pop() {
            captured.push(sample);
        }
        if !captured.is_empty() {
            capture_resampler.process(&captured, &mut resampled);
            encoded.clear();
            context.engine.push_mic(&resampled, &mut encoded)?;
            for frame in encoded.drain(..) {
                let _ = context.encoded_tx.send(frame);
            }
        }

        for _ in 16 {
            let buffered = context
                .playback_capacity
                .saturating_sub(context.playback.slots());
            if buffered >= cushion_samples {
                break;
            }
            context.engine.render_playback(now_ms, &mut rendered)?;
            playback_resampler.process(&rendered, &mut device_out);
            let mut pushed_all = true;
            for &sample in &device_out {
                if context.playback.push(sample).is_err() {
                    pushed_all = false;
                    break;
                }
            }
            if !pushed_all {
                break;
            }
        }
        if !context.primed.load(Ordering::Relaxed) {
            let buffered = context
                .playback_capacity
                .saturating_sub(context.playback.slots());
            if buffered >= cushion_samples {
                context.primed.store(true, Ordering::Release);
            }
        }
        if let Ok(mut guard) = context.stats.lock() {
            *guard = context.engine.stats();
        }
        thread::sleep(Duration::from_millis(5));
    }
    Ok(())
}
```

> Nota de implementación: el límite `16` del bucle de reproducción equivale a 320 ms de audio por iteración; con un búfer máximo de 100 ms + 5 ms de colchón alcanza y evita bucles largos si el anillo está lleno. La espera de `5 ms` del hilo trabajador es un compromiso de v1; los callbacks de `cpal` no duermen ni asignan memoria.

- [ ] **Paso 4: Formatear, ejecutar los tests de dispositivo/runtime y lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test audio_device
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: pasan 2 tests de `audio_device`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 7**

```bash
git add core/src/audio/mod.rs core/src/audio/device.rs core/src/audio/runtime.rs core/tests/audio_device.rs
git commit -m "feat(audio): add safe cpal device layer and runtime worker"
```

---

### Tarea 8: Interfaces UniFFI de audio en `bindings/` y build Android

**Archivos:**
- Modificar: `bindings/src/lib.rs`
- Crear: `bindings/src/audio.rs`
- Crear: `bindings/tests/audio_api.rs`
- Modificar: `scripts/build-android.sh`
- Modificar: `.github/workflows/ci.yml`

**Interfaces:**
- Consume: `jumpvoice_core::audio::{device, runtime, settings}` de las Tareas 1–7 y `NodeId`.
- Produce: enum UniFFI `AudioPreset`; registros `AudioSettings`, `ChainParams`, `GainParams`, `NoiseSuppressionParams`, `GateParams`, `EqBand`, `EqParams`, `CompressorParams`, `LimiterParams`, `DeviceCapabilities`, `EncodedAudio`, `AudioStats`; funciones `default_audio_settings()`, `validate_audio_settings(AudioSettings)`; objeto `AudioEngineHandle { new(AudioSettings), start(), stop(), is_running(), update_settings(AudioSettings), push_remote_audio(source_id: String, seq: u64, payload: Vec<u8>), take_encoded_audio() -> Vec<EncodedAudio>, stats() -> AudioStats, device_capabilities() -> DeviceCapabilities }`; variante `FfiError::Audio { reason }`. Sin Kotlin, Compose, UI ni lógica de sesión: este plan solo expone las interfaces que consumirá el plan de sesión Android.

- [ ] **Paso 1: Escribir los tests de la API UniFFI que fallan**

Crear `bindings/tests/audio_api.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_bindings::audio::{
    default_audio_settings, validate_audio_settings, AudioEngineHandle, AudioPreset,
};
use jumpvoice_bindings::FfiError;

#[test]
fn default_audio_settings_match_the_core_defaults() {
    let settings = default_audio_settings();
    assert_eq!(settings.preset, AudioPreset::Balanced);
    assert_eq!(settings.device_buffer_ms, 20);
    assert_eq!(settings.extra_latency_ms, 0);
    assert!(!settings.playback_chain.noise_suppression.enabled);
    assert!(!settings.playback_chain.gate.enabled);
    assert!(settings.playback_chain.limiter.enabled);
    validate_audio_settings(settings).unwrap();
}

#[test]
fn invalid_audio_settings_are_rejected() {
    let mut settings = default_audio_settings();
    settings.device_buffer_ms = 1;
    assert!(matches!(
        validate_audio_settings(settings),
        Err(FfiError::Audio { .. })
    ));

    let mut settings = default_audio_settings();
    settings.extra_latency_ms = 201;
    assert!(validate_audio_settings(settings).is_err());
}

#[test]
fn engine_handle_validates_source_ids_and_requires_running() {
    let handle = AudioEngineHandle::new(default_audio_settings()).unwrap();
    assert!(!handle.is_running());
    let error = handle
        .push_remote_audio("not-a-node-id".to_string(), 0, vec![1, 2, 3])
        .unwrap_err();
    assert!(error.to_string().contains("source id"));
    let error = handle
        .push_remote_audio("01010101010101010101010101010101".to_string(), 0, vec![1, 2, 3])
        .unwrap_err();
    assert!(error.to_string().contains("not running"));
    assert!(handle.take_encoded_audio().is_empty());
    assert_eq!(handle.stats().active_sources, 0);
}
```

- [ ] **Paso 2: Ejecutar los tests de bindings y verificar que fallan**

Ejecutar: `cargo test -p jumpvoice-bindings --test audio_api`

Esperado: FALLA al compilar porque `jumpvoice_bindings::audio` no existe.

- [ ] **Paso 3: Implementar los registros, conversiones y handle UniFFI**

Modificar `bindings/src/lib.rs` para declarar `pub mod audio;` debajo de `uniffi::setup_scaffolding!();`, agregar la variante `Audio { reason: String }` a `FfiError` y su brazo en `Display` (`write!(f, "audio error: {reason}")`).

Crear `bindings/src/audio.rs`:

```rust
use std::sync::{Arc, Mutex, MutexGuard};

use jumpvoice_core::audio::device::{
    query_device_capabilities, DeviceCapabilities as CoreDeviceCapabilities,
};
use jumpvoice_core::audio::runtime::{AudioRuntime, AudioStatsSnapshot};
use jumpvoice_core::audio::settings as core_settings;
use jumpvoice_core::ids::NodeId;

use crate::FfiError;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum AudioPreset {
    Latency,
    Balanced,
    Quality,
}

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct GainParams {
    pub gain_db: f32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct NoiseSuppressionParams {
    pub enabled: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct GateParams {
    pub enabled: bool,
    pub threshold_db: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
}

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct EqBand {
    pub frequency_hz: f32,
    pub q: f32,
    pub gain_db: f32,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct EqParams {
    pub enabled: bool,
    pub bands: Vec<EqBand>,
}

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct CompressorParams {
    pub enabled: bool,
    pub threshold_db: f32,
    pub ratio: f32,
    pub attack_ms: f32,
    pub release_ms: f32,
    pub makeup_db: f32,
}

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct LimiterParams {
    pub enabled: bool,
    pub ceiling_db: f32,
    pub release_ms: f32,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct ChainParams {
    pub gain: GainParams,
    pub noise_suppression: NoiseSuppressionParams,
    pub gate: GateParams,
    pub eq: EqParams,
    pub compressor: CompressorParams,
    pub limiter: LimiterParams,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct AudioSettings {
    pub preset: AudioPreset,
    pub device_buffer_ms: u32,
    pub extra_latency_ms: u32,
    pub mic_chain: ChainParams,
    pub playback_chain: ChainParams,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Record)]
pub struct DeviceCapabilities {
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub input_channels: u16,
    pub output_channels: u16,
    pub min_buffer_ms: u32,
    pub max_buffer_ms: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct EncodedAudio {
    pub seq: u64,
    pub payload: Vec<u8>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Record)]
pub struct AudioStats {
    pub underruns: u64,
    pub overruns: u64,
    pub plc_frames: u64,
    pub fec_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub active_sources: u32,
    pub max_jitter_ms: u32,
    pub max_target_ms: u32,
    pub decode_errors: u64,
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub device_failed: bool,
}

#[uniffi::export]
pub fn default_audio_settings() -> AudioSettings {
    core_settings::AudioSettings::default().into()
}

#[uniffi::export]
pub fn validate_audio_settings(settings: AudioSettings) -> Result<(), FfiError> {
    core_settings::AudioSettings::try_from(settings).map(|_| ())
}

#[derive(uniffi::Object)]
pub struct AudioEngineHandle {
    inner: Mutex<AudioRuntime>,
}

#[uniffi::export]
impl AudioEngineHandle {
    #[uniffi::constructor]
    pub fn new(settings: AudioSettings) -> Result<Arc<Self>, FfiError> {
        let settings = core_settings::AudioSettings::try_from(settings)?;
        let runtime = AudioRuntime::new(settings).map_err(audio_error)?;
        Ok(Arc::new(Self {
            inner: Mutex::new(runtime),
        }))
    }

    pub fn start(&self) -> Result<(), FfiError> {
        self.lock()?.start().map_err(audio_error)
    }

    pub fn stop(&self) -> Result<(), FfiError> {
        self.lock()?.stop();
        Ok(())
    }

    pub fn is_running(&self) -> bool {
        self.lock().map(|runtime| runtime.is_running()).unwrap_or(false)
    }

    pub fn update_settings(&self, settings: AudioSettings) -> Result<(), FfiError> {
        let settings = core_settings::AudioSettings::try_from(settings)?;
        self.lock()?.update_settings(settings).map_err(audio_error)
    }

    pub fn push_remote_audio(
        &self,
        source_id: String,
        seq: u64,
        payload: Vec<u8>,
    ) -> Result<(), FfiError> {
        let source = parse_node_id(&source_id).ok_or_else(|| FfiError::Audio {
            reason: "invalid source id".to_string(),
        })?;
        self.lock()?
            .push_remote(source, seq, payload)
            .map_err(audio_error)
    }

    pub fn take_encoded_audio(&self) -> Vec<EncodedAudio> {
        match self.lock() {
            Ok(mut runtime) => runtime
                .drain_encoded()
                .into_iter()
                .map(|frame| EncodedAudio {
                    seq: frame.seq,
                    payload: frame.payload,
                })
                .collect(),
            Err(_) => Vec::new(),
        }
    }

    pub fn stats(&self) -> AudioStats {
        match self.lock() {
            Ok(runtime) => runtime.stats().into(),
            Err(_) => AudioStats::default(),
        }
    }

    pub fn device_capabilities(&self) -> Result<DeviceCapabilities, FfiError> {
        query_device_capabilities()
            .map(DeviceCapabilities::from)
            .map_err(audio_error)
    }
}

impl AudioEngineHandle {
    fn lock(&self) -> Result<MutexGuard<'_, AudioRuntime>, FfiError> {
        self.inner.lock().map_err(|_| FfiError::Audio {
            reason: "audio engine lock poisoned".to_string(),
        })
    }
}
```

Agregar en el mismo archivo las conversiones y helper de ID hexadecimal:

```rust
fn audio_error(error: jumpvoice_core::audio::AudioError) -> FfiError {
    FfiError::Audio {
        reason: error.to_string(),
    }
}

fn parse_node_id(value: &str) -> Option<NodeId> {
    if value.len() != 32 {
        return None;
    }
    let mut bytes = [0_u8; 16];
    for (index, chunk) in value.as_bytes().chunks_exact(2).enumerate() {
        let high = hex_value(chunk[0])?;
        let low = hex_value(chunk[1])?;
        bytes[index] = (high << 4) | low;
    }
    Some(NodeId::from_bytes(bytes))
}

fn hex_value(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

impl From<AudioPreset> for core_settings::AudioPreset {
    fn from(value: AudioPreset) -> Self {
        match value {
            AudioPreset::Latency => Self::Latency,
            AudioPreset::Balanced => Self::Balanced,
            AudioPreset::Quality => Self::Quality,
        }
    }
}

impl From<core_settings::AudioPreset> for AudioPreset {
    fn from(value: core_settings::AudioPreset) -> Self {
        match value {
            core_settings::AudioPreset::Latency => Self::Latency,
            core_settings::AudioPreset::Balanced => Self::Balanced,
            core_settings::AudioPreset::Quality => Self::Quality,
        }
    }
}

impl From<GainParams> for core_settings::GainParams {
    fn from(value: GainParams) -> Self {
        Self { gain_db: value.gain_db }
    }
}

impl From<core_settings::GainParams> for GainParams {
    fn from(value: core_settings::GainParams) -> Self {
        Self { gain_db: value.gain_db }
    }
}

impl From<NoiseSuppressionParams> for core_settings::NoiseSuppressionParams {
    fn from(value: NoiseSuppressionParams) -> Self {
        Self { enabled: value.enabled }
    }
}

impl From<core_settings::NoiseSuppressionParams> for NoiseSuppressionParams {
    fn from(value: core_settings::NoiseSuppressionParams) -> Self {
        Self { enabled: value.enabled }
    }
}

impl From<GateParams> for core_settings::GateParams {
    fn from(value: GateParams) -> Self {
        Self {
            enabled: value.enabled,
            threshold_db: value.threshold_db,
            attack_ms: value.attack_ms,
            release_ms: value.release_ms,
        }
    }
}

impl From<core_settings::GateParams> for GateParams {
    fn from(value: core_settings::GateParams) -> Self {
        Self {
            enabled: value.enabled,
            threshold_db: value.threshold_db,
            attack_ms: value.attack_ms,
            release_ms: value.release_ms,
        }
    }
}

impl From<EqBand> for core_settings::EqBand {
    fn from(value: EqBand) -> Self {
        Self {
            frequency_hz: value.frequency_hz,
            q: value.q,
            gain_db: value.gain_db,
        }
    }
}

impl From<core_settings::EqBand> for EqBand {
    fn from(value: core_settings::EqBand) -> Self {
        Self {
            frequency_hz: value.frequency_hz,
            q: value.q,
            gain_db: value.gain_db,
        }
    }
}

impl From<EqParams> for core_settings::EqParams {
    fn from(value: EqParams) -> Self {
        Self {
            enabled: value.enabled,
            bands: value.bands.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<core_settings::EqParams> for EqParams {
    fn from(value: core_settings::EqParams) -> Self {
        Self {
            enabled: value.enabled,
            bands: value.bands.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<CompressorParams> for core_settings::CompressorParams {
    fn from(value: CompressorParams) -> Self {
        Self {
            enabled: value.enabled,
            threshold_db: value.threshold_db,
            ratio: value.ratio,
            attack_ms: value.attack_ms,
            release_ms: value.release_ms,
            makeup_db: value.makeup_db,
        }
    }
}

impl From<core_settings::CompressorParams> for CompressorParams {
    fn from(value: core_settings::CompressorParams) -> Self {
        Self {
            enabled: value.enabled,
            threshold_db: value.threshold_db,
            ratio: value.ratio,
            attack_ms: value.attack_ms,
            release_ms: value.release_ms,
            makeup_db: value.makeup_db,
        }
    }
}

impl From<LimiterParams> for core_settings::LimiterParams {
    fn from(value: LimiterParams) -> Self {
        Self {
            enabled: value.enabled,
            ceiling_db: value.ceiling_db,
            release_ms: value.release_ms,
        }
    }
}

impl From<core_settings::LimiterParams> for LimiterParams {
    fn from(value: core_settings::LimiterParams) -> Self {
        Self {
            enabled: value.enabled,
            ceiling_db: value.ceiling_db,
            release_ms: value.release_ms,
        }
    }
}

impl From<ChainParams> for core_settings::ChainParams {
    fn from(value: ChainParams) -> Self {
        Self {
            gain: value.gain.into(),
            noise_suppression: value.noise_suppression.into(),
            gate: value.gate.into(),
            eq: value.eq.into(),
            compressor: value.compressor.into(),
            limiter: value.limiter.into(),
        }
    }
}

impl From<core_settings::ChainParams> for ChainParams {
    fn from(value: core_settings::ChainParams) -> Self {
        Self {
            gain: value.gain.into(),
            noise_suppression: value.noise_suppression.into(),
            gate: value.gate.into(),
            eq: value.eq.into(),
            compressor: value.compressor.into(),
            limiter: value.limiter.into(),
        }
    }
}

impl TryFrom<AudioSettings> for core_settings::AudioSettings {
    type Error = FfiError;

    fn try_from(value: AudioSettings) -> Result<Self, Self::Error> {
        let converted = Self {
            preset: value.preset.into(),
            device_buffer_ms: value.device_buffer_ms,
            extra_latency_ms: value.extra_latency_ms,
            mic_chain: value.mic_chain.into(),
            playback_chain: value.playback_chain.into(),
        };
        converted.validate().map_err(audio_error)?;
        Ok(converted)
    }
}

impl From<core_settings::AudioSettings> for AudioSettings {
    fn from(value: core_settings::AudioSettings) -> Self {
        Self {
            preset: value.preset.into(),
            device_buffer_ms: value.device_buffer_ms,
            extra_latency_ms: value.extra_latency_ms,
            mic_chain: value.mic_chain.into(),
            playback_chain: value.playback_chain.into(),
        }
    }
}

impl From<CoreDeviceCapabilities> for DeviceCapabilities {
    fn from(value: CoreDeviceCapabilities) -> Self {
        Self {
            input_sample_rate_hz: value.input_sample_rate_hz,
            output_sample_rate_hz: value.output_sample_rate_hz,
            input_channels: value.input_channels,
            output_channels: value.output_channels,
            min_buffer_ms: value.min_buffer_ms,
            max_buffer_ms: value.max_buffer_ms,
        }
    }
}

impl From<AudioStatsSnapshot> for AudioStats {
    fn from(value: AudioStatsSnapshot) -> Self {
        Self {
            underruns: value.underruns,
            overruns: value.overruns,
            plc_frames: value.plc_frames,
            fec_frames: value.fec_frames,
            late_packets: value.late_packets,
            duplicate_packets: value.duplicate_packets,
            active_sources: value.active_sources,
            max_jitter_ms: value.max_jitter_ms,
            max_target_ms: value.max_target_ms,
            decode_errors: value.decode_errors,
            input_sample_rate_hz: value.input_sample_rate_hz,
            output_sample_rate_hz: value.output_sample_rate_hz,
            device_failed: value.device_failed,
        }
    }
}
```

- [ ] **Paso 4: Ajustar build Android, CI y ejecutar tests**

En `scripts/build-android.sh`, después de `export ANDROID_SDK_ROOT="$ANDROID_HOME"`, agregar:

```bash
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
if [ ! -f "$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" ]; then
  echo "Android NDK not found at $ANDROID_NDK_HOME" >&2
  exit 1
fi
```

`opusic-sys` usa `ANDROID_NDK_HOME` para configurar CMake al compilar libopus para Android; `cpal` usa el NDK vía `cargo ndk`.

En `.github/workflows/ci.yml`, extender el chequeo de APIs prohibidas a los bindings:

```yaml
      - name: Reject forbidden memory APIs
        run: |
          if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests bindings/src bindings/tests; then
            echo "Forbidden API found in project code"
            exit 1
          fi
```

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-bindings --test audio_api
cargo clippy --workspace --all-targets -- -D warnings
bash -n scripts/build-android.sh
```

Esperado: pasan 3 tests de `audio_api`; Clippy termina con código 0; `bash -n` no imprime errores.

- [ ] **Paso 5: Commit de la Tarea 8**

```bash
git add bindings/src/lib.rs bindings/src/audio.rs bindings/tests/audio_api.rs scripts/build-android.sh .github/workflows/ci.yml
git commit -m "feat(bindings): expose audio engine interfaces through UniFFI"
```

---

## Verificación final

Ejecutar desde la raíz del repositorio:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests bindings/src bindings/tests; then
  echo "FAIL: forbidden API found"
  exit 1
else
  echo "PASS: no forbidden APIs"
fi
bash -n scripts/build-android.sh
```

Esperado: formato y Clippy con código 0; todos los tests del workspace pasan, incluidos los 46 tests nuevos de audio (settings 4, DSP 9, remuestreo 9, Opus 4, jitter 8, mezcla 3, motor/loopback 4, dispositivo 2, bindings 3); `PASS: no forbidden APIs`; el script de build Android parsea sin errores.

Verificación cruzada Android (cuando el NDK y `cargo ndk` están disponibles; no requiere emulador ni dispositivo):

```bash
ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}" cargo ndk -t arm64-v8a check -p jumpvoice-bindings
```

Esperado: código 0; `cpal` usa AAudio y `opusic-sys` compila libopus con el toolchain del NDK. No se abre ningún dispositivo real en CI: la prueba de audio de hardware (SCO, latencia real, underruns) se ejecuta en el laboratorio de dispositivos del plan de sesión Android.

## Cobertura del plan

- **6.1 Dispositivo y enrutado:** Tarea 7 abre captura/reproducción con la API segura de `cpal` (AAudio en Android, CoreAudio en Apple), procesa a 48 kHz interno y remuestrea ambos bordes con `Resampler`; `device_buffer_frames` respeta el rango informado por la plataforma y la captura promedia canales / la reproducción replica mono. La selección de dispositivo de comunicación, SCO y el stop de sesión al desconectarse quedan para el plan de sesión Android.
- **6.2 Cadenas DSP:** Tarea 2 implementa ganancia, `nnnoiseless` opcional (tramas de 10 ms), puerta, EQ paramétrico, compresor y limitador en el orden fijo; micrófono y reproducción usan cadenas independientes; supresión y puerta quedan desactivadas por defecto en reproducción; la cadena no tiene constructor libre. Tarea 6 demuestra cambio de parámetros en vivo sin reiniciar la sesión.
- **6.3 Búferes, presets y latencia:** Tarea 1 define Latencia/Balanceado (por defecto)/Calidad, validación de búfer de dispositivo 5–100 ms y latencia extra 0–200 ms (margen de jitter y FEC a partir de 20 ms); Tarea 5 implementa jitter automático por fuente; Tarea 7 aplica el búfer de dispositivo; no se promete latencia dura y la medición real queda en hardware.
- **6.4 Mezcla:** Tarea 5 suma fuentes activas con headroom `1/N` suavizado; la cadena de reproducción termina en limitador; duplicados, tardíos y paquetes malformados se descartan antes de decodificar/mezclar (Tareas 4–6).
- **11.1 Pruebas Rust:** Tareas 1–8 cubren tests unitarios/integración de DSP, remuestreo en bordes de tasa, Opus/PLC/FEC, jitter, mezcla, loopback extremo a extremo, configuración de dispositivo y API UniFFI; CI verifica formato, Clippy, tests y APIs prohibidas.
- **Interfaces Android:** Tarea 8 expone en `bindings/` los tipos y el handle `AudioEngineHandle` sin agregar UI ni sesión; los planes posteriores consumen estas interfaces y agregan servicio/SCO/transporte.
- **Restricción sin `unsafe` ni FFI manual:** todo el código propio nuevo vive en `core/` con `#![forbid(unsafe_code)]` y en `bindings/` sin APIs prohibidas; `cpal`, `opus`/`opusic-sys`, `nnnoiseless` y `rtrb` se usan solo mediante su API segura, y UniFFI sigue siendo el único mecanismo de binding.
