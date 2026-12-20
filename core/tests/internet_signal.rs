#![forbid(unsafe_code)]

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::signal::{
    decode_signaling, encode_signaling, new_exchange_id, validate_sdp, SignalKind,
    SignalingMessage, MAX_SDP_BYTES,
};
use jumpvoice_core::internet::InternetError;
use jumpvoice_core::invite::GroupKey;

const NOW: u64 = 1_800_000_000;

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn message(kind: SignalKind) -> SignalingMessage {
    SignalingMessage {
        kind,
        group_id: GroupId::from_bytes([1; 16]),
        from: NodeId::from_bytes([2; 16]),
        exchange_id: [3; 16],
        expires_at_unix: NOW + 600,
        sdp: "v=0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n".to_string(),
    }
}

#[test]
fn offer_and_answer_round_trip_with_prefixes() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    assert!(offer.starts_with("jvo1."));
    assert_eq!(offer.lines().count(), 1);

    let decoded = decode_signaling(
        &key(),
        &offer,
        SignalKind::Offer,
        GroupId::from_bytes([1; 16]),
        NOW,
    )
    .unwrap();
    assert_eq!(decoded, message(SignalKind::Offer));

    let answer = encode_signaling(&key(), &message(SignalKind::Answer)).unwrap();
    assert!(answer.starts_with("jva1."));
    assert_eq!(
        decode_signaling(
            &key(),
            &answer,
            SignalKind::Answer,
            GroupId::from_bytes([1; 16]),
            NOW
        )
        .unwrap(),
        message(SignalKind::Answer)
    );
}

#[test]
fn wrong_key_tampering_and_wrong_group_are_rejected() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    let wrong_key = GroupKey::from_bytes([9; 32]);

    assert_eq!(
        decode_signaling(
            &wrong_key,
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );

    let mut tampered = offer.clone().into_bytes();
    let mid = tampered.len() / 2;
    tampered[mid] = if tampered[mid] == b'A' { b'B' } else { b'A' };
    let tampered = String::from_utf8(tampered).unwrap();
    assert_eq!(
        decode_signaling(
            &key(),
            &tampered,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );

    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([4; 16]),
            NOW
        ),
        Err(InternetError::GroupMismatch)
    );
}

#[test]
fn expired_and_wrong_kind_codes_are_rejected() {
    let offer = encode_signaling(&key(), &message(SignalKind::Offer)).unwrap();
    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Offer,
            GroupId::from_bytes([1; 16]),
            NOW + 600
        ),
        Err(InternetError::SignalingExpired)
    );
    assert_eq!(
        decode_signaling(
            &key(),
            &offer,
            SignalKind::Answer,
            GroupId::from_bytes([1; 16]),
            NOW
        ),
        Err(InternetError::InvalidSignaling)
    );
}

#[test]
fn exchange_ids_are_fresh_and_limits_hold() {
    let a = new_exchange_id().unwrap();
    let b = new_exchange_id().unwrap();
    assert_ne!(a, b);

    let mut too_big = message(SignalKind::Offer);
    too_big.sdp = "x".repeat(MAX_SDP_BYTES + 1);
    assert_eq!(
        encode_signaling(&key(), &too_big),
        Err(InternetError::InvalidSignaling)
    );
}

#[test]
fn relay_candidates_are_rejected_explicitly() {
    let sdp = "v=0\r\n\
a=candidate:1 1 udp 2122260223 10.0.0.2 5000 typ host\r\n\
a=candidate:2 1 udp 1686052607 203.0.113.5 5000 typ srflx raddr 10.0.0.2 rport 5000\r\n\
a=candidate:3 1 udp 41885439 198.51.100.9 3478 typ relay raddr 203.0.113.5 rport 5000\r\n";
    assert_eq!(validate_sdp(sdp), Err(InternetError::RelayNotSupported));

    let no_relay = "v=0\r\n\
a=candidate:1 1 udp 2122260223 10.0.0.2 5000 typ host\r\n\
a=candidate:2 1 udp 1686052607 203.0.113.5 5000 typ srflx raddr 10.0.0.2 rport 5000\r\n";
    validate_sdp(no_relay).unwrap();
}
