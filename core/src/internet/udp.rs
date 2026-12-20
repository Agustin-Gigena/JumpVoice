use std::collections::VecDeque;
use std::io::ErrorKind;
use std::net::{SocketAddr, UdpSocket};
use std::time::Instant;

use crate::ids::NodeId;
use crate::invite::GroupKey;

use super::engine::{AnswerEngine, OfferEngine, WebRtcEngine};
use super::error::InternetError;
use super::link::{DeliveryClass, InternetLink, LinkEvent, LinkIdentity, LinkState};
use super::stun::{bind_and_discover_any, DiscoveredSocket};
use super::InternetConfig;

pub struct StartedOffer {
    pub code: String,
    pub link: UdpInternetLink,
}

pub struct StartedAnswer {
    pub code: String,
    pub link: UdpInternetLink,
}

pub struct UdpInternetLink {
    socket: UdpSocket,
    local_addr: SocketAddr,
    engine: WebRtcEngine,
    pending_events: VecDeque<LinkEvent>,
    pending_timeout: Option<Instant>,
}

impl UdpInternetLink {
    pub fn start_offer(
        now: Instant,
        now_unix: u64,
        config: &InternetConfig,
        group_key: GroupKey,
        identity: LinkIdentity,
    ) -> Result<StartedOffer, InternetError> {
        let DiscoveredSocket {
            socket,
            local_addr,
            srflx_addr,
        } = bind_and_discover_any(config)?;
        socket
            .set_nonblocking(true)
            .map_err(|e| InternetError::Io(e.to_string()))?;
        let OfferEngine {
            code,
            engine,
            output,
        } = WebRtcEngine::create_offer(
            now, now_unix, group_key, identity, local_addr, srflx_addr, config,
        )?;
        let mut link = Self {
            socket,
            local_addr,
            engine,
            pending_events: VecDeque::new(),
            pending_timeout: None,
        };
        link.flush_output(now, output)?;
        Ok(StartedOffer { code, link })
    }

    pub fn accept_offer(
        now: Instant,
        now_unix: u64,
        config: &InternetConfig,
        group_key: GroupKey,
        identity: LinkIdentity,
        offer_code: &str,
    ) -> Result<StartedAnswer, InternetError> {
        let DiscoveredSocket {
            socket,
            local_addr,
            srflx_addr,
        } = bind_and_discover_any(config)?;
        socket
            .set_nonblocking(true)
            .map_err(|e| InternetError::Io(e.to_string()))?;
        let AnswerEngine {
            code,
            engine,
            output,
        } = WebRtcEngine::accept_offer(
            now, now_unix, group_key, identity, local_addr, srflx_addr, offer_code, config,
        )?;
        let mut link = Self {
            socket,
            local_addr,
            engine,
            pending_events: VecDeque::new(),
            pending_timeout: None,
        };
        link.flush_output(now, output)?;
        Ok(StartedAnswer { code, link })
    }

    pub fn accept_answer(
        &mut self,
        now: Instant,
        now_unix: u64,
        answer_code: &str,
    ) -> Result<(), InternetError> {
        let output = self.engine.accept_answer(now, now_unix, answer_code)?;
        self.flush_output(now, output)
    }

    pub fn poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError> {
        let mut buf = [0u8; 2048];
        loop {
            match self.socket.recv_from(&mut buf) {
                Ok((n, source)) => {
                    let output =
                        self.engine
                            .handle_datagram(now, source, self.local_addr, &buf[..n]);
                    self.flush_output(now, output)?;
                }
                Err(error) if error.kind() == ErrorKind::WouldBlock => break,
                Err(error) if error.kind() == ErrorKind::Interrupted => continue,
                Err(error) => return Err(InternetError::Io(error.to_string())),
            }
        }
        let output = self.engine.handle_timeout(now);
        self.flush_output(now, output)?;
        Ok(self.pending_events.drain(..).collect())
    }

    pub fn send_frame(
        &mut self,
        now: Instant,
        delivery: DeliveryClass,
        bytes: &[u8],
    ) -> Result<(), InternetError> {
        let output = self.engine.send_frame(now, delivery, bytes)?;
        self.flush_output(now, output)
    }

    pub fn next_timeout(&self) -> Option<Instant> {
        min_timeout(self.engine.next_timeout(), self.pending_timeout)
    }

    pub fn state(&self) -> LinkState {
        self.engine.state()
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn close(&mut self, now: Instant) {
        let output = self.engine.close(now);
        let _ = self.flush_output(now, output);
        self.pending_timeout = None;
    }

    fn flush_output(
        &mut self,
        _now: Instant,
        output: super::engine::EngineOutput,
    ) -> Result<(), InternetError> {
        self.pending_events.extend(output.events);
        self.pending_timeout = output.timeout;
        for datagram in output.transmits {
            match self
                .socket
                .send_to(&datagram.contents, datagram.destination)
            {
                Ok(_) => {}
                Err(error) if error.kind() == ErrorKind::WouldBlock => {
                    return Err(InternetError::Backpressure);
                }
                Err(error) => return Err(InternetError::Io(error.to_string())),
            }
        }
        Ok(())
    }
}

impl InternetLink for UdpInternetLink {
    fn node_id(&self) -> NodeId {
        self.engine.node_id()
    }

    fn state(&self) -> LinkState {
        UdpInternetLink::state(self)
    }

    fn poll(&mut self, now: Instant) -> Result<Vec<LinkEvent>, InternetError> {
        UdpInternetLink::poll(self, now)
    }

    fn send_frame(
        &mut self,
        now: Instant,
        delivery: DeliveryClass,
        bytes: &[u8],
    ) -> Result<(), InternetError> {
        UdpInternetLink::send_frame(self, now, delivery, bytes)
    }

    fn next_timeout(&self) -> Option<Instant> {
        UdpInternetLink::next_timeout(self)
    }

    fn close(&mut self, now: Instant) {
        UdpInternetLink::close(self, now);
    }
}

fn min_timeout(a: Option<Instant>, b: Option<Instant>) -> Option<Instant> {
    match (a, b) {
        (Some(a), Some(b)) => Some(a.min(b)),
        (Some(a), None) => Some(a),
        (None, Some(b)) => Some(b),
        (None, None) => None,
    }
}
