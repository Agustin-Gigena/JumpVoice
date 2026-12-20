use std::net::SocketAddr;
use std::time::{Duration, Instant};

use crate::ids::{GroupId, NodeId};

use super::error::InternetError;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LinkState {
    Connecting,
    Connected,
    Reconnecting,
    Unavailable,
    Closed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DeliveryClass {
    UnreliableAudio,
    ReliableControl,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum LinkEvent {
    StateChanged(LinkState),
    Frame {
        delivery: DeliveryClass,
        bytes: Vec<u8>,
    },
    FrameDropped(DeliveryClass),
    ReconnectScheduled {
        attempt: u32,
        delay: Duration,
    },
    Failed(InternetError),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkIdentity {
    pub group_id: GroupId,
    pub node_id: NodeId,
}

pub trait InternetLink {
    fn node_id(&self) -> NodeId;
    fn state(&self) -> LinkState;
    fn poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError>;
    fn send_frame(
        &mut self,
        now: Instant,
        delivery: DeliveryClass,
        bytes: &[u8],
    ) -> Result<(), InternetError>;
    fn next_timeout(&self) -> Option<Instant>;
    fn close(&mut self, now: Instant);
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OutboundDatagram {
    pub destination: SocketAddr,
    pub contents: Vec<u8>,
}
