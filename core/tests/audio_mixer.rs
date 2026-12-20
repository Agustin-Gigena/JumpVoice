#![forbid(unsafe_code)]

use jumpvoice_core::audio::mixer::Mixer;
use jumpvoice_core::audio::OPUS_FRAME_SAMPLES;

#[test]
fn headroom_tracks_the_number_of_active_sources() {
    let mut mixer = Mixer::new();
    let a = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let b = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let mut output = vec![0.0_f32; OPUS_FRAME_SAMPLES];

    mixer.mix(&[&a, &b], &mut output);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);

    mixer.mix(&[&a], &mut output);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);
}

#[test]
fn gain_changes_ramp_within_a_frame() {
    let mut mixer = Mixer::new();
    let a = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let b = vec![0.5_f32; OPUS_FRAME_SAMPLES];
    let mut output = vec![0.0_f32; OPUS_FRAME_SAMPLES];

    mixer.mix(&[&a, &b], &mut output);
    mixer.mix(&[&a], &mut output);
    assert!(output[0] > 0.24 && output[0] < 0.26);
    assert!(output[1] > output[0]);
    assert!((output[OPUS_FRAME_SAMPLES - 1] - 0.5).abs() < 1e-4);
}

#[test]
fn empty_mix_outputs_silence() {
    let mut mixer = Mixer::new();
    let mut output = vec![1.0_f32; OPUS_FRAME_SAMPLES];
    mixer.mix(&[], &mut output);
    assert!(output.iter().all(|sample| *sample == 0.0));
}
