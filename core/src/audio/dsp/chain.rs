use crate::audio::dsp::{Compressor, Gain, Limiter, NoiseGate, NoiseSuppressor, ParametricEq};
use crate::audio::settings::ChainParams;
use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE, NNNOISELESS_FRAME_SAMPLES};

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
        if !block.len().is_multiple_of(NNNOISELESS_FRAME_SAMPLES) {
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
