#[cfg(not(target_os = "android"))]
use std::sync::atomic::Ordering;
use std::sync::atomic::{AtomicBool, AtomicU64};
use std::sync::Arc;

#[cfg(not(target_os = "android"))]
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
#[cfg(not(target_os = "android"))]
use cpal::{
    BufferSize, FromSample, Sample, SampleFormat, SizedSample, Stream, StreamConfig,
    SupportedBufferSize,
};

use crate::audio::settings::AudioSettings;
use crate::audio::{AudioError, MAX_DEVICE_BUFFER_MS, MIN_DEVICE_BUFFER_MS};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DeviceCapabilities {
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub input_channels: u16,
    pub output_channels: u16,
    pub min_buffer_ms: u32,
    pub max_buffer_ms: u32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DeviceStreamInfo {
    pub input_sample_rate_hz: u32,
    pub output_sample_rate_hz: u32,
    pub input_channels: u16,
    pub output_channels: u16,
}

#[derive(Debug, Default)]
pub struct DeviceStats {
    pub capture_overruns: AtomicU64,
    pub playback_underruns: AtomicU64,
    pub playback_underrun_frames: AtomicU64,
    pub stream_errors: AtomicU64,
}

pub(crate) enum DeviceStream {
    #[cfg(not(target_os = "android"))]
    Cpal(Stream),
    #[cfg(target_os = "android")]
    Android(Arc<android::AndroidAudioThread>),
}

impl DeviceStream {
    pub(crate) fn play(&self) -> Result<(), AudioError> {
        match self {
            #[cfg(not(target_os = "android"))]
            Self::Cpal(stream) => stream
                .play()
                .map_err(|error| AudioError::Device(error.to_string())),
            #[cfg(target_os = "android")]
            Self::Android(thread) => thread.play(),
        }
    }
}

pub struct DeviceStreams {
    pub(crate) input: DeviceStream,
    pub(crate) output: DeviceStream,
    pub capture: rtrb::Consumer<f32>,
    pub playback: rtrb::Producer<f32>,
    pub info: DeviceStreamInfo,
    pub stats: Arc<DeviceStats>,
    pub failed: Arc<AtomicBool>,
}

#[cfg(not(target_os = "android"))]
impl DeviceStreams {
    pub fn open(settings: &AudioSettings) -> Result<Self, AudioError> {
        let host = cpal::default_host();
        let input_device = host
            .default_input_device()
            .ok_or_else(|| AudioError::Device("no default input device".to_string()))?;
        let output_device = host
            .default_output_device()
            .ok_or_else(|| AudioError::Device("no default output device".to_string()))?;
        let input_default = input_device.default_input_config().map_err(device_error)?;
        let output_default = output_device
            .default_output_config()
            .map_err(device_error)?;

        let input_rate = input_default.sample_rate();
        let output_rate = output_default.sample_rate();
        let input_channels = input_default.channels();
        let output_channels = output_default.channels();
        let input_frames = device_buffer_frames(
            input_rate,
            settings.device_buffer_ms,
            *input_default.buffer_size(),
        )?;
        let output_frames = device_buffer_frames(
            output_rate,
            settings.device_buffer_ms,
            *output_default.buffer_size(),
        )?;
        let input_config = StreamConfig {
            channels: input_channels,
            sample_rate: input_rate,
            buffer_size: BufferSize::Fixed(input_frames),
        };
        let output_config = StreamConfig {
            channels: output_channels,
            sample_rate: output_rate,
            buffer_size: BufferSize::Fixed(output_frames),
        };

        let stats = Arc::new(DeviceStats::default());
        let failed = Arc::new(AtomicBool::new(false));
        let (capture_producer, capture_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(input_rate));
        let (playback_producer, playback_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(output_rate));

        let input = match input_default.sample_format() {
            SampleFormat::F32 => build_input_stream::<f32>(
                &input_device,
                input_config,
                input_channels,
                capture_producer,
                stats.clone(),
                failed.clone(),
            )?,
            SampleFormat::I16 => build_input_stream::<i16>(
                &input_device,
                input_config,
                input_channels,
                capture_producer,
                stats.clone(),
                failed.clone(),
            )?,
            other => {
                return Err(AudioError::UnsupportedConfig(format!(
                    "unsupported input sample format: {other:?}"
                )))
            }
        };
        let output = match output_default.sample_format() {
            SampleFormat::F32 => build_output_stream::<f32>(
                &output_device,
                output_config,
                output_channels,
                playback_consumer,
                stats.clone(),
                failed.clone(),
            )?,
            SampleFormat::I16 => build_output_stream::<i16>(
                &output_device,
                output_config,
                output_channels,
                playback_consumer,
                stats.clone(),
                failed.clone(),
            )?,
            other => {
                return Err(AudioError::UnsupportedConfig(format!(
                    "unsupported output sample format: {other:?}"
                )))
            }
        };

        Ok(Self {
            info: DeviceStreamInfo {
                input_sample_rate_hz: input_rate,
                output_sample_rate_hz: output_rate,
                input_channels,
                output_channels,
            },
            input: DeviceStream::Cpal(input),
            output: DeviceStream::Cpal(output),
            capture: capture_consumer,
            playback: playback_producer,
            stats,
            failed,
        })
    }
}

#[cfg(target_os = "android")]
impl DeviceStreams {
    pub fn open(settings: &AudioSettings) -> Result<Self, AudioError> {
        android::open(settings)
    }
}

#[cfg(not(target_os = "android"))]
pub fn device_buffer_frames(
    sample_rate: u32,
    buffer_ms: u32,
    supported: SupportedBufferSize,
) -> Result<u32, AudioError> {
    if sample_rate == 0 || buffer_ms == 0 {
        return Err(AudioError::UnsupportedConfig(
            "invalid device buffer".to_string(),
        ));
    }
    let requested = ((sample_rate as u64 * buffer_ms as u64) / 1000).max(1);
    let frames = match supported {
        SupportedBufferSize::Range { min, max } => {
            if max == 0 || min > max {
                return Err(AudioError::UnsupportedConfig(
                    "invalid platform buffer range".to_string(),
                ));
            }
            requested.clamp((min as u64).max(1), max as u64)
        }
        SupportedBufferSize::Unknown => requested,
    };
    u32::try_from(frames)
        .map_err(|_| AudioError::UnsupportedConfig("device buffer is too large".to_string()))
}

#[cfg(not(target_os = "android"))]
pub fn query_device_capabilities() -> Result<DeviceCapabilities, AudioError> {
    let host = cpal::default_host();
    let input_device = host
        .default_input_device()
        .ok_or_else(|| AudioError::Device("no default input device".to_string()))?;
    let output_device = host
        .default_output_device()
        .ok_or_else(|| AudioError::Device("no default output device".to_string()))?;
    let input_default = input_device.default_input_config().map_err(device_error)?;
    let output_default = output_device
        .default_output_config()
        .map_err(device_error)?;
    let input_rate = input_default.sample_rate();
    let output_rate = output_default.sample_rate();
    let (input_min, input_max) = buffer_range_ms(input_rate, *input_default.buffer_size());
    let (output_min, output_max) = buffer_range_ms(output_rate, *output_default.buffer_size());
    let min_buffer_ms = input_min
        .max(output_min)
        .clamp(MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS);
    let max_buffer_ms = input_max
        .min(output_max)
        .clamp(min_buffer_ms, MAX_DEVICE_BUFFER_MS);
    Ok(DeviceCapabilities {
        input_sample_rate_hz: input_rate,
        output_sample_rate_hz: output_rate,
        input_channels: input_default.channels(),
        output_channels: output_default.channels(),
        min_buffer_ms,
        max_buffer_ms,
    })
}

#[cfg(target_os = "android")]
pub fn query_device_capabilities() -> Result<DeviceCapabilities, AudioError> {
    Ok(DeviceCapabilities {
        input_sample_rate_hz: crate::audio::INTERNAL_SAMPLE_RATE,
        output_sample_rate_hz: crate::audio::INTERNAL_SAMPLE_RATE,
        input_channels: 1,
        output_channels: 1,
        min_buffer_ms: MIN_DEVICE_BUFFER_MS,
        max_buffer_ms: MAX_DEVICE_BUFFER_MS,
    })
}

pub(crate) fn ring_capacity(sample_rate: u32) -> usize {
    (sample_rate as usize).saturating_mul(2).max(4096)
}

#[cfg(not(target_os = "android"))]
fn buffer_range_ms(rate: u32, supported: SupportedBufferSize) -> (u32, u32) {
    match supported {
        SupportedBufferSize::Range { min, max } if rate > 0 && max > 0 => {
            let raw_min = ((min as u64 * 1000) / rate as u64) as u32;
            let raw_max = ((max as u64 * 1000) / rate as u64) as u32;
            let min_ms = raw_min.clamp(MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS);
            let max_ms = raw_max.clamp(min_ms, MAX_DEVICE_BUFFER_MS);
            (min_ms, max_ms)
        }
        _ => (MIN_DEVICE_BUFFER_MS, MAX_DEVICE_BUFFER_MS),
    }
}

#[cfg(not(target_os = "android"))]
fn device_error(error: cpal::Error) -> AudioError {
    AudioError::Device(error.to_string())
}

#[cfg(not(target_os = "android"))]
fn build_input_stream<T>(
    device: &cpal::Device,
    config: StreamConfig,
    channels: u16,
    mut producer: rtrb::Producer<f32>,
    stats: Arc<DeviceStats>,
    failed: Arc<AtomicBool>,
) -> Result<Stream, AudioError>
where
    T: SizedSample,
    f32: FromSample<T>,
{
    let callback_stats = stats.clone();
    let error_stats = stats;
    let error_failed = failed;
    device
        .build_input_stream::<T, _, _>(
            config,
            move |data: &[T], _: &cpal::InputCallbackInfo| {
                let channel_count = channels as usize;
                if channel_count == 0 {
                    return;
                }
                let mut overruns = 0_u64;
                for frame in data.chunks_exact(channel_count) {
                    let mut sum = 0.0_f32;
                    for sample in frame {
                        sum += (*sample).to_sample::<f32>();
                    }
                    if producer.push(sum / channel_count as f32).is_err() {
                        overruns += 1;
                    }
                }
                if overruns > 0 {
                    callback_stats
                        .capture_overruns
                        .fetch_add(overruns, Ordering::Relaxed);
                }
            },
            move |_error| {
                error_stats.stream_errors.fetch_add(1, Ordering::Relaxed);
                error_failed.store(true, Ordering::Relaxed);
            },
            None,
        )
        .map_err(device_error)
}

#[cfg(not(target_os = "android"))]
fn build_output_stream<T>(
    device: &cpal::Device,
    config: StreamConfig,
    channels: u16,
    mut consumer: rtrb::Consumer<f32>,
    stats: Arc<DeviceStats>,
    failed: Arc<AtomicBool>,
) -> Result<Stream, AudioError>
where
    T: SizedSample + FromSample<f32>,
{
    let callback_stats = stats.clone();
    let error_stats = stats;
    let error_failed = failed;
    device
        .build_output_stream::<T, _, _>(
            config,
            move |data: &mut [T], _: &cpal::OutputCallbackInfo| {
                let channel_count = channels as usize;
                if channel_count == 0 {
                    return;
                }
                let mut missing_frames = 0_u64;
                for frame in data.chunks_exact_mut(channel_count) {
                    let sample = match consumer.pop() {
                        Ok(sample) => sample,
                        Err(_) => {
                            missing_frames += 1;
                            0.0
                        }
                    };
                    let converted = sample.to_sample::<T>();
                    for slot in frame {
                        *slot = converted;
                    }
                }
                if missing_frames > 0 {
                    callback_stats
                        .playback_underrun_frames
                        .fetch_add(missing_frames, Ordering::Relaxed);
                    callback_stats
                        .playback_underruns
                        .fetch_add(1, Ordering::Relaxed);
                }
            },
            move |_error| {
                error_stats.stream_errors.fetch_add(1, Ordering::Relaxed);
                error_failed.store(true, Ordering::Relaxed);
            },
            None,
        )
        .map_err(device_error)
}

#[cfg(target_os = "android")]
mod android {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::mpsc::{self, Receiver, Sender};
    use std::sync::{Arc, Mutex};
    use std::thread::{self, JoinHandle};
    use std::time::Duration;

    use oboe::{
        AudioInputCallback, AudioInputStreamSafe, AudioOutputCallback, AudioOutputStreamSafe,
        AudioStream, AudioStreamAsync, AudioStreamBuilder, ContentType, DataCallbackResult, Input,
        InputPreset, Mono, Output, PerformanceMode, Usage,
    };

    use super::{ring_capacity, DeviceStats, DeviceStream, DeviceStreamInfo, DeviceStreams};
    use crate::audio::settings::AudioSettings;
    use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE};

    const CHANNELS: u16 = 1;

    enum Command {
        Start,
        Stop,
    }

    pub(crate) struct AndroidAudioThread {
        command_tx: Mutex<Option<Sender<Command>>>,
        join: Mutex<Option<JoinHandle<()>>>,
        started: AtomicBool,
    }

    impl AndroidAudioThread {
        pub(crate) fn play(&self) -> Result<(), AudioError> {
            if self.started.swap(true, Ordering::AcqRel) {
                return Ok(());
            }
            let sender = self
                .command_tx
                .lock()
                .ok()
                .and_then(|mut guard| guard.take());
            if let Some(sender) = sender {
                sender
                    .send(Command::Start)
                    .map_err(|_| AudioError::WorkerStopped)?;
                if let Ok(mut guard) = self.command_tx.lock() {
                    *guard = Some(sender);
                }
            }
            Ok(())
        }
    }

    impl Drop for AndroidAudioThread {
        fn drop(&mut self) {
            if let Ok(mut guard) = self.command_tx.lock() {
                if let Some(sender) = guard.take() {
                    let _ = sender.send(Command::Stop);
                }
            }
            if let Ok(mut guard) = self.join.lock() {
                if let Some(handle) = guard.take() {
                    let _ = handle.join();
                }
            }
        }
    }

    struct CaptureCallback {
        producer: rtrb::Producer<f32>,
        stats: Arc<DeviceStats>,
        failed: Arc<AtomicBool>,
    }

    impl AudioInputCallback for CaptureCallback {
        type FrameType = (f32, Mono);

        fn on_error_before_close(
            &mut self,
            _audio_stream: &mut dyn AudioInputStreamSafe,
            _error: oboe::Error,
        ) {
            self.stats.stream_errors.fetch_add(1, Ordering::Relaxed);
            self.failed.store(true, Ordering::Relaxed);
        }

        fn on_audio_ready(
            &mut self,
            _audio_stream: &mut dyn AudioInputStreamSafe,
            audio_data: &[f32],
        ) -> DataCallbackResult {
            let mut overruns = 0_u64;
            for &sample in audio_data {
                if self.producer.push(sample).is_err() {
                    overruns += 1;
                }
            }
            if overruns > 0 {
                self.stats
                    .capture_overruns
                    .fetch_add(overruns, Ordering::Relaxed);
            }
            DataCallbackResult::Continue
        }
    }

    struct PlaybackCallback {
        consumer: rtrb::Consumer<f32>,
        stats: Arc<DeviceStats>,
        failed: Arc<AtomicBool>,
    }

    impl AudioOutputCallback for PlaybackCallback {
        type FrameType = (f32, Mono);

        fn on_error_before_close(
            &mut self,
            _audio_stream: &mut dyn AudioOutputStreamSafe,
            _error: oboe::Error,
        ) {
            self.stats.stream_errors.fetch_add(1, Ordering::Relaxed);
            self.failed.store(true, Ordering::Relaxed);
        }

        fn on_audio_ready(
            &mut self,
            _audio_stream: &mut dyn AudioOutputStreamSafe,
            audio_data: &mut [f32],
        ) -> DataCallbackResult {
            let mut missing = 0_u64;
            for slot in audio_data.iter_mut() {
                match self.consumer.pop() {
                    Ok(sample) => *slot = sample,
                    Err(_) => {
                        *slot = 0.0;
                        missing += 1;
                    }
                }
            }
            if missing > 0 {
                self.stats
                    .playback_underrun_frames
                    .fetch_add(missing, Ordering::Relaxed);
                self.stats
                    .playback_underruns
                    .fetch_add(1, Ordering::Relaxed);
            }
            DataCallbackResult::Continue
        }
    }

    pub(super) fn open(settings: &AudioSettings) -> Result<DeviceStreams, AudioError> {
        let frames = ((INTERNAL_SAMPLE_RATE as u64 * settings.device_buffer_ms as u64) / 1000)
            .clamp(1, i32::MAX as u64) as i32;
        let stats = Arc::new(DeviceStats::default());
        let failed = Arc::new(AtomicBool::new(false));
        let (capture_producer, capture_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(INTERNAL_SAMPLE_RATE));
        let (playback_producer, playback_consumer) =
            rtrb::RingBuffer::<f32>::new(ring_capacity(INTERNAL_SAMPLE_RATE));
        let (command_tx, command_rx) = mpsc::channel::<Command>();
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
        let thread_stats = stats.clone();
        let thread_failed = failed.clone();
        let handle = thread::Builder::new()
            .name("jumpvoice-audio-android".to_string())
            .spawn(move || {
                run_audio_thread(
                    frames,
                    capture_producer,
                    playback_consumer,
                    thread_stats,
                    thread_failed,
                    command_rx,
                    ready_tx,
                )
            })
            .map_err(|error| AudioError::Device(error.to_string()))?;

        match ready_rx.recv_timeout(Duration::from_secs(2)) {
            Ok(Ok(())) => {}
            Ok(Err(message)) => {
                let _ = command_tx.send(Command::Stop);
                let _ = handle.join();
                return Err(AudioError::Device(message));
            }
            Err(_) => {
                let _ = command_tx.send(Command::Stop);
                let _ = handle.join();
                return Err(AudioError::Device(
                    "audio stream startup timed out".to_string(),
                ));
            }
        }

        let thread = Arc::new(AndroidAudioThread {
            command_tx: Mutex::new(Some(command_tx)),
            join: Mutex::new(Some(handle)),
            started: AtomicBool::new(false),
        });
        Ok(DeviceStreams {
            input: DeviceStream::Android(thread.clone()),
            output: DeviceStream::Android(thread),
            capture: capture_consumer,
            playback: playback_producer,
            info: DeviceStreamInfo {
                input_sample_rate_hz: INTERNAL_SAMPLE_RATE,
                output_sample_rate_hz: INTERNAL_SAMPLE_RATE,
                input_channels: CHANNELS,
                output_channels: CHANNELS,
            },
            stats,
            failed,
        })
    }

    #[allow(clippy::too_many_arguments)]
    fn run_audio_thread(
        frames: i32,
        capture_producer: rtrb::Producer<f32>,
        playback_consumer: rtrb::Consumer<f32>,
        stats: Arc<DeviceStats>,
        failed: Arc<AtomicBool>,
        command_rx: Receiver<Command>,
        ready_tx: Sender<Result<(), String>>,
    ) {
        let input = AudioStreamBuilder::default()
            .set_input()
            .set_format::<f32>()
            .set_mono()
            .set_sample_rate(INTERNAL_SAMPLE_RATE as i32)
            .set_frames_per_callback(frames)
            .set_buffer_capacity_in_frames(frames.saturating_mul(2))
            .set_performance_mode(PerformanceMode::LowLatency)
            // Some Samsung devices apply heavy attenuation (about 35 dB) to
            // VOICE_COMMUNICATION input; use the raw microphone preset.
            .set_input_preset(InputPreset::Generic)
            .set_callback(CaptureCallback {
                producer: capture_producer,
                stats: stats.clone(),
                failed: failed.clone(),
            });
        let mut input: AudioStreamAsync<Input, CaptureCallback> = match input.open_stream() {
            Ok(stream) => stream,
            Err(error) => {
                let _ = ready_tx.send(Err(format!("audio input open failed: {error}")));
                return;
            }
        };
        let output = AudioStreamBuilder::default()
            .set_output()
            .set_format::<f32>()
            .set_mono()
            .set_sample_rate(INTERNAL_SAMPLE_RATE as i32)
            .set_frames_per_callback(frames)
            .set_buffer_capacity_in_frames(frames.saturating_mul(2))
            .set_performance_mode(PerformanceMode::LowLatency)
            .set_usage(Usage::VoiceCommunication)
            .set_content_type(ContentType::Speech)
            .set_callback(PlaybackCallback {
                consumer: playback_consumer,
                stats,
                failed,
            });
        let mut output: AudioStreamAsync<Output, PlaybackCallback> = match output.open_stream() {
            Ok(stream) => stream,
            Err(error) => {
                let _ = ready_tx.send(Err(format!("audio output open failed: {error}")));
                return;
            }
        };
        if ready_tx.send(Ok(())).is_err() {
            return;
        }
        while let Ok(command) = command_rx.recv() {
            match command {
                Command::Start => {
                    if let Err(error) = input.request_start() {
                        let _ = ready_tx.send(Err(format!("audio input start failed: {error}")));
                        break;
                    }
                    if let Err(error) = output.request_start() {
                        let _ = ready_tx.send(Err(format!("audio output start failed: {error}")));
                        let _ = input.request_stop();
                        break;
                    }
                }
                Command::Stop => break,
            }
        }
        let _ = output.request_stop();
        let _ = input.request_stop();
    }
}
