use std::collections::BTreeMap;

use crate::frame::FrameHeader;
use crate::ids::NodeId;
use crate::routing::duplicate::{DuplicateCache, FrameKey};
use crate::routing::link_state::{ApplyOutcome, LinkStateAdvertisement, TopologyView};
use crate::routing::metric::MetricConfig;
use crate::routing::tree::{HysteresisConfig, ShortestPathTree};

pub const DEFAULT_TTL: u8 = 8;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DropReason {
    TtlExpired,
    Duplicate,
    WrongNeighbor,
    Unreachable,
    Loop,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ForwardDecision {
    Deliver {
        forward_ttl: u8,
        next_hops: Vec<NodeId>,
    },
    Drop(DropReason),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RouterConfig {
    pub metric: MetricConfig,
    pub hysteresis: HysteresisConfig,
    pub duplicate_capacity: usize,
}

impl Default for RouterConfig {
    fn default() -> Self {
        Self {
            metric: MetricConfig::default(),
            hysteresis: HysteresisConfig::default(),
            duplicate_capacity: 1024,
        }
    }
}

#[derive(Debug)]
pub struct MeshRouter {
    local: NodeId,
    config: RouterConfig,
    topology: TopologyView,
    trees: BTreeMap<NodeId, ShortestPathTree>,
    duplicates: DuplicateCache,
}

impl MeshRouter {
    pub fn new(local: NodeId, config: RouterConfig) -> Self {
        Self {
            local,
            config,
            topology: TopologyView::new(),
            trees: BTreeMap::new(),
            duplicates: DuplicateCache::with_capacity(config.duplicate_capacity),
        }
    }

    pub fn local(&self) -> NodeId {
        self.local
    }

    pub fn topology(&self) -> &TopologyView {
        &self.topology
    }

    pub fn tree(&self, source: NodeId) -> Option<&ShortestPathTree> {
        self.trees.get(&source)
    }

    pub fn apply_advertisement(&mut self, advertisement: LinkStateAdvertisement) -> ApplyOutcome {
        let outcome = self.topology.apply(advertisement);
        if matches!(outcome, ApplyOutcome::Installed { .. }) {
            self.recompute_trees();
        }
        outcome
    }

    pub fn replace_topology(
        &mut self,
        advertisements: impl IntoIterator<Item = LinkStateAdvertisement>,
    ) {
        self.topology = TopologyView::new();
        for advertisement in advertisements {
            self.topology.apply(advertisement);
        }
        self.recompute_trees();
    }

    fn recompute_trees(&mut self) {
        let sources = self.topology.nodes();
        let mut next_trees = BTreeMap::new();
        for source in sources {
            let previous = self.trees.get(&source);
            let tree = ShortestPathTree::compute(
                source,
                &self.topology,
                &self.config.metric,
                previous,
                &self.config.hysteresis,
            );
            next_trees.insert(source, tree);
        }
        self.trees = next_trees;
    }

    pub fn originate(&mut self, header: &FrameHeader) -> Result<Vec<NodeId>, DropReason> {
        if header.source != self.local {
            return Err(DropReason::WrongNeighbor);
        }
        if header.ttl == 0 {
            return Err(DropReason::TtlExpired);
        }
        let tree = self
            .trees
            .get(&header.source)
            .ok_or(DropReason::Unreachable)?;
        Ok(tree.children(self.local))
    }

    pub fn on_receive(&mut self, incoming: NodeId, header: &FrameHeader) -> ForwardDecision {
        if header.source == self.local {
            return ForwardDecision::Drop(DropReason::Loop);
        }
        if header.ttl == 0 {
            return ForwardDecision::Drop(DropReason::TtlExpired);
        }
        let Some(tree) = self.trees.get(&header.source) else {
            return ForwardDecision::Drop(DropReason::Unreachable);
        };
        if !tree.contains(self.local) {
            return ForwardDecision::Drop(DropReason::Unreachable);
        }
        if tree.parent(self.local) != Some(incoming) {
            return ForwardDecision::Drop(DropReason::WrongNeighbor);
        }
        let next_hops = if header.ttl <= 1 {
            Vec::new()
        } else {
            tree.children(self.local)
        };
        let key = FrameKey::from_header(header);
        if !self.duplicates.accept(key) {
            return ForwardDecision::Drop(DropReason::Duplicate);
        }
        ForwardDecision::Deliver {
            forward_ttl: header.ttl.saturating_sub(1),
            next_hops,
        }
    }
}
