use std::collections::BTreeMap;

use crate::audio::settings::JitterConfig;
use crate::audio::{AudioError, MAX_OPUS_PACKET_BYTES};

const SOURCE_TIMEOUT_MS: u64 = 500;
const SHRINK_INTERVAL_MS: u64 = 1_000;
const MAX_SEQ_AHEAD: u64 = 128;
const MAX_QUEUED_FRAMES: usize = 128;
const FRAME_MS: f32 = 20.0;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JitterAction {
    Packet(Vec<u8>),
    Fec(Vec<u8>),
    Conceal,
    Silence,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct JitterStats {
    pub target_ms: u32,
    pub jitter_ms: u32,
    pub decoded_frames: u64,
    pub concealed_frames: u64,
    pub fec_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub out_of_window_packets: u64,
    pub buffered_packets: u32,
    pub active: bool,
}

pub struct JitterBuffer {
    packets: BTreeMap<u64, Vec<u8>>,
    base_ms: f32,
    max_ms: f32,
    target_ms: f32,
    jitter_ewma_ms: f32,
    fec_enabled: bool,
    started: bool,
    next_seq: Option<u64>,
    first_arrival_ms: Option<u64>,
    start_at_ms: u64,
    last_receive_ms: u64,
    last_seq: Option<u64>,
    last_arrival_ms: u64,
    last_adjust_ms: u64,
    last_active: bool,
    decoded_frames: u64,
    concealed_frames: u64,
    fec_frames: u64,
    late_packets: u64,
    duplicate_packets: u64,
    out_of_window_packets: u64,
}

impl JitterBuffer {
    pub fn new(config: JitterConfig) -> Self {
        let base_ms = config.initial_ms.max(FRAME_MS as u32) as f32;
        let max_ms = config.max_ms.max(base_ms as u32) as f32;
        Self {
            packets: BTreeMap::new(),
            base_ms,
            max_ms,
            target_ms: base_ms,
            jitter_ewma_ms: 0.0,
            fec_enabled: config.fec_enabled,
            started: false,
            next_seq: None,
            first_arrival_ms: None,
            start_at_ms: 0,
            last_receive_ms: 0,
            last_seq: None,
            last_arrival_ms: 0,
            last_adjust_ms: 0,
            last_active: false,
            decoded_frames: 0,
            concealed_frames: 0,
            fec_frames: 0,
            late_packets: 0,
            duplicate_packets: 0,
            out_of_window_packets: 0,
        }
    }

    pub fn reconfigure(&mut self, config: JitterConfig) {
        let base_ms = config.initial_ms.max(FRAME_MS as u32);
        self.base_ms = base_ms as f32;
        self.max_ms = config.max_ms.max(base_ms) as f32;
        self.fec_enabled = config.fec_enabled;
        self.target_ms = self.target_ms.clamp(self.base_ms, self.max_ms);
        if !self.started {
            if let Some(first) = self.first_arrival_ms {
                self.start_at_ms = first.saturating_add(self.target_ms.round() as u64);
            }
        }
    }

    pub fn push(&mut self, seq: u64, payload: Vec<u8>, now_ms: u64) -> Result<(), AudioError> {
        if payload.is_empty() || payload.len() > MAX_OPUS_PACKET_BYTES {
            return Err(AudioError::InvalidPacket);
        }
        if let Some(next) = self.next_seq {
            if seq < next {
                self.late_packets += 1;
                self.note_late(now_ms);
                return Ok(());
            }
            if seq >= next.saturating_add(MAX_SEQ_AHEAD) {
                self.out_of_window_packets += 1;
                return Ok(());
            }
        } else if let Some(lowest) = self.packets.keys().next().copied() {
            if seq >= lowest.saturating_add(MAX_SEQ_AHEAD) {
                self.out_of_window_packets += 1;
                return Ok(());
            }
        }
        if self.packets.contains_key(&seq) {
            self.duplicate_packets += 1;
            return Ok(());
        }
        if self.packets.len() >= MAX_QUEUED_FRAMES {
            self.out_of_window_packets += 1;
            return Ok(());
        }
        if let Some(prev) = self.last_seq {
            if seq > prev {
                if seq == prev + 1 {
                    let delta = now_ms.saturating_sub(self.last_arrival_ms) as f32;
                    let deviation = (delta - FRAME_MS).abs();
                    self.jitter_ewma_ms = self.jitter_ewma_ms * 0.9 + deviation * 0.1;
                    self.adjust_target(now_ms);
                }
                self.last_seq = Some(seq);
                self.last_arrival_ms = now_ms;
            }
        } else {
            self.last_seq = Some(seq);
            self.last_arrival_ms = now_ms;
        }
        if self.first_arrival_ms.is_none() {
            self.first_arrival_ms = Some(now_ms);
            self.start_at_ms = now_ms.saturating_add(self.target_ms.round() as u64);
        }
        self.last_receive_ms = now_ms;
        self.packets.insert(seq, payload);
        Ok(())
    }

    pub fn next_action(&mut self, now_ms: u64) -> JitterAction {
        if !self.started {
            if self.packets.is_empty() || now_ms < self.start_at_ms {
                self.last_active = false;
                return JitterAction::Silence;
            }
            let Some(&lowest) = self.packets.keys().next() else {
                self.last_active = false;
                return JitterAction::Silence;
            };
            self.started = true;
            self.next_seq = Some(lowest);
            self.last_adjust_ms = now_ms;
        }
        if self.packets.is_empty()
            && now_ms.saturating_sub(self.last_receive_ms) > SOURCE_TIMEOUT_MS
        {
            self.started = false;
            self.next_seq = None;
            self.first_arrival_ms = None;
            self.last_seq = None;
            self.last_active = false;
            return JitterAction::Silence;
        }
        let next = self.next_seq.unwrap_or(0);
        if let Some(payload) = self.packets.remove(&next) {
            self.next_seq = Some(next.saturating_add(1));
            self.decoded_frames += 1;
            self.last_active = true;
            return JitterAction::Packet(payload);
        }
        if self.fec_enabled {
            if let Some(payload) = self.packets.get(&next.saturating_add(1)).cloned() {
                self.next_seq = Some(next.saturating_add(1));
                self.fec_frames += 1;
                self.last_active = true;
                return JitterAction::Fec(payload);
            }
        }
        self.next_seq = Some(next.saturating_add(1));
        self.concealed_frames += 1;
        self.last_active = true;
        JitterAction::Conceal
    }

    pub fn stats(&self) -> JitterStats {
        JitterStats {
            target_ms: self.target_ms.round() as u32,
            jitter_ms: self.jitter_ewma_ms.round() as u32,
            decoded_frames: self.decoded_frames,
            concealed_frames: self.concealed_frames,
            fec_frames: self.fec_frames,
            late_packets: self.late_packets,
            duplicate_packets: self.duplicate_packets,
            out_of_window_packets: self.out_of_window_packets,
            buffered_packets: self.packets.len() as u32,
            active: self.started && self.last_active,
        }
    }

    fn note_late(&mut self, now_ms: u64) {
        self.target_ms = (self.target_ms + FRAME_MS).min(self.max_ms);
        self.last_adjust_ms = now_ms;
    }

    fn adjust_target(&mut self, now_ms: u64) {
        let desired = (self.base_ms + 3.0 * self.jitter_ewma_ms).clamp(self.base_ms, self.max_ms);
        if desired > self.target_ms {
            self.target_ms = desired;
            self.last_adjust_ms = now_ms;
        } else if self.target_ms > desired
            && now_ms.saturating_sub(self.last_adjust_ms) >= SHRINK_INTERVAL_MS
        {
            self.target_ms = (self.target_ms - FRAME_MS).max(desired).max(self.base_ms);
            self.last_adjust_ms = now_ms;
        }
    }
}
