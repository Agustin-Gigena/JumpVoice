#![forbid(unsafe_code)]

use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::auth::{AuthAction, AuthRole, LinkAuth};
use jumpvoice_core::internet::InternetError;
use jumpvoice_core::invite::GroupKey;

fn auth(role: AuthRole, node: [u8; 16]) -> LinkAuth {
    LinkAuth::new(
        role,
        GroupKey::from_bytes([7; 32]),
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes(node),
    )
    .unwrap()
}

#[test]
fn both_sides_exchange_hello_and_proof_and_authenticate() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);

    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    assert_eq!(hello_i.len(), 66);
    assert_eq!(hello_i[0], 1);

    let proof_r = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };
    assert_eq!(proof_r.len(), 33);
    assert_eq!(proof_r[0], 2);

    let proof_i = match initiator.handle_control(&hello_r).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };

    assert_eq!(
        responder.handle_control(&proof_i).unwrap(),
        AuthAction::Authenticated
    );
    assert_eq!(
        initiator.handle_control(&proof_r).unwrap(),
        AuthAction::Authenticated
    );
    assert!(initiator.is_authenticated());
    assert!(responder.is_authenticated());
    assert_eq!(initiator.peer_node_id(), Some(NodeId::from_bytes([3; 16])));
    assert_eq!(responder.peer_node_id(), Some(NodeId::from_bytes([2; 16])));
}

#[test]
fn tampered_proof_and_wrong_key_fail() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);
    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    let mut proof = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(bytes) => bytes,
        other => panic!("unexpected {other:?}"),
    };
    let _ = initiator.handle_control(&hello_r).unwrap();
    proof[1] ^= 0x01;
    assert_eq!(
        initiator.handle_control(&proof),
        Err(InternetError::HandshakeFailed)
    );

    let mut wrong = LinkAuth::new(
        AuthRole::Initiator,
        GroupKey::from_bytes([9; 32]),
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
    )
    .unwrap();
    let mut good = auth(AuthRole::Responder, [3; 16]);
    let hello_good = good.hello_payload();
    let proof_good = match good.handle_control(&wrong.hello_payload()).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    let _ = wrong.handle_control(&hello_good).unwrap();
    assert_eq!(
        wrong.handle_control(&proof_good),
        Err(InternetError::HandshakeFailed)
    );
}

#[test]
fn application_payloads_are_opaque_after_authentication() {
    let mut initiator = auth(AuthRole::Initiator, [2; 16]);
    let mut responder = auth(AuthRole::Responder, [3; 16]);
    let hello_i = initiator.hello_payload();
    let hello_r = responder.hello_payload();
    let proof_r = match responder.handle_control(&hello_i).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    let proof_i = match initiator.handle_control(&hello_r).unwrap() {
        AuthAction::SendProof(b) => b,
        other => panic!("unexpected {other:?}"),
    };
    responder.handle_control(&proof_i).unwrap();
    initiator.handle_control(&proof_r).unwrap();

    assert_eq!(
        initiator.handle_control(&[1u8, 2, 3]).unwrap(),
        AuthAction::Application(vec![1, 2, 3])
    );
    assert_eq!(
        responder.handle_control(&[]).unwrap(),
        AuthAction::Application(vec![])
    );
}
