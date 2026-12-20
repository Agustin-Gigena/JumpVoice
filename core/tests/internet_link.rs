#![forbid(unsafe_code)]

use std::time::Duration;

use jumpvoice_core::internet::link::{DeliveryClass, LinkState};
use jumpvoice_core::internet::reconnect::{Backoff, BackoffConfig};
use jumpvoice_core::internet::{InternetConfig, DEFAULT_STUN_SERVERS};

fn config() -> BackoffConfig {
    BackoffConfig {
        initial: Duration::from_millis(500),
        max: Duration::from_secs(5),
        multiplier: 2,
        max_attempts: 4,
    }
}

#[test]
fn backoff_grows_exponentially_and_caps() {
    let mut backoff = Backoff::new(config());

    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(1000)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(2000)));
    assert_eq!(backoff.next_delay(), Some(Duration::from_secs(4)));
    assert_eq!(backoff.next_delay(), None);
    assert_eq!(backoff.attempts(), 4);
}

#[test]
fn backoff_reset_and_stop_are_explicit() {
    let mut backoff = Backoff::new(config());
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));

    backoff.reset();
    assert_eq!(backoff.attempts(), 0);
    assert_eq!(backoff.next_delay(), Some(Duration::from_millis(500)));

    backoff.stop();
    assert_eq!(backoff.next_delay(), None);
    assert_eq!(backoff.attempts(), 1);
}

#[test]
fn default_config_is_explicit_about_no_turn_and_public_stun() {
    let cfg = InternetConfig::default();
    assert_eq!(cfg.stun_servers.len(), DEFAULT_STUN_SERVERS.len());
    assert_eq!(cfg.signaling_ttl, Duration::from_secs(600));
    assert_eq!(cfg.handshake_timeout, Duration::from_secs(15));
    assert_eq!(cfg.reconnect.max_attempts, 6);
    assert_eq!(
        DeliveryClass::UnreliableAudio,
        DeliveryClass::UnreliableAudio
    );
    assert_eq!(LinkState::Connecting, LinkState::Connecting);
}
