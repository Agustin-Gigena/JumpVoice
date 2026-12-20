#![forbid(unsafe_code)]

use jumpvoice_core::frame::{FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::duplicate::{DuplicateCache, FrameKey};

fn key(stream: u32, seq: u64) -> FrameKey {
    FrameKey::new(NodeId::from_bytes([1; 16]), stream, seq)
}

#[test]
fn accepts_new_keys_and_rejects_duplicates() {
    let mut cache = DuplicateCache::with_capacity(8);
    assert!(cache.accept(key(1, 10)));
    assert!(!cache.accept(key(1, 10)));
    assert!(cache.accept(key(2, 10)));
    assert!(cache.accept(key(1, 11)));
}

#[test]
fn evicts_oldest_entry_at_capacity() {
    let mut cache = DuplicateCache::with_capacity(2);
    assert!(cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 2)));
    assert!(!cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 3)));
    assert!(!cache.accept(key(1, 2)));
    assert!(cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 2)));
}

#[test]
fn frame_key_is_derived_from_header_identity() {
    let header = FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        5,
        99,
        4,
    );
    assert_eq!(
        FrameKey::from_header(&header),
        FrameKey::new(NodeId::from_bytes([2; 16]), 5, 99)
    );
}
