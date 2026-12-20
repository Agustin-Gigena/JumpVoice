#![forbid(unsafe_code)]

use std::net::SocketAddr;
use std::time::{Duration, Instant};

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::engine::WebRtcEngine;
use jumpvoice_core::internet::reconnect::{BackoffConfig, ReconnectController};
use jumpvoice_core::internet::signal::{
    decode_signaling, encode_signaling, validate_sdp, SignalKind, SignalingMessage,
};
use jumpvoice_core::internet::{InternetConfig, InternetError, LinkEvent, LinkIdentity, LinkState};
use jumpvoice_core::invite::GroupKey;

fn backoff_config() -> BackoffConfig {
    BackoffConfig {
        initial: Duration::from_millis(500),
        max: Duration::from_secs(4),
        multiplier: 2,
        max_attempts: 3,
    }
}

#[test]
fn awkward_disconnect_schedules_exponential_retries_then_unavailable() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    assert_eq!(controller.state(), LinkState::Connecting);

    let events = controller.on_connected(start);
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Connected)]);
    assert_eq!(controller.state(), LinkState::Connected);

    let events = controller.on_disconnected(start);
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Reconnecting),
            LinkEvent::ReconnectScheduled {
                attempt: 1,
                delay: Duration::from_millis(500),
            },
        ]
    );
    assert_eq!(
        controller.next_deadline(),
        Some(start + Duration::from_millis(500))
    );
    assert!(controller.poll_timeout(start).is_none());

    let events = controller
        .poll_timeout(start + Duration::from_millis(500))
        .unwrap();
    assert_eq!(
        events,
        vec![LinkEvent::ReconnectScheduled {
            attempt: 2,
            delay: Duration::from_millis(1000),
        }]
    );

    let events = controller
        .poll_timeout(start + Duration::from_millis(1500))
        .unwrap();
    assert_eq!(
        events,
        vec![LinkEvent::ReconnectScheduled {
            attempt: 3,
            delay: Duration::from_millis(2000),
        }]
    );

    let events = controller
        .poll_timeout(start + Duration::from_millis(3500))
        .unwrap();
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Unavailable),
            LinkEvent::Failed(InternetError::NoDirectRoute),
        ]
    );
    assert_eq!(controller.state(), LinkState::Unavailable);
    assert_eq!(controller.next_deadline(), None);
    assert!(controller
        .poll_timeout(start + Duration::from_secs(60))
        .is_none());
}

#[test]
fn reconnecting_resets_backoff_and_close_stops_retries() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    controller.on_connected(start);
    let _ = controller.on_disconnected(start);
    let events = controller.on_connected(start + Duration::from_millis(250));
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Connected)]);
    assert_eq!(controller.next_deadline(), None);

    let events = controller.on_disconnected(start + Duration::from_millis(300));
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Reconnecting),
            LinkEvent::ReconnectScheduled {
                attempt: 1,
                delay: Duration::from_millis(500),
            },
        ]
    );
    let events = controller.close();
    assert_eq!(events, vec![LinkEvent::StateChanged(LinkState::Closed)]);
    assert_eq!(controller.state(), LinkState::Closed);
    assert!(controller
        .poll_timeout(start + Duration::from_secs(60))
        .is_none());
}

#[test]
fn explicit_failures_are_reported_once() {
    let start = Instant::now();
    let mut controller = ReconnectController::new(backoff_config());
    controller.on_connected(start);
    let events = controller.force_unavailable();
    assert_eq!(
        events,
        vec![
            LinkEvent::StateChanged(LinkState::Unavailable),
            LinkEvent::Failed(InternetError::NoDirectRoute),
        ]
    );
    assert!(controller.force_unavailable().is_empty());
    assert_eq!(controller.state(), LinkState::Unavailable);
}

#[test]
fn invalid_key_is_rejected_before_any_engine() {
    let key = GroupKey::from_bytes([7; 32]);
    let wrong = GroupKey::from_bytes([9; 32]);
    let group = GroupId::from_bytes([1; 16]);
    let node = NodeId::from_bytes([2; 16]);
    let message = SignalingMessage {
        kind: SignalKind::Offer,
        group_id: group,
        from: node,
        exchange_id: [3; 16],
        expires_at_unix: 1_800_000_600,
        sdp: "v=0\r\n".to_string(),
    };
    let code = encode_signaling(&key, &message).unwrap();
    assert_eq!(
        decode_signaling(&wrong, &code, SignalKind::Offer, group, 1_800_000_000),
        Err(InternetError::InvalidSignaling)
    );
    let _ = LinkIdentity {
        group_id: group,
        node_id: node,
    };
}

#[test]
fn signaling_never_contains_turn_or_relay_candidates() {
    let now = Instant::now();
    let key = GroupKey::from_bytes([7; 32]);
    let group = GroupId::from_bytes([1; 16]);
    let node = NodeId::from_bytes([2; 16]);
    let identity = LinkIdentity {
        group_id: group,
        node_id: node,
    };
    let local: SocketAddr = "10.0.0.1:5000".parse().unwrap();
    let srflx: SocketAddr = "203.0.113.1:5000".parse().unwrap();
    let config = InternetConfig {
        handshake_timeout: Duration::from_secs(5),
        ..Default::default()
    };

    let offer =
        WebRtcEngine::create_offer(now, 1_800_000_000, key, identity, local, srflx, &config)
            .unwrap();
    let decoded =
        decode_signaling(&key, &offer.code, SignalKind::Offer, group, 1_800_000_000).unwrap();
    assert!(decoded.sdp.contains("typ host"));
    assert!(decoded.sdp.contains("typ srflx"));
    assert!(!decoded.sdp.contains("typ relay"));
    assert!(!decoded.sdp.to_ascii_uppercase().contains("TURN"));

    let relay_sdp = "v=0\r\n\
a=candidate:1 1 udp 41885439 198.51.100.9 3478 typ relay raddr 203.0.113.5 rport 5000\r\n";
    assert_eq!(
        validate_sdp(relay_sdp),
        Err(InternetError::RelayNotSupported)
    );
}
