#![forbid(unsafe_code)]

use jumpvoice_core::audio::engine::AudioEngine;
use jumpvoice_core::audio::opus::{EncodedFrame, OpusDecoder};
use jumpvoice_core::audio::settings::AudioSettings;
use jumpvoice_core::audio::{INTERNAL_SAMPLE_RATE, MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES};
use jumpvoice_core::ids::NodeId;

fn tone_chunk(len: usize, start_sample: u64, hz: f32, amplitude: f32) -> Vec<f32> {
    (0..len)
        .map(|index| {
            let t = (start_sample + index as u64) as f32 / INTERNAL_SAMPLE_RATE as f32;
            (2.0 * std::f32::consts::PI * hz * t).sin() * amplitude
        })
        .collect()
}

fn encode_tone(
    settings: AudioSettings,
    hz: f32,
    duration_ms: usize,
) -> (AudioEngine, Vec<EncodedFrame>) {
    let mut engine = AudioEngine::new(settings).unwrap();
    let mut frames = Vec::new();
    let mut start_sample = 0_u64;
    for _ in 0..(duration_ms / 10) {
        let chunk = tone_chunk(480, start_sample, hz, 0.3);
        engine.push_mic(&chunk, &mut frames).unwrap();
        start_sample += 480;
    }
    (engine, frames)
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn loopback_transports_voice_and_handles_reordering_and_loss() {
    let settings = AudioSettings::default();
    let (_sender, frames) = encode_tone(settings.clone(), 1_000.0, 1_000);
    assert!(frames.len() >= 40);

    let mut receiver = AudioEngine::new(settings).unwrap();
    let source = NodeId::from_bytes([7; 16]);
    let mut arrivals = Vec::new();
    for (index, frame) in frames.iter().enumerate() {
        if index == 10 {
            continue;
        }
        let mut arrive = 60 + index as u64 * 20;
        if index == 3 {
            arrive += 20;
        }
        if index == 4 {
            arrive = arrive.saturating_sub(20);
        }
        arrivals.push((arrive, frame.seq, frame.payload.clone()));
    }
    arrivals.sort_by_key(|entry| (entry.0, entry.1));

    let mut output = Vec::new();
    let mut cursor = 0_usize;
    for tick in 0..120_u64 {
        let now_ms = tick * 20;
        while cursor < arrivals.len() && arrivals[cursor].0 <= now_ms {
            let (_, seq, payload) = &arrivals[cursor];
            receiver
                .push_remote(source, *seq, payload.clone(), now_ms)
                .unwrap();
            cursor += 1;
        }
        let mut frame = [0.0_f32; OPUS_FRAME_SAMPLES];
        receiver.render_playback(now_ms, &mut frame).unwrap();
        output.extend_from_slice(&frame);
    }

    let stats = receiver.stats();
    assert!(stats.decoded_frames > 0);
    assert!(stats.plc_frames + stats.fec_frames >= 1, "stats={stats:?}");
    assert!(stats.active_sources <= 1);
    assert!(output.iter().all(|sample| sample.is_finite()));
    let peak = output
        .iter()
        .fold(0.0_f32, |acc, sample| acc.max(sample.abs()));
    let ceiling = 10f32.powf(-1.0 / 20.0);
    assert!(peak > 0.01, "peak={peak}");
    assert!(peak <= ceiling + 1e-4, "peak={peak}");
    assert!(rms(&output) > 0.01);
}

#[test]
fn settings_update_applies_live_and_preserves_sequence() {
    let settings = AudioSettings::default();
    let (mut sender, first) = encode_tone(settings.clone(), 440.0, 200);
    assert!(!first.is_empty());
    let last_seq = first.last().unwrap().seq;

    let mut louder = settings;
    louder.mic_chain.gain.gain_db = 6.0;
    sender.update_settings(louder).unwrap();

    let mut second = Vec::new();
    let mut start_sample = 200 * 48;
    for _ in 0..10 {
        let chunk = tone_chunk(480, start_sample, 440.0, 0.3);
        sender.push_mic(&chunk, &mut second).unwrap();
        start_sample += 480;
    }
    assert!(!second.is_empty());
    assert_eq!(second[0].seq, last_seq + 1);

    let mut decoder_before = OpusDecoder::new().unwrap();
    let before = decoder_before
        .decode(&first.last().unwrap().payload)
        .unwrap();
    let mut decoder_after = OpusDecoder::new().unwrap();
    let after = decoder_after.decode(&second[2].payload).unwrap();
    let ratio = rms(&after) / rms(&before);
    assert!(ratio > 1.4, "ratio={ratio}");
}

#[test]
fn extra_latency_delays_first_playback() {
    let base = AudioSettings::default();
    let (_sender, frames) = encode_tone(base.clone(), 440.0, 200);
    let first_audible_ms = |settings: AudioSettings| -> u64 {
        let mut engine = AudioEngine::new(settings).unwrap();
        let source = NodeId::from_bytes([9; 16]);
        for frame in &frames {
            engine
                .push_remote(source, frame.seq, frame.payload.clone(), 0)
                .unwrap();
        }
        for tick in 0..200_u64 {
            let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
            engine.render_playback(tick * 20, &mut output).unwrap();
            if output.iter().any(|sample| sample.abs() > 0.001) {
                return tick * 20;
            }
        }
        u64::MAX
    };

    let mut low = base.clone();
    low.extra_latency_ms = 0;
    let mut high = base;
    high.extra_latency_ms = 80;
    let low_start = first_audible_ms(low);
    let high_start = first_audible_ms(high);
    assert!(low_start < u64::MAX, "no audible output at 0 ms extra");
    assert!(low_start >= 40, "low_start={low_start}");
    assert!(
        high_start >= low_start + 60,
        "low={low_start} high={high_start}"
    );
}

#[test]
fn rejects_oversized_remote_packets_before_they_reach_the_mixer() {
    let mut engine = AudioEngine::new(AudioSettings::default()).unwrap();
    let source = NodeId::from_bytes([5; 16]);
    let result = engine.push_remote(source, 0, vec![0_u8; MAX_OPUS_PACKET_BYTES + 1], 0);
    assert!(result.is_err());

    let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
    for tick in 0..10_u64 {
        engine.render_playback(tick * 20, &mut output).unwrap();
    }
    assert_eq!(engine.stats().decoded_frames, 0);
    assert!(output.iter().all(|sample| *sample == 0.0));
}

#[test]
fn remote_speaking_is_tracked_by_source_rms() {
    use jumpvoice_core::audio::engine::AudioEngine;
    use jumpvoice_core::audio::settings::AudioSettings;
    use jumpvoice_core::ids::NodeId;
    use jumpvoice_core::presence::SpeakingTracker;
    use std::sync::{Arc, Mutex};

    let settings = AudioSettings::default();
    let tracker = Arc::new(Mutex::new(SpeakingTracker::default()));
    let mut receiver = AudioEngine::new_with_speaking(settings.clone(), tracker.clone()).unwrap();
    let mut sender = AudioEngine::new(settings).unwrap();
    let source = NodeId::from_bytes([9; 16]);
    let frame = [0.25_f32; 960];
    let mut encoded = Vec::new();
    let mut input = frame.to_vec();
    // Se usa el encoder de un motor emisor para obtener un payload Opus válido.
    let mut pushes = 0;
    sender.push_mic_at(&input, 0, &mut encoded).unwrap();
    // El bloque de 960 muestras se encola; el encoder emite cuando completa su frame de 20 ms.
    while encoded.is_empty() && pushes < 10 {
        pushes += 1;
        input.extend_from_slice(&frame);
        sender.push_mic_at(&input, pushes, &mut encoded).unwrap();
    }
    let payload = encoded.into_iter().next().expect("encoded frame").payload;
    receiver.push_remote(source, 1, payload, 100).unwrap();
    let mut output = [0.0_f32; 960];
    receiver.render_playback(160, &mut output).unwrap();
    assert!(tracker.lock().unwrap().is_speaking(source, 160));
}
