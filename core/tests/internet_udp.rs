#![cfg(target_os = "linux")]
#![forbid(unsafe_code)]

use std::net::{IpAddr, SocketAddr, UdpSocket};
use std::thread;
use std::time::{Duration, Instant};

use jumpvoice_core::frame::{open_frame, seal_frame, FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::udp::UdpInternetLink;
use jumpvoice_core::internet::{
    DeliveryClass, InternetConfig, InternetError, LinkEvent, LinkIdentity, LinkState,
};
use jumpvoice_core::invite::GroupKey;

fn xor_mapped_v4(addr: SocketAddr) -> [u8; 12] {
    let ip = match addr.ip() {
        IpAddr::V4(ip) => ip.octets(),
        IpAddr::V6(_) => panic!("test helper expects v4"),
    };
    let port = addr.port() ^ 0x2112;
    let ip = [ip[0] ^ 0x21, ip[1] ^ 0x12, ip[2] ^ 0xA4, ip[3] ^ 0x42];
    [
        0x00,
        0x20,
        0x00,
        0x08,
        0x00,
        0x01,
        (port >> 8) as u8,
        port as u8,
        ip[0],
        ip[1],
        ip[2],
        ip[3],
    ]
}

fn spawn_fake_stun(reply: bool) -> (SocketAddr, thread::JoinHandle<()>) {
    let server = UdpSocket::bind("127.0.0.1:0").unwrap();
    let addr = server.local_addr().unwrap();
    server
        .set_read_timeout(Some(Duration::from_millis(500)))
        .unwrap();
    let handle = thread::spawn(move || {
        let mut buf = [0u8; 128];
        while let Ok((n, source)) = server.recv_from(&mut buf) {
            if !reply || n < 20 || buf[0..2] != [0x00, 0x01] {
                if !reply {
                    break;
                }
                continue;
            }
            let mut response = Vec::new();
            response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
            response.extend_from_slice(&buf[4..20]);
            response.extend_from_slice(&xor_mapped_v4(source));
            server.send_to(&response, source).unwrap();
        }
    });
    (addr, handle)
}

fn config(server: SocketAddr) -> InternetConfig {
    InternetConfig {
        stun_servers: vec![server.to_string()],
        stun_attempts: 2,
        stun_attempt_timeout: Duration::from_millis(200),
        handshake_timeout: Duration::from_secs(5),
        ..Default::default()
    }
}

#[test]
fn two_udp_links_connect_exchange_frames_and_close() {
    let (server, handle) = spawn_fake_stun(true);
    let cfg = config(server);
    let key = GroupKey::from_bytes([7; 32]);
    let group = GroupId::from_bytes([1; 16]);
    let a_identity = LinkIdentity {
        group_id: group,
        node_id: NodeId::from_bytes([2; 16]),
    };
    let b_identity = LinkIdentity {
        group_id: group,
        node_id: NodeId::from_bytes([3; 16]),
    };
    let now = Instant::now();
    let now_unix = 1_800_000_000;

    let offer = UdpInternetLink::start_offer(now, now_unix, &cfg, key, a_identity).unwrap();
    let answer =
        UdpInternetLink::accept_offer(now, now_unix, &cfg, key, b_identity, &offer.code).unwrap();
    let mut a = offer.link;
    let mut b = answer.link;
    a.accept_answer(now, now_unix, &answer.code).unwrap();

    let deadline = Instant::now() + Duration::from_secs(5);
    let mut events_a = Vec::new();
    let mut events_b = Vec::new();
    while Instant::now() < deadline {
        events_a.extend(a.poll(Instant::now()).unwrap());
        events_b.extend(b.poll(Instant::now()).unwrap());
        if a.state() == LinkState::Connected && b.state() == LinkState::Connected {
            break;
        }
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(a.state(), LinkState::Connected);
    assert_eq!(b.state(), LinkState::Connected);

    let control_header = FrameHeader::new(FrameKind::Control, group, a_identity.node_id, 1, 10, 4);
    let control = seal_frame(&key, &control_header, b"control").unwrap();
    a.send_frame(Instant::now(), DeliveryClass::ReliableControl, &control)
        .unwrap();

    let audio_header = FrameHeader::new(FrameKind::Audio, group, a_identity.node_id, 2, 0, 4);
    let audio = seal_frame(&key, &audio_header, b"opus-20ms").unwrap();
    a.send_frame(Instant::now(), DeliveryClass::UnreliableAudio, &audio)
        .unwrap();

    let deadline = Instant::now() + Duration::from_secs(5);
    let mut frames = Vec::new();
    while Instant::now() < deadline && frames.len() < 2 {
        events_b.extend(b.poll(Instant::now()).unwrap());
        frames = events_b
            .iter()
            .filter_map(|e| match e {
                LinkEvent::Frame { delivery, bytes } => Some((*delivery, bytes.clone())),
                _ => None,
            })
            .collect();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(frames.len(), 2);
    let (_, opened) = frames
        .iter()
        .find(|(d, _)| *d == DeliveryClass::ReliableControl)
        .map(|(_, bytes)| open_frame(&key, bytes).unwrap())
        .unwrap();
    assert_eq!(opened, b"control".to_vec());
    assert_eq!(
        a.send_frame(
            Instant::now(),
            DeliveryClass::ReliableControl,
            &vec![0u8; 2049]
        ),
        Err(InternetError::FrameTooLarge)
    );

    a.close(Instant::now());
    b.close(Instant::now());
    assert_eq!(a.state(), LinkState::Closed);
    assert_eq!(b.state(), LinkState::Closed);
    handle.join().unwrap();
}

#[test]
fn stun_failure_is_explicit_and_codes_have_no_relay() {
    let (server, handle) = spawn_fake_stun(false);
    let cfg = config(server);
    let key = GroupKey::from_bytes([7; 32]);
    let identity = LinkIdentity {
        group_id: GroupId::from_bytes([1; 16]),
        node_id: NodeId::from_bytes([2; 16]),
    };
    let result = UdpInternetLink::start_offer(Instant::now(), 1_800_000_000, &cfg, key, identity);
    assert_eq!(result.err(), Some(InternetError::StunUnavailable));
    handle.join().unwrap();

    let (server, handle) = spawn_fake_stun(true);
    let cfg = config(server);
    let offer =
        UdpInternetLink::start_offer(Instant::now(), 1_800_000_000, &cfg, key, identity).unwrap();
    let decoded = jumpvoice_core::internet::signal::decode_signaling(
        &key,
        &offer.code,
        jumpvoice_core::internet::signal::SignalKind::Offer,
        identity.group_id,
        1_800_000_000,
    )
    .unwrap();
    assert!(decoded.sdp.contains("typ host"));
    assert!(decoded.sdp.contains("typ srflx"));
    assert!(!decoded.sdp.contains("typ relay"));
    handle.join().unwrap();
}
