#![forbid(unsafe_code)]

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::routing::link_state::{
    ApplyOutcome, LinkAdvertisement, LinkStateAdvertisement, TopologyView,
};
use jumpvoice_core::routing::metric::Transport;

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn advert(origin: NodeId, sequence: u64, peers: &[u8]) -> LinkStateAdvertisement {
    LinkStateAdvertisement::new(
        origin,
        sequence,
        peers
            .iter()
            .map(|peer| LinkAdvertisement::new(node(*peer), Transport::WifiDirect, 10, 0))
            .collect(),
    )
}

#[test]
fn installs_first_advertisement() {
    let mut view = TopologyView::new();
    let (a, b) = (node(1), node(2));
    assert_eq!(
        view.apply(advert(a, 1, &[2])),
        ApplyOutcome::Installed {
            previous_sequence: None,
        }
    );
    assert_eq!(
        view.links_from(a).unwrap().to_vec(),
        vec![LinkAdvertisement::new(b, Transport::WifiDirect, 10, 0)]
    );
    assert!(view.has_directed_link(a, b));
    assert!(!view.has_directed_link(b, a));
}

#[test]
fn newer_sequence_replaces_previous_links() {
    let mut view = TopologyView::new();
    let (a, b, c) = (node(1), node(2), node(3));
    view.apply(advert(a, 1, &[2]));
    assert_eq!(
        view.apply(advert(a, 2, &[3])),
        ApplyOutcome::Installed {
            previous_sequence: Some(1),
        }
    );
    assert!(!view.has_directed_link(a, b));
    assert!(view.has_directed_link(a, c));
}

#[test]
fn stale_and_duplicate_sequences_are_ignored() {
    let mut view = TopologyView::new();
    let a = node(1);
    view.apply(advert(a, 5, &[2]));
    assert_eq!(
        view.apply(advert(a, 4, &[3])),
        ApplyOutcome::IgnoredStale {
            current_sequence: 5,
        }
    );
    assert_eq!(
        view.apply(advert(a, 5, &[3])),
        ApplyOutcome::IgnoredStale {
            current_sequence: 5,
        }
    );
    assert!(view.has_directed_link(a, node(2)));
    assert!(!view.has_directed_link(a, node(3)));
}

#[test]
fn nodes_lists_origins_and_peers_in_order() {
    let mut view = TopologyView::new();
    view.apply(advert(node(3), 1, &[1]));
    view.apply(advert(node(2), 1, &[4]));
    assert_eq!(view.nodes(), vec![node(1), node(2), node(3), node(4)]);
    assert_eq!(view.advertisement(node(2)).unwrap().sequence, 1);
}
