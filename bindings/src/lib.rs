uniffi::setup_scaffolding!();

pub mod audio;
pub mod link_verify;
pub mod session;

use jumpvoice_core::invite::{Invite, InviteError};

#[derive(Debug, uniffi::Error)]
pub enum FfiError {
    InvalidInvite { reason: String },
    Audio { reason: String },
    Internet { reason: String },
    RandomFailure,
}

impl std::fmt::Display for FfiError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidInvite { reason } => write!(f, "invalid invite: {reason}"),
            Self::Audio { reason } => write!(f, "audio error: {reason}"),
            Self::Internet { reason } => write!(f, "internet error: {reason}"),
            Self::RandomFailure => write!(f, "random source failed"),
        }
    }
}

impl std::error::Error for FfiError {}

#[derive(Debug, Clone, uniffi::Record)]
pub struct InviteInfo {
    pub code: String,
    pub group_id: String,
}

fn group_id_hex(invite: &Invite) -> String {
    invite
        .group_id
        .as_bytes()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

#[uniffi::export]
pub fn generate_invite() -> Result<InviteInfo, FfiError> {
    let invite = Invite::generate().map_err(|_| FfiError::RandomFailure)?;
    Ok(InviteInfo {
        code: invite.to_code(),
        group_id: group_id_hex(&invite),
    })
}

#[uniffi::export]
pub fn parse_invite(code: String) -> Result<InviteInfo, FfiError> {
    let invite = Invite::parse(code.trim()).map_err(invite_error)?;
    Ok(InviteInfo {
        code: invite.to_code(),
        group_id: group_id_hex(&invite),
    })
}

fn invite_error(error: InviteError) -> FfiError {
    FfiError::InvalidInvite {
        reason: error.to_string(),
    }
}
