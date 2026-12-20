#![forbid(unsafe_code)]

use jumpvoice_core::frame::{FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::link_state::{
    ApplyOutcome, LinkAdvertisement, LinkStateAdvertisement,
};
use jumpvoice_core::routing::metric::{MetricConfig, Transport, TransportCosts};
use jumpvoice_core::routing::router::{DropReason, ForwardDecision, MeshRouter, RouterConfig};
use jumpvoice_core::routing::tree::HysteresisConfig;

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn header(source: NodeId, seq: u64, ttl: u8) -> FrameHeader {
    FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        source,
        7,
        seq,
        ttl,
    )
}

fn advert(origin: NodeId, sequence: u64, links: Vec<(NodeId, u32)>) -> LinkStateAdvertisement {
    LinkStateAdvertisement::new(
        origin,
        sequence,
        links
            .into_iter()
            .map(|(peer, rtt_ms)| LinkAdvertisement::new(peer, Transport::WifiDirect, rtt_ms, 0))
            .collect(),
    )
}

fn chain_routers() -> (MeshRouter, MeshRouter, MeshRouter) {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut ra = MeshRouter::new(a, RouterConfig::default());
    let mut rb = MeshRouter::new(b, RouterConfig::default());
    let mut rc = MeshRouter::new(c, RouterConfig::default());
    let adverts = [
        advert(a, 1, vec![(b, 10)]),
        advert(b, 1, vec![(a, 10), (c, 10)]),
        advert(c, 1, vec![(b, 10)]),
    ];
    for advertisement in adverts {
        ra.apply_advertisement(advertisement.clone());
        rb.apply_advertisement(advertisement.clone());
        rc.apply_advertisement(advertisement);
    }
    (ra, rb, rc)
}

fn zero_metric() -> MetricConfig {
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

#[test]
fn forwards_to_children_and_delivers_at_leaf() {
    let (mut ra, mut rb, mut rc) = chain_routers();
    let frame = header(node(1), 1, 4);
    assert_eq!(ra.originate(&frame).unwrap(), vec![node(2)]);

    let decision = rb.on_receive(node(1), &frame);
    let ForwardDecision::Deliver {
        forward_ttl,
        next_hops,
    } = decision
    else {
        panic!("expected forward decision");
    };
    assert_eq!(forward_ttl, 3);
    assert_eq!(next_hops, vec![node(3)]);

    let mut forwarded = frame;
    forwarded.ttl = forward_ttl;
    assert_eq!(
        rc.on_receive(node(2), &forwarded),
        ForwardDecision::Deliver {
            forward_ttl: 2,
            next_hops: Vec::new(),
        }
    );

    assert_eq!(
        ra.originate(&header(node(2), 1, 4)),
        Err(DropReason::WrongNeighbor)
    );
}

#[test]
fn rejects_wrong_neighbor_and_loop_back_to_source() {
    let (mut ra, mut rb, _rc) = chain_routers();
    let frame = header(node(1), 1, 4);

    assert_eq!(
        rb.on_receive(node(3), &frame),
        ForwardDecision::Drop(DropReason::WrongNeighbor)
    );
    assert_eq!(
        ra.on_receive(node(2), &frame),
        ForwardDecision::Drop(DropReason::Loop)
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(3), 1, 4)),
        ForwardDecision::Drop(DropReason::WrongNeighbor)
    );
}

#[test]
fn drops_duplicate_frames_after_first_copy() {
    let (_ra, mut rb, _rc) = chain_routers();
    let frame = header(node(1), 1, 4);

    assert_eq!(
        rb.on_receive(node(1), &frame),
        ForwardDecision::Deliver {
            forward_ttl: 3,
            next_hops: vec![node(3)],
        }
    );
    assert_eq!(
        rb.on_receive(node(1), &frame),
        ForwardDecision::Drop(DropReason::Duplicate)
    );
}

#[test]
fn enforces_ttl_limits() {
    let (mut ra, mut rb, _rc) = chain_routers();

    assert_eq!(
        ra.originate(&header(node(1), 1, 0)),
        Err(DropReason::TtlExpired)
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(1), 2, 1)),
        ForwardDecision::Deliver {
            forward_ttl: 0,
            next_hops: Vec::new(),
        }
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(1), 3, 0)),
        ForwardDecision::Drop(DropReason::TtlExpired)
    );
}

#[test]
fn drops_frames_from_unknown_source() {
    let (_ra, mut rb, _rc) = chain_routers();
    assert_eq!(
        rb.on_receive(node(1), &header(node(9), 1, 4)),
        ForwardDecision::Drop(DropReason::Unreachable)
    );
}

#[test]
fn hysteresis_keeps_old_route_until_improvement_threshold() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut router = MeshRouter::new(
        a,
        RouterConfig {
            metric: zero_metric(),
            hysteresis: HysteresisConfig {
                min_improvement: 20,
            },
            duplicate_capacity: 16,
        },
    );
    let initial = [
        advert(a, 1, vec![(b, 10), (c, 30)]),
        advert(b, 1, vec![(c, 30)]),
        advert(c, 1, vec![]),
    ];
    for advertisement in initial {
        router.apply_advertisement(advertisement);
    }
    assert_eq!(router.tree(a).unwrap().parent(c), Some(a));

    assert_eq!(
        router.apply_advertisement(advert(b, 2, vec![(c, 1)])),
        ApplyOutcome::Installed {
            previous_sequence: Some(1),
        }
    );
    assert_eq!(router.tree(a).unwrap().parent(c), Some(a));
    assert_eq!(router.tree(a).unwrap().cost(c), Some(30));

    router.apply_advertisement(advert(b, 3, vec![(c, 0)]));
    assert_eq!(router.tree(a).unwrap().parent(c), Some(b));
    assert_eq!(router.tree(a).unwrap().cost(c), Some(10));
}
