use std::io::ErrorKind;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, ToSocketAddrs, UdpSocket};

use super::error::InternetError;
use super::InternetConfig;

const COOKIE: [u8; 4] = [0x21, 0x12, 0xA4, 0x42];
const BINDING_REQUEST: [u8; 2] = [0x00, 0x01];
const BINDING_RESPONSE: [u8; 2] = [0x01, 0x01];
const XOR_MAPPED_ADDRESS: u16 = 0x0020;
const HEADER_LEN: usize = 20;

#[derive(Debug)]
pub struct DiscoveredSocket {
    pub socket: UdpSocket,
    pub local_addr: SocketAddr,
    pub srflx_addr: SocketAddr,
}

pub fn encode_binding_request(transaction_id: [u8; 12]) -> [u8; 20] {
    let mut request = [0u8; 20];
    request[0..2].copy_from_slice(&BINDING_REQUEST);
    request[4..8].copy_from_slice(&COOKIE);
    request[8..20].copy_from_slice(&transaction_id);
    request
}

pub fn decode_binding_response(
    packet: &[u8],
    transaction_id: &[u8; 12],
) -> Result<SocketAddr, InternetError> {
    if packet.len() < HEADER_LEN
        || packet[0..2] != BINDING_RESPONSE
        || packet[4..8] != COOKIE
        || packet[8..20] != transaction_id[..]
    {
        return Err(InternetError::StunUnavailable);
    }
    let message_length = u16::from_be_bytes([packet[2], packet[3]]) as usize;
    if !message_length.is_multiple_of(4) || packet.len() != HEADER_LEN + message_length {
        return Err(InternetError::StunUnavailable);
    }

    let mut pos = HEADER_LEN;
    while pos < packet.len() {
        if pos + 4 > packet.len() {
            return Err(InternetError::StunUnavailable);
        }
        let attr_type = u16::from_be_bytes([packet[pos], packet[pos + 1]]);
        let attr_len = u16::from_be_bytes([packet[pos + 2], packet[pos + 3]]) as usize;
        let value_start = pos + 4;
        let value_end = value_start
            .checked_add(attr_len)
            .ok_or(InternetError::StunUnavailable)?;
        if value_end > packet.len() {
            return Err(InternetError::StunUnavailable);
        }
        let padded = (attr_len + 3) & !3;
        let next = value_start
            .checked_add(padded)
            .ok_or(InternetError::StunUnavailable)?;
        if next > packet.len() {
            return Err(InternetError::StunUnavailable);
        }
        if attr_type == XOR_MAPPED_ADDRESS {
            return decode_xor_mapped(&packet[value_start..value_end], transaction_id);
        }
        pos = next;
    }
    Err(InternetError::StunUnavailable)
}

fn decode_xor_mapped(value: &[u8], transaction_id: &[u8; 12]) -> Result<SocketAddr, InternetError> {
    if value.len() < 4 || value[0] != 0 {
        return Err(InternetError::StunUnavailable);
    }
    let port = u16::from_be_bytes([value[2], value[3]]) ^ 0x2112;
    match value[1] {
        0x01 => {
            if value.len() != 8 {
                return Err(InternetError::StunUnavailable);
            }
            let ip = Ipv4Addr::new(
                value[4] ^ COOKIE[0],
                value[5] ^ COOKIE[1],
                value[6] ^ COOKIE[2],
                value[7] ^ COOKIE[3],
            );
            Ok(SocketAddr::new(IpAddr::V4(ip), port))
        }
        0x02 => {
            if value.len() != 20 {
                return Err(InternetError::StunUnavailable);
            }
            let mut mask = [0u8; 16];
            mask[..4].copy_from_slice(&COOKIE);
            mask[4..].copy_from_slice(transaction_id);
            let mut octets = [0u8; 16];
            for index in 0..16 {
                octets[index] = value[4 + index] ^ mask[index];
            }
            Ok(SocketAddr::new(IpAddr::V6(Ipv6Addr::from(octets)), port))
        }
        _ => Err(InternetError::StunUnavailable),
    }
}

pub fn bind_and_discover(
    server: &str,
    config: &InternetConfig,
) -> Result<DiscoveredSocket, InternetError> {
    let remote = server
        .to_socket_addrs()
        .map_err(|_| InternetError::StunUnavailable)?
        .next()
        .ok_or(InternetError::StunUnavailable)?;

    let probe = UdpSocket::bind(if remote.is_ipv4() {
        "0.0.0.0:0"
    } else {
        "[::]:0"
    })
    .map_err(|e| InternetError::Io(e.to_string()))?;
    probe
        .connect(remote)
        .map_err(|e| InternetError::Io(e.to_string()))?;
    let local_ip = probe
        .local_addr()
        .map_err(|e| InternetError::Io(e.to_string()))?
        .ip();
    drop(probe);

    let socket = UdpSocket::bind(SocketAddr::new(local_ip, 0))
        .map_err(|e| InternetError::Io(e.to_string()))?;
    let local_addr = socket
        .local_addr()
        .map_err(|e| InternetError::Io(e.to_string()))?;
    socket
        .set_read_timeout(Some(config.stun_attempt_timeout))
        .map_err(|e| InternetError::Io(e.to_string()))?;

    let attempts = config.stun_attempts.max(1);
    for _ in 0..attempts {
        let mut transaction_id = [0u8; 12];
        getrandom::getrandom(&mut transaction_id)
            .map_err(|_| InternetError::Io("random source failed".into()))?;
        let request = encode_binding_request(transaction_id);
        socket
            .send_to(&request, remote)
            .map_err(|e| InternetError::Io(e.to_string()))?;

        let mut buf = [0u8; 1500];
        loop {
            match socket.recv_from(&mut buf) {
                Ok((n, _source)) => {
                    if let Ok(srflx_addr) = decode_binding_response(&buf[..n], &transaction_id) {
                        return Ok(DiscoveredSocket {
                            socket,
                            local_addr,
                            srflx_addr,
                        });
                    }
                }
                Err(error)
                    if matches!(error.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) =>
                {
                    break;
                }
                Err(error) if error.kind() == ErrorKind::Interrupted => continue,
                Err(error) => return Err(InternetError::Io(error.to_string())),
            }
        }
    }
    Err(InternetError::StunUnavailable)
}

pub fn bind_and_discover_any(config: &InternetConfig) -> Result<DiscoveredSocket, InternetError> {
    for server in &config.stun_servers {
        if let Ok(discovered) = bind_and_discover(server, config) {
            return Ok(discovered);
        }
    }
    Err(InternetError::StunUnavailable)
}
