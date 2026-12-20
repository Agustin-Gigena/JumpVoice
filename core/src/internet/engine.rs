use std::net::SocketAddr;
use std::time::Instant;

use str0m::change::{SdpAnswer, SdpOffer, SdpPendingOffer};
use str0m::channel::{ChannelConfig, ChannelId, Reliability};
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event, IceConnectionState, Input, Output, Rtc};

use crate::frame::MAX_FRAME_BYTES;
use crate::ids::NodeId;
use crate::invite::GroupKey;

use super::auth::{AuthAction, AuthRole, LinkAuth};
use super::error::InternetError;
use super::link::{DeliveryClass, LinkEvent, LinkIdentity, LinkState, OutboundDatagram};
use super::reconnect::ReconnectController;
use super::signal::{
    decode_signaling, encode_signaling, new_exchange_id, SignalKind, SignalingMessage,
};
use super::InternetConfig;

const AUDIO_LABEL: &str = "jv-audio";
const CONTROL_LABEL: &str = "jv-control";

#[derive(Default)]
struct ChannelSet {
    audio: Option<ChannelId>,
    control: Option<ChannelId>,
}

impl ChannelSet {
    fn both_open(&self) -> bool {
        self.audio.is_some() && self.control.is_some()
    }
}

#[derive(Debug, PartialEq, Eq)]
pub struct EngineOutput {
    pub transmits: Vec<OutboundDatagram>,
    pub events: Vec<LinkEvent>,
    pub timeout: Option<Instant>,
}

impl EngineOutput {
    fn empty() -> Self {
        Self {
            transmits: Vec::new(),
            events: Vec::new(),
            timeout: None,
        }
    }
}

pub struct OfferEngine {
    pub code: String,
    pub engine: WebRtcEngine,
    pub output: EngineOutput,
}

pub struct AnswerEngine {
    pub code: String,
    pub engine: WebRtcEngine,
    pub output: EngineOutput,
}

pub struct WebRtcEngine {
    rtc: Rtc,
    identity: LinkIdentity,
    key: GroupKey,
    auth: LinkAuth,
    pending: Option<SdpPendingOffer>,
    pending_exchange: Option<[u8; 16]>,
    channels: ChannelSet,
    controller: ReconnectController,
    timeout: Option<Instant>,
    deadline: Instant,
    hello_sent: bool,
    closing: bool,
}

impl WebRtcEngine {
    fn new(
        now: Instant,
        identity: LinkIdentity,
        key: GroupKey,
        role: AuthRole,
        config: &InternetConfig,
    ) -> Result<Self, InternetError> {
        let rtc = Rtc::builder().set_stats_interval(None).build(now);
        let auth = LinkAuth::new(role, key, identity.group_id, identity.node_id)?;
        Ok(Self {
            rtc,
            identity,
            key,
            auth,
            pending: None,
            pending_exchange: None,
            channels: ChannelSet::default(),
            controller: ReconnectController::new(config.reconnect.clone()),
            timeout: None,
            deadline: now + config.handshake_timeout,
            hello_sent: false,
            closing: false,
        })
    }

    pub fn create_offer(
        now: Instant,
        now_unix: u64,
        group_key: GroupKey,
        identity: LinkIdentity,
        local: SocketAddr,
        srflx: SocketAddr,
        config: &InternetConfig,
    ) -> Result<OfferEngine, InternetError> {
        let mut engine = Self::new(now, identity, group_key, AuthRole::Initiator, config)?;
        let mut output = EngineOutput::empty();
        engine.add_candidates(now, local, srflx, &mut output)?;

        let mut api = engine.rtc.sdp_api();
        api.add_channel_with_config(ChannelConfig {
            label: AUDIO_LABEL.to_string(),
            ordered: false,
            reliability: Reliability::MaxRetransmits { retransmits: 0 },
            negotiated: None,
            ..Default::default()
        });
        api.add_channel_with_config(ChannelConfig {
            label: CONTROL_LABEL.to_string(),
            ordered: true,
            reliability: Reliability::Reliable,
            negotiated: None,
            ..Default::default()
        });
        let (offer, pending) = api
            .apply()
            .ok_or_else(|| InternetError::Sdp("offer was not created".into()))?;
        engine.pending = Some(pending);

        let exchange_id = new_exchange_id()?;
        engine.pending_exchange = Some(exchange_id);
        let message = SignalingMessage {
            kind: SignalKind::Offer,
            group_id: identity.group_id,
            from: identity.node_id,
            exchange_id,
            expires_at_unix: now_unix.saturating_add(config.signaling_ttl.as_secs()),
            sdp: sdp_with_discovered_srflx(offer.to_sdp_string(), local, srflx)?,
        };
        let code = encode_signaling(&group_key, &message)?;
        engine.drain(now, &mut output);
        output.timeout = engine.next_timeout();
        Ok(OfferEngine {
            code,
            engine,
            output,
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub fn accept_offer(
        now: Instant,
        now_unix: u64,
        group_key: GroupKey,
        identity: LinkIdentity,
        local: SocketAddr,
        srflx: SocketAddr,
        code: &str,
        config: &InternetConfig,
    ) -> Result<AnswerEngine, InternetError> {
        let decoded = decode_signaling(
            &group_key,
            code,
            SignalKind::Offer,
            identity.group_id,
            now_unix,
        )?;
        let offer = SdpOffer::from_sdp_string(&decoded.sdp)
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        let mut engine = Self::new(now, identity, group_key, AuthRole::Responder, config)?;
        let mut output = EngineOutput::empty();
        engine.add_candidates(now, local, srflx, &mut output)?;

        let answer = engine
            .rtc
            .sdp_api()
            .accept_offer(offer)
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        let message = SignalingMessage {
            kind: SignalKind::Answer,
            group_id: identity.group_id,
            from: identity.node_id,
            exchange_id: decoded.exchange_id,
            expires_at_unix: now_unix.saturating_add(config.signaling_ttl.as_secs()),
            sdp: sdp_with_discovered_srflx(answer.to_sdp_string(), local, srflx)?,
        };
        let answer_code = encode_signaling(&group_key, &message)?;
        engine.drain(now, &mut output);
        output.timeout = engine.next_timeout();
        Ok(AnswerEngine {
            code: answer_code,
            engine,
            output,
        })
    }

    pub fn accept_answer(
        &mut self,
        now: Instant,
        now_unix: u64,
        code: &str,
    ) -> Result<EngineOutput, InternetError> {
        if self.pending.is_none() {
            return Err(InternetError::Sdp("no pending offer".into()));
        }
        let message = decode_signaling(
            &self.key,
            code,
            SignalKind::Answer,
            self.identity.group_id,
            now_unix,
        )?;
        if Some(message.exchange_id) != self.pending_exchange {
            return Err(InternetError::ExchangeMismatch);
        }
        let pending = self
            .pending
            .take()
            .ok_or_else(|| InternetError::Sdp("no pending offer".into()))?;
        let answer = SdpAnswer::from_sdp_string(&message.sdp)
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        self.rtc
            .sdp_api()
            .accept_answer(pending, answer)
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        self.pending_exchange = None;

        let mut output = EngineOutput::empty();
        self.drain(now, &mut output);
        output.timeout = self.next_timeout();
        Ok(output)
    }

    pub fn handle_datagram(
        &mut self,
        now: Instant,
        source: SocketAddr,
        local: SocketAddr,
        bytes: &[u8],
    ) -> EngineOutput {
        let mut output = EngineOutput::empty();
        if !self.rtc.is_alive() {
            output.timeout = self.next_timeout();
            return output;
        }
        let receive = match Receive::new(Protocol::Udp, source, local, bytes) {
            Ok(receive) => receive,
            Err(_) => {
                output.timeout = self.next_timeout();
                return output;
            }
        };
        if self.rtc.handle_input(Input::Receive(now, receive)).is_ok() {
            self.drain(now, &mut output);
        }
        output.timeout = self.next_timeout();
        output
    }

    pub fn handle_timeout(&mut self, now: Instant) -> EngineOutput {
        let mut output = EngineOutput::empty();
        if self.rtc.is_alive() && self.rtc.handle_input(Input::Timeout(now)).is_ok() {
            self.drain(now, &mut output);
        }

        if self.controller.state() == LinkState::Reconnecting {
            if let Some(events) = self.controller.poll_timeout(now) {
                output.events.extend(events);
                if self.controller.state() == LinkState::Unavailable {
                    self.rtc.disconnect();
                    self.timeout = None;
                }
            }
        }
        if self.controller.state() == LinkState::Connecting && now >= self.deadline {
            let events = self
                .controller
                .force_unavailable_with(InternetError::NoDirectRoute);
            output.events.extend(events);
            self.rtc.disconnect();
            self.timeout = None;
        }
        output.timeout = self.next_timeout();
        output
    }

    pub fn send_frame(
        &mut self,
        now: Instant,
        delivery: DeliveryClass,
        bytes: &[u8],
    ) -> Result<EngineOutput, InternetError> {
        if self.controller.state() != LinkState::Connected {
            return Err(InternetError::NotConnected);
        }
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(InternetError::FrameTooLarge);
        }
        let channel_id = match delivery {
            DeliveryClass::ReliableControl => self.channels.control,
            DeliveryClass::UnreliableAudio => self.channels.audio,
        }
        .ok_or(InternetError::NotConnected)?;
        let result = {
            let mut channel = self
                .rtc
                .channel(channel_id)
                .ok_or(InternetError::NotConnected)?;
            channel.write(true, bytes)
        };
        match result {
            Ok(true) => {}
            Ok(false) => return Err(InternetError::Backpressure),
            Err(error) => return Err(InternetError::Io(error.to_string())),
        }
        let mut output = EngineOutput::empty();
        self.drain(now, &mut output);
        output.timeout = self.next_timeout();
        Ok(output)
    }

    pub fn state(&self) -> LinkState {
        self.controller.state()
    }

    pub fn next_timeout(&self) -> Option<Instant> {
        if matches!(
            self.controller.state(),
            LinkState::Closed | LinkState::Unavailable
        ) {
            return None;
        }
        let mut next = self.timeout;
        if self.controller.state() == LinkState::Connecting {
            next = min_timeout(next, Some(self.deadline));
        }
        if let Some(deadline) = self.controller.next_deadline() {
            next = min_timeout(next, Some(deadline));
        }
        next
    }

    pub fn close(&mut self, now: Instant) -> EngineOutput {
        if self.controller.state() == LinkState::Closed {
            return EngineOutput::empty();
        }
        self.closing = true;
        let _ = self.rtc.close();
        let mut output = EngineOutput::empty();
        self.drain(now, &mut output);
        output.events.extend(self.controller.close());
        self.timeout = None;
        output.timeout = None;
        output
    }

    pub fn node_id(&self) -> NodeId {
        self.identity.node_id
    }

    fn add_candidates(
        &mut self,
        now: Instant,
        local: SocketAddr,
        srflx: SocketAddr,
        output: &mut EngineOutput,
    ) -> Result<(), InternetError> {
        let host = Candidate::host(local, "udp").map_err(|e| InternetError::Sdp(e.to_string()))?;
        self.rtc.add_local_candidate(host);
        self.drain(now, output);
        let reflexive = Candidate::server_reflexive(srflx, local, "udp")
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        self.rtc.add_local_candidate(reflexive);
        self.drain(now, output);
        Ok(())
    }

    fn drain(&mut self, now: Instant, output: &mut EngineOutput) {
        loop {
            match self.rtc.poll_output() {
                Ok(Output::Timeout(timeout)) => {
                    self.timeout = Some(timeout);
                    break;
                }
                Ok(Output::Transmit(transmit)) => output.transmits.push(OutboundDatagram {
                    destination: transmit.destination,
                    contents: transmit.contents.into(),
                }),
                Ok(Output::Event(event)) => self.handle_event(now, event, output),
                Err(error) => {
                    let events = self
                        .controller
                        .force_unavailable_with(InternetError::Io(error.to_string()));
                    output.events.extend(events);
                    self.rtc.disconnect();
                    self.timeout = None;
                    break;
                }
            }
        }
    }

    fn handle_event(&mut self, now: Instant, event: Event, output: &mut EngineOutput) {
        match event {
            Event::ChannelOpen(id, label) => {
                if label == AUDIO_LABEL {
                    if self.channels.audio.replace(id).is_some() {
                        self.fail_with_close(
                            InternetError::Protocol("unexpected channel".into()),
                            output,
                        );
                        return;
                    }
                } else if label == CONTROL_LABEL {
                    if self.channels.control.replace(id).is_some() {
                        self.fail_with_close(
                            InternetError::Protocol("unexpected channel".into()),
                            output,
                        );
                        return;
                    }
                } else {
                    self.fail_with_close(
                        InternetError::Protocol("unexpected channel".into()),
                        output,
                    );
                    return;
                }
                if self.channels.both_open() && !self.hello_sent {
                    self.hello_sent = true;
                    let hello = self.auth.hello_payload();
                    if let Some(channel_id) = self.channels.control {
                        if let Err(error) = self.write_control(channel_id, &hello) {
                            self.fail_with_close(error, output);
                        }
                    }
                }
            }
            Event::ChannelData(data) => {
                let delivery = if self.channels.control == Some(data.id) {
                    DeliveryClass::ReliableControl
                } else if self.channels.audio == Some(data.id) {
                    DeliveryClass::UnreliableAudio
                } else {
                    return;
                };
                if !data.binary {
                    output.events.push(LinkEvent::FrameDropped(delivery));
                    return;
                }
                if delivery == DeliveryClass::ReliableControl {
                    match self.auth.handle_control(&data.data) {
                        Ok(AuthAction::SendProof(bytes)) => {
                            if let Some(channel_id) = self.channels.control {
                                if let Err(error) = self.write_control(channel_id, &bytes) {
                                    self.fail_with_close(error, output);
                                }
                            }
                        }
                        Ok(AuthAction::Authenticated) => {
                            output.events.extend(self.controller.on_connected(now));
                        }
                        Ok(AuthAction::Application(bytes)) => {
                            if bytes.len() <= MAX_FRAME_BYTES {
                                output.events.push(LinkEvent::Frame { delivery, bytes });
                            } else {
                                output.events.push(LinkEvent::FrameDropped(delivery));
                            }
                        }
                        Ok(AuthAction::Ignore) => {}
                        Err(_) => {
                            self.fail_with_close(InternetError::HandshakeFailed, output);
                        }
                    }
                } else if self.auth.is_authenticated() && data.data.len() <= MAX_FRAME_BYTES {
                    output.events.push(LinkEvent::Frame {
                        delivery,
                        bytes: data.data,
                    });
                } else {
                    output.events.push(LinkEvent::FrameDropped(delivery));
                }
            }
            Event::IceConnectionStateChange(
                IceConnectionState::Connected | IceConnectionState::Completed,
            ) => {
                if self.controller.state() == LinkState::Reconnecting
                    && self.auth.is_authenticated()
                    && self.channels.both_open()
                {
                    output.events.extend(self.controller.on_connected(now));
                }
            }
            Event::IceConnectionStateChange(IceConnectionState::Disconnected) => {
                if self.controller.state() == LinkState::Connected {
                    output.events.extend(self.controller.on_disconnected(now));
                }
            }
            Event::IceConnectionStateChange(_) => {}
            Event::Closed | Event::ChannelClose(_) if !self.closing => {
                let events = self
                    .controller
                    .force_unavailable_with(InternetError::PeerClosed);
                output.events.extend(events);
            }
            _ => {}
        }
    }

    fn write_control(&mut self, channel_id: ChannelId, bytes: &[u8]) -> Result<(), InternetError> {
        let mut channel = self
            .rtc
            .channel(channel_id)
            .ok_or(InternetError::NotConnected)?;
        match channel.write(true, bytes) {
            Ok(true) => Ok(()),
            Ok(false) => Err(InternetError::Backpressure),
            Err(error) => Err(InternetError::Io(error.to_string())),
        }
    }

    fn fail_with_close(&mut self, reason: InternetError, output: &mut EngineOutput) {
        let events = self.controller.force_unavailable_with(reason);
        output.events.extend(events);
        let _ = self.rtc.close();
    }
}

fn sdp_with_discovered_srflx(
    mut sdp: String,
    local: SocketAddr,
    srflx: SocketAddr,
) -> Result<String, InternetError> {
    if srflx == local && !sdp.contains("typ srflx") {
        let candidate = Candidate::server_reflexive(srflx, local, "udp")
            .map_err(|e| InternetError::Sdp(e.to_string()))?;
        if !sdp.ends_with("\r\n") {
            sdp.push_str("\r\n");
        }
        sdp.push_str(&format!("a={}\r\n", candidate.to_sdp_string()));
    }
    Ok(sdp)
}

fn min_timeout(a: Option<Instant>, b: Option<Instant>) -> Option<Instant> {
    match (a, b) {
        (Some(a), Some(b)) => Some(a.min(b)),
        (Some(a), None) => Some(a),
        (None, Some(b)) => Some(b),
        (None, None) => None,
    }
}
