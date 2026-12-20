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
                for (tap, (&low, &high)) in w0_slice.iter().zip(w1_slice.iter()).enumerate() {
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
