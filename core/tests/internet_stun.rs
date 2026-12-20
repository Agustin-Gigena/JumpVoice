#![forbid(unsafe_code)]

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, UdpSocket};
use std::thread;
use std::time::Duration;

use jumpvoice_core::internet::stun::{
    bind_and_discover, decode_binding_response, encode_binding_request,
};
use jumpvoice_core::internet::{InternetConfig, InternetError};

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
    let handle = thread::spawn(move || {
        let mut buf = [0u8; 128];
        let (n, source) = server.recv_from(&mut buf).unwrap();
        if !reply || n < 20 || buf[0..2] != [0x00, 0x01] {
            return;
        }
        let mut response = Vec::new();
        response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
        response.extend_from_slice(&buf[4..20]);
        response.extend_from_slice(&xor_mapped_v4(source));
        server.send_to(&response, source).unwrap();
    });
    (addr, handle)
}

#[test]
fn codec_encodes_request_and_decodes_xor_mapped_address() {
    let tid = [9u8; 12];
    let request = encode_binding_request(tid);
    assert_eq!(request[0..2], [0x00, 0x01]);
    assert_eq!(&request[4..8], &[0x21, 0x12, 0xA4, 0x42]);
    assert_eq!(&request[8..20], &tid);

    let mapped = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(203, 0, 113, 5)), 40000);
    let mut response = Vec::new();
    response.extend_from_slice(&[0x01, 0x01, 0x00, 0x0C]);
    response.extend_from_slice(&[0x21, 0x12, 0xA4, 0x42]);
    response.extend_from_slice(&tid);
    response.extend_from_slice(&xor_mapped_v4(mapped));
    assert_eq!(decode_binding_response(&response, &tid), Ok(mapped));
    assert_eq!(
        decode_binding_response(&response, &[8u8; 12]),
        Err(InternetError::StunUnavailable)
    );
}

#[test]
fn codec_decodes_xor_mapped_ipv6_address() {
    let tid = [7u8; 12];
    let mapped = SocketAddr::new(
        IpAddr::V6(Ipv6Addr::new(0x2001, 0xdb8, 0, 0, 0, 0, 0, 0x1234)),
        34567,
    );
    let port = mapped.port() ^ 0x2112;
    let mut mask = [0u8; 16];
    mask[..4].copy_from_slice(&[0x21, 0x12, 0xA4, 0x42]);
    mask[4..].copy_from_slice(&tid);
    let octets = match mapped.ip() {
        IpAddr::V6(ip) => ip.octets(),
        IpAddr::V4(_) => panic!("test helper expects v6"),
    };
    let mut xor_ip = [0u8; 16];
    for index in 0..16 {
        xor_ip[index] = octets[index] ^ mask[index];
    }

    let mut response = Vec::new();
    response.extend_from_slice(&[0x01, 0x01, 0x00, 0x18]);
    response.extend_from_slice(&[0x21, 0x12, 0xA4, 0x42]);
    response.extend_from_slice(&tid);
    response.extend_from_slice(&[0x00, 0x20, 0x00, 0x14, 0x00, 0x02]);
    response.extend_from_slice(&port.to_be_bytes());
    response.extend_from_slice(&xor_ip);

    assert_eq!(decode_binding_response(&response, &tid), Ok(mapped));
}

#[test]
fn discover_returns_host_socket_and_srflx_address() {
    let (server, handle) = spawn_fake_stun(true);
    let cfg = InternetConfig {
        stun_attempts: 2,
        stun_attempt_timeout: Duration::from_millis(300),
        ..Default::default()
    };

    let discovered = bind_and_discover(&server.to_string(), &cfg).unwrap();
    assert_eq!(discovered.local_addr.ip(), IpAddr::V4(Ipv4Addr::LOCALHOST));
    assert_eq!(discovered.srflx_addr, discovered.local_addr);
    assert!(discovered.socket.local_addr().is_ok());
    handle.join().unwrap();
}

#[test]
fn missing_stun_response_fails_explicitly() {
    let (server, handle) = spawn_fake_stun(false);
    let cfg = InternetConfig {
        stun_attempts: 1,
        stun_attempt_timeout: Duration::from_millis(100),
        ..Default::default()
    };

    assert_eq!(
        bind_and_discover(&server.to_string(), &cfg).unwrap_err(),
        InternetError::StunUnavailable
    );
    handle.join().unwrap();
}
