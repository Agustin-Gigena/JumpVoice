#![forbid(unsafe_code)]

use jumpvoice_core::handshake::{auth_tag, derive_link_key, verify_peer, HandshakeError, Hello};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::invite::GroupKey;
use jumpvoice_core::PROTOCOL_VERSION;

fn hello(group: [u8; 16], node: [u8; 16], nonce: [u8; 32]) -> Hello {
    Hello {
        version: PROTOCOL_VERSION,
        group_id: GroupId::from_bytes(group),
        node_id: NodeId::from_bytes(node),
        nonce,
    }
}

fn key() -> GroupKey {
    GroupKey::from_bytes([42; 32])
}

#[test]
fn both_sides_derive_the_same_key_and_verify_the_tag() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let group_key = key();

    let tag = auth_tag(&group_key, &initiator, &responder).unwrap();
    verify_peer(&group_key, &initiator, &responder, &tag).unwrap();

    let initiator_key = derive_link_key(&group_key, &initiator, &responder).unwrap();
    let responder_key = derive_link_key(&group_key, &initiator, &responder).unwrap();
    assert_eq!(initiator_key, responder_key);
}

#[test]
fn wrong_group_key_is_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let tag = auth_tag(&key(), &initiator, &responder).unwrap();
    let attacker_key = GroupKey::from_bytes([99; 32]);

    assert_eq!(
        verify_peer(&attacker_key, &initiator, &responder, &tag),
        Err(HandshakeError::InvalidProof)
    );
    assert_ne!(
        derive_link_key(&key(), &initiator, &responder).unwrap(),
        derive_link_key(&attacker_key, &initiator, &responder).unwrap()
    );
}

#[test]
fn tampered_hello_is_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);
    let tag = auth_tag(&key(), &initiator, &responder).unwrap();
    let mut tampered = responder;
    tampered.nonce[0] ^= 0x01;

    assert_eq!(
        verify_peer(&key(), &initiator, &tampered, &tag),
        Err(HandshakeError::InvalidProof)
    );
    assert_ne!(
        derive_link_key(&key(), &initiator, &responder).unwrap(),
        derive_link_key(&key(), &initiator, &tampered).unwrap()
    );
}

#[test]
fn version_and_group_mismatch_are_rejected() {
    let initiator = hello([1; 16], [2; 16], [3; 32]);
    let responder = hello([1; 16], [4; 16], [5; 32]);

    let mut wrong_version = initiator;
    wrong_version.version = PROTOCOL_VERSION + 1;
    assert_eq!(
        auth_tag(&key(), &wrong_version, &responder),
        Err(HandshakeError::UnsupportedVersion)
    );

    let wrong_group = hello([9; 16], [4; 16], [5; 32]);
    assert_eq!(
        auth_tag(&key(), &initiator, &wrong_group),
        Err(HandshakeError::GroupMismatch)
    );
}

#[test]
fn tag_depends_on_role_order() {
    let first = hello([1; 16], [2; 16], [3; 32]);
    let second = hello([1; 16], [4; 16], [5; 32]);

    assert_ne!(
        auth_tag(&key(), &first, &second).unwrap(),
        auth_tag(&key(), &second, &first).unwrap()
    );
}

#[test]
fn hello_new_uses_fresh_nonces() {
    let first = Hello::new(GroupId::from_bytes([1; 16]), NodeId::from_bytes([2; 16])).unwrap();
    let second = Hello::new(GroupId::from_bytes([1; 16]), NodeId::from_bytes([2; 16])).unwrap();

    assert_ne!(first.nonce, second.nonce);
}
