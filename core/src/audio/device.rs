use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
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

pub struct DeviceStreams {
    pub input: Stream,
    pub output: Stream,
    pub capture: rtrb::Consumer<f32>,
    pub playback: rtrb::Producer<f32>,
    pub info: DeviceStreamInfo,
    pub stats: Arc<DeviceStats>,
    pub failed: Arc<AtomicBool>,
}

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
            input,
            output,
            capture: capture_consumer,
            playback: playback_producer,
            stats,
            failed,
        })
    }

    pub fn play(&self) -> Result<(), AudioError> {
        self.input.play().map_err(device_error)?;
        self.output.play().map_err(device_error)
    }
}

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

pub(crate) fn ring_capacity(sample_rate: u32) -> usize {
    (sample_rate as usize).saturating_mul(2).max(4096)
}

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

fn device_error(error: cpal::Error) -> AudioError {
    AudioError::Device(error.to_string())
}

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
