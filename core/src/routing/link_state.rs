use std::collections::{BTreeMap, BTreeSet};

use crate::ids::NodeId;
use crate::routing::metric::{LinkSnapshot, Transport};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkAdvertisement {
    pub peer: NodeId,
    pub transport: Transport,
    pub rtt_ms: u32,
    pub loss_permille: u16,
}

impl LinkAdvertisement {
    pub const fn new(peer: NodeId, transport: Transport, rtt_ms: u32, loss_permille: u16) -> Self {
        Self {
            peer,
            transport,
            rtt_ms,
            loss_permille,
        }
    }

    pub const fn snapshot(&self) -> LinkSnapshot {
        LinkSnapshot {
            transport: self.transport,
            rtt_ms: self.rtt_ms,
            loss_permille: self.loss_permille,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LinkStateAdvertisement {
    pub origin: NodeId,
    pub sequence: u64,
    pub links: Vec<LinkAdvertisement>,
}

impl LinkStateAdvertisement {
    pub fn new(origin: NodeId, sequence: u64, links: Vec<LinkAdvertisement>) -> Self {
        Self {
            origin,
            sequence,
            links,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ApplyOutcome {
    Installed { previous_sequence: Option<u64> },
    IgnoredStale { current_sequence: u64 },
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TopologyView {
    advertisements: BTreeMap<NodeId, LinkStateAdvertisement>,
}

impl TopologyView {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn apply(&mut self, advertisement: LinkStateAdvertisement) -> ApplyOutcome {
        if let Some(current) = self.advertisements.get(&advertisement.origin) {
            if advertisement.sequence <= current.sequence {
                return ApplyOutcome::IgnoredStale {
                    current_sequence: current.sequence,
                };
            }
            let previous_sequence = Some(current.sequence);
            self.advertisements
                .insert(advertisement.origin, advertisement);
            ApplyOutcome::Installed { previous_sequence }
        } else {
            self.advertisements
                .insert(advertisement.origin, advertisement);
            ApplyOutcome::Installed {
                previous_sequence: None,
            }
        }
    }

    pub fn advertisement(&self, origin: NodeId) -> Option<&LinkStateAdvertisement> {
        self.advertisements.get(&origin)
    }

    pub fn links_from(&self, origin: NodeId) -> Option<&[LinkAdvertisement]> {
        self.advertisements
            .get(&origin)
            .map(|advertisement| advertisement.links.as_slice())
    }

    pub fn nodes(&self) -> Vec<NodeId> {
        let mut nodes = BTreeSet::new();
        for (origin, advertisement) in &self.advertisements {
            nodes.insert(*origin);
            for link in &advertisement.links {
                nodes.insert(link.peer);
            }
        }
        nodes.into_iter().collect()
    }

    pub fn has_directed_link(&self, from: NodeId, to: NodeId) -> bool {
        self.links_from(from)
            .is_some_and(|links| links.iter().any(|link| link.peer == to))
    }
}
