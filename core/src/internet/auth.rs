use crate::handshake::{auth_tag, verify_peer, Hello};
use crate::ids::{GroupId, NodeId};
use crate::invite::GroupKey;

use super::error::InternetError;

const HELLO_TYPE: u8 = 1;
const PROOF_TYPE: u8 = 2;
const HELLO_LEN: usize = 66;
const PROOF_LEN: usize = 33;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AuthRole {
    Initiator,
    Responder,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AuthAction {
    SendProof(Vec<u8>),
    Authenticated,
    Application(Vec<u8>),
    Ignore,
}

#[derive(Clone)]
pub struct LinkAuth {
    role: AuthRole,
    key: GroupKey,
    local_hello: Hello,
    peer_hello: Option<Hello>,
    authenticated: bool,
}

impl LinkAuth {
    pub fn new(
        role: AuthRole,
        key: GroupKey,
        group_id: GroupId,
        node_id: NodeId,
    ) -> Result<Self, InternetError> {
        let local_hello =
            Hello::new(group_id, node_id).map_err(|_| InternetError::HandshakeFailed)?;
        Ok(Self {
            role,
            key,
            local_hello,
            peer_hello: None,
            authenticated: false,
        })
    }

    pub fn hello_payload(&self) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(HELLO_LEN);
        bytes.push(HELLO_TYPE);
        bytes.push(self.local_hello.version);
        bytes.extend_from_slice(self.local_hello.group_id.as_bytes());
        bytes.extend_from_slice(self.local_hello.node_id.as_bytes());
        bytes.extend_from_slice(&self.local_hello.nonce);
        bytes
    }

    pub fn handle_control(&mut self, payload: &[u8]) -> Result<AuthAction, InternetError> {
        if self.authenticated {
            return Ok(AuthAction::Application(payload.to_vec()));
        }
        if payload.is_empty() {
            return Err(InternetError::HandshakeFailed);
        }
        match payload[0] {
            HELLO_TYPE => self.handle_hello(payload),
            PROOF_TYPE => self.handle_proof(payload),
            _ => Err(InternetError::HandshakeFailed),
        }
    }

    fn handle_hello(&mut self, payload: &[u8]) -> Result<AuthAction, InternetError> {
        if payload.len() != HELLO_LEN || self.peer_hello.is_some() {
            return Err(InternetError::HandshakeFailed);
        }
        let mut group_bytes = [0u8; 16];
        group_bytes.copy_from_slice(&payload[2..18]);
        let mut node_bytes = [0u8; 16];
        node_bytes.copy_from_slice(&payload[18..34]);
        let mut nonce = [0u8; 32];
        nonce.copy_from_slice(&payload[34..66]);
        let peer = Hello {
            version: payload[1],
            group_id: GroupId::from_bytes(group_bytes),
            node_id: NodeId::from_bytes(node_bytes),
            nonce,
        };
        self.peer_hello = Some(peer);
        let (initiator, responder) = self.pair_for(peer);
        let tag = auth_tag(&self.key, &initiator, &responder)
            .map_err(|_| InternetError::HandshakeFailed)?;
        let mut proof = Vec::with_capacity(PROOF_LEN);
        proof.push(PROOF_TYPE);
        proof.extend_from_slice(&tag);
        Ok(AuthAction::SendProof(proof))
    }

    fn handle_proof(&mut self, payload: &[u8]) -> Result<AuthAction, InternetError> {
        if payload.len() != PROOF_LEN {
            return Err(InternetError::HandshakeFailed);
        }
        let peer = self.peer_hello.ok_or(InternetError::HandshakeFailed)?;
        let mut tag = [0u8; 32];
        tag.copy_from_slice(&payload[1..33]);
        let (initiator, responder) = self.pair_for(peer);
        verify_peer(&self.key, &initiator, &responder, &tag)
            .map_err(|_| InternetError::HandshakeFailed)?;
        self.authenticated = true;
        Ok(AuthAction::Authenticated)
    }

    fn pair_for(&self, peer: Hello) -> (Hello, Hello) {
        match self.role {
            AuthRole::Initiator => (self.local_hello, peer),
            AuthRole::Responder => (peer, self.local_hello),
        }
    }

    pub fn is_authenticated(&self) -> bool {
        self.authenticated
    }

    pub fn peer_node_id(&self) -> Option<NodeId> {
        self.peer_hello.map(|hello| hello.node_id)
    }
}
