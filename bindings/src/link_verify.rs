pub const VERIFY_NONCE_LEN: usize = 16;
pub const VERIFY_INTERVAL_MS: u64 = 5_000;
pub const MAX_MISSED_VERIFICATIONS: u8 = 2;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum VerifyAction {
    SendAck([u8; VERIFY_NONCE_LEN]),
    SendChallenge([u8; VERIFY_NONCE_LEN]),
    Failed,
}

#[derive(Clone, Debug)]
pub struct LinkVerifier {
    pending: Option<[u8; VERIFY_NONCE_LEN]>,
    last_attempt_ms: u64,
    peer_reached: bool,
    own_ack: bool,
    verified: bool,
    missed: u8,
}

impl LinkVerifier {
    pub fn new(now_ms: u64, nonce: [u8; VERIFY_NONCE_LEN]) -> (Self, VerifyAction) {
        let verifier = Self {
            pending: Some(nonce),
            last_attempt_ms: now_ms,
            peer_reached: false,
            own_ack: false,
            verified: false,
            missed: 0,
        };
        (verifier, VerifyAction::SendChallenge(nonce))
    }

    pub fn is_verified(&self) -> bool {
        self.verified
    }

    pub fn on_verify(&mut self, nonce: [u8; VERIFY_NONCE_LEN]) -> VerifyAction {
        self.peer_reached = true;
        self.update_verified();
        VerifyAction::SendAck(nonce)
    }

    pub fn on_verify_ack(&mut self, nonce: [u8; VERIFY_NONCE_LEN]) -> bool {
        if self.pending != Some(nonce) {
            return false;
        }
        self.pending = None;
        self.own_ack = true;
        self.missed = 0;
        self.update_verified();
        true
    }

    pub fn tick(
        &mut self,
        now_ms: u64,
        next_nonce: [u8; VERIFY_NONCE_LEN],
    ) -> Option<VerifyAction> {
        if now_ms.saturating_sub(self.last_attempt_ms) < VERIFY_INTERVAL_MS {
            return None;
        }
        if self.pending.is_some() {
            self.missed = self.missed.saturating_add(1);
            if self.missed >= MAX_MISSED_VERIFICATIONS {
                self.verified = false;
                self.pending = None;
                return Some(VerifyAction::Failed);
            }
        }
        self.pending = Some(next_nonce);
        self.last_attempt_ms = now_ms;
        Some(VerifyAction::SendChallenge(next_nonce))
    }

    fn update_verified(&mut self) {
        if self.peer_reached && self.own_ack {
            self.verified = true;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn nonce(value: u8) -> [u8; VERIFY_NONCE_LEN] {
        [value; VERIFY_NONCE_LEN]
    }

    #[test]
    fn initial_verification_requires_peer_request_and_own_ack() {
        let (mut verifier, action) = LinkVerifier::new(0, nonce(1));
        assert!(matches!(action, VerifyAction::SendChallenge(n) if n == nonce(1)));
        assert!(!verifier.is_verified());

        assert_eq!(
            verifier.on_verify(nonce(2)),
            VerifyAction::SendAck(nonce(2))
        );
        assert!(!verifier.is_verified());

        assert!(verifier.on_verify_ack(nonce(1)));
        assert!(verifier.is_verified());
    }

    #[test]
    fn wrong_ack_is_ignored() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        assert_eq!(
            verifier.on_verify(nonce(2)),
            VerifyAction::SendAck(nonce(2))
        );

        assert!(!verifier.on_verify_ack(nonce(9)));
        assert!(!verifier.is_verified());
    }

    #[test]
    fn valid_ack_resets_missed_counter_and_periodic_tick_uses_new_nonce() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        verifier.on_verify(nonce(2));
        assert!(verifier.on_verify_ack(nonce(1)));
        assert!(verifier.is_verified());

        assert_eq!(verifier.tick(4_999, nonce(3)), None);
        assert_eq!(
            verifier.tick(5_000, nonce(3)),
            Some(VerifyAction::SendChallenge(nonce(3)))
        );
        assert!(verifier.on_verify_ack(nonce(3)));
        assert_eq!(
            verifier.tick(10_000, nonce(4)),
            Some(VerifyAction::SendChallenge(nonce(4)))
        );
    }

    #[test]
    fn two_consecutive_missed_intervals_fail_the_link() {
        let (mut verifier, _) = LinkVerifier::new(0, nonce(1));
        verifier.on_verify(nonce(2));
        assert!(verifier.on_verify_ack(nonce(1)));

        assert_eq!(
            verifier.tick(5_000, nonce(3)),
            Some(VerifyAction::SendChallenge(nonce(3)))
        );
        assert_eq!(
            verifier.tick(10_000, nonce(4)),
            Some(VerifyAction::SendChallenge(nonce(4)))
        );
        assert_eq!(verifier.tick(15_000, nonce(5)), Some(VerifyAction::Failed));
        assert!(!verifier.is_verified());
    }
}
