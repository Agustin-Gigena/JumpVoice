#![forbid(unsafe_code)]

use jumpvoice_core::audio::jitter::{JitterAction, JitterBuffer};
use jumpvoice_core::audio::settings::JitterConfig;
use jumpvoice_core::audio::{AudioError, MAX_OPUS_PACKET_BYTES};

fn config(initial_ms: u32, max_ms: u32, fec_enabled: bool) -> JitterConfig {
    JitterConfig {
        initial_ms,
        max_ms,
        fec_enabled,
    }
}

#[test]
fn starts_after_the_initial_jitter_delay() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(1, vec![1], 20).unwrap();
    buffer.push(2, vec![2], 40).unwrap();

    assert_eq!(buffer.next_action(0), JitterAction::Silence);
    assert_eq!(buffer.next_action(20), JitterAction::Silence);
    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Packet(vec![1]));
}

#[test]
fn reorders_packets_by_sequence_before_start() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(1, vec![1], 0).unwrap();
    buffer.push(0, vec![0], 20).unwrap();
    buffer.push(2, vec![2], 40).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Packet(vec![1]));
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
}

#[test]
fn conceals_missing_packets_and_advances_sequence() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(2, vec![2], 20).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
    assert_eq!(buffer.stats().concealed_frames, 1);
}

#[test]
fn uses_fec_from_the_next_packet_when_enabled() {
    let mut buffer = JitterBuffer::new(config(40, 200, true));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(2, vec![2], 20).unwrap();

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Fec(vec![2]));
    assert_eq!(buffer.next_action(80), JitterAction::Packet(vec![2]));
    assert_eq!(buffer.stats().fec_frames, 1);
}

#[test]
fn drops_duplicates_and_late_packets() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    buffer.push(0, vec![0], 10).unwrap();
    assert_eq!(buffer.stats().duplicate_packets, 1);

    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    buffer.push(0, vec![0], 60).unwrap();
    assert_eq!(buffer.stats().late_packets, 1);
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
}

#[test]
fn adaptive_target_grows_with_jitter_and_shrinks_when_stable() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    let mut now_ms = 0_u64;
    buffer.push(0, vec![0], now_ms).unwrap();
    for seq in 1..=20_u64 {
        now_ms += if seq % 2 == 0 { 20 } else { 60 };
        buffer.push(seq, vec![seq as u8], now_ms).unwrap();
    }
    let grown = buffer.stats().target_ms;
    assert!(grown > 60, "grown={grown}");

    for seq in 21..=300_u64 {
        now_ms += 20;
        buffer.push(seq, vec![seq as u8], now_ms).unwrap();
        let _ = buffer.next_action(now_ms);
    }
    let later = buffer.stats().target_ms;
    assert!(later < grown, "later={later} grown={grown}");
    assert!(later <= 60, "later={later}");
}

#[test]
fn times_out_an_inactive_source() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    buffer.push(0, vec![0], 0).unwrap();
    assert_eq!(buffer.next_action(40), JitterAction::Packet(vec![0]));
    assert_eq!(buffer.next_action(60), JitterAction::Conceal);
    assert_eq!(buffer.next_action(600), JitterAction::Silence);
    assert!(!buffer.stats().active);
}

#[test]
fn rejects_empty_and_oversized_packets() {
    let mut buffer = JitterBuffer::new(config(40, 200, false));
    assert!(matches!(
        buffer.push(0, Vec::new(), 0),
        Err(AudioError::InvalidPacket)
    ));
    assert!(matches!(
        buffer.push(0, vec![0; MAX_OPUS_PACKET_BYTES + 1], 0),
        Err(AudioError::InvalidPacket)
    ));
    assert_eq!(buffer.stats().buffered_packets, 0);
}
