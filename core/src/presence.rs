use std::collections::{BTreeMap, BTreeSet};

use crate::ids::NodeId;

pub const MAX_DISPLAY_NAME_CHARS: usize = 32;
pub const MAX_DISPLAY_NAME_BYTES: usize = 128;
pub const PRESENCE_VERSION: u8 = 1;
pub const PRESENCE_STREAM: u32 = 2;
pub const PRESENCE_INTERVAL_MS: u64 = 2_000;
pub const PRESENCE_TTL_MS: u64 = 6_000;
pub const SPEAKING_RMS_START: f32 = 0.02;
pub const SPEAKING_RMS_HOLD: f32 = 0.01;
pub const SPEAKING_HOLD_MS: u64 = 300;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Participant {
    pub node_id: NodeId,
    pub display_name: String,
    pub is_local: bool,
    pub is_speaking: bool,
}

pub fn normalize_display_name(raw: &str) -> String {
    let cleaned: String = raw.chars().filter(|ch| !ch.is_control()).collect();
    let mut out = String::new();
    for ch in cleaned.trim().chars().take(MAX_DISPLAY_NAME_CHARS) {
        if out.len() + ch.len_utf8() > MAX_DISPLAY_NAME_BYTES {
            break;
        }
        out.push(ch);
    }
    out.trim().to_string()
}

pub fn encode_presence(display_name: &str) -> Vec<u8> {
    let name = normalize_display_name(display_name);
    let bytes = name.as_bytes();
    let mut out = Vec::with_capacity(2 + bytes.len());
    out.push(PRESENCE_VERSION);
    out.push(bytes.len() as u8);
    out.extend_from_slice(bytes);
    out
}

pub fn decode_presence(payload: &[u8]) -> Option<String> {
    if payload.len() < 2 || payload[0] != PRESENCE_VERSION {
        return None;
    }
    let len = payload[1] as usize;
    if len > MAX_DISPLAY_NAME_BYTES || payload.len() != 2 + len {
        return None;
    }
    let raw = std::str::from_utf8(&payload[2..]).ok()?;
    Some(normalize_display_name(raw))
}

#[derive(Clone, Debug)]
struct Entry {
    display_name: String,
    last_presence_ms: u64,
}

#[derive(Debug, Default)]
pub struct ParticipantRegistry {
    entries: BTreeMap<NodeId, Entry>,
}

impl ParticipantRegistry {
    pub fn observe(&mut self, node_id: NodeId, display_name: String, now_ms: u64) {
        self.entries.insert(
            node_id,
            Entry {
                display_name: normalize_display_name(&display_name),
                last_presence_ms: now_ms,
            },
        );
    }

    pub fn prune(&mut self, now_ms: u64) {
        self.entries
            .retain(|_, entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS);
    }

    pub fn recent_nodes(&self, now_ms: u64) -> impl Iterator<Item = NodeId> + '_ {
        self.entries
            .iter()
            .filter(move |(_, entry)| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
            .map(|(node, _)| *node)
    }

    pub fn snapshot(
        &self,
        local: NodeId,
        local_name: &str,
        connected: &BTreeSet<NodeId>,
        speakers: &BTreeSet<NodeId>,
        local_speaking: bool,
        now_ms: u64,
    ) -> Vec<Participant> {
        let mut out = vec![Participant {
            node_id: local,
            display_name: normalize_display_name(local_name),
            is_local: true,
            is_speaking: local_speaking,
        }];
        let mut remotes: Vec<NodeId> = connected
            .iter()
            .copied()
            .filter(|node| *node != local)
            .collect();
        remotes.sort_by(|a, b| {
            let a_name = self
                .entries
                .get(a)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.to_lowercase())
                .unwrap_or_default();
            let b_name = self
                .entries
                .get(b)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.to_lowercase())
                .unwrap_or_default();
            a_name.cmp(&b_name).then_with(|| a.cmp(b))
        });
        for node in remotes {
            let display_name = self
                .entries
                .get(&node)
                .filter(|entry| now_ms.saturating_sub(entry.last_presence_ms) <= PRESENCE_TTL_MS)
                .map(|entry| entry.display_name.clone())
                .unwrap_or_default();
            out.push(Participant {
                node_id: node,
                display_name,
                is_local: false,
                is_speaking: speakers.contains(&node),
            });
        }
        out
    }
}

#[derive(Debug, Default)]
pub struct SpeakingTracker {
    sources: BTreeMap<NodeId, u64>,
    local_last_loud_ms: Option<u64>,
}

impl SpeakingTracker {
    pub fn observe_frame(&mut self, source: NodeId, rms: f32, now_ms: u64) {
        let holding = self
            .sources
            .get(&source)
            .is_some_and(|last| now_ms.saturating_sub(*last) <= SPEAKING_HOLD_MS);
        let threshold = if holding {
            SPEAKING_RMS_HOLD
        } else {
            SPEAKING_RMS_START
        };
        if rms >= threshold {
            self.sources.insert(source, now_ms);
        }
    }

    pub fn observe_local(&mut self, rms: f32, muted: bool, now_ms: u64) {
        if muted {
            self.local_last_loud_ms = None;
            return;
        }
        let holding = self
            .local_last_loud_ms
            .is_some_and(|last| now_ms.saturating_sub(last) <= SPEAKING_HOLD_MS);
        let threshold = if holding {
            SPEAKING_RMS_HOLD
        } else {
            SPEAKING_RMS_START
        };
        if rms >= threshold {
            self.local_last_loud_ms = Some(now_ms);
        }
    }

    pub fn is_speaking(&self, source: NodeId, now_ms: u64) -> bool {
        self.sources
            .get(&source)
            .is_some_and(|last| now_ms.saturating_sub(*last) <= SPEAKING_HOLD_MS)
    }

    pub fn local_speaking(&self, now_ms: u64) -> bool {
        self.local_last_loud_ms
            .is_some_and(|last| now_ms.saturating_sub(last) <= SPEAKING_HOLD_MS)
    }

    pub fn speaking_nodes(&self, now_ms: u64) -> BTreeSet<NodeId> {
        self.sources
            .iter()
            .filter(|(_, last)| now_ms.saturating_sub(**last) <= SPEAKING_HOLD_MS)
            .map(|(node, _)| *node)
            .collect()
    }
}
