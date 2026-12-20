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
