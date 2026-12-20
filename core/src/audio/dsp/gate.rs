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
