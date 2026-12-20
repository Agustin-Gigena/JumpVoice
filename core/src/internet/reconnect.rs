use std::time::{Duration, Instant};

use super::error::InternetError;
use super::link::{LinkEvent, LinkState};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BackoffConfig {
    pub initial: Duration,
    pub max: Duration,
    pub multiplier: u32,
    pub max_attempts: u32,
}

impl Default for BackoffConfig {
    fn default() -> Self {
        Self {
            initial: Duration::from_millis(500),
            max: Duration::from_secs(30),
            multiplier: 2,
            max_attempts: 6,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Backoff {
    config: BackoffConfig,
    current: Duration,
    attempts: u32,
    stopped: bool,
}

impl Backoff {
    pub fn new(config: BackoffConfig) -> Self {
        let current = config.initial;
        Self {
            config,
            current,
            attempts: 0,
            stopped: false,
        }
    }

    pub fn next_delay(&mut self) -> Option<Duration> {
        if self.stopped || self.attempts >= self.config.max_attempts {
            return None;
        }
        let delay = self.current;
        self.attempts += 1;
        self.current = delay
            .saturating_mul(self.config.multiplier)
            .min(self.config.max);
        Some(delay)
    }

    pub fn reset(&mut self) {
        self.attempts = 0;
        self.current = self.config.initial;
        self.stopped = false;
    }

    pub fn stop(&mut self) {
        self.stopped = true;
    }

    pub fn attempts(&self) -> u32 {
        self.attempts
    }
}

#[derive(Clone, Debug)]
pub struct ReconnectController {
    state: LinkState,
    backoff: Backoff,
    deadline: Option<Instant>,
}

impl ReconnectController {
    pub fn new(config: BackoffConfig) -> Self {
        Self {
            state: LinkState::Connecting,
            backoff: Backoff::new(config),
            deadline: None,
        }
    }

    pub fn state(&self) -> LinkState {
        self.state
    }

    pub fn on_connected(&mut self, _now: Instant) -> Vec<LinkEvent> {
        if self.state == LinkState::Connected {
            return Vec::new();
        }
        self.backoff.reset();
        self.deadline = None;
        self.state = LinkState::Connected;
        vec![LinkEvent::StateChanged(LinkState::Connected)]
    }

    pub fn on_disconnected(&mut self, now: Instant) -> Vec<LinkEvent> {
        match self.state {
            LinkState::Connected => {}
            LinkState::Connecting
            | LinkState::Reconnecting
            | LinkState::Unavailable
            | LinkState::Closed => return Vec::new(),
        }
        self.state = LinkState::Reconnecting;
        match self.backoff.next_delay() {
            Some(delay) => {
                self.deadline = Some(now + delay);
                vec![
                    LinkEvent::StateChanged(LinkState::Reconnecting),
                    LinkEvent::ReconnectScheduled {
                        attempt: self.backoff.attempts(),
                        delay,
                    },
                ]
            }
            None => {
                self.deadline = None;
                self.state = LinkState::Unavailable;
                vec![
                    LinkEvent::StateChanged(LinkState::Unavailable),
                    LinkEvent::Failed(InternetError::NoDirectRoute),
                ]
            }
        }
    }

    pub fn poll_timeout(&mut self, now: Instant) -> Option<Vec<LinkEvent>> {
        if self.state != LinkState::Reconnecting {
            return None;
        }
        let deadline = self.deadline?;
        if deadline > now {
            return None;
        }
        match self.backoff.next_delay() {
            Some(delay) => {
                self.deadline = Some(now + delay);
                Some(vec![LinkEvent::ReconnectScheduled {
                    attempt: self.backoff.attempts(),
                    delay,
                }])
            }
            None => {
                self.deadline = None;
                self.state = LinkState::Unavailable;
                Some(vec![
                    LinkEvent::StateChanged(LinkState::Unavailable),
                    LinkEvent::Failed(InternetError::NoDirectRoute),
                ])
            }
        }
    }

    pub fn next_deadline(&self) -> Option<Instant> {
        if self.state == LinkState::Reconnecting {
            self.deadline
        } else {
            None
        }
    }

    pub fn close(&mut self) -> Vec<LinkEvent> {
        if self.state == LinkState::Closed {
            return Vec::new();
        }
        self.state = LinkState::Closed;
        self.deadline = None;
        self.backoff.stop();
        vec![LinkEvent::StateChanged(LinkState::Closed)]
    }

    pub fn force_unavailable(&mut self) -> Vec<LinkEvent> {
        self.force_unavailable_with(InternetError::NoDirectRoute)
    }

    pub fn force_unavailable_with(&mut self, reason: InternetError) -> Vec<LinkEvent> {
        if matches!(self.state, LinkState::Unavailable | LinkState::Closed) {
            return Vec::new();
        }
        self.state = LinkState::Unavailable;
        self.deadline = None;
        vec![
            LinkEvent::StateChanged(LinkState::Unavailable),
            LinkEvent::Failed(reason),
        ]
    }
}
