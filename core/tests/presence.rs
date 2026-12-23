use std::collections::BTreeSet;

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::presence::{
    decode_presence, encode_presence, normalize_display_name, ParticipantRegistry, SpeakingTracker,
    MAX_DISPLAY_NAME_BYTES, PRESENCE_TTL_MS, SPEAKING_HOLD_MS,
};

fn node(value: u8) -> NodeId {
    NodeId::from_bytes([value; 16])
}

#[test]
fn normalizes_names_and_presence_codec() {
    assert_eq!(normalize_display_name("  Ana\u{0007}  "), "Ana");
    assert_eq!(normalize_display_name(&"a".repeat(40)).chars().count(), 32);
    assert!(normalize_display_name(&"ñ".repeat(70)).len() <= MAX_DISPLAY_NAME_BYTES);
    let encoded = encode_presence("  Ana  ");
    assert_eq!(decode_presence(&encoded).as_deref(), Some("Ana"));
    assert_eq!(decode_presence(&[2, 0]), None);
    assert_eq!(decode_presence(&[1, 2, 0xF0, 0x28]), None);
}

#[test]
fn roster_only_returns_connected_recent_nodes() {
    let local = node(1);
    let remote = node(2);
    let other = node(3);
    let mut registry = ParticipantRegistry::default();
    registry.observe(remote, "Ana".into(), 1_000);
    registry.observe(other, "Otro".into(), 1_000);
    let connected = BTreeSet::from([remote]);
    let speakers = BTreeSet::new();
    let snapshot = registry.snapshot(local, "Yo", &connected, &speakers, false, 1_000);
    assert_eq!(
        snapshot
            .iter()
            .map(|p| p.display_name.as_str())
            .collect::<Vec<_>>(),
        vec!["Yo", "Ana"]
    );
    registry.prune(1_000 + PRESENCE_TTL_MS + 1);
    assert_eq!(
        registry.recent_nodes(1_000 + PRESENCE_TTL_MS + 1).count(),
        0
    );
}

#[test]
fn snapshot_includes_connected_nodes_without_live_presence_as_empty_names() {
    let local = node(1);
    let stale = node(2);
    let never_seen = node(3);
    let live = node(4);
    let mut registry = ParticipantRegistry::default();
    registry.observe(stale, "Viejo".into(), 1_000);
    registry.observe(live, "Ana".into(), 1_000);
    let connected = BTreeSet::from([stale, never_seen, live]);
    let speakers = BTreeSet::new();
    let now_ms = 1_000 + PRESENCE_TTL_MS + 1;
    let snapshot = registry.snapshot(local, "Yo", &connected, &speakers, false, now_ms);
    // stale and live are older than TTL at now_ms; move live presence current to prove inclusion.
    assert_eq!(
        snapshot
            .iter()
            .map(|p| p.display_name.as_str())
            .collect::<Vec<_>>(),
        vec!["Yo", "", "", ""]
    );
    assert_eq!(
        snapshot
            .iter()
            .filter(|p| !p.is_local)
            .map(|p| p.node_id)
            .collect::<Vec<_>>(),
        vec![stale, never_seen, live]
    );
    registry.observe(live, "Ana".into(), now_ms);
    let snapshot = registry.snapshot(local, "Yo", &connected, &speakers, false, now_ms);
    assert_eq!(
        snapshot
            .iter()
            .map(|p| p.display_name.as_str())
            .collect::<Vec<_>>(),
        vec!["Yo", "", "", "Ana"]
    );
}

#[test]
fn remove_drops_presence_for_detached_node() {
    let local = node(1);
    let remote = node(2);
    let mut registry = ParticipantRegistry::default();
    registry.observe(remote, "Ana".into(), 1_000);
    registry.remove(remote);
    assert_eq!(registry.recent_nodes(1_000).count(), 0);
    let connected = BTreeSet::from([remote]);
    let snapshot = registry.snapshot(local, "Yo", &connected, &BTreeSet::new(), false, 1_000);
    assert_eq!(
        snapshot
            .iter()
            .map(|p| p.display_name.as_str())
            .collect::<Vec<_>>(),
        vec!["Yo", ""]
    );
}

#[test]
fn speaking_tracker_applies_threshold_hold_and_local_mute() {
    let source = node(2);
    let mut tracker = SpeakingTracker::default();
    tracker.observe_frame(source, 0.021, 100);
    assert!(tracker.is_speaking(source, 100));
    tracker.observe_frame(source, 0.009, 100 + SPEAKING_HOLD_MS);
    assert!(tracker.is_speaking(source, 100 + SPEAKING_HOLD_MS));
    assert!(!tracker.is_speaking(source, 100 + SPEAKING_HOLD_MS + 1));
    tracker.observe_local(0.5, true, 500);
    assert!(!tracker.local_speaking(500));
    tracker.observe_local(0.5, false, 600);
    assert!(tracker.local_speaking(600));
}
