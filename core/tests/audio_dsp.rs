#![forbid(unsafe_code)]

use jumpvoice_core::audio::dsp::{
    AudioChain, Compressor, Gain, Limiter, NoiseGate, NoiseSuppressor, ParametricEq,
};
use jumpvoice_core::audio::settings::{
    ChainParams, CompressorParams, EqBand, EqParams, GainParams, GateParams, LimiterParams,
    NoiseSuppressionParams,
};
use jumpvoice_core::audio::{INTERNAL_SAMPLE_RATE, NNNOISELESS_FRAME_SAMPLES};

fn tone(len: usize, hz: f32, amplitude: f32) -> Vec<f32> {
    let sr = INTERNAL_SAMPLE_RATE as f32;
    (0..len)
        .map(|i| (2.0 * std::f32::consts::PI * hz * i as f32 / sr).sin() * amplitude)
        .collect()
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn gain_applies_decibels() {
    let mut block = vec![0.1_f32; 480];
    Gain::new(&GainParams { gain_db: 6.0 }).process(&mut block);
    let expected = 0.1 * 10f32.powf(6.0 / 20.0);
    assert!((block[0] - expected).abs() < 1e-4);
}

#[test]
fn noise_suppression_bypass_is_exact_when_disabled() {
    let mut block = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
    for (i, sample) in block.iter_mut().enumerate() {
        *sample = (i as f32 * 0.03).sin() * 0.2;
    }
    let original = block;
    let mut processor = NoiseSuppressor::new(&NoiseSuppressionParams { enabled: false });
    processor.process_480(&mut block);
    assert_eq!(block.map(f32::to_bits), original.map(f32::to_bits));
}

#[test]
fn noise_suppression_runs_10ms_frames_when_enabled() {
    let mut block = [0.0_f32; NNNOISELESS_FRAME_SAMPLES];
    for (i, sample) in block.iter_mut().enumerate() {
        *sample = (i as f32 * 0.05).sin() * 0.2;
    }
    let mut processor = NoiseSuppressor::new(&NoiseSuppressionParams { enabled: true });
    processor.process_480(&mut block);
    assert!(block.iter().all(|sample| sample.is_finite()));
}

#[test]
fn gate_attenuates_low_level_and_passes_high_level() {
    let params = GateParams {
        enabled: true,
        threshold_db: -30.0,
        attack_ms: 1.0,
        release_ms: 20.0,
    };

    let mut quiet = tone(4_800, 440.0, 0.001);
    NoiseGate::new(&params, INTERNAL_SAMPLE_RATE).process(&mut quiet);
    assert!(rms(&quiet[2_400..]) < 5.0e-4);

    let mut loud = tone(4_800, 440.0, 0.5);
    NoiseGate::new(&params, INTERNAL_SAMPLE_RATE).process(&mut loud);
    assert!(rms(&loud[2_400..]) > 0.3);
}

#[test]
fn parametric_eq_boosts_the_configured_band() {
    let mut band = tone(4_800, 1_000.0, 0.1);
    let params = EqParams {
        enabled: true,
        bands: vec![EqBand {
            frequency_hz: 1_000.0,
            q: 2.0,
            gain_db: 6.0,
        }],
    };
    ParametricEq::new(&params, INTERNAL_SAMPLE_RATE).process(&mut band);
    let reference = tone(4_800, 1_000.0, 0.1);
    let gain_db = 20.0 * (rms(&band[2_400..]) / rms(&reference[2_400..])).log10();
    assert!((gain_db - 6.0).abs() < 1.5, "gain_db={gain_db}");
}

#[test]
fn compressor_reduces_level_above_threshold() {
    let params = CompressorParams {
        enabled: true,
        threshold_db: -20.0,
        ratio: 4.0,
        attack_ms: 1.0,
        release_ms: 50.0,
        makeup_db: 0.0,
    };
    let mut block = vec![0.5_f32; 4_800];
    Compressor::new(&params, INTERNAL_SAMPLE_RATE).process(&mut block);
    let expected_db = -6.0206 + 20.0;
    let expected_gain_db = -expected_db * (1.0 - 1.0 / 4.0);
    let expected = 0.5 * 10f32.powf(expected_gain_db / 20.0);
    let last = block[block.len() - 1];
    assert!(
        (last - expected).abs() < 0.01,
        "last={last} expected={expected}"
    );
}

#[test]
fn limiter_caps_peaks_at_ceiling() {
    let params = LimiterParams {
        enabled: true,
        ceiling_db: -1.0,
        release_ms: 50.0,
    };
    let ceiling = 10f32.powf(params.ceiling_db / 20.0);
    let mut block = tone(4_800, 440.0, 2.0);
    Limiter::new(&params, INTERNAL_SAMPLE_RATE).process(&mut block);
    let peak = block
        .iter()
        .fold(0.0_f32, |acc, sample| acc.max(sample.abs()));
    assert!(peak <= ceiling + 1e-5, "peak={peak} ceiling={ceiling}");
    assert!(peak > ceiling * 0.95);
}

#[test]
fn chain_matches_fixed_processor_order() {
    let params = ChainParams {
        gain: GainParams { gain_db: 3.0 },
        noise_suppression: NoiseSuppressionParams { enabled: true },
        gate: GateParams {
            enabled: true,
            threshold_db: -50.0,
            attack_ms: 1.0,
            release_ms: 20.0,
        },
        eq: EqParams {
            enabled: true,
            bands: vec![EqBand {
                frequency_hz: 1_000.0,
                q: 1.5,
                gain_db: 4.0,
            }],
        },
        compressor: CompressorParams {
            enabled: true,
            threshold_db: -24.0,
            ratio: 3.0,
            attack_ms: 5.0,
            release_ms: 80.0,
            makeup_db: 1.0,
        },
        limiter: LimiterParams {
            enabled: true,
            ceiling_db: -2.0,
            release_ms: 40.0,
        },
    };
    let input: Vec<f32> = (0..NNNOISELESS_FRAME_SAMPLES)
        .map(|i| (i as f32 * 0.07).sin() * 0.4)
        .collect();

    let mut chain_output = input.clone();
    AudioChain::new(&params).process(&mut chain_output).unwrap();

    let mut manual = input;
    Gain::new(&params.gain).process(&mut manual);
    let frame: &mut [f32; NNNOISELESS_FRAME_SAMPLES] = manual.as_mut_slice().try_into().unwrap();
    NoiseSuppressor::new(&params.noise_suppression).process_480(frame);
    NoiseGate::new(&params.gate, INTERNAL_SAMPLE_RATE).process(&mut manual);
    ParametricEq::new(&params.eq, INTERNAL_SAMPLE_RATE).process(&mut manual);
    Compressor::new(&params.compressor, INTERNAL_SAMPLE_RATE).process(&mut manual);
    Limiter::new(&params.limiter, INTERNAL_SAMPLE_RATE).process(&mut manual);

    for (a, b) in chain_output.iter().zip(manual.iter()) {
        assert_eq!(a.to_bits(), b.to_bits());
    }
}

#[test]
fn chain_rejects_blocks_that_are_not_multiples_of_10ms() {
    let mut block = vec![0.0_f32; 100];
    assert!(AudioChain::new(&ChainParams::default())
        .process(&mut block)
        .is_err());
}
