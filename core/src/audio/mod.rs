pub mod device;
pub mod dsp;
pub mod engine;
pub mod jitter;
pub mod mixer;
pub mod opus;
pub mod resample;
pub mod runtime;
pub mod settings;

use thiserror::Error;

pub const INTERNAL_SAMPLE_RATE: u32 = 48_000;
pub const OPUS_FRAME_MS: u32 = 20;
pub const OPUS_FRAME_SAMPLES: usize =
    (INTERNAL_SAMPLE_RATE as usize * OPUS_FRAME_MS as usize) / 1000;
pub const NNNOISELESS_FRAME_SAMPLES: usize = 480;
pub const MAX_OPUS_PACKET_BYTES: usize = 1280;
pub const MIN_DEVICE_BUFFER_MS: u32 = 5;
pub const MAX_DEVICE_BUFFER_MS: u32 = 100;
pub const MAX_EXTRA_LATENCY_MS: u32 = 200;
pub const MAX_EQ_BANDS: usize = 6;

#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum AudioError {
    #[error("invalid audio settings: {0}")]
    InvalidSettings(String),
    #[error("audio block length must be a multiple of 480 samples")]
    InvalidBlockLength,
    #[error("invalid opus packet")]
    InvalidPacket,
    #[error("audio device error: {0}")]
    Device(String),
    #[error("unsupported audio configuration: {0}")]
    UnsupportedConfig(String),
    #[error("opus codec error: {0}")]
    Codec(String),
    #[error("audio runtime is not running")]
    NotRunning,
    #[error("audio runtime is already running")]
    AlreadyRunning,
    #[error("audio worker stopped")]
    WorkerStopped,
}
