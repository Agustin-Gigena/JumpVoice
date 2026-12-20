#![forbid(unsafe_code)]

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use jumpvoice_core::ids::GroupId;
use jumpvoice_core::invite::{GroupKey, Invite, InviteError};

#[test]
fn invite_round_trips() {
    let invite = Invite::new(GroupId::from_bytes([7; 16]), GroupKey::from_bytes([9; 32]));
    let code = invite.to_code();

    assert!(code.starts_with("jv1."));
    assert_eq!(Invite::parse(&code).unwrap(), invite);
}

#[test]
fn generated_invites_are_unique() {
    let first = Invite::generate().unwrap();
    let second = Invite::generate().unwrap();

    assert_ne!(first.group_id, second.group_id);
    assert_ne!(first.key, second.key);
}

#[test]
fn rejects_unknown_prefix_and_version() {
    assert_eq!(
        Invite::parse("xx1.AAAA.AAAA").unwrap_err(),
        InviteError::InvalidPrefix
    );
    assert_eq!(
        Invite::parse("jv2.AAAA.AAAA").unwrap_err(),
        InviteError::UnsupportedVersion
    );
}

#[test]
fn rejects_wrong_part_lengths() {
    let wrong_group = format!(
        "jv1.{}.{}",
        URL_SAFE_NO_PAD.encode([0u8; 15]),
        URL_SAFE_NO_PAD.encode([0u8; 32])
    );
    assert_eq!(
        Invite::parse(&wrong_group).unwrap_err(),
        InviteError::InvalidGroupIdLength
    );

    let wrong_key = format!(
        "jv1.{}.{}",
        URL_SAFE_NO_PAD.encode([0u8; 16]),
        URL_SAFE_NO_PAD.encode([0u8; 31])
    );
    assert_eq!(
        Invite::parse(&wrong_key).unwrap_err(),
        InviteError::InvalidKeyLength
    );
}

#[test]
fn rejects_bad_base64() {
    assert_eq!(
        Invite::parse("jv1.@@@.@@@").unwrap_err(),
        InviteError::InvalidEncoding
    );
}
