use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};

use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;
use crate::PROTOCOL_VERSION;

pub const MAX_FRAME_BYTES: usize = 2048;

const HEADER_LEN: usize = 47;
const NONCE_LEN: usize = 12;
const TAG_LEN: usize = 16;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameKind {
    Audio = 1,
    Control = 2,
    Presence = 3,
}

impl FrameKind {
    fn from_u8(value: u8) -> Result<Self, FrameError> {
        match value {
            1 => Ok(Self::Audio),
            2 => Ok(Self::Control),
            3 => Ok(Self::Presence),
            _ => Err(FrameError::InvalidKind),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FrameHeader {
    pub version: u8,
    pub kind: FrameKind,
    pub group_id: GroupId,
    pub source: NodeId,
    pub stream: u32,
    pub seq: u64,
    pub ttl: u8,
}

impl FrameHeader {
    pub fn new(
        kind: FrameKind,
        group_id: GroupId,
        source: NodeId,
        stream: u32,
        seq: u64,
        ttl: u8,
    ) -> Self {
        Self {
            version: PROTOCOL_VERSION,
            kind,
            group_id,
            source,
            stream,
            seq,
            ttl,
        }
    }

    fn encode(&self, out: &mut Vec<u8>) {
        out.push(self.version);
        out.push(self.kind as u8);
        out.extend_from_slice(self.group_id.as_bytes());
        out.extend_from_slice(self.source.as_bytes());
        out.extend_from_slice(&self.stream.to_be_bytes());
        out.extend_from_slice(&self.seq.to_be_bytes());
        out.push(self.ttl);
    }

    fn decode(bytes: &[u8]) -> Result<Self, FrameError> {
        if bytes.len() != HEADER_LEN {
            return Err(FrameError::InvalidLength);
        }
        let version = bytes[0];
        let kind = FrameKind::from_u8(bytes[1])?;
        let group_id = GroupId::from_bytes(
            bytes[2..18]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let source = NodeId::from_bytes(
            bytes[18..34]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let stream = u32::from_be_bytes(
            bytes[34..38]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let seq = u64::from_be_bytes(
            bytes[38..46]
                .try_into()
                .map_err(|_| FrameError::InvalidLength)?,
        );
        let ttl = bytes[46];
        Ok(Self {
            version,
            kind,
            group_id,
            source,
            stream,
            seq,
            ttl,
        })
    }
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum FrameError {
    #[error("frame is too short")]
    TooShort,
    #[error("frame exceeds maximum size")]
    TooLarge,
    #[error("unsupported frame version")]
    UnsupportedVersion,
    #[error("invalid frame kind")]
    InvalidKind,
    #[error("invalid frame length")]
    InvalidLength,
    #[error("frame authentication failed")]
    Crypto,
}

pub fn seal_frame(
    key: &GroupKey,
    header: &FrameHeader,
    plaintext: &[u8],
) -> Result<Vec<u8>, FrameError> {
    let total = HEADER_LEN + NONCE_LEN + plaintext.len() + TAG_LEN;
    if total > MAX_FRAME_BYTES {
        return Err(FrameError::TooLarge);
    }

    let cipher = ChaCha20Poly1305::new(Key::from_slice(key.as_bytes()));
    let mut nonce_bytes = [0u8; NONCE_LEN];
    getrandom::getrandom(&mut nonce_bytes).map_err(|_| FrameError::Crypto)?;
    let nonce = Nonce::from_slice(&nonce_bytes);

    let mut header_bytes = Vec::with_capacity(HEADER_LEN);
    header.encode(&mut header_bytes);
    let ciphertext = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad: &header_bytes,
            },
        )
        .map_err(|_| FrameError::Crypto)?;

    let mut out = Vec::with_capacity(total);
    out.extend_from_slice(&header_bytes);
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ciphertext);
    Ok(out)
}

pub fn open_frame(key: &GroupKey, bytes: &[u8]) -> Result<(FrameHeader, Vec<u8>), FrameError> {
    if bytes.len() < HEADER_LEN + NONCE_LEN + TAG_LEN {
        return Err(FrameError::TooShort);
    }
    if bytes.len() > MAX_FRAME_BYTES {
        return Err(FrameError::TooLarge);
    }

    let header = FrameHeader::decode(&bytes[..HEADER_LEN])?;
    if header.version != PROTOCOL_VERSION {
        return Err(FrameError::UnsupportedVersion);
    }

    let cipher = ChaCha20Poly1305::new(Key::from_slice(key.as_bytes()));
    let nonce = Nonce::from_slice(&bytes[HEADER_LEN..HEADER_LEN + NONCE_LEN]);
    let plaintext = cipher
        .decrypt(
            nonce,
            Payload {
                msg: &bytes[HEADER_LEN + NONCE_LEN..],
                aad: &bytes[..HEADER_LEN],
            },
        )
        .map_err(|_| FrameError::Crypto)?;

    Ok((header, plaintext))
}

#[derive(Debug, Default)]
pub struct ReplayWindow {
    highest: Option<u64>,
    seen: u64,
}

impl ReplayWindow {
    const WINDOW: u64 = 64;

    pub fn new() -> Self {
        Self::default()
    }

    pub fn accept(&mut self, seq: u64) -> bool {
        match self.highest {
            None => {
                self.highest = Some(seq);
                self.seen = 1;
                true
            }
            Some(highest) if seq > highest => {
                let shift = seq - highest;
                if shift >= Self::WINDOW {
                    self.seen = 1;
                } else {
                    self.seen = (self.seen << shift) | 1;
                }
                self.highest = Some(seq);
                true
            }
            Some(highest) => {
                let age = highest - seq;
                if age >= Self::WINDOW {
                    return false;
                }
                let bit = 1u64 << age;
                if self.seen & bit != 0 {
                    false
                } else {
                    self.seen |= bit;
                    true
                }
            }
        }
    }
}
