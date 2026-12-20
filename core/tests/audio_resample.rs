#![forbid(unsafe_code)]

use jumpvoice_core::audio::resample::Resampler;
use jumpvoice_core::audio::AudioError;

fn tone(len: usize, hz: f32, rate: u32) -> Vec<f32> {
    (0..len)
        .map(|i| (2.0 * std::f32::consts::PI * hz * i as f32 / rate as f32).sin())
        .collect()
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len().max(1) as f32).sqrt()
}

fn assert_sine(rate_in: u32, rate_out: u32, hz: f32) {
    let input = tone((rate_in as f32 * 0.5) as usize, hz, rate_in);
    let mut resampler = Resampler::new(rate_in, rate_out).unwrap();
    let mut output = Vec::new();
    for chunk in input.chunks(113) {
        let mut part = Vec::new();
        resampler.process(chunk, &mut part);
        output.extend_from_slice(&part);
    }
    let expected = input.len() as f32 * rate_out as f32 / rate_in as f32;
    let tolerance = 25.0 * rate_out as f32 / rate_in as f32 + 4.0;
    assert!(
        (output.len() as f32 - expected).abs() <= tolerance,
        "len={} expected={expected}",
        output.len()
    );
    let start = output.len() / 4;
    let end = output.len() * 3 / 4;
    let level = rms(&output[start..end]);
    assert!(
        (level - std::f32::consts::FRAC_1_SQRT_2).abs() < 0.08,
        "rms={level}"
    );
}

#[test]
fn same_rate_is_exact_passthrough_across_chunks() {
    let mut resampler = Resampler::new(48_000, 48_000).unwrap();
    let input: Vec<f32> = (0..2_000).map(|i| (i as f32 * 0.01).sin()).collect();
    let mut output = Vec::new();
    let mut collected = Vec::new();
    for chunk in input.chunks(137) {
        resampler.process(chunk, &mut output);
        collected.extend_from_slice(&output);
    }
    assert_eq!(collected.len(), input.len());
    for (a, b) in collected.iter().zip(input.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn upsamples_8k_to_48k_preserving_a_1khz_tone() {
    assert_sine(8_000, 48_000, 1_000.0);
}

#[test]
fn upsamples_16k_to_48k_preserving_a_1khz_tone() {
    assert_sine(16_000, 48_000, 1_000.0);
}

#[test]
fn downsamples_48k_to_16k_preserving_a_1khz_tone() {
    assert_sine(48_000, 16_000, 1_000.0);
}

#[test]
fn downsamples_48k_to_8k_preserving_a_1khz_tone() {
    assert_sine(48_000, 8_000, 1_000.0);
}

#[test]
fn resamples_44k1_to_48k_preserving_a_1khz_tone() {
    assert_sine(44_100, 48_000, 1_000.0);
}

#[test]
fn downsample_rejects_content_above_the_new_nyquist() {
    let input = tone(24_000, 10_000.0, 48_000);
    let mut resampler = Resampler::new(48_000, 8_000).unwrap();
    let mut output = Vec::new();
    resampler.process(&input, &mut output);
    let start = output.len() / 4;
    let end = output.len() * 3 / 4;
    assert!(rms(&output[start..end]) < 0.5);
}

#[test]
fn chunk_size_does_not_change_output_samples() {
    let input = tone(2_000, 440.0, 16_000);
    let mut one_shot = Resampler::new(16_000, 48_000).unwrap();
    let mut whole = Vec::new();
    one_shot.process(&input, &mut whole);

    let mut chunked = Resampler::new(16_000, 48_000).unwrap();
    let mut pieces = Vec::new();
    for chunk in input.chunks(37) {
        let mut part = Vec::new();
        chunked.process(chunk, &mut part);
        pieces.extend_from_slice(&part);
    }
    assert_eq!(whole.len(), pieces.len());
    for (a, b) in whole.iter().zip(pieces.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn rejects_zero_sample_rates() {
    assert!(matches!(
        Resampler::new(0, 48_000),
        Err(AudioError::UnsupportedConfig(_))
    ));
    assert!(matches!(
        Resampler::new(48_000, 0),
        Err(AudioError::UnsupportedConfig(_))
    ));
}
