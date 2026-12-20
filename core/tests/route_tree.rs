#![forbid(unsafe_code)]

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::routing::link_state::{
    LinkAdvertisement, LinkStateAdvertisement, TopologyView,
};
use jumpvoice_core::routing::metric::{MetricConfig, Transport, TransportCosts};
use jumpvoice_core::routing::tree::{HysteresisConfig, ShortestPathTree};

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn rtt_only_metric() -> MetricConfig {
    MetricConfig {
        rtt_weight: 1,
        loss_weight: 0,
        hop_penalty: 0,
        transport_costs: TransportCosts {
            wifi_direct: 0,
            bluetooth: 0,
            internet: 0,
        },
        forced_transport: None,
    }
}

type TopologyEntry = (NodeId, u64, Vec<(NodeId, u32)>);

fn build_topology(entries: Vec<TopologyEntry>) -> TopologyView {
    let mut view = TopologyView::new();
    for (origin, sequence, links) in entries {
        let links = links
            .into_iter()
            .map(|(peer, rtt)| LinkAdvertisement::new(peer, Transport::WifiDirect, rtt, 0))
            .collect();
        view.apply(LinkStateAdvertisement::new(origin, sequence, links));
    }
    view
}

#[test]
fn builds_weighted_tree_from_source() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let tree = ShortestPathTree::compute(
        a,
        &view,
        &rtt_only_metric(),
        None,
        &HysteresisConfig::default(),
    );

    assert_eq!(tree.parent(b), Some(a));
    assert_eq!(tree.parent(c), Some(b));
    assert_eq!(tree.cost(c), Some(20));
    assert_eq!(tree.children(a), vec![b]);
    assert_eq!(tree.children(b), vec![c]);
    assert_eq!(tree.path(c), Some(vec![a, b, c]));
}

#[test]
fn trees_are_rooted_per_source() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(a, 10), (c, 10)]),
        (c, 1, vec![(a, 30), (b, 10)]),
    ]);
    let metric = rtt_only_metric();
    let from_a = ShortestPathTree::compute(a, &view, &metric, None, &HysteresisConfig::default());
    let from_c = ShortestPathTree::compute(c, &view, &metric, None, &HysteresisConfig::default());

    assert!(from_a.is_forwarding_edge(a, b));
    assert!(from_a.is_forwarding_edge(b, c));
    assert!(!from_a.is_forwarding_edge(c, b));

    assert_eq!(from_c.path(a), Some(vec![c, b, a]));
    assert!(from_c.is_forwarding_edge(c, b));
    assert!(from_c.is_forwarding_edge(b, a));
}

#[test]
fn unreachable_nodes_are_absent() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10)]),
        (b, 1, vec![(a, 10)]),
        (c, 1, vec![]),
    ]);
    let tree = ShortestPathTree::compute(
        a,
        &view,
        &rtt_only_metric(),
        None,
        &HysteresisConfig::default(),
    );

    assert!(tree.contains(a));
    assert!(tree.contains(b));
    assert!(!tree.contains(c));
    assert_eq!(tree.parent(c), None);
    assert_eq!(tree.path(c), None);
    assert_eq!(tree.nodes(), vec![a, b]);
}

#[test]
fn hysteresis_requires_minimum_improvement_before_switching() {
    let (a, b, c) = (node(1), node(2), node(3));
    let metric = rtt_only_metric();
    let initial_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(c, 30)]),
        (c, 1, vec![]),
    ]);
    let initial = ShortestPathTree::compute(
        a,
        &initial_view,
        &metric,
        None,
        &HysteresisConfig::default(),
    );
    assert_eq!(initial.parent(c), Some(a));

    let small_improvement_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 2, vec![(c, 1)]),
        (c, 1, vec![]),
    ]);
    let kept = ShortestPathTree::compute(
        a,
        &small_improvement_view,
        &metric,
        Some(&initial),
        &HysteresisConfig {
            min_improvement: 20,
        },
    );
    assert_eq!(kept.parent(c), Some(a));
    assert_eq!(kept.cost(c), Some(30));

    let large_improvement_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 3, vec![(c, 0)]),
        (c, 1, vec![]),
    ]);
    let switched = ShortestPathTree::compute(
        a,
        &large_improvement_view,
        &metric,
        Some(&kept),
        &HysteresisConfig {
            min_improvement: 20,
        },
    );
    assert_eq!(switched.parent(c), Some(b));
    assert_eq!(switched.cost(c), Some(10));
}

#[test]
fn hysteresis_switches_when_old_path_breaks() {
    let (a, b, c) = (node(1), node(2), node(3));
    let metric = rtt_only_metric();
    let initial_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 10)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let initial = ShortestPathTree::compute(
        a,
        &initial_view,
        &metric,
        None,
        &HysteresisConfig::default(),
    );
    assert_eq!(initial.parent(c), Some(a));

    let broken_view = build_topology(vec![
        (a, 2, vec![(b, 10)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let switched = ShortestPathTree::compute(
        a,
        &broken_view,
        &metric,
        Some(&initial),
        &HysteresisConfig {
            min_improvement: 1000,
        },
    );
    assert_eq!(switched.parent(c), Some(b));
    assert_eq!(switched.cost(c), Some(20));
}
