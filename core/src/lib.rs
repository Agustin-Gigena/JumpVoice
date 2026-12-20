#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod audio;
pub mod frame;
pub mod handshake;
pub mod ids;
pub mod internet;
pub mod invite;
pub mod presence;
pub mod routing;
pub mod sim;

pub const PROTOCOL_VERSION: u8 = 1;
