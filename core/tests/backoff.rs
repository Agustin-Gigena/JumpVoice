#![forbid(unsafe_code)]

use std::time::Duration;

use jumpvoice_core::routing::backoff::{BackoffConfig, ReconnectBackoff};

fn config() -> BackoffConfig {
    BackoffConfig {
        initial: Duration::from_millis(500),
        max: Duration::from_millis(3000),
        multiplier: 2,
    }
}

#[test]
fn delay_grows_exponentially_and_caps_at_max() {
    let mut backoff = ReconnectBackoff::new(config());
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(500)));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(1000)));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(2000)));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(3000)));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(3000)));
}

#[test]
fn successful_connection_resets_delay() {
    let mut backoff = ReconnectBackoff::new(config());
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(500)));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(1000)));

    backoff.on_connected();
    assert_eq!(backoff.next_delay(), Duration::from_millis(500));
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(500)));
}

#[test]
fn ending_session_stops_retries() {
    let mut backoff = ReconnectBackoff::new(config());
    assert_eq!(backoff.on_disconnect(), Some(Duration::from_millis(500)));
    backoff.end_session();
    assert!(!backoff.active());
    assert_eq!(backoff.on_disconnect(), None);
}
