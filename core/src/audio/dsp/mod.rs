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
