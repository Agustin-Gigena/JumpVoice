#![forbid(unsafe_code)]

use jumpvoice_core::audio::settings::{AudioPreset, AudioSettings, EqBand};
use jumpvoice_core::audio::{AudioError, MAX_EQ_BANDS};

#[test]
fn default_audio_settings_are_balanced_and_neutral_except_limiter() {
    let settings = AudioSettings::default();
    assert_eq!(settings.preset, AudioPreset::Balanced);
    assert_eq!(settings.device_buffer_ms, 20);
    assert_eq!(settings.extra_latency_ms, 0);
    settings.validate().unwrap();
    assert!(!settings.playback_chain.noise_suppression.enabled);
    assert!(!settings.playback_chain.gate.enabled);
    assert!(settings.playback_chain.limiter.enabled);
    assert!(settings.playback_chain.limiter.ceiling_db < 0.0);
    assert!(!settings.mic_chain.noise_suppression.enabled);
}

#[test]
fn presets_define_encoder_and_jitter_profiles() {
    let latency = AudioPreset::Latency.config();
    let balanced = AudioPreset::Balanced.config();
    let quality = AudioPreset::Quality.config();

    assert!(!latency.opus_inband_fec);
    assert!(balanced.opus_inband_fec);
    assert!(quality.opus_inband_fec);
    assert!(latency.opus_complexity < balanced.opus_complexity);
    assert!(balanced.opus_complexity < quality.opus_complexity);
    assert!(latency.jitter_initial_ms < balanced.jitter_initial_ms);
    assert!(balanced.jitter_initial_ms < quality.jitter_initial_ms);
    assert!(latency.jitter_max_ms < balanced.jitter_max_ms);
    assert!(balanced.jitter_max_ms < quality.jitter_max_ms);
}

#[test]
fn extra_latency_is_bounded_and_adds_jitter_margin() {
    let mut settings = AudioSettings {
        preset: AudioPreset::Latency,
        extra_latency_ms: 20,
        ..Default::default()
    };
    settings.validate().unwrap();

    let encoder = settings.effective_encoder_config();
    let jitter = settings.effective_jitter_config();
    assert!(encoder.inband_fec);
    assert_eq!(encoder.packet_loss_percent, 10);
    assert_eq!(jitter.initial_ms, 40);
    assert_eq!(jitter.max_ms, 120);
    assert!(jitter.fec_enabled);

    settings.extra_latency_ms = 201;
    assert!(matches!(
        settings.validate(),
        Err(AudioError::InvalidSettings(_))
    ));
}

#[test]
fn validation_rejects_out_of_range_parameters() {
    let settings = AudioSettings {
        device_buffer_ms: 4,
        ..Default::default()
    };
    assert!(settings.validate().is_err());

    let settings = AudioSettings {
        device_buffer_ms: 101,
        ..Default::default()
    };
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.mic_chain.eq.bands.push(EqBand {
        frequency_hz: 10.0,
        q: 1.0,
        gain_db: 0.0,
    });
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.compressor.ratio = 0.5;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.limiter.ceiling_db = 1.0;
    assert!(settings.validate().is_err());

    let mut settings = AudioSettings::default();
    settings.playback_chain.eq.bands = vec![
        EqBand {
            frequency_hz: 1_000.0,
            q: 1.0,
            gain_db: 0.0,
        };
        MAX_EQ_BANDS + 1
    ];
    assert!(settings.validate().is_err());
}
