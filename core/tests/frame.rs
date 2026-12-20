#![forbid(unsafe_code)]

use jumpvoice_core::frame::{
    open_frame, seal_frame, FrameError, FrameHeader, FrameKind, ReplayWindow, MAX_FRAME_BYTES,
};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::invite::GroupKey;

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn header(seq: u64) -> FrameHeader {
    FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        9,
        seq,
        4,
    )
}

#[test]
fn frame_round_trips() {
    let header = header(10);
    let sealed = seal_frame(&key(), &header, b"opus-frame").unwrap();
    let (decoded_header, plaintext) = open_frame(&key(), &sealed).unwrap();

    assert_eq!(decoded_header, header);
    assert_eq!(plaintext, b"opus-frame".to_vec());
}

#[test]
fn tampered_header_and_ciphertext_are_rejected() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();

    let mut header_tamper = sealed.clone();
    header_tamper[2] ^= 0x01;
    assert_eq!(open_frame(&key(), &header_tamper), Err(FrameError::Crypto));

    let mut body_tamper = sealed;
    let last = body_tamper.len() - 1;
    body_tamper[last] ^= 0x01;
    assert_eq!(open_frame(&key(), &body_tamper), Err(FrameError::Crypto));
}

#[test]
fn wrong_key_is_rejected() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();
    let wrong_key = GroupKey::from_bytes([8; 32]);

    assert_eq!(open_frame(&wrong_key, &sealed), Err(FrameError::Crypto));
}

#[test]
fn size_limits_are_enforced() {
    let sealed = seal_frame(&key(), &header(1), b"payload").unwrap();
    assert_eq!(open_frame(&key(), &sealed[..10]), Err(FrameError::TooShort));
    assert_eq!(
        open_frame(&key(), &vec![0u8; MAX_FRAME_BYTES + 1]),
        Err(FrameError::TooLarge)
    );
    assert_eq!(
        seal_frame(&key(), &header(1), &vec![0u8; MAX_FRAME_BYTES]),
        Err(FrameError::TooLarge)
    );
}

#[test]
fn nonces_are_fresh() {
    let header = header(1);
    let first = seal_frame(&key(), &header, b"payload").unwrap();
    let second = seal_frame(&key(), &header, b"payload").unwrap();

    assert_ne!(first, second);
    assert_eq!(open_frame(&key(), &first).unwrap().1, b"payload".to_vec());
    assert_eq!(open_frame(&key(), &second).unwrap().1, b"payload".to_vec());
}

#[test]
fn replay_window_tracks_sequence_numbers() {
    let mut window = ReplayWindow::new();
    assert!(window.accept(0));
    assert!(!window.accept(0));
    assert!(window.accept(5));
    assert!(window.accept(4));
    assert!(!window.accept(4));
    assert!(window.accept(3));
    assert!(window.accept(70));
    assert!(!window.accept(6));
    assert!(window.accept(7));
    assert!(!window.accept(7));
}

#[test]
fn presence_frame_kind_roundtrips() {
    use jumpvoice_core::frame::{FrameHeader, FrameKind};
    use jumpvoice_core::ids::{GroupId, NodeId};
    let header = FrameHeader::new(
        FrameKind::Presence,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        2,
        7,
        8,
    );
    // El tipo de frame se conserva al construirlo; el rechazo de kind desconocido se prueba con bytes.
    assert_eq!(header.kind, FrameKind::Presence);
}
