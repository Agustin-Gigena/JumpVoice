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
