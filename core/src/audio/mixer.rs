#[derive(Debug)]
pub struct Mixer {
    current_gain: f32,
}

impl Mixer {
    pub fn new() -> Self {
        Self { current_gain: 1.0 }
    }

    pub fn mix(&mut self, inputs: &[&[f32]], output: &mut [f32]) {
        let active = inputs.len();
        if active == 0 {
            output.fill(0.0);
            self.current_gain = 1.0;
            return;
        }
        let target_gain = 1.0 / active as f32;
        let start = self.current_gain;
        let len = output.len();
        if len == 0 {
            self.current_gain = target_gain;
            return;
        }
        for (index, sample) in output.iter_mut().enumerate() {
            let mix_gain = start + (target_gain - start) * (index as f32 + 1.0) / len as f32;
            let mut sum = 0.0_f32;
            for input in inputs {
                if let Some(value) = input.get(index) {
                    sum += *value;
                }
            }
            *sample = sum * mix_gain;
        }
        self.current_gain = target_gain;
    }
}

impl Default for Mixer {
    fn default() -> Self {
        Self::new()
    }
}
