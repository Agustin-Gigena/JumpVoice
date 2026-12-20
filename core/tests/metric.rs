#![forbid(unsafe_code)]

use jumpvoice_core::routing::metric::{
    LinkQuality, LinkSnapshot, MetricConfig, Transport, TransportCosts,
};

#[test]
fn ewma_tracks_rtt_and_loss() {
    let mut quality = LinkQuality::new();
    quality.observe(100, false);
    assert_eq!(quality.rtt_ms(), 100);
    assert_eq!(quality.loss_permille(), 0);

    quality.observe(200, false);
    assert_eq!(quality.rtt_ms(), 125);
    assert_eq!(quality.loss_permille(), 0);

    quality.observe(0, true);
    assert_eq!(quality.rtt_ms(), 125);
    assert_eq!(quality.loss_permille(), 250);
    assert_eq!(
        quality.snapshot(Transport::Bluetooth),
        LinkSnapshot {
            transport: Transport::Bluetooth,
            rtt_ms: 125,
            loss_permille: 250,
        }
    );
}

#[test]
fn first_loss_sample_sets_full_loss() {
    let mut quality = LinkQuality::new();
    quality.observe(80, true);
    assert_eq!(quality.rtt_ms(), 0);
    assert_eq!(quality.loss_permille(), 1000);
    assert_eq!(quality.samples(), 1);
}

#[test]
fn weighted_metric_matches_formula() {
    let config = MetricConfig {
        rtt_weight: 2,
        loss_weight: 3,
        hop_penalty: 5,
        transport_costs: TransportCosts {
            wifi_direct: 1,
            bluetooth: 7,
            internet: 11,
        },
        forced_transport: None,
    };
    let link = LinkSnapshot {
        transport: Transport::Bluetooth,
        rtt_ms: 10,
        loss_permille: 20,
    };
    assert_eq!(config.edge_cost(link), Some(5 + 7 + 20 + 60));
}

#[test]
fn forced_transport_excludes_other_links() {
    let mut config = MetricConfig::default();
    let wifi = LinkSnapshot {
        transport: Transport::WifiDirect,
        rtt_ms: 50,
        loss_permille: 0,
    };
    let internet = LinkSnapshot {
        transport: Transport::Internet,
        rtt_ms: 50,
        loss_permille: 0,
    };
    assert!(config.edge_cost(internet).unwrap() > config.edge_cost(wifi).unwrap());

    config.forced_transport = Some(Transport::Internet);
    assert_eq!(config.edge_cost(wifi), None);
    assert_eq!(config.edge_cost(internet), Some(10 + 60 + 50));
}
