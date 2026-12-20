use std::time::Duration;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct BackoffConfig {
    pub initial: Duration,
    pub max: Duration,
    pub multiplier: u32,
}

impl Default for BackoffConfig {
    fn default() -> Self {
        Self {
            initial: Duration::from_millis(500),
            max: Duration::from_secs(30),
            multiplier: 2,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReconnectBackoff {
    config: BackoffConfig,
    next: Duration,
    active: bool,
}

impl ReconnectBackoff {
    pub fn new(config: BackoffConfig) -> Self {
        Self {
            config,
            next: config.initial.min(config.max),
            active: true,
        }
    }

    pub fn active(&self) -> bool {
        self.active
    }

    pub fn next_delay(&self) -> Duration {
        self.next
    }

    pub fn on_disconnect(&mut self) -> Option<Duration> {
        if !self.active {
            return None;
        }
        let delay = self.next;
        self.next = delay
            .saturating_mul(self.config.multiplier)
            .min(self.config.max);
        Some(delay)
    }

    pub fn on_connected(&mut self) {
        self.next = self.config.initial.min(self.config.max);
    }

    pub fn end_session(&mut self) {
        self.active = false;
    }
}
