use std::collections::{HashSet, VecDeque};

use crate::frame::FrameHeader;
use crate::ids::NodeId;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct FrameKey {
    pub source: NodeId,
    pub stream: u32,
    pub seq: u64,
}

impl FrameKey {
    pub const fn new(source: NodeId, stream: u32, seq: u64) -> Self {
        Self {
            source,
            stream,
            seq,
        }
    }

    pub fn from_header(header: &FrameHeader) -> Self {
        Self {
            source: header.source,
            stream: header.stream,
            seq: header.seq,
        }
    }
}

#[derive(Debug)]
pub struct DuplicateCache {
    capacity: usize,
    order: VecDeque<FrameKey>,
    seen: HashSet<FrameKey>,
}

impl DuplicateCache {
    pub fn with_capacity(capacity: usize) -> Self {
        Self {
            capacity,
            order: VecDeque::new(),
            seen: HashSet::new(),
        }
    }

    pub fn accept(&mut self, key: FrameKey) -> bool {
        if self.seen.contains(&key) {
            return false;
        }
        if self.capacity == 0 {
            return false;
        }
        while self.order.len() >= self.capacity {
            if let Some(oldest) = self.order.pop_front() {
                self.seen.remove(&oldest);
            }
        }
        self.order.push_back(key);
        self.seen.insert(key);
        true
    }

    pub fn len(&self) -> usize {
        self.seen.len()
    }

    pub fn is_empty(&self) -> bool {
        self.seen.is_empty()
    }
}

impl Default for DuplicateCache {
    fn default() -> Self {
        Self::with_capacity(1024)
    }
}
