#![forbid(unsafe_code)]

use jumpvoice_bindings::audio::{
    default_audio_settings, validate_audio_settings, AudioEngineHandle, AudioPreset,
};
use jumpvoice_bindings::FfiError;

#[test]
fn default_audio_settings_match_the_core_defaults() {
    let settings = default_audio_settings();
    assert_eq!(settings.preset, AudioPreset::Balanced);
    assert_eq!(settings.device_buffer_ms, 20);
    assert_eq!(settings.extra_latency_ms, 0);
    assert!(!settings.playback_chain.noise_suppression.enabled);
    assert!(!settings.playback_chain.gate.enabled);
    assert!(settings.playback_chain.limiter.enabled);
    validate_audio_settings(settings).unwrap();
}

#[test]
fn invalid_audio_settings_are_rejected() {
    let mut settings = default_audio_settings();
    settings.device_buffer_ms = 1;
    assert!(matches!(
        validate_audio_settings(settings),
        Err(FfiError::Audio { .. })
    ));

    let mut settings = default_audio_settings();
    settings.extra_latency_ms = 201;
    assert!(validate_audio_settings(settings).is_err());
}

#[test]
fn engine_handle_validates_source_ids_and_requires_running() {
    let handle = AudioEngineHandle::new(default_audio_settings()).unwrap();
    assert!(!handle.is_running());
    let error = handle
        .push_remote_audio("not-a-node-id".to_string(), 0, vec![1, 2, 3])
        .unwrap_err();
    assert!(error.to_string().contains("source id"));
    let error = handle
        .push_remote_audio(
            "01010101010101010101010101010101".to_string(),
            0,
            vec![1, 2, 3],
        )
        .unwrap_err();
    assert!(error.to_string().contains("not running"));
    assert!(handle.take_encoded_audio().is_empty());
    assert_eq!(handle.stats().active_sources, 0);
}
