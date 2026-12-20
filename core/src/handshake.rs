use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use sha2::Sha256;

use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;
use crate::PROTOCOL_VERSION;

type HmacSha256 = Hmac<Sha256>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Hello {
    pub version: u8,
    pub group_id: GroupId,
    pub node_id: NodeId,
    pub nonce: [u8; 32],
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum HandshakeError {
    #[error("unsupported protocol version")]
    UnsupportedVersion,
    #[error("group id mismatch")]
    GroupMismatch,
    #[error("invalid handshake proof")]
    InvalidProof,
    #[error("random source failed")]
    RandomSource,
    #[error("key derivation failed")]
    KeyDerivation,
}

impl Hello {
    pub fn new(group_id: GroupId, node_id: NodeId) -> Result<Self, HandshakeError> {
        let mut nonce = [0u8; 32];
        getrandom::getrandom(&mut nonce).map_err(|_| HandshakeError::RandomSource)?;
        Ok(Self {
            version: PROTOCOL_VERSION,
            group_id,
            node_id,
            nonce,
        })
    }
}

fn validate_pair(initiator: &Hello, responder: &Hello) -> Result<(), HandshakeError> {
    if initiator.version != PROTOCOL_VERSION || responder.version != PROTOCOL_VERSION {
        return Err(HandshakeError::UnsupportedVersion);
    }
    if initiator.group_id != responder.group_id {
        return Err(HandshakeError::GroupMismatch);
    }
    Ok(())
}

fn transcript(initiator: &Hello, responder: &Hello) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(22 + 16 * 2 + 32 * 2);
    bytes.extend_from_slice(b"jumpvoice-handshake-v1");
    bytes.extend_from_slice(initiator.group_id.as_bytes());
    bytes.extend_from_slice(initiator.node_id.as_bytes());
    bytes.extend_from_slice(&initiator.nonce);
    bytes.extend_from_slice(responder.node_id.as_bytes());
    bytes.extend_from_slice(&responder.nonce);
    bytes
}

pub fn auth_tag(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
) -> Result<[u8; 32], HandshakeError> {
    validate_pair(initiator, responder)?;
    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| HandshakeError::InvalidProof)?;
    mac.update(&transcript(initiator, responder));
    let mut tag = [0u8; 32];
    tag.copy_from_slice(&mac.finalize().into_bytes());
    Ok(tag)
}

pub fn verify_peer(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
    tag: &[u8; 32],
) -> Result<(), HandshakeError> {
    validate_pair(initiator, responder)?;
    let mut mac =
        HmacSha256::new_from_slice(key.as_bytes()).map_err(|_| HandshakeError::InvalidProof)?;
    mac.update(&transcript(initiator, responder));
    mac.verify_slice(tag)
        .map_err(|_| HandshakeError::InvalidProof)
}

pub fn derive_link_key(
    key: &GroupKey,
    initiator: &Hello,
    responder: &Hello,
) -> Result<[u8; 32], HandshakeError> {
    validate_pair(initiator, responder)?;
    let hkdf = Hkdf::<Sha256>::new(Some(initiator.group_id.as_bytes()), key.as_bytes());
    let mut out = [0u8; 32];
    hkdf.expand(&transcript(initiator, responder), &mut out)
        .map_err(|_| HandshakeError::KeyDerivation)?;
    Ok(out)
}
