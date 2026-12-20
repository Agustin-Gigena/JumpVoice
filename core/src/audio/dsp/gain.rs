use crate::audio::settings::GainParams;

#[derive(Debug, Clone)]
pub struct Gain {
    linear: f32,
}

impl Gain {
    pub fn new(params: &GainParams) -> Self {
        Self {
            linear: 10f32.powf(params.gain_db / 20.0),
        }
    }

    pub fn process(&mut self, block: &mut [f32]) {
        if self.linear == 1.0 {
            return;
        }
        for sample in block {
            *sample *= self.linear;
        }
    }
}
