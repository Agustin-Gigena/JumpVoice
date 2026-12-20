#![forbid(unsafe_code)]

mod support;

use std::net::SocketAddr;
use std::time::{Duration, Instant};

use jumpvoice_core::frame::{open_frame, seal_frame, FrameHeader, FrameKind, ReplayWindow};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::engine::WebRtcEngine;
use jumpvoice_core::internet::{
    DeliveryClass, InternetConfig, InternetError, LinkEvent, LinkIdentity, LinkState,
};
use jumpvoice_core::invite::GroupKey;
use support::VirtualNet;

const GROUP: GroupId = GroupId::from_bytes([1; 16]);
const A: NodeId = NodeId::from_bytes([2; 16]);
const B: NodeId = NodeId::from_bytes([3; 16]);

fn key() -> GroupKey {
    GroupKey::from_bytes([7; 32])
}

fn config() -> InternetConfig {
    InternetConfig {
        handshake_timeout: Duration::from_secs(5),
        ..Default::default()
    }
}

fn identity(node: NodeId) -> LinkIdentity {
    LinkIdentity {
        group_id: GROUP,
        node_id: node,
    }
}

fn connect_pair() -> (
    WebRtcEngine,
    WebRtcEngine,
    SocketAddr,
    SocketAddr,
    VirtualNet,
) {
    let now = Instant::now();
    let local_a: SocketAddr = "10.0.0.1:5000".parse().unwrap();
    let srflx_a: SocketAddr = "203.0.113.1:5000".parse().unwrap();
    let local_b: SocketAddr = "10.0.0.2:6000".parse().unwrap();
    let srflx_b: SocketAddr = "203.0.113.2:6000".parse().unwrap();

    let offer = WebRtcEngine::create_offer(
        now,
        1_800_000_000,
        key(),
        identity(A),
        local_a,
        srflx_a,
        &config(),
    )
    .unwrap();
    let answer = WebRtcEngine::accept_offer(
        now,
        1_800_000_000,
        key(),
        identity(B),
        local_b,
        srflx_b,
        &offer.code,
        &config(),
    )
    .unwrap();
    let mut a = offer.engine;
    let b = answer.engine;
    let offer_output = offer.output;
    let answer_output = answer.output;
    let answer_applied = a.accept_answer(now, 1_800_000_000, &answer.code).unwrap();

    let mut net = VirtualNet::new(now);
    net.attach(local_a, srflx_a);
    net.attach(local_b, srflx_b);
    net.enqueue(local_a, offer_output);
    net.enqueue(local_b, answer_output);
    net.enqueue(local_a, answer_applied);
    (a, b, local_a, local_b, net)
}

fn drive_until_connected(
    a: &mut WebRtcEngine,
    b: &mut WebRtcEngine,
    local_a: SocketAddr,
    local_b: SocketAddr,
    net: &mut VirtualNet,
) -> (Vec<LinkEvent>, Vec<LinkEvent>) {
    let mut events_a = Vec::new();
    let mut events_b = Vec::new();
    for _ in 0..200 {
        for (local, event) in net.deliver_once(&mut [(a, local_a), (b, local_b)]) {
            if local == local_a {
                events_a.push(event);
            } else if local == local_b {
                events_b.push(event);
            }
        }
        let mut out_a = a.handle_timeout(net.now);
        events_a.extend(std::mem::take(&mut out_a.events));
        net.enqueue(local_a, out_a);
        let mut out_b = b.handle_timeout(net.now);
        events_b.extend(std::mem::take(&mut out_b.events));
        net.enqueue(local_b, out_b);
        if a.state() == LinkState::Connected && b.state() == LinkState::Connected {
            return (events_a, events_b);
        }
        net.now += Duration::from_millis(20);
    }
    panic!(
        "engines did not connect: a={:?} b={:?}",
        a.state(),
        b.state()
    );
}

#[test]
fn offer_and_answer_authenticate_and_connect_over_virtual_net() {
    let (mut a, mut b, la, lb, mut net) = connect_pair();
    let (ea, eb) = drive_until_connected(&mut a, &mut b, la, lb, &mut net);
    assert!(ea.contains(&LinkEvent::StateChanged(LinkState::Connected)));
    assert!(eb.contains(&LinkEvent::StateChanged(LinkState::Connected)));
}

#[test]
fn wrong_key_and_wrong_answer_exchange_are_rejected() {
    let now = Instant::now();
    let la: SocketAddr = "10.0.0.1:5000".parse().unwrap();
    let sa: SocketAddr = "203.0.113.1:5000".parse().unwrap();
    let lb: SocketAddr = "10.0.0.2:6000".parse().unwrap();
    let sb: SocketAddr = "203.0.113.2:6000".parse().unwrap();
    let offer =
        WebRtcEngine::create_offer(now, 1_800_000_000, key(), identity(A), la, sa, &config())
            .unwrap();

    assert_eq!(
        WebRtcEngine::accept_offer(
            now,
            1_800_000_000,
            GroupKey::from_bytes([9; 32]),
            identity(B),
            lb,
            sb,
            &offer.code,
            &config(),
        )
        .err(),
        Some(InternetError::InvalidSignaling)
    );

    let wrong = WebRtcEngine::accept_offer(
        now,
        1_800_000_000,
        key(),
        identity(B),
        lb,
        sb,
        &offer.code,
        &config(),
    )
    .unwrap();
    let mut other_offer =
        WebRtcEngine::create_offer(now, 1_800_000_000, key(), identity(A), la, sa, &config())
            .unwrap();
    assert_eq!(
        other_offer
            .engine
            .accept_answer(now, 1_800_000_000, &wrong.code)
            .err(),
        Some(InternetError::ExchangeMismatch)
    );
}

#[test]
fn frames_cross_audio_and_control_channels_and_replay_is_rejected() {
    let (mut a, mut b, la, lb, mut net) = connect_pair();
    drive_until_connected(&mut a, &mut b, la, lb, &mut net);

    let control_header = FrameHeader::new(FrameKind::Control, GROUP, A, 1, 10, 4);
    let control = seal_frame(&key(), &control_header, b"control").unwrap();
    let audio_header = FrameHeader::new(FrameKind::Audio, GROUP, A, 2, 0, 4);
    let audio = seal_frame(&key(), &audio_header, b"opus-20ms").unwrap();

    let out_a = a
        .send_frame(net.now, DeliveryClass::ReliableControl, &control)
        .unwrap();
    net.enqueue(la, out_a);
    let out_b = a
        .send_frame(net.now, DeliveryClass::UnreliableAudio, &audio)
        .unwrap();
    net.enqueue(la, out_b);

    let mut events_b = Vec::new();
    for _ in 0..20 {
        for (local, event) in net.deliver_once(&mut [(&mut a, la), (&mut b, lb)]) {
            if local == lb {
                events_b.push(event);
            }
        }
        let out_a = a.handle_timeout(net.now);
        net.enqueue(la, out_a);
        let mut out_b = b.handle_timeout(net.now);
        events_b.extend(std::mem::take(&mut out_b.events));
        net.enqueue(lb, out_b);
        if events_b
            .iter()
            .filter(|e| matches!(e, LinkEvent::Frame { .. }))
            .count()
            >= 2
        {
            break;
        }
        net.now += Duration::from_millis(10);
    }

    let frames: Vec<_> = events_b
        .iter()
        .filter_map(|e| match e {
            LinkEvent::Frame { delivery, bytes } => Some((*delivery, bytes.clone())),
            _ => None,
        })
        .collect();
    assert_eq!(frames.len(), 2);
    let (_, opened_control) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::ReliableControl)
        .map(|(_, b)| open_frame(&key(), b).unwrap())
        .unwrap();
    assert_eq!(opened_control, b"control".to_vec());

    let (_, opened_audio) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::UnreliableAudio)
        .map(|(_, b)| open_frame(&key(), b).unwrap())
        .unwrap();
    assert_eq!(opened_audio, b"opus-20ms".to_vec());

    let mut replay = ReplayWindow::new();
    assert!(replay.accept(0));
    assert!(!replay.accept(0));
    assert_eq!(
        a.send_frame(net.now, DeliveryClass::ReliableControl, &vec![0u8; 2049]),
        Err(InternetError::FrameTooLarge)
    );
}

#[test]
fn dropped_network_fails_explicitly_without_relay() {
    let (mut a, mut b, _la, _lb, mut net) = connect_pair();
    net.drop_all = true;
    let mut events_a = Vec::new();
    for _ in 0..300 {
        events_a.extend(a.handle_timeout(net.now).events);
        let _ = b.handle_timeout(net.now);
        if a.state() == LinkState::Unavailable {
            break;
        }
        net.now += Duration::from_millis(20);
    }
    assert_eq!(a.state(), LinkState::Unavailable);
    assert!(events_a.contains(&LinkEvent::Failed(InternetError::NoDirectRoute)));
}
