#![forbid(unsafe_code)]

use jumpvoice_core::frame::FrameKind;
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::metric::Transport;
use jumpvoice_core::routing::router::{DropReason, RouterConfig};
use jumpvoice_core::sim::{LinkProfile, VirtualNetwork};

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn group() -> GroupId {
    GroupId::from_bytes([1; 16])
}

fn wifi(latency_ms: u32) -> LinkProfile {
    LinkProfile::new(Transport::WifiDirect, latency_ms)
}

#[test]
fn forced_chain_delivers_multi_hop_with_latency() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 1, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_node(c);
    net.add_link(a, b, wifi(10)).unwrap();
    net.add_link(b, c, wifi(15)).unwrap();

    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    assert_eq!(net.path(c, a), Some(vec![c, b, a]));

    net.send_audio(a, 7, 1, b"opus-frame").unwrap();
    net.run_until(9);
    assert!(net.delivered().is_empty());

    net.run_until(10);
    assert_eq!(net.delivered().len(), 1);
    assert_eq!((net.delivered()[0].node, net.delivered()[0].at_ms), (b, 10));

    net.run_until(24);
    assert_eq!(net.delivered().len(), 1);

    net.run_until(25);
    let delivered = net.delivered();
    assert_eq!(delivered.len(), 2);
    assert_eq!(
        (delivered[1].node, delivered[1].from, delivered[1].at_ms),
        (c, b, 25)
    );
    assert_eq!(delivered[1].header.kind, FrameKind::Audio);
    assert_eq!(delivered[1].header.source, a);
    assert_eq!(delivered[1].header.seq, 1);
    assert_eq!(delivered[1].payload, b"opus-frame".to_vec());
    assert!(net.drops().is_empty());
    assert_eq!(net.transmissions(), 2);
}

#[test]
fn duplicate_cache_prevents_duplicate_deliveries() {
    let (a, b) = (node(1), node(2));
    let mut net = VirtualNetwork::new(group(), 2, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_link(a, b, wifi(5).with_duplication(1000)).unwrap();

    for seq in 0..3 {
        net.send_audio(a, 9, seq, b"audio").unwrap();
    }
    net.run_until(100);

    assert_eq!(net.delivered().len(), 3);
    let seqs: Vec<u64> = net
        .delivered()
        .iter()
        .map(|frame| frame.header.seq)
        .collect();
    assert_eq!(seqs, vec![0, 1, 2]);
    assert_eq!(net.drops().len(), 3);
    assert!(net
        .drops()
        .iter()
        .all(|frame| frame.reason == DropReason::Duplicate));
}

#[test]
fn reordering_is_seeded_and_changes_arrival_order() {
    fn run(seed: u64) -> Vec<(u64, u64)> {
        let (a, b) = (node(1), node(2));
        let mut net = VirtualNetwork::new(group(), seed, RouterConfig::default());
        net.add_node(a);
        net.add_node(b);
        net.add_link(a, b, wifi(5).with_reordering(1000, 50))
            .unwrap();
        for seq in 0..16 {
            net.send_audio(a, 3, seq, b"x").unwrap();
        }
        net.run_until(1000);
        net.delivered()
            .iter()
            .map(|frame| (frame.header.seq, frame.at_ms))
            .collect()
    }

    let first = run(7654321);
    assert_eq!(first.len(), 16);
    assert_eq!(run(7654321), first);
    assert!(
        first.windows(2).any(|pair| pair[0].0 > pair[1].0),
        "expected reordered arrivals, got {first:?}"
    );
}

#[test]
fn total_loss_drops_packets_without_router_drops() {
    let (a, b) = (node(1), node(6));
    let mut net = VirtualNetwork::new(group(), 3, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_link(a, b, wifi(5).with_loss(1000)).unwrap();

    net.send_audio(a, 1, 1, b"audio").unwrap();
    net.run_until(100);

    assert!(net.delivered().is_empty());
    assert!(net.drops().is_empty());
}

#[test]
fn partition_removes_routes_and_healing_restores_them() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 4, RouterConfig::default());
    for n in [a, b, c] {
        net.add_node(n);
    }
    net.add_link(a, b, wifi(5)).unwrap();
    net.add_link(b, c, wifi(5)).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));

    net.send_audio(a, 1, 1, b"one").unwrap();
    net.run_until(100);
    assert_eq!(net.delivered().iter().filter(|f| f.node == c).count(), 1);

    net.partition(&[a, b], &[c]);
    assert_eq!(net.path(a, c), None);
    net.send_audio(a, 1, 2, b"two").unwrap();
    net.run_until(150);
    assert_eq!(net.delivered().iter().filter(|f| f.node == c).count(), 1);

    net.set_link_up(b, c, true).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    net.send_audio(a, 1, 3, b"three").unwrap();
    net.run_until(200);
    let at_c: Vec<u64> = net
        .delivered()
        .iter()
        .filter(|frame| frame.node == c)
        .map(|frame| frame.header.seq)
        .collect();
    assert_eq!(at_c, vec![1, 3]);
}

#[test]
fn topology_change_reroutes_from_direct_to_chain() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 5, RouterConfig::default());
    for n in [a, b, c] {
        net.add_node(n);
    }
    net.add_link(a, b, wifi(10)).unwrap();
    net.add_link(b, c, wifi(10)).unwrap();
    net.add_link(a, c, wifi(10)).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, c]));

    net.set_link_up(a, c, false).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    net.send_audio(a, 2, 1, b"rerouted").unwrap();
    net.run_until(100);

    let delivered = net.delivered();
    assert_eq!(delivered.len(), 2);
    assert_eq!(delivered[0].node, b);
    assert_eq!(delivered[1].node, c);
    assert_eq!(delivered[1].at_ms, 20);
    assert!(net.drops().is_empty());
}
