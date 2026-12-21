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
        self.lock()
            .map(|runtime| runtime.is_running())
            .unwrap_or(false)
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

    pub fn mic_level_dbfs(&self) -> f32 {
        match self.lock() {
            Ok(runtime) => runtime.mic_level_dbfs(),
            Err(_) => -120.0,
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
        Self {
            gain_db: value.gain_db,
        }
    }
}

impl From<core_settings::GainParams> for GainParams {
    fn from(value: core_settings::GainParams) -> Self {
        Self {
            gain_db: value.gain_db,
        }
    }
}

impl From<NoiseSuppressionParams> for core_settings::NoiseSuppressionParams {
    fn from(value: NoiseSuppressionParams) -> Self {
        Self {
            enabled: value.enabled,
        }
    }
}

impl From<core_settings::NoiseSuppressionParams> for NoiseSuppressionParams {
    fn from(value: core_settings::NoiseSuppressionParams) -> Self {
        Self {
            enabled: value.enabled,
        }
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
