#![forbid(unsafe_code)]

use cpal::SupportedBufferSize;
use jumpvoice_core::audio::device::device_buffer_frames;
use jumpvoice_core::audio::runtime::AudioRuntime;
use jumpvoice_core::audio::settings::AudioSettings;
use jumpvoice_core::audio::AudioError;
use jumpvoice_core::ids::NodeId;

#[test]
fn device_buffer_frames_clamps_to_platform_range() {
    let range = SupportedBufferSize::Range { min: 480, max: 960 };
    assert_eq!(device_buffer_frames(48_000, 20, range).unwrap(), 960);
    assert_eq!(device_buffer_frames(48_000, 5, range).unwrap(), 480);
    assert_eq!(
        device_buffer_frames(16_000, 20, SupportedBufferSize::Unknown).unwrap(),
        320
    );
    assert!(device_buffer_frames(0, 20, SupportedBufferSize::Unknown).is_err());
    assert!(device_buffer_frames(
        48_000,
        20,
        SupportedBufferSize::Range { min: 960, max: 480 }
    )
    .is_err());
}

#[test]
fn runtime_requires_valid_settings_and_rejects_remote_audio_while_stopped() {
    let invalid = AudioSettings {
        device_buffer_ms: 1,
        ..Default::default()
    };
    assert!(matches!(
        AudioRuntime::new(invalid),
        Err(AudioError::InvalidSettings(_))
    ));

    let mut runtime = AudioRuntime::new(AudioSettings::default()).unwrap();
    assert!(!runtime.is_running());
    assert!(!runtime.device_failed());
    assert!(matches!(
        runtime.push_remote(NodeId::from_bytes([1; 16]), 0, vec![1, 2, 3]),
        Err(AudioError::NotRunning)
    ));
    assert!(runtime.drain_encoded().is_empty());
    let stats = runtime.stats();
    assert_eq!(stats.active_sources, 0);
    assert_eq!(stats.underruns, 0);

    let updated = AudioSettings {
        extra_latency_ms: 40,
        ..Default::default()
    };
    runtime.update_settings(updated).unwrap();

    let invalid = AudioSettings {
        extra_latency_ms: 201,
        ..Default::default()
    };
    assert!(runtime.update_settings(invalid).is_err());
}
