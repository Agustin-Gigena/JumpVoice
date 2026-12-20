#![forbid(unsafe_code)]

use jumpvoice_core::audio::opus::{OpusDecoder, OpusEncoder};
use jumpvoice_core::audio::settings::{AudioPreset, AudioSettings};
use jumpvoice_core::audio::{MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES};

fn tone_frame(start_sample: u64, hz: f32, amplitude: f32) -> [f32; OPUS_FRAME_SAMPLES] {
    let mut frame = [0.0_f32; OPUS_FRAME_SAMPLES];
    for (index, sample) in frame.iter_mut().enumerate() {
        let t = (start_sample + index as u64) as f32 / 48_000.0;
        *sample = (2.0 * std::f32::consts::PI * hz * t).sin() * amplitude;
    }
    frame
}

fn rms(samples: &[f32]) -> f32 {
    (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt()
}

#[test]
fn encodes_and_decodes_20ms_mono_frames() {
    let config = AudioSettings::default().effective_encoder_config();
    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let mut frames = Vec::new();
    for index in 0..5_u64 {
        let pcm = tone_frame(index * OPUS_FRAME_SAMPLES as u64, 440.0, 0.3);
        frames.push(encoder.encode_frame(&pcm).unwrap());
    }

    assert_eq!(frames[0].seq, 0);
    assert_eq!(frames[4].seq, 4);
    assert!(frames.iter().all(|frame| {
        !frame.payload.is_empty()
            && frame.payload.len() <= MAX_OPUS_PACKET_BYTES
            && frame.payload.len() < 400
    }));

    let mut total_rms = 0.0_f32;
    for frame in &frames {
        let decoded = decoder.decode(&frame.payload).unwrap();
        assert!(decoded.iter().all(|sample| sample.is_finite()));
        total_rms += rms(&decoded);
    }
    let average_rms = total_rms / frames.len() as f32;
    assert!(
        (0.05..0.5).contains(&average_rms),
        "average_rms={average_rms}"
    );
}

#[test]
fn plc_conceals_a_missing_frame_and_decoding_continues() {
    let config = AudioSettings::default().effective_encoder_config();
    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let first = encoder.encode_frame(&tone_frame(0, 440.0, 0.3)).unwrap();
    decoder.decode(&first.payload).unwrap();

    let concealed = decoder.conceal_plc().unwrap();
    assert!(concealed.iter().all(|sample| sample.is_finite()));
    assert!(rms(&concealed) < 1.0);

    let next = encoder
        .encode_frame(&tone_frame(OPUS_FRAME_SAMPLES as u64, 440.0, 0.3))
        .unwrap();
    let decoded = decoder.decode(&next.payload).unwrap();
    assert!(decoded.iter().all(|sample| sample.is_finite()));
}

#[test]
fn fec_recovers_a_lost_frame_from_the_next_packet() {
    let settings = AudioSettings {
        preset: AudioPreset::Quality,
        ..Default::default()
    };
    let config = settings.effective_encoder_config();
    assert!(config.inband_fec);

    let mut encoder = OpusEncoder::new(&config).unwrap();
    let mut decoder = OpusDecoder::new().unwrap();
    let mut frames = Vec::new();
    for index in 0..3_u64 {
        let pcm = tone_frame(index * OPUS_FRAME_SAMPLES as u64, 440.0, 0.3);
        frames.push(encoder.encode_frame(&pcm).unwrap());
    }

    decoder.decode(&frames[0].payload).unwrap();
    let recovered = decoder.decode_fec(&frames[2].payload).unwrap();
    assert!(recovered.iter().all(|sample| sample.is_finite()));
    let next = decoder.decode(&frames[2].payload).unwrap();
    assert!(next.iter().all(|sample| sample.is_finite()));
}

#[test]
fn rejects_empty_and_oversized_packets() {
    let mut decoder = OpusDecoder::new().unwrap();
    assert!(decoder.decode(&[]).is_err());
    assert!(decoder
        .decode(&vec![0_u8; MAX_OPUS_PACKET_BYTES + 1])
        .is_err());
    assert!(decoder.decode_fec(&[]).is_err());
}
