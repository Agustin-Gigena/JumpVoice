use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

use crate::audio::dsp::AudioChain;
use crate::audio::jitter::{JitterAction, JitterBuffer};
use crate::audio::mixer::Mixer;
use crate::audio::opus::{EncodedFrame, OpusDecoder, OpusEncoder};
use crate::audio::settings::AudioSettings;
use crate::audio::{AudioError, NNNOISELESS_FRAME_SAMPLES, OPUS_FRAME_SAMPLES};
use crate::ids::NodeId;
use crate::presence::SpeakingTracker;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct EngineStats {
    pub plc_frames: u64,
    pub fec_frames: u64,
    pub decoded_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub active_sources: u32,
    pub max_jitter_ms: u32,
    pub max_target_ms: u32,
    pub decode_errors: u64,
    pub mic_frames_encoded: u64,
    pub playback_frames_rendered: u64,
}

struct SourceState {
    jitter: JitterBuffer,
    decoder: OpusDecoder,
}

pub struct AudioEngine {
    settings: AudioSettings,
    mic_chain: AudioChain,
    playback_chain: AudioChain,
    encoder: OpusEncoder,
    mic_input: Vec<f32>,
    mic_processed: Vec<f32>,
    mixer: Mixer,
    sources: BTreeMap<NodeId, SourceState>,
    decode_errors: u64,
    mic_frames_encoded: u64,
    playback_frames_rendered: u64,
    speaking: Arc<Mutex<SpeakingTracker>>,
}

impl AudioEngine {
    pub fn new(settings: AudioSettings) -> Result<Self, AudioError> {
        Self::new_with_speaking(settings, Arc::new(Mutex::new(SpeakingTracker::default())))
    }

    pub fn new_with_speaking(
        settings: AudioSettings,
        speaking: Arc<Mutex<SpeakingTracker>>,
    ) -> Result<Self, AudioError> {
        settings.validate()?;
        let encoder = OpusEncoder::new(&settings.effective_encoder_config())?;
        Ok(Self {
            mic_chain: AudioChain::new(&settings.mic_chain),
            playback_chain: AudioChain::new(&settings.playback_chain),
            encoder,
            mic_input: Vec::with_capacity(NNNOISELESS_FRAME_SAMPLES),
            mic_processed: Vec::with_capacity(OPUS_FRAME_SAMPLES),
            mixer: Mixer::new(),
            sources: BTreeMap::new(),
            decode_errors: 0,
            mic_frames_encoded: 0,
            playback_frames_rendered: 0,
            settings,
            speaking,
        })
    }

    pub fn update_settings(&mut self, settings: AudioSettings) -> Result<(), AudioError> {
        settings.validate()?;
        let next_seq = self.encoder.next_sequence();
        let mut encoder = OpusEncoder::new(&settings.effective_encoder_config())?;
        encoder.set_next_sequence(next_seq);
        let jitter_config = settings.effective_jitter_config();
        for state in self.sources.values_mut() {
            state.jitter.reconfigure(jitter_config);
        }
        self.mic_chain = AudioChain::new(&settings.mic_chain);
        self.playback_chain = AudioChain::new(&settings.playback_chain);
        self.encoder = encoder;
        self.settings = settings;
        Ok(())
    }

    pub fn push_mic(
        &mut self,
        samples_48k: &[f32],
        out: &mut Vec<EncodedFrame>,
    ) -> Result<(), AudioError> {
        self.push_mic_at(samples_48k, 0, out)
    }

    pub fn push_mic_at(
        &mut self,
        samples_48k: &[f32],
        now_ms: u64,
        out: &mut Vec<EncodedFrame>,
    ) -> Result<(), AudioError> {
        if !samples_48k.is_empty() {
            let rms =
                (samples_48k.iter().map(|s| s * s).sum::<f32>() / samples_48k.len() as f32).sqrt();
            if let Ok(mut tracker) = self.speaking.lock() {
                tracker.observe_local(rms, false, now_ms);
            }
        }
        for &sample in samples_48k {
            self.mic_input.push(sample);
            if self.mic_input.len() == NNNOISELESS_FRAME_SAMPLES {
                let mut chunk: [f32; NNNOISELESS_FRAME_SAMPLES] = self.mic_input[..]
                    .try_into()
                    .map_err(|_| AudioError::InvalidBlockLength)?;
                self.mic_input.clear();
                self.mic_chain.process(&mut chunk)?;
                self.mic_processed.extend_from_slice(&chunk);
                if self.mic_processed.len() == OPUS_FRAME_SAMPLES {
                    let frame: [f32; OPUS_FRAME_SAMPLES] = self.mic_processed[..]
                        .try_into()
                        .map_err(|_| AudioError::InvalidBlockLength)?;
                    self.mic_processed.clear();
                    let encoded = self.encoder.encode_frame(&frame)?;
                    self.mic_frames_encoded += 1;
                    out.push(encoded);
                }
            }
        }
        Ok(())
    }

    pub fn push_remote(
        &mut self,
        source: NodeId,
        seq: u64,
        payload: Vec<u8>,
        now_ms: u64,
    ) -> Result<(), AudioError> {
        if !self.sources.contains_key(&source) {
            let decoder = OpusDecoder::new()?;
            let jitter = JitterBuffer::new(self.settings.effective_jitter_config());
            self.sources.insert(source, SourceState { jitter, decoder });
        }
        let Some(state) = self.sources.get_mut(&source) else {
            return Err(AudioError::WorkerStopped);
        };
        state.jitter.push(seq, payload, now_ms)
    }

    pub fn render_playback(
        &mut self,
        now_ms: u64,
        output: &mut [f32; OPUS_FRAME_SAMPLES],
    ) -> Result<(), AudioError> {
        let mut frames: Vec<[f32; OPUS_FRAME_SAMPLES]> = Vec::with_capacity(self.sources.len());
        let speaking = Arc::clone(&self.speaking);
        let mut decode_errors = self.decode_errors;
        for (source, state) in self.sources.iter_mut() {
            let mut push = |frame: [f32; OPUS_FRAME_SAMPLES]| {
                let rms =
                    (frame.iter().map(|s| s * s).sum::<f32>() / OPUS_FRAME_SAMPLES as f32).sqrt();
                if let Ok(mut tracker) = speaking.lock() {
                    tracker.observe_frame(*source, rms, now_ms);
                }
                frames.push(frame);
            };
            match state.jitter.next_action(now_ms) {
                JitterAction::Silence => {}
                JitterAction::Packet(payload) => match state.decoder.decode(&payload) {
                    Ok(frame) => push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            push(frame);
                        }
                    }
                },
                JitterAction::Fec(payload) => match state.decoder.decode_fec(&payload) {
                    Ok(frame) => push(frame),
                    Err(_) => {
                        decode_errors += 1;
                        if let Ok(frame) = state.decoder.conceal_plc() {
                            push(frame);
                        }
                    }
                },
                JitterAction::Conceal => {
                    if let Ok(frame) = state.decoder.conceal_plc() {
                        push(frame);
                    }
                }
            }
        }
        self.decode_errors = decode_errors;
        let inputs: Vec<&[f32]> = frames.iter().map(|frame| frame.as_slice()).collect();
        self.mixer.mix(&inputs, output);
        self.playback_chain.process(output)?;
        self.playback_frames_rendered += 1;
        Ok(())
    }

    pub fn stats(&self) -> EngineStats {
        let mut plc_frames = 0;
        let mut fec_frames = 0;
        let mut decoded_frames = 0;
        let mut late_packets = 0;
        let mut duplicate_packets = 0;
        let mut active_sources = 0;
        let mut max_jitter_ms = 0;
        let mut max_target_ms = 0;
        for state in self.sources.values() {
            let jitter = state.jitter.stats();
            plc_frames += jitter.concealed_frames;
            fec_frames += jitter.fec_frames;
            decoded_frames += jitter.decoded_frames;
            late_packets += jitter.late_packets;
            duplicate_packets += jitter.duplicate_packets;
            if jitter.active {
                active_sources += 1;
            }
            max_jitter_ms = max_jitter_ms.max(jitter.jitter_ms);
            max_target_ms = max_target_ms.max(jitter.target_ms);
        }
        EngineStats {
            plc_frames,
            fec_frames,
            decoded_frames,
            late_packets,
            duplicate_packets,
            active_sources,
            max_jitter_ms,
            max_target_ms,
            decode_errors: self.decode_errors,
            mic_frames_encoded: self.mic_frames_encoded,
            playback_frames_rendered: self.playback_frames_rendered,
        }
    }
}
