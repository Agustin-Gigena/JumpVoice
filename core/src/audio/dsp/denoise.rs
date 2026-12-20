use nnnoiseless::DenoiseState;

use crate::audio::settings::NoiseSuppressionParams;
use crate::audio::NNNOISELESS_FRAME_SAMPLES;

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
