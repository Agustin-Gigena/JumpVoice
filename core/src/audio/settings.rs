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

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct NoiseSuppressionParams {
    pub enabled: bool,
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

#[derive(Clone, Debug, Default, PartialEq)]
pub struct ChainParams {
    pub gain: GainParams,
    pub noise_suppression: NoiseSuppressionParams,
    pub gate: GateParams,
    pub eq: EqParams,
    pub compressor: CompressorParams,
    pub limiter: LimiterParams,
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
