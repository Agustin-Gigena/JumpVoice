use std::cmp::{Ordering, Reverse};
use std::collections::{BTreeMap, BTreeSet, BinaryHeap};

use crate::frame::{FrameHeader, FrameKind};
use crate::ids::{GroupId, NodeId};
use crate::routing::link_state::{LinkAdvertisement, LinkStateAdvertisement};
use crate::routing::metric::Transport;
use crate::routing::router::{DropReason, ForwardDecision, MeshRouter, RouterConfig, DEFAULT_TTL};

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum SimError {
    #[error("unknown node")]
    UnknownNode,
    #[error("link already exists")]
    LinkExists,
    #[error("unknown link")]
    UnknownLink,
    #[error("invalid link profile")]
    InvalidProfile,
    #[error("source has no route")]
    Unroutable,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkProfile {
    pub transport: Transport,
    pub latency_ms: u32,
    pub loss_permille: u16,
    pub duplicate_permille: u16,
    pub reorder_permille: u16,
    pub reorder_extra_ms: u32,
}

impl LinkProfile {
    pub const fn new(transport: Transport, latency_ms: u32) -> Self {
        Self {
            transport,
            latency_ms,
            loss_permille: 0,
            duplicate_permille: 0,
            reorder_permille: 0,
            reorder_extra_ms: 0,
        }
    }

    pub const fn with_loss(mut self, loss_permille: u16) -> Self {
        self.loss_permille = loss_permille;
        self
    }

    pub const fn with_duplication(mut self, duplicate_permille: u16) -> Self {
        self.duplicate_permille = duplicate_permille;
        self
    }

    pub const fn with_reordering(mut self, reorder_permille: u16, extra_ms: u32) -> Self {
        self.reorder_permille = reorder_permille;
        self.reorder_extra_ms = extra_ms;
        self
    }

    fn validate(&self) -> Result<(), SimError> {
        if self.loss_permille > 1000
            || self.duplicate_permille > 1000
            || self.reorder_permille > 1000
        {
            Err(SimError::InvalidProfile)
        } else {
            Ok(())
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeliveredFrame {
    pub at_ms: u64,
    pub node: NodeId,
    pub from: NodeId,
    pub header: FrameHeader,
    pub payload: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DroppedFrame {
    pub at_ms: u64,
    pub node: NodeId,
    pub from: NodeId,
    pub reason: DropReason,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
struct LinkKey(NodeId, NodeId);

impl LinkKey {
    fn new(a: NodeId, b: NodeId) -> Self {
        if a <= b {
            Self(a, b)
        } else {
            Self(b, a)
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct VirtualLink {
    profile: LinkProfile,
    up: bool,
}

#[derive(Clone, Debug)]
struct ScheduledDelivery {
    at_ms: u64,
    order: u64,
    from: NodeId,
    to: NodeId,
    header: FrameHeader,
    payload: Vec<u8>,
}

impl PartialEq for ScheduledDelivery {
    fn eq(&self, other: &Self) -> bool {
        self.at_ms == other.at_ms && self.order == other.order
    }
}

impl Eq for ScheduledDelivery {}

impl Ord for ScheduledDelivery {
    fn cmp(&self, other: &Self) -> Ordering {
        self.at_ms
            .cmp(&other.at_ms)
            .then(self.order.cmp(&other.order))
    }
}

impl PartialOrd for ScheduledDelivery {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Clone, Debug)]
struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn chance(&mut self, permille: u16) -> bool {
        if permille == 0 {
            return false;
        }
        self.next_u64() % 1000 < u64::from(permille)
    }

    fn extra_delay(&mut self, max_ms: u32) -> u32 {
        if max_ms == 0 {
            0
        } else {
            (self.next_u64() % (u64::from(max_ms) + 1)) as u32
        }
    }
}

#[derive(Debug)]
pub struct VirtualNetwork {
    group_id: GroupId,
    now_ms: u64,
    rng: SplitMix64,
    config: RouterConfig,
    routers: BTreeMap<NodeId, MeshRouter>,
    local_sequences: BTreeMap<NodeId, u64>,
    links: BTreeMap<LinkKey, VirtualLink>,
    queue: BinaryHeap<Reverse<ScheduledDelivery>>,
    next_order: u64,
    delivered: Vec<DeliveredFrame>,
    drops: Vec<DroppedFrame>,
    transmissions: u64,
}

impl VirtualNetwork {
    pub fn new(group_id: GroupId, seed: u64, config: RouterConfig) -> Self {
        Self {
            group_id,
            now_ms: 0,
            rng: SplitMix64::new(seed),
            config,
            routers: BTreeMap::new(),
            local_sequences: BTreeMap::new(),
            links: BTreeMap::new(),
            queue: BinaryHeap::new(),
            next_order: 0,
            delivered: Vec::new(),
            drops: Vec::new(),
            transmissions: 0,
        }
    }

    pub fn add_node(&mut self, node: NodeId) {
        if self.routers.contains_key(&node) {
            return;
        }
        let config = self.config;
        self.routers.insert(node, MeshRouter::new(node, config));
        self.local_sequences.insert(node, 0);
        self.sync_control_plane();
    }

    pub fn add_link(&mut self, a: NodeId, b: NodeId, profile: LinkProfile) -> Result<(), SimError> {
        if a == b {
            return Err(SimError::InvalidProfile);
        }
        self.ensure_node(a)?;
        self.ensure_node(b)?;
        profile.validate()?;
        let key = LinkKey::new(a, b);
        if self.links.contains_key(&key) {
            return Err(SimError::LinkExists);
        }
        self.links.insert(key, VirtualLink { profile, up: true });
        self.sync_control_plane();
        Ok(())
    }

    pub fn remove_link(&mut self, a: NodeId, b: NodeId) -> Result<(), SimError> {
        if self.links.remove(&LinkKey::new(a, b)).is_none() {
            return Err(SimError::UnknownLink);
        }
        self.sync_control_plane();
        Ok(())
    }

    pub fn set_link_up(&mut self, a: NodeId, b: NodeId, up: bool) -> Result<(), SimError> {
        let key = LinkKey::new(a, b);
        {
            let link = self.links.get_mut(&key).ok_or(SimError::UnknownLink)?;
            link.up = up;
        }
        self.sync_control_plane();
        Ok(())
    }

    pub fn partition(&mut self, side_a: &[NodeId], side_b: &[NodeId]) {
        for (key, link) in self.links.iter_mut() {
            if (side_a.contains(&key.0) && side_b.contains(&key.1))
                || (side_a.contains(&key.1) && side_b.contains(&key.0))
            {
                link.up = false;
            }
        }
        self.sync_control_plane();
    }

    pub fn send_audio(
        &mut self,
        source: NodeId,
        stream: u32,
        seq: u64,
        payload: &[u8],
    ) -> Result<(), SimError> {
        let header = FrameHeader::new(
            FrameKind::Audio,
            self.group_id,
            source,
            stream,
            seq,
            DEFAULT_TTL,
        );
        let next_hops = {
            let router = self.routers.get_mut(&source).ok_or(SimError::UnknownNode)?;
            router
                .originate(&header)
                .map_err(|_| SimError::Unroutable)?
        };
        for hop in next_hops {
            self.transmit(source, hop, header, payload);
        }
        Ok(())
    }

    pub fn run_until(&mut self, deadline_ms: u64) {
        while let Some(entry) = self.queue.peek() {
            let next_at = entry.0.at_ms;
            if next_at > deadline_ms {
                break;
            }
            let delivery = self.queue.pop().expect("peeked").0;
            self.now_ms = delivery.at_ms;
            self.process_delivery(delivery);
        }
        self.now_ms = self.now_ms.max(deadline_ms);
    }

    pub fn now_ms(&self) -> u64 {
        self.now_ms
    }

    pub fn path(&self, source: NodeId, destination: NodeId) -> Option<Vec<NodeId>> {
        let router = self.routers.get(&destination)?;
        router.tree(source)?.path(destination)
    }

    pub fn delivered(&self) -> &[DeliveredFrame] {
        &self.delivered
    }

    pub fn drops(&self) -> &[DroppedFrame] {
        &self.drops
    }

    pub fn transmissions(&self) -> u64 {
        self.transmissions
    }

    fn ensure_node(&self, node: NodeId) -> Result<(), SimError> {
        if self.routers.contains_key(&node) {
            Ok(())
        } else {
            Err(SimError::UnknownNode)
        }
    }

    fn sync_control_plane(&mut self) {
        let nodes: Vec<NodeId> = self.routers.keys().copied().collect();
        for node in &nodes {
            if let Some(sequence) = self.local_sequences.get_mut(node) {
                *sequence = sequence.saturating_add(1);
            }
        }

        let mut adverts: BTreeMap<NodeId, LinkStateAdvertisement> = BTreeMap::new();
        for node in &nodes {
            let mut links = Vec::new();
            for (key, link) in &self.links {
                if !link.up {
                    continue;
                }
                let peer = if key.0 == *node {
                    Some(key.1)
                } else if key.1 == *node {
                    Some(key.0)
                } else {
                    None
                };
                if let Some(peer) = peer {
                    links.push(LinkAdvertisement::new(
                        peer,
                        link.profile.transport,
                        link.profile.latency_ms,
                        link.profile.loss_permille,
                    ));
                }
            }
            links.sort_by_key(|link| link.peer);
            let sequence = self.local_sequences.get(node).copied().unwrap_or(0);
            adverts.insert(*node, LinkStateAdvertisement::new(*node, sequence, links));
        }

        let mut updates = Vec::new();
        for node in &nodes {
            let component = self.component_of(*node);
            let component_adverts = component
                .iter()
                .filter_map(|origin| adverts.get(origin).cloned())
                .collect::<Vec<_>>();
            updates.push((*node, component_adverts));
        }
        for (node, component_adverts) in updates {
            if let Some(router) = self.routers.get_mut(&node) {
                router.replace_topology(component_adverts);
            }
        }
    }

    fn component_of(&self, start: NodeId) -> Vec<NodeId> {
        let mut seen = BTreeSet::new();
        let mut stack = vec![start];
        while let Some(node) = stack.pop() {
            if !seen.insert(node) {
                continue;
            }
            for (key, link) in &self.links {
                if !link.up {
                    continue;
                }
                let peer = if key.0 == node {
                    Some(key.1)
                } else if key.1 == node {
                    Some(key.0)
                } else {
                    None
                };
                if let Some(peer) = peer {
                    if !seen.contains(&peer) {
                        stack.push(peer);
                    }
                }
            }
        }
        seen.into_iter().collect()
    }

    fn transmit(&mut self, from: NodeId, to: NodeId, header: FrameHeader, payload: &[u8]) {
        let Some(link) = self.links.get(&LinkKey::new(from, to)).copied() else {
            return;
        };
        if !link.up {
            return;
        }
        let profile = link.profile;
        if self.rng.chance(profile.loss_permille) {
            return;
        }
        let mut reorder_delay = 0u32;
        if self.rng.chance(profile.reorder_permille) {
            reorder_delay = self.rng.extra_delay(profile.reorder_extra_ms);
        }
        self.schedule_delivery(
            from,
            to,
            header,
            payload,
            u64::from(profile.latency_ms) + u64::from(reorder_delay),
        );
        if self.rng.chance(profile.duplicate_permille) {
            let mut duplicate_delay = 0u32;
            if self.rng.chance(profile.reorder_permille) {
                duplicate_delay = self.rng.extra_delay(profile.reorder_extra_ms);
            }
            self.schedule_delivery(
                from,
                to,
                header,
                payload,
                u64::from(profile.latency_ms) + u64::from(duplicate_delay),
            );
        }
    }

    fn schedule_delivery(
        &mut self,
        from: NodeId,
        to: NodeId,
        header: FrameHeader,
        payload: &[u8],
        delay_ms: u64,
    ) {
        let order = self.next_order;
        self.next_order = self.next_order.wrapping_add(1);
        let at_ms = self.now_ms.saturating_add(delay_ms);
        self.queue.push(Reverse(ScheduledDelivery {
            at_ms,
            order,
            from,
            to,
            header,
            payload: payload.to_vec(),
        }));
        self.transmissions = self.transmissions.saturating_add(1);
    }

    fn process_delivery(&mut self, delivery: ScheduledDelivery) {
        let ScheduledDelivery {
            at_ms,
            from,
            to,
            header,
            payload,
            ..
        } = delivery;
        let decision = match self.routers.get_mut(&to) {
            Some(router) => router.on_receive(from, &header),
            None => return,
        };
        match decision {
            ForwardDecision::Deliver {
                forward_ttl,
                next_hops,
            } => {
                self.delivered.push(DeliveredFrame {
                    at_ms,
                    node: to,
                    from,
                    header,
                    payload: payload.clone(),
                });
                if !next_hops.is_empty() {
                    let mut forwarded = header;
                    forwarded.ttl = forward_ttl;
                    for hop in next_hops {
                        self.transmit(to, hop, forwarded, &payload);
                    }
                }
            }
            ForwardDecision::Drop(reason) => {
                self.drops.push(DroppedFrame {
                    at_ms,
                    node: to,
                    from,
                    reason,
                });
            }
        }
    }
}
