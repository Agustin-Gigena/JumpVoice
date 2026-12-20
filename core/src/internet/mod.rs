pub mod auth;
pub mod engine;
pub mod error;
pub mod link;
pub mod reconnect;
pub mod signal;
pub mod stun;
pub mod udp;

use std::time::Duration;

use crate::frame::MAX_FRAME_BYTES;

pub use error::InternetError;
pub use link::{DeliveryClass, InternetLink, LinkEvent, LinkIdentity, LinkState, OutboundDatagram};
pub use reconnect::{Backoff, BackoffConfig, ReconnectController};
pub use signal::{SignalKind, SignalingMessage};
pub use udp::{StartedAnswer, StartedOffer, UdpInternetLink};

pub const DEFAULT_STUN_SERVERS: [&str; 2] = ["stun.cloudflare.com:3478", "stun.l.google.com:19302"];
pub const SIGNALING_TTL: Duration = Duration::from_secs(600);
pub const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);
pub const STUN_ATTEMPTS: u8 = 3;
pub const STUN_ATTEMPT_TIMEOUT: Duration = Duration::from_millis(500);

#[derive(Clone, Debug)]
pub struct InternetConfig {
    pub stun_servers: Vec<String>,
    pub stun_attempts: u8,
    pub stun_attempt_timeout: Duration,
    pub signaling_ttl: Duration,
    pub handshake_timeout: Duration,
    pub reconnect: BackoffConfig,
}

impl Default for InternetConfig {
    fn default() -> Self {
        Self {
            stun_servers: DEFAULT_STUN_SERVERS.iter().map(|s| s.to_string()).collect(),
            stun_attempts: STUN_ATTEMPTS,
            stun_attempt_timeout: STUN_ATTEMPT_TIMEOUT,
            signaling_ttl: SIGNALING_TTL,
            handshake_timeout: HANDSHAKE_TIMEOUT,
            reconnect: BackoffConfig::default(),
        }
    }
}

// Keep this near the config so every transport path has one size limit.
pub const MAX_INTERNET_FRAME_BYTES: usize = MAX_FRAME_BYTES;
