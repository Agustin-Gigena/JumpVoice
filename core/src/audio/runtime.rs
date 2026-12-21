use std::collections::BTreeSet;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::mpsc::{self, Receiver, Sender, TryRecvError};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crate::audio::device::{
    ring_capacity, DeviceStats, DeviceStream, DeviceStreamInfo, DeviceStreams,
};
use crate::audio::engine::{AudioEngine, EngineStats};
use crate::audio::opus::EncodedFrame;
use crate::audio::resample::Resampler;
use crate::audio::settings::AudioSettings;
use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE, OPUS_FRAME_SAMPLES};
use crate::ids::NodeId;
use crate::presence::SpeakingTracker;

pub enum WorkerCommand {
    Remote {
        source: NodeId,
        seq: u64,
        payload: Vec<u8>,
    },
    Settings(AudioSettings),
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct AudioStatsSnapshot {
    pub underruns: u64,
    pub overruns: u64,
    pub plc_frames: u64,
    pub fec_frames: u64,
    pub late_packets: u64,
    pub duplicate_packets: u64,
    pub active_sources: u32,
    pub max_jitter_ms: u32,
    pub max_target_ms: u32,
    pub decode_errors: u64,
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub device_failed: bool,
}

pub struct AudioRuntime {
    settings: AudioSettings,
    running: bool,
    control_tx: Option<Sender<WorkerCommand>>,
    encoded_rx: Receiver<EncodedFrame>,
    input_stream: Option<DeviceStream>,
    output_stream: Option<DeviceStream>,
    worker: Option<JoinHandle<()>>,
    stop: Arc<AtomicBool>,
    engine_stats: Arc<Mutex<EngineStats>>,
    device_stats: Arc<DeviceStats>,
    device_failed: Arc<AtomicBool>,
    device_info: Option<DeviceStreamInfo>,
    speaking: Arc<Mutex<SpeakingTracker>>,
    mic_level: Arc<AtomicU32>,
    origin: Instant,
}

impl AudioRuntime {
    pub fn new(settings: AudioSettings) -> Result<Self, AudioError> {
        settings.validate()?;
        let (_tx, rx) = mpsc::channel();
        Ok(Self {
            settings,
            running: false,
            control_tx: None,
            encoded_rx: rx,
            input_stream: None,
            output_stream: None,
            worker: None,
            stop: Arc::new(AtomicBool::new(false)),
            engine_stats: Arc::new(Mutex::new(EngineStats::default())),
            device_stats: Arc::new(DeviceStats::default()),
            device_failed: Arc::new(AtomicBool::new(false)),
            device_info: None,
            speaking: Arc::new(Mutex::new(SpeakingTracker::default())),
            mic_level: Arc::new(AtomicU32::new(0)),
            origin: Instant::now(),
        })
    }

    pub fn start(&mut self) -> Result<(), AudioError> {
        if self.is_running() {
            return Err(AudioError::AlreadyRunning);
        }
        let streams = DeviceStreams::open(&self.settings)?;
        let DeviceStreams {
            input,
            output,
            capture,
            playback,
            info,
            stats: device_stats,
            failed: device_failed,
        } = streams;
        let engine =
            AudioEngine::new_with_speaking(self.settings.clone(), Arc::clone(&self.speaking))?;
        let (control_tx, control_rx) = mpsc::channel::<WorkerCommand>();
        let (encoded_tx, encoded_rx) = mpsc::channel::<EncodedFrame>();
        let stop = Arc::new(AtomicBool::new(false));
        let worker_stop = stop.clone();
        let primed = Arc::new(AtomicBool::new(false));
        let worker_primed = primed.clone();
        let engine_stats = Arc::new(Mutex::new(EngineStats::default()));
        let worker_stats = engine_stats.clone();
        let worker_failed = device_failed.clone();
        self.mic_level.store(0, Ordering::Relaxed);
        let worker_mic_level = Arc::clone(&self.mic_level);
        let cushion_ms = self.settings.device_buffer_ms.saturating_add(5).max(10);
        let playback_capacity = ring_capacity(info.output_sample_rate_hz);
        let context = WorkerContext {
            engine,
            info,
            commands: control_rx,
            encoded_tx,
            capture,
            playback,
            playback_capacity,
            cushion_ms,
            primed: worker_primed,
            stop: worker_stop,
            stats: worker_stats,
            mic_level: worker_mic_level,
            origin: self.origin,
        };
        let handle = thread::Builder::new()
            .name("jumpvoice-audio".to_string())
            .spawn(move || {
                if run_worker(context).is_err() {
                    worker_failed.store(true, Ordering::Relaxed);
                }
            })
            .map_err(|error| AudioError::Device(error.to_string()))?;

        let wait_start = Instant::now();
        while !primed.load(Ordering::Acquire)
            && !device_failed.load(Ordering::Relaxed)
            && wait_start.elapsed() < Duration::from_millis(200)
            && !handle.is_finished()
        {
            thread::sleep(Duration::from_millis(1));
        }
        if device_failed.load(Ordering::Relaxed) || handle.is_finished() {
            stop.store(true, Ordering::Relaxed);
            let _ = handle.join();
            return Err(AudioError::Device(
                "audio worker failed to start".to_string(),
            ));
        }
        let play_result = input.play().and_then(|_| output.play());
        if let Err(error) = play_result {
            stop.store(true, Ordering::Relaxed);
            let _ = handle.join();
            return Err(error);
        }
        self.running = true;
        self.control_tx = Some(control_tx);
        self.encoded_rx = encoded_rx;
        self.input_stream = Some(input);
        self.output_stream = Some(output);
        self.worker = Some(handle);
        self.stop = stop;
        self.engine_stats = engine_stats;
        self.device_stats = device_stats;
        self.device_failed = device_failed;
        self.device_info = Some(info);
        Ok(())
    }

    pub fn stop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        self.control_tx = None;
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
        self.input_stream = None;
        self.output_stream = None;
        self.running = false;
        self.device_info = None;
        self.mic_level.store(0, Ordering::Relaxed);
    }

    pub fn is_running(&self) -> bool {
        self.running
            && self
                .worker
                .as_ref()
                .is_some_and(|handle| !handle.is_finished())
    }

    pub fn update_settings(&mut self, settings: AudioSettings) -> Result<(), AudioError> {
        settings.validate()?;
        if self.is_running() {
            if settings.device_buffer_ms != self.settings.device_buffer_ms {
                return Err(AudioError::UnsupportedConfig(
                    "restart audio to change the device buffer".to_string(),
                ));
            }
            let control_tx = self.control_tx.as_ref().ok_or(AudioError::NotRunning)?;
            control_tx
                .send(WorkerCommand::Settings(settings.clone()))
                .map_err(|_| AudioError::WorkerStopped)?;
        }
        self.settings = settings;
        Ok(())
    }

    pub fn push_remote(
        &self,
        source: NodeId,
        seq: u64,
        payload: Vec<u8>,
    ) -> Result<(), AudioError> {
        if !self.is_running() {
            return Err(AudioError::NotRunning);
        }
        let control_tx = self.control_tx.as_ref().ok_or(AudioError::NotRunning)?;
        control_tx
            .send(WorkerCommand::Remote {
                source,
                seq,
                payload,
            })
            .map_err(|_| AudioError::WorkerStopped)
    }

    pub fn drain_encoded(&mut self) -> Vec<EncodedFrame> {
        let mut frames = Vec::new();
        while let Ok(frame) = self.encoded_rx.try_recv() {
            frames.push(frame);
        }
        frames
    }

    pub fn stats(&self) -> AudioStatsSnapshot {
        let engine = self
            .engine_stats
            .lock()
            .map(|guard| *guard)
            .unwrap_or_default();
        let info = self.device_info.unwrap_or_default();
        AudioStatsSnapshot {
            underruns: self.device_stats.playback_underruns.load(Ordering::Relaxed),
            overruns: self.device_stats.capture_overruns.load(Ordering::Relaxed),
            plc_frames: engine.plc_frames,
            fec_frames: engine.fec_frames,
            late_packets: engine.late_packets,
            duplicate_packets: engine.duplicate_packets,
            active_sources: engine.active_sources,
            max_jitter_ms: engine.max_jitter_ms,
            max_target_ms: engine.max_target_ms,
            decode_errors: engine.decode_errors,
            input_sample_rate_hz: info.input_sample_rate_hz,
            output_sample_rate_hz: info.output_sample_rate_hz,
            device_failed: self.device_failed.load(Ordering::Relaxed),
        }
    }

    pub fn device_failed(&self) -> bool {
        self.device_failed.load(Ordering::Relaxed)
    }

    pub fn now_ms(&self) -> u64 {
        self.origin.elapsed().as_millis() as u64
    }

    pub fn speaking_nodes(&self) -> BTreeSet<NodeId> {
        self.speaking
            .lock()
            .map(|tracker| tracker.speaking_nodes(self.now_ms()))
            .unwrap_or_default()
    }

    pub fn local_speaking(&self) -> bool {
        self.speaking
            .lock()
            .map(|tracker| tracker.local_speaking(self.now_ms()))
            .unwrap_or(false)
    }

    pub fn mic_level_dbfs(&self) -> f32 {
        let rms = f32::from_bits(self.mic_level.load(Ordering::Relaxed));
        if !rms.is_finite() || rms <= 1e-6 {
            -120.0
        } else {
            (20.0 * rms.log10()).clamp(-120.0, 0.0)
        }
    }
}

impl Drop for AudioRuntime {
    fn drop(&mut self) {
        self.stop();
    }
}

struct WorkerContext {
    engine: AudioEngine,
    info: DeviceStreamInfo,
    commands: Receiver<WorkerCommand>,
    encoded_tx: Sender<EncodedFrame>,
    capture: rtrb::Consumer<f32>,
    playback: rtrb::Producer<f32>,
    playback_capacity: usize,
    cushion_ms: u32,
    primed: Arc<AtomicBool>,
    stop: Arc<AtomicBool>,
    stats: Arc<Mutex<EngineStats>>,
    mic_level: Arc<AtomicU32>,
    origin: Instant,
}

fn run_worker(mut context: WorkerContext) -> Result<(), AudioError> {
    let mut capture_resampler =
        Resampler::new(context.info.input_sample_rate_hz, INTERNAL_SAMPLE_RATE)?;
    let mut playback_resampler =
        Resampler::new(INTERNAL_SAMPLE_RATE, context.info.output_sample_rate_hz)?;
    let cushion_samples =
        (((context.info.output_sample_rate_hz as u64) * context.cushion_ms as u64) / 1000).max(1)
            as usize;
    let mut captured = Vec::with_capacity(4096);
    let mut resampled = Vec::with_capacity(4096);
    let mut encoded = Vec::with_capacity(4);
    let mut rendered = [0.0_f32; OPUS_FRAME_SAMPLES];
    let mut device_out = Vec::with_capacity(4096);

    loop {
        if context.stop.load(Ordering::Relaxed) {
            break;
        }
        let now_ms = context.origin.elapsed().as_millis() as u64;
        loop {
            match context.commands.try_recv() {
                Ok(WorkerCommand::Remote {
                    source,
                    seq,
                    payload,
                }) => {
                    let _ = context.engine.push_remote(source, seq, payload, now_ms);
                }
                Ok(WorkerCommand::Settings(settings)) => {
                    context.engine.update_settings(settings)?;
                }
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => {
                    context.stop.store(true, Ordering::Relaxed);
                    break;
                }
            }
        }

        captured.clear();
        while let Ok(sample) = context.capture.pop() {
            captured.push(sample);
        }
        if !captured.is_empty() {
            let sum_sq: f32 = captured.iter().map(|sample| sample * sample).sum();
            let rms = (sum_sq / captured.len() as f32).sqrt();
            let previous = f32::from_bits(context.mic_level.load(Ordering::Relaxed));
            let smoothed = if rms > previous {
                rms
            } else {
                previous * 0.85 + rms * 0.15
            };
            context
                .mic_level
                .store(smoothed.to_bits(), Ordering::Relaxed);
            capture_resampler.process(&captured, &mut resampled);
            encoded.clear();
            context
                .engine
                .push_mic_at(&resampled, now_ms, &mut encoded)?;
            for frame in encoded.drain(..) {
                let _ = context.encoded_tx.send(frame);
            }
        }

        for _ in 0..16 {
            let buffered = context
                .playback_capacity
                .saturating_sub(context.playback.slots());
            if buffered >= cushion_samples {
                break;
            }
            context.engine.render_playback(now_ms, &mut rendered)?;
            playback_resampler.process(&rendered, &mut device_out);
            let mut pushed_all = true;
            for &sample in &device_out {
                if context.playback.push(sample).is_err() {
                    pushed_all = false;
                    break;
                }
            }
            if !pushed_all {
                break;
            }
        }
        if !context.primed.load(Ordering::Relaxed) {
            let buffered = context
                .playback_capacity
                .saturating_sub(context.playback.slots());
            if buffered >= cushion_samples {
                context.primed.store(true, Ordering::Release);
            }
        }
        if let Ok(mut guard) = context.stats.lock() {
            *guard = context.engine.stats();
        }
        thread::sleep(Duration::from_millis(5));
    }
    Ok(())
}
