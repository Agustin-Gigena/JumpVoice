use std::fmt;

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};

use crate::ids::GroupId;

const INVITE_PREFIX: &str = "jv1";

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct GroupKey([u8; 32]);

impl GroupKey {
    pub const fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    pub const fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    pub fn generate() -> Result<Self, InviteError> {
        let mut bytes = [0u8; 32];
        getrandom::getrandom(&mut bytes).map_err(|_| InviteError::RandomSource)?;
        Ok(Self(bytes))
    }
}

impl fmt::Debug for GroupKey {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("GroupKey(<redacted>)")
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Invite {
    pub group_id: GroupId,
    pub key: GroupKey,
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum InviteError {
    #[error("invalid invite prefix")]
    InvalidPrefix,
    #[error("unsupported invite version")]
    UnsupportedVersion,
    #[error("invalid invite encoding")]
    InvalidEncoding,
    #[error("invalid group id length")]
    InvalidGroupIdLength,
    #[error("invalid group key length")]
    InvalidKeyLength,
    #[error("random source failed")]
    RandomSource,
}

impl Invite {
    pub const fn new(group_id: GroupId, key: GroupKey) -> Self {
        Self { group_id, key }
    }

    pub fn generate() -> Result<Self, InviteError> {
        let mut group_bytes = [0u8; 16];
        let mut key_bytes = [0u8; 32];
        getrandom::getrandom(&mut group_bytes).map_err(|_| InviteError::RandomSource)?;
        getrandom::getrandom(&mut key_bytes).map_err(|_| InviteError::RandomSource)?;
        Ok(Self {
            group_id: GroupId::from_bytes(group_bytes),
            key: GroupKey::from_bytes(key_bytes),
        })
    }

    pub fn to_code(&self) -> String {
        format!(
            "{INVITE_PREFIX}.{}.{}",
            URL_SAFE_NO_PAD.encode(self.group_id.as_bytes()),
            URL_SAFE_NO_PAD.encode(self.key.as_bytes())
        )
    }

    pub fn parse(code: &str) -> Result<Self, InviteError> {
        let mut parts = code.split('.');
        let prefix = parts.next().ok_or(InviteError::InvalidPrefix)?;
        let group_part = parts.next().ok_or(InviteError::InvalidPrefix)?;
        let key_part = parts.next().ok_or(InviteError::InvalidPrefix)?;
        if parts.next().is_some() {
            return Err(InviteError::InvalidPrefix);
        }

        if prefix != INVITE_PREFIX {
            return if prefix.starts_with("jv") {
                Err(InviteError::UnsupportedVersion)
            } else {
                Err(InviteError::InvalidPrefix)
            };
        }

        let group_bytes = URL_SAFE_NO_PAD
            .decode(group_part)
            .map_err(|_| InviteError::InvalidEncoding)?;
        let group_arr: [u8; 16] = group_bytes
            .as_slice()
            .try_into()
            .map_err(|_| InviteError::InvalidGroupIdLength)?;

        let key_bytes = URL_SAFE_NO_PAD
            .decode(key_part)
            .map_err(|_| InviteError::InvalidEncoding)?;
        let key_arr: [u8; 32] = key_bytes
            .as_slice()
            .try_into()
            .map_err(|_| InviteError::InvalidKeyLength)?;

        Ok(Self {
            group_id: GroupId::from_bytes(group_arr),
            key: GroupKey::from_bytes(key_arr),
        })
    }
}
