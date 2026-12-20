use std::cmp::Reverse;
use std::collections::{BTreeMap, BinaryHeap};

use crate::ids::NodeId;
use crate::routing::link_state::TopologyView;
use crate::routing::metric::MetricConfig;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct HysteresisConfig {
    pub min_improvement: u32,
}

impl Default for HysteresisConfig {
    fn default() -> Self {
        Self {
            min_improvement: 10,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ShortestPathTree {
    source: NodeId,
    parents: BTreeMap<NodeId, NodeId>,
    costs: BTreeMap<NodeId, u32>,
}

impl ShortestPathTree {
    pub fn compute(
        source: NodeId,
        topology: &TopologyView,
        metric: &MetricConfig,
        previous: Option<&ShortestPathTree>,
        hysteresis: &HysteresisConfig,
    ) -> Self {
        let candidate = Self::compute_fresh(source, topology, metric);
        let Some(previous) = previous.filter(|tree| tree.source == source) else {
            return candidate;
        };
        let Some(previous_costs) = previous.current_costs(topology, metric) else {
            return candidate;
        };
        if candidate.costs.len() != previous.costs.len() {
            return candidate;
        }
        let previous_total = previous_costs
            .values()
            .copied()
            .fold(0u32, |acc, cost| acc.saturating_add(cost));
        let candidate_total = candidate.total_cost();
        let improvement = previous_total.saturating_sub(candidate_total);
        if candidate_total < previous_total && improvement >= hysteresis.min_improvement {
            candidate
        } else {
            ShortestPathTree {
                source: previous.source,
                parents: previous.parents.clone(),
                costs: previous_costs,
            }
        }
    }

    fn compute_fresh(source: NodeId, topology: &TopologyView, metric: &MetricConfig) -> Self {
        let mut costs: BTreeMap<NodeId, u32> = BTreeMap::new();
        let mut parents: BTreeMap<NodeId, NodeId> = BTreeMap::new();
        let mut heap: BinaryHeap<Reverse<(u32, NodeId)>> = BinaryHeap::new();
        costs.insert(source, 0);
        heap.push(Reverse((0, source)));

        while let Some(Reverse((cost, node))) = heap.pop() {
            if costs.get(&node).copied() != Some(cost) {
                continue;
            }
            let Some(links) = topology.links_from(node) else {
                continue;
            };
            for link in links {
                if link.peer == node {
                    continue;
                }
                let Some(edge_cost) = metric.edge_cost(link.snapshot()) else {
                    continue;
                };
                let next_cost = cost.saturating_add(edge_cost);
                match costs.get(&link.peer).copied() {
                    Some(existing) if existing <= next_cost => {}
                    _ => {
                        costs.insert(link.peer, next_cost);
                        parents.insert(link.peer, node);
                        heap.push(Reverse((next_cost, link.peer)));
                    }
                }
            }
        }

        ShortestPathTree {
            source,
            parents,
            costs,
        }
    }

    fn current_costs(
        &self,
        topology: &TopologyView,
        metric: &MetricConfig,
    ) -> Option<BTreeMap<NodeId, u32>> {
        let mut updated = BTreeMap::new();
        for node in self.costs.keys().copied() {
            if node == self.source {
                updated.insert(node, 0);
                continue;
            }
            let mut total = 0u32;
            let mut current = node;
            while current != self.source {
                let parent = self.parents.get(&current).copied()?;
                let links = topology.links_from(parent)?;
                let link = links.iter().find(|link| link.peer == current)?;
                let cost = metric.edge_cost(link.snapshot())?;
                total = total.saturating_add(cost);
                current = parent;
            }
            updated.insert(node, total);
        }
        Some(updated)
    }

    pub fn source(&self) -> NodeId {
        self.source
    }

    pub fn parent(&self, node: NodeId) -> Option<NodeId> {
        self.parents.get(&node).copied()
    }

    pub fn children(&self, node: NodeId) -> Vec<NodeId> {
        self.parents
            .iter()
            .filter(|(_, parent)| **parent == node)
            .map(|(child, _)| *child)
            .collect()
    }

    pub fn cost(&self, node: NodeId) -> Option<u32> {
        self.costs.get(&node).copied()
    }

    pub fn contains(&self, node: NodeId) -> bool {
        self.costs.contains_key(&node)
    }

    pub fn nodes(&self) -> Vec<NodeId> {
        self.costs.keys().copied().collect()
    }

    pub fn total_cost(&self) -> u32 {
        self.costs
            .values()
            .copied()
            .fold(0u32, |acc, cost| acc.saturating_add(cost))
    }

    pub fn is_forwarding_edge(&self, from: NodeId, to: NodeId) -> bool {
        self.parents.get(&to) == Some(&from)
    }

    pub fn path(&self, node: NodeId) -> Option<Vec<NodeId>> {
        if !self.costs.contains_key(&node) {
            return None;
        }
        let mut path = vec![node];
        let mut current = node;
        while current != self.source {
            let parent = self.parent(current)?;
            path.push(parent);
            current = parent;
        }
        path.reverse();
        Some(path)
    }
}
