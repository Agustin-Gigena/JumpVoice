use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use hmac::{Hmac, Mac};
use sha2::Sha256;

use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;

use super::error::InternetError;

type HmacSha256 = Hmac<Sha256>;

pub const OFFER_PREFIX: &str = "jvo1";
pub const ANSWER_PREFIX: &str = "jva1";
pub const MAX_SDP_BYTES: usize = 4096;
pub const MAX_SIGNALING_CODE_BYTES: usize = 8192;

const FIXED_PAYLOAD_LEN: usize = 16 + 16 + 16 + 8 + 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SignalKind {
    Offer,
    Answer,
}

impl SignalKind {
    fn prefix(self) -> &'static str {
        match self {
            SignalKind::Offer => OFFER_PREFIX,
            SignalKind::Answer => ANSWER_PREFIX,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SignalingMessage {
    pub kind: SignalKind,
    pub group_id: GroupId,
    pub from: NodeId,
    pub exchange_id: [u8; 16],
    pub expires_at_unix: u64,
    pub sdp: String,
}

pub fn new_exchange_id() -> Result<[u8; 16], InternetError> {
    let mut id = [0u8; 16];
    getrandom::getrandom(&mut id).map_err(|_| InternetError::Io("random source failed".into()))?;
    Ok(id)
}

pub fn validate_sdp(sdp: &str) -> Result<(), InternetError> {
    if sdp.is_empty() || sdp.len() > MAX_SDP_BYTES || sdp.as_bytes().contains(&0) {
        return Err(InternetError::InvalidSignaling);
    }
    for line in sdp.lines() {
        let line = line.trim();
        if let Some(rest) = line.strip_prefix("a=candidate:") {
            let mut tokens = rest.split_whitespace();
            let mut kind = None;
            while let Some(token) = tokens.next() {
                if token == "typ" {
                    kind = tokens.next();
                    break;
                }
            }
            let kind = kind.ok_or(InternetError::InvalidSignaling)?;
            match kind {
                "host" | "srflx" => {}
                "relay" => return Err(InternetError::RelayNotSupported),
                _ => return Err(InternetError::InvalidSignaling),
            }
        }
    }
    Ok(())
}

fn tag_for(key: &GroupKey, prefix: &str, payload: &[u8]) -> Result<[u8; 32], InternetError> {
    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| InternetError::InvalidSignaling)?;
    mac.update(prefix.as_bytes());
    mac.update(payload);
    let bytes = mac.finalize().into_bytes();
    let mut tag = [0u8; 32];
    tag.copy_from_slice(&bytes);
    Ok(tag)
}

pub fn encode_signaling(
    key: &GroupKey,
    message: &SignalingMessage,
) -> Result<String, InternetError> {
    validate_sdp(&message.sdp)?;
    if message.sdp.len() > MAX_SDP_BYTES {
        return Err(InternetError::InvalidSignaling);
    }
    let prefix = message.kind.prefix();
    let mut payload = Vec::with_capacity(FIXED_PAYLOAD_LEN + message.sdp.len());
    payload.extend_from_slice(message.group_id.as_bytes());
    payload.extend_from_slice(message.from.as_bytes());
    payload.extend_from_slice(&message.exchange_id);
    payload.extend_from_slice(&message.expires_at_unix.to_be_bytes());
    payload.extend_from_slice(&(message.sdp.len() as u16).to_be_bytes());
    payload.extend_from_slice(message.sdp.as_bytes());

    let tag = tag_for(key, prefix, &payload)?;
    let code = format!(
        "{}.{}.{}",
        prefix,
        URL_SAFE_NO_PAD.encode(&payload),
        URL_SAFE_NO_PAD.encode(tag)
    );
    if code.len() > MAX_SIGNALING_CODE_BYTES {
        return Err(InternetError::InvalidSignaling);
    }
    Ok(code)
}

pub fn decode_signaling(
    key: &GroupKey,
    code: &str,
    expected_kind: SignalKind,
    expected_group: GroupId,
    now_unix: u64,
) -> Result<SignalingMessage, InternetError> {
    if code.len() > MAX_SIGNALING_CODE_BYTES {
        return Err(InternetError::InvalidSignaling);
    }
    let mut parts = code.split('.');
    let prefix = parts.next().ok_or(InternetError::InvalidSignaling)?;
    let payload_part = parts.next().ok_or(InternetError::InvalidSignaling)?;
    let tag_part = parts.next().ok_or(InternetError::InvalidSignaling)?;
    if parts.next().is_some() || prefix != expected_kind.prefix() {
        return Err(InternetError::InvalidSignaling);
    }

    let payload = URL_SAFE_NO_PAD
        .decode(payload_part)
        .map_err(|_| InternetError::InvalidSignaling)?;
    let tag = URL_SAFE_NO_PAD
        .decode(tag_part)
        .map_err(|_| InternetError::InvalidSignaling)?;
    if tag.len() != 32 {
        return Err(InternetError::InvalidSignaling);
    }

    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| InternetError::InvalidSignaling)?;
    mac.update(prefix.as_bytes());
    mac.update(&payload);
    mac.verify_slice(&tag)
        .map_err(|_| InternetError::InvalidSignaling)?;

    if payload.len() < FIXED_PAYLOAD_LEN {
        return Err(InternetError::InvalidSignaling);
    }
    let sdp_len = u16::from_be_bytes([payload[56], payload[57]]) as usize;
    if payload.len() != FIXED_PAYLOAD_LEN + sdp_len {
        return Err(InternetError::InvalidSignaling);
    }
    let sdp = std::str::from_utf8(&payload[58..])
        .map_err(|_| InternetError::InvalidSignaling)?
        .to_string();

    let mut group_bytes = [0u8; 16];
    group_bytes.copy_from_slice(&payload[0..16]);
    let group_id = GroupId::from_bytes(group_bytes);
    let mut from_bytes = [0u8; 16];
    from_bytes.copy_from_slice(&payload[16..32]);
    let from = NodeId::from_bytes(from_bytes);
    let mut exchange_id = [0u8; 16];
    exchange_id.copy_from_slice(&payload[32..48]);
    let expires_at_unix = u64::from_be_bytes([
        payload[48],
        payload[49],
        payload[50],
        payload[51],
        payload[52],
        payload[53],
        payload[54],
        payload[55],
    ]);

    if now_unix >= expires_at_unix {
        return Err(InternetError::SignalingExpired);
    }
    if group_id != expected_group {
        return Err(InternetError::GroupMismatch);
    }
    validate_sdp(&sdp)?;

    Ok(SignalingMessage {
        kind: expected_kind,
        group_id,
        from,
        exchange_id,
        expires_at_unix,
        sdp,
    })
}
