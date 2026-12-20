#[derive(Clone, Debug, PartialEq, Eq, thiserror::Error)]
pub enum InternetError {
    #[error("io error: {0}")]
    Io(String),
    #[error("stun discovery failed")]
    StunUnavailable,
    #[error("invalid signaling code")]
    InvalidSignaling,
    #[error("signaling code expired")]
    SignalingExpired,
    #[error("signaling group mismatch")]
    GroupMismatch,
    #[error("signaling is for a different exchange")]
    ExchangeMismatch,
    #[error("relay candidates are not supported")]
    RelayNotSupported,
    #[error("sdp negotiation failed: {0}")]
    Sdp(String),
    #[error("link protocol error: {0}")]
    Protocol(String),
    #[error("message exceeds maximum frame size")]
    FrameTooLarge,
    #[error("link is not connected")]
    NotConnected,
    #[error("channel is backpressured")]
    Backpressure,
    #[error("link handshake failed")]
    HandshakeFailed,
    #[error("no direct route available")]
    NoDirectRoute,
    #[error("peer closed the link")]
    PeerClosed,
    #[error("link is closed")]
    Closed,
}
