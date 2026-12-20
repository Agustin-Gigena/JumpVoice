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
