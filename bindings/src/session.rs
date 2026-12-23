use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use hmac::{Hmac, Mac};
use sha2::Sha256;

use jumpvoice_core::audio::runtime::AudioRuntime;
use jumpvoice_core::audio::settings as core_settings;
use jumpvoice_core::frame::{open_frame, seal_frame, FrameHeader, FrameKind};
use jumpvoice_core::handshake::{auth_tag, verify_peer, Hello};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::internet::{
    DeliveryClass, InternetConfig, LinkEvent, LinkIdentity, LinkState as CoreInternetLinkState,
    UdpInternetLink,
};
use jumpvoice_core::invite::{GroupKey, Invite, InviteError};
use jumpvoice_core::presence::{
    decode_presence, encode_presence, normalize_display_name, ParticipantRegistry,
    PRESENCE_INTERVAL_MS, PRESENCE_STREAM,
};
use jumpvoice_core::routing::link_state::{
    ApplyOutcome, LinkAdvertisement, LinkStateAdvertisement,
};
use jumpvoice_core::routing::metric::Transport;
use jumpvoice_core::routing::router::{ForwardDecision, MeshRouter, RouterConfig, DEFAULT_TTL};

use crate::audio::AudioSettings;
use crate::link_verify::{LinkVerifier, VerifyAction, VERIFY_NONCE_LEN};
use crate::FfiError;

type HmacSha256 = Hmac<Sha256>;

const MAX_PACKET_BYTES: usize = 8192;
const MAX_LINK_BUFFER_BYTES: usize = 131_072;
const AUDIO_STREAM: u32 = 1;
const PACKET_HELLO: u8 = 1;
const PACKET_AUTH: u8 = 2;
const PACKET_DATA: u8 = 3;
const PACKET_VERIFY: u8 = 4;
const PACKET_VERIFY_ACK: u8 = 5;
const HELLO_BYTES: usize = 1 + 1 + 16 + 16 + 32;
const ADVERT_FIXED_BYTES: usize = 16 + 8 + 2;
const ADVERT_LINK_BYTES: usize = 16 + 1 + 4 + 2;
const MAX_INTERNET_OUTBOX_FRAMES: usize = 64;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum LinkKind {
    WifiDirect,
    BleL2cap,
    Internet,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SessionConfig {
    pub invite_code: String,
    pub display_name: String,
    pub preset: String,
    pub buffer_ms: u32,
}

#[uniffi::export(callback_interface)]
pub trait TransportLinkIo: Send + Sync {
    fn write(&self, bytes: Vec<u8>) -> bool;
    fn close(&self);
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ParticipantInfo {
    pub node_id: String,
    pub display_name: String,
    pub is_local: bool,
    pub is_speaking: bool,
}

#[derive(uniffi::Object)]
pub struct Session {
    shared: Arc<SharedSession>,
    worker: Mutex<Option<JoinHandle<()>>>,
}

struct SharedSession {
    inner: Mutex<InnerSession>,
    stop: Mutex<bool>,
}

struct InnerSession {
    invite: Invite,
    local: NodeId,
    audio: AudioRuntime,
    router: MeshRouter,
    links: BTreeMap<i64, LinkState>,
    internet: Option<InternetBridge>,
    next_link_id: i64,
    local_sequence: u64,
    control_sequence: u64,
    muted: bool,
    stopped: bool,
    display_name: String,
    participants: ParticipantRegistry,
    presence_sequence: u64,
    started_at: Instant,
}

enum LinkIo {
    Callback(Box<dyn TransportLinkIo>),
    Internet,
}

struct LinkState {
    kind: LinkKind,
    io: LinkIo,
    local_hello: Hello,
    peer_hello: Option<Hello>,
    peer: Option<NodeId>,
    authenticated: bool,
    verify: Option<LinkVerifier>,
    buffer: Vec<u8>,
}

impl LinkState {
    fn verified(&self) -> bool {
        self.authenticated && self.verify.as_ref().is_some_and(LinkVerifier::is_verified)
    }
}

struct InternetBridge {
    link: UdpInternetLink,
    link_id: i64,
    outbox: VecDeque<Vec<u8>>,
    state: CoreInternetLinkState,
}

#[uniffi::export]
impl Session {
    pub fn participants(&self) -> Vec<ParticipantInfo> {
        let mut inner = lock_inner(&self.shared);
        if inner.stopped {
            return Vec::new();
        }
        inner.snapshot_participants()
    }

    pub fn local_node_id(&self) -> String {
        let inner = lock_inner(&self.shared);
        hex_bytes(inner.local.as_bytes())
    }

    pub fn verified_link_kinds(&self) -> Vec<LinkKind> {
        let inner = lock_inner(&self.shared);
        let mut kinds = Vec::new();
        for link in inner.links.values().filter(|link| link.verified()) {
            if !kinds.contains(&link.kind) {
                kinds.push(link.kind);
            }
        }
        kinds
    }

    pub fn discovery_tag(&self, epoch_bucket: i64) -> Vec<u8> {
        let inner = lock_inner(&self.shared);
        let mut mac = match HmacSha256::new_from_slice(inner.invite.key.as_bytes()) {
            Ok(mac) => mac,
            Err(_) => return vec![0u8; 16],
        };
        mac.update(b"jv-discovery");
        mac.update(&epoch_bucket.to_be_bytes());
        let digest = mac.finalize().into_bytes();
        digest[..16].to_vec()
    }

    pub fn pairing_topic(&self) -> String {
        let inner = lock_inner(&self.shared);
        pairing_topic_for_key(&inner.invite.key)
    }

    pub fn attach_link(
        &self,
        kind: LinkKind,
        remote_hint: Option<String>,
        io: Box<dyn TransportLinkIo>,
    ) -> i64 {
        let _ = remote_hint;
        let mut inner = lock_inner(&self.shared);
        if inner.stopped {
            return -1;
        }
        let local_hello = match Hello::new(inner.invite.group_id, inner.local) {
            Ok(hello) => hello,
            Err(_) => return -1,
        };
        let link_id = inner.next_link_id;
        inner.next_link_id = inner.next_link_id.saturating_add(1);
        let packet = encode_hello(&local_hello);
        inner.links.insert(
            link_id,
            LinkState {
                kind,
                io: LinkIo::Callback(io),
                local_hello,
                peer_hello: None,
                peer: None,
                authenticated: false,
                verify: None,
                buffer: Vec::new(),
            },
        );
        inner.send_packet(link_id, &packet);
        link_id
    }

    pub fn receive(&self, link_id: i64, bytes: Vec<u8>) {
        let mut inner = lock_inner(&self.shared);
        inner.on_link_bytes(link_id, &bytes);
    }

    pub fn detach_link(&self, link_id: i64) {
        let mut inner = lock_inner(&self.shared);
        let removed = if inner
            .internet
            .as_ref()
            .is_some_and(|bridge| bridge.link_id == link_id)
        {
            inner.close_internet()
        } else {
            inner.remove_link(link_id)
        };
        if removed.is_some() && !inner.stopped {
            inner.broadcast_local_advertisement();
        }
    }

    pub fn set_muted(&self, muted: bool) {
        let mut inner = lock_inner(&self.shared);
        inner.muted = muted;
    }

    pub fn update_audio_settings(&self, settings: AudioSettings) -> Result<(), FfiError> {
        let settings = core_settings::AudioSettings::try_from(settings)?;
        let mut inner = lock_inner(&self.shared);
        inner.audio.update_settings(settings).map_err(audio_error)
    }

    pub fn start_internet_offer(&self) -> Result<String, FfiError> {
        let mut inner = lock_inner(&self.shared);
        let local_hello =
            Hello::new(inner.invite.group_id, inner.local).map_err(|_| FfiError::RandomFailure)?;
        inner.close_internet();
        let identity = LinkIdentity {
            group_id: inner.invite.group_id,
            node_id: inner.local,
        };
        let started = UdpInternetLink::start_offer(
            Instant::now(),
            now_unix(),
            &InternetConfig::default(),
            inner.invite.key,
            identity,
        )
        .map_err(internet_error)?;
        let code = started.code.clone();
        inner.install_internet(local_hello, started.link);
        Ok(code)
    }

    pub fn accept_internet_offer(&self, offer_code: String) -> Result<String, FfiError> {
        let mut inner = lock_inner(&self.shared);
        let local_hello =
            Hello::new(inner.invite.group_id, inner.local).map_err(|_| FfiError::RandomFailure)?;
        inner.close_internet();
        let identity = LinkIdentity {
            group_id: inner.invite.group_id,
            node_id: inner.local,
        };
        let started = UdpInternetLink::accept_offer(
            Instant::now(),
            now_unix(),
            &InternetConfig::default(),
            inner.invite.key,
            identity,
            offer_code.trim(),
        )
        .map_err(internet_error)?;
        let code = started.code.clone();
        inner.install_internet(local_hello, started.link);
        Ok(code)
    }

    pub fn accept_internet_answer(&self, answer_code: String) -> Result<(), FfiError> {
        let mut inner = lock_inner(&self.shared);
        let Some(bridge) = inner.internet.as_mut() else {
            return Err(FfiError::Internet {
                reason: "no internet offer is active".to_string(),
            });
        };
        bridge
            .link
            .accept_answer(Instant::now(), now_unix(), answer_code.trim())
            .map_err(internet_error)
    }

    pub fn internet_state(&self) -> String {
        let inner = lock_inner(&self.shared);
        inner
            .internet
            .as_ref()
            .map(|bridge| internet_state_name(bridge.state).to_string())
            .unwrap_or_else(|| "none".to_string())
    }

    pub fn close_internet_link(&self) -> bool {
        let mut inner = lock_inner(&self.shared);
        let closed = inner.close_internet().is_some();
        if closed && !inner.stopped {
            inner.broadcast_local_advertisement();
        }
        closed
    }

    pub fn stop(&self) {
        {
            let mut stop = match self.shared.stop.lock() {
                Ok(guard) => guard,
                Err(poisoned) => poisoned.into_inner(),
            };
            if *stop {
                return;
            }
            *stop = true;
        }
        let handle = self.worker.lock().ok().and_then(|mut guard| guard.take());
        if let Some(handle) = handle {
            let _ = handle.join();
        }
        let mut inner = lock_inner(&self.shared);
        inner.stopped = true;
        inner.close_internet();
        inner.links.clear();
        inner.audio.stop();
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.stop();
    }
}

#[uniffi::export]
pub fn open_session(config: SessionConfig) -> Result<Arc<Session>, FfiError> {
    let invite = Invite::parse(config.invite_code.trim()).map_err(invite_error)?;
    let preset = parse_preset(&config.preset)?;
    let buffer_ms = config.buffer_ms.clamp(5, 100);
    let settings = core_settings::AudioSettings {
        preset,
        device_buffer_ms: buffer_ms,
        ..core_settings::AudioSettings::default()
    };
    settings.validate().map_err(audio_error)?;
    let mut audio = AudioRuntime::new(settings).map_err(audio_error)?;
    audio.start().map_err(audio_error)?;
    let mut local_bytes = [0u8; 16];
    getrandom::getrandom(&mut local_bytes).map_err(|_| FfiError::RandomFailure)?;
    let local = NodeId::from_bytes(local_bytes);
    let display_name = normalize_display_name(&config.display_name);
    let started_at = Instant::now();
    let shared = Arc::new(SharedSession {
        inner: Mutex::new(InnerSession {
            invite,
            local,
            audio,
            router: MeshRouter::new(local, RouterConfig::default()),
            links: BTreeMap::new(),
            internet: None,
            next_link_id: 1,
            local_sequence: 0,
            control_sequence: 1,
            muted: false,
            stopped: false,
            display_name,
            participants: ParticipantRegistry::default(),
            presence_sequence: 0,
            started_at,
        }),
        stop: Mutex::new(false),
    });
    let worker_shared = Arc::clone(&shared);
    let handle = thread::Builder::new()
        .name("jumpvoice-session".to_string())
        .spawn(move || session_worker(worker_shared))
        .map_err(|error| FfiError::Audio {
            reason: format!("session worker failed: {error}"),
        })?;
    Ok(Arc::new(Session {
        shared,
        worker: Mutex::new(Some(handle)),
    }))
}

fn session_worker(shared: Arc<SharedSession>) {
    let mut last_advertisement = Instant::now();
    let mut last_presence = Instant::now();
    loop {
        {
            let stop = shared.stop.lock().map(|guard| *guard).unwrap_or(true);
            if stop {
                break;
            }
        }
        let close_ios = {
            let mut inner = lock_inner(&shared);
            let now_ms = inner.now_ms();
            inner.poll_internet();
            inner.pump_audio();
            if !inner.links.is_empty() && last_advertisement.elapsed() >= Duration::from_secs(2) {
                inner.broadcast_local_advertisement();
                last_advertisement = Instant::now();
            }
            if last_presence.elapsed() >= Duration::from_millis(PRESENCE_INTERVAL_MS) {
                inner.broadcast_presence();
                last_presence = Instant::now();
            }
            inner.tick_link_verifications(now_ms)
        };
        for io in close_ios {
            match io {
                LinkIo::Callback(callback) => callback.close(),
                LinkIo::Internet => {}
            }
        }
        thread::sleep(Duration::from_millis(10));
    }
}

impl InnerSession {
    fn now_ms(&self) -> u64 {
        self.started_at.elapsed().as_millis() as u64
    }

    fn connected_remote_nodes(&self, now_ms: u64) -> BTreeSet<NodeId> {
        let mut connected = BTreeSet::new();
        for link in self.links.values().filter(|link| link.verified()) {
            if let Some(peer) = link.peer {
                connected.insert(peer);
            }
        }
        for node in self.participants.recent_nodes(now_ms) {
            if node == self.local {
                continue;
            }
            if self
                .router
                .tree(node)
                .is_some_and(|tree| tree.contains(self.local))
            {
                connected.insert(node);
            }
        }
        connected
    }

    fn snapshot_participants(&mut self) -> Vec<ParticipantInfo> {
        let now_ms = self.now_ms();
        self.participants.prune(now_ms);
        let connected = self.connected_remote_nodes(now_ms);
        let speakers = self.audio.speaking_nodes();
        let local_speaking = !self.muted && self.audio.local_speaking();
        self.participants
            .snapshot(
                self.local,
                &self.display_name,
                &connected,
                &speakers,
                local_speaking,
                now_ms,
            )
            .into_iter()
            .map(|participant| ParticipantInfo {
                node_id: hex_bytes(participant.node_id.as_bytes()),
                display_name: participant.display_name,
                is_local: participant.is_local,
                is_speaking: participant.is_speaking,
            })
            .collect()
    }

    fn broadcast_presence(&mut self) {
        self.presence_sequence = self.presence_sequence.saturating_add(1);
        let header = FrameHeader::new(
            FrameKind::Presence,
            self.invite.group_id,
            self.local,
            PRESENCE_STREAM,
            self.presence_sequence,
            DEFAULT_TTL,
        );
        let payload = encode_presence(&self.display_name);
        let Ok(sealed) = seal_frame(&self.invite.key, &header, &payload) else {
            return;
        };
        let hops = match self.router.originate(&header) {
            Ok(hops) if !hops.is_empty() => hops,
            _ => self.authenticated_peers(),
        };
        for hop in hops {
            self.send_data_to_peer(hop, &sealed);
        }
    }

    fn remove_link(&mut self, link_id: i64) -> Option<LinkIo> {
        let was_verified = self.links.get(&link_id).is_some_and(LinkState::verified);
        self.remove_link_with_verification(link_id, was_verified)
    }

    fn remove_link_with_verification(
        &mut self,
        link_id: i64,
        was_verified: bool,
    ) -> Option<LinkIo> {
        let removed = self.links.remove(&link_id)?;
        if was_verified {
            if let Some(peer) = removed.peer {
                let still_connected = self
                    .links
                    .values()
                    .any(|link| link.verified() && link.peer == Some(peer));
                if !still_connected {
                    self.participants.remove(peer);
                }
            }
        }
        Some(removed.io)
    }

    fn close_internet(&mut self) -> Option<LinkIo> {
        let mut bridge = self.internet.take()?;
        bridge.link.close(Instant::now());
        self.remove_link(bridge.link_id)
    }

    fn install_internet(&mut self, local_hello: Hello, link: UdpInternetLink) {
        let link_id = self.next_link_id;
        self.next_link_id = self.next_link_id.saturating_add(1);
        self.internet = Some(InternetBridge {
            link,
            link_id,
            outbox: VecDeque::new(),
            state: CoreInternetLinkState::Connecting,
        });
        self.links.insert(
            link_id,
            LinkState {
                kind: LinkKind::Internet,
                io: LinkIo::Internet,
                local_hello,
                peer_hello: None,
                peer: None,
                authenticated: false,
                verify: None,
                buffer: Vec::new(),
            },
        );
        let hello_packet = encode_hello(&local_hello);
        self.send_packet(link_id, &hello_packet);
    }

    fn poll_internet(&mut self) {
        let Some(mut bridge) = self.internet.take() else {
            return;
        };
        let now = Instant::now();
        let mut frames = Vec::new();
        match bridge.link.poll(now) {
            Ok(events) => {
                for event in events {
                    match event {
                        LinkEvent::Frame { bytes, .. } => frames.push(bytes),
                        LinkEvent::StateChanged(state) => bridge.state = state,
                        LinkEvent::Failed(_) => bridge.state = CoreInternetLinkState::Unavailable,
                        _ => {}
                    }
                }
            }
            Err(_) => bridge.state = CoreInternetLinkState::Unavailable,
        }
        bridge.state = bridge.link.state();
        while bridge.state == CoreInternetLinkState::Connected {
            let Some(bytes) = bridge.outbox.front().cloned() else {
                break;
            };
            match bridge
                .link
                .send_frame(now, DeliveryClass::ReliableControl, &bytes)
            {
                Ok(()) => {
                    bridge.outbox.pop_front();
                }
                Err(_) => {
                    bridge.state = bridge.link.state();
                    break;
                }
            }
        }
        let link_id = bridge.link_id;
        self.internet = Some(bridge);
        for frame in frames {
            self.on_link_bytes(link_id, &frame);
        }
    }

    fn on_link_bytes(&mut self, link_id: i64, bytes: &[u8]) {
        let mut packets = Vec::new();
        let Some(link) = self.links.get_mut(&link_id) else {
            return;
        };
        link.buffer.extend_from_slice(bytes);
        if link.buffer.len() > MAX_LINK_BUFFER_BYTES {
            link.buffer.clear();
            return;
        }
        loop {
            if link.buffer.len() < 4 {
                break;
            }
            let mut len_bytes = [0u8; 4];
            len_bytes.copy_from_slice(&link.buffer[..4]);
            let len = u32::from_be_bytes(len_bytes) as usize;
            if len == 0 || len > MAX_PACKET_BYTES {
                link.buffer.clear();
                break;
            }
            if link.buffer.len() < 4 + len {
                break;
            }
            let packet = link.buffer[4..4 + len].to_vec();
            link.buffer.drain(..4 + len);
            packets.push(packet);
        }
        for packet in packets {
            self.process_packet(link_id, &packet);
        }
    }

    fn process_packet(&mut self, link_id: i64, packet: &[u8]) {
        let Some(first) = packet.first().copied() else {
            return;
        };
        match first {
            PACKET_HELLO => self.handle_hello(link_id, &packet[1..]),
            PACKET_AUTH => self.handle_auth(link_id, &packet[1..]),
            PACKET_DATA => self.handle_data(link_id, &packet[1..]),
            PACKET_VERIFY => self.handle_verify(link_id, &packet[1..]),
            PACKET_VERIFY_ACK => self.handle_verify_ack(link_id, &packet[1..]),
            _ => {}
        }
    }

    fn handle_hello(&mut self, link_id: i64, payload: &[u8]) {
        let Some(hello) = decode_hello(payload) else {
            return;
        };
        if hello.group_id != self.invite.group_id
            || hello.version != jumpvoice_core::PROTOCOL_VERSION
        {
            return;
        }
        let Some(link) = self.links.get(&link_id) else {
            return;
        };
        if let Some(existing) = link.peer {
            if existing != hello.node_id {
                return;
            }
        }
        let Some(local_hello) = self.links.get(&link_id).map(|link| link.local_hello) else {
            return;
        };
        let (initiator, responder) = ordered_hellos(local_hello, hello);
        let tag = match auth_tag(&self.invite.key, &initiator, &responder) {
            Ok(tag) => tag,
            Err(_) => return,
        };
        if let Some(link) = self.links.get_mut(&link_id) {
            link.peer = Some(hello.node_id);
            link.peer_hello = Some(hello);
        }
        let mut packet = vec![PACKET_AUTH];
        packet.extend_from_slice(&tag);
        self.send_packet(link_id, &packet);
    }

    fn handle_auth(&mut self, link_id: i64, payload: &[u8]) {
        if payload.len() != 32 {
            return;
        }
        let Some(link) = self.links.get(&link_id) else {
            return;
        };
        if link.authenticated {
            return;
        }
        let local_hello = link.local_hello;
        let Some(peer_hello) = link.peer_hello else {
            return;
        };
        let Some(peer) = link.peer else {
            return;
        };
        let mut tag = [0u8; 32];
        tag.copy_from_slice(payload);
        let (initiator, responder) = ordered_hellos(local_hello, peer_hello);
        if verify_peer(&self.invite.key, &initiator, &responder, &tag).is_err() {
            return;
        }
        if let Some(link) = self.links.get_mut(&link_id) {
            link.authenticated = true;
            link.peer = Some(peer);
        }
        let Some(nonce) = random_verify_nonce() else {
            return;
        };
        let (verifier, action) = LinkVerifier::new(self.now_ms(), nonce);
        if let Some(link) = self.links.get_mut(&link_id) {
            link.verify = Some(verifier);
        }
        if let VerifyAction::SendChallenge(nonce) = action {
            self.send_verify_packet(link_id, PACKET_VERIFY, nonce);
        }
    }

    fn send_verify_packet(&mut self, link_id: i64, packet_type: u8, nonce: [u8; VERIFY_NONCE_LEN]) {
        let mut packet = vec![packet_type];
        packet.extend_from_slice(&nonce);
        self.send_packet(link_id, &packet);
    }

    fn handle_verify(&mut self, link_id: i64, payload: &[u8]) {
        if payload.len() != VERIFY_NONCE_LEN {
            return;
        }
        let Some(link) = self.links.get(&link_id) else {
            return;
        };
        if !link.authenticated {
            return;
        }
        let mut nonce = [0u8; VERIFY_NONCE_LEN];
        nonce.copy_from_slice(payload);
        let action = self.links.get_mut(&link_id).and_then(|link| {
            link.verify.as_mut().map(|verifier| {
                let was_verified = verifier.is_verified();
                let action = verifier.on_verify(nonce);
                (action, was_verified, verifier.is_verified())
            })
        });
        let Some((action, was_verified, now_verified)) = action else {
            return;
        };
        if let VerifyAction::SendAck(ack) = action {
            self.send_verify_packet(link_id, PACKET_VERIFY_ACK, ack);
        }
        if !was_verified && now_verified {
            self.broadcast_local_advertisement();
            self.broadcast_presence();
        }
    }

    fn handle_verify_ack(&mut self, link_id: i64, payload: &[u8]) {
        if payload.len() != VERIFY_NONCE_LEN {
            return;
        }
        let Some(link) = self.links.get(&link_id) else {
            return;
        };
        if !link.authenticated {
            return;
        }
        let mut nonce = [0u8; VERIFY_NONCE_LEN];
        nonce.copy_from_slice(payload);
        let became_verified = self.links.get_mut(&link_id).is_some_and(|link| {
            link.verify.as_mut().is_some_and(|verifier| {
                let was_verified = verifier.is_verified();
                verifier.on_verify_ack(nonce) && !was_verified && verifier.is_verified()
            })
        });
        if became_verified {
            self.broadcast_local_advertisement();
            self.broadcast_presence();
        }
    }

    fn handle_data(&mut self, link_id: i64, sealed: &[u8]) {
        let Some((peer, verified)) = self
            .links
            .get(&link_id)
            .map(|link| (link.peer, link.verified()))
        else {
            return;
        };
        let Some(peer) = peer else {
            return;
        };
        if !verified {
            return;
        }
        let Ok((header, plaintext)) = open_frame(&self.invite.key, sealed) else {
            return;
        };
        if header.group_id != self.invite.group_id || header.source == self.local {
            return;
        }
        match header.kind {
            FrameKind::Control => {
                if let Some(advertisement) = decode_advertisement(&plaintext) {
                    if advertisement.origin == self.local {
                        return;
                    }
                    let outcome = self.router.apply_advertisement(advertisement.clone());
                    if matches!(outcome, ApplyOutcome::Installed { .. }) && header.ttl > 1 {
                        self.flood_advertisement(&advertisement, Some(link_id), header.ttl - 1);
                    }
                }
            }
            FrameKind::Presence => {
                let ForwardDecision::Deliver {
                    forward_ttl,
                    next_hops,
                } = self.router.on_receive(peer, &header)
                else {
                    return;
                };
                if let Some(name) = decode_presence(&plaintext) {
                    let now_ms = self.now_ms();
                    self.participants.observe(header.source, name, now_ms);
                }
                if forward_ttl > 0 && !next_hops.is_empty() {
                    let mut forwarded = header;
                    forwarded.ttl = forward_ttl;
                    if let Ok(bytes) = seal_frame(&self.invite.key, &forwarded, &plaintext) {
                        for hop in next_hops {
                            self.send_data_to_peer(hop, &bytes);
                        }
                    }
                }
            }
            FrameKind::Audio => {
                if let ForwardDecision::Deliver {
                    forward_ttl,
                    next_hops,
                } = self.router.on_receive(peer, &header)
                {
                    let _ = self
                        .audio
                        .push_remote(header.source, header.seq, plaintext.clone());
                    if forward_ttl > 0 && !next_hops.is_empty() {
                        let mut forwarded = header;
                        forwarded.ttl = forward_ttl;
                        if let Ok(bytes) = seal_frame(&self.invite.key, &forwarded, &plaintext) {
                            for hop in next_hops {
                                self.send_data_to_peer(hop, &bytes);
                            }
                        }
                    }
                }
            }
        }
    }

    fn pump_audio(&mut self) {
        let frames = self.audio.drain_encoded();
        if self.muted {
            return;
        }
        for frame in frames {
            let header = FrameHeader::new(
                FrameKind::Audio,
                self.invite.group_id,
                self.local,
                AUDIO_STREAM,
                frame.seq,
                DEFAULT_TTL,
            );
            let Ok(sealed) = seal_frame(&self.invite.key, &header, &frame.payload) else {
                continue;
            };
            let hops = match self.router.originate(&header) {
                Ok(hops) if !hops.is_empty() => hops,
                _ => self.authenticated_peers(),
            };
            for hop in hops {
                self.send_data_to_peer(hop, &sealed);
            }
        }
    }

    fn broadcast_local_advertisement(&mut self) {
        self.local_sequence = self.local_sequence.saturating_add(1);
        let mut links_by_peer: BTreeMap<NodeId, (Transport, u32, u16)> = BTreeMap::new();
        for link in self.links.values().filter(|link| link.verified()) {
            let Some(peer) = link.peer else {
                continue;
            };
            let (transport, rtt_ms, loss_permille) = transport_metrics(link.kind);
            let entry = links_by_peer
                .entry(peer)
                .or_insert((transport, rtt_ms, loss_permille));
            if transport_rank(transport) < transport_rank(entry.0) {
                *entry = (transport, rtt_ms, loss_permille);
            }
        }
        let links = links_by_peer
            .into_iter()
            .map(|(peer, (transport, rtt_ms, loss_permille))| {
                LinkAdvertisement::new(peer, transport, rtt_ms, loss_permille)
            })
            .collect();
        let advertisement = LinkStateAdvertisement::new(self.local, self.local_sequence, links);
        self.router.apply_advertisement(advertisement.clone());
        self.flood_advertisement(&advertisement, None, DEFAULT_TTL);
    }

    fn flood_advertisement(
        &mut self,
        advertisement: &LinkStateAdvertisement,
        exclude_link: Option<i64>,
        ttl: u8,
    ) {
        let payload = encode_advertisement(advertisement);
        let header = FrameHeader::new(
            FrameKind::Control,
            self.invite.group_id,
            self.local,
            0,
            self.control_sequence,
            ttl,
        );
        self.control_sequence = self.control_sequence.saturating_add(1);
        let Ok(sealed) = seal_frame(&self.invite.key, &header, &payload) else {
            return;
        };
        let mut packet = vec![PACKET_DATA];
        packet.extend_from_slice(&sealed);
        let link_ids: Vec<i64> = self
            .links
            .iter()
            .filter(|(id, link)| link.verified() && Some(**id) != exclude_link)
            .map(|(id, _)| *id)
            .collect();
        for link_id in link_ids {
            self.send_packet(link_id, &packet);
        }
    }

    fn send_data_to_peer(&mut self, peer: NodeId, sealed: &[u8]) {
        let mut packet = vec![PACKET_DATA];
        packet.extend_from_slice(sealed);
        let link_ids: Vec<i64> = self
            .links
            .iter()
            .filter(|(_, link)| link.verified() && link.peer == Some(peer))
            .map(|(id, _)| *id)
            .collect();
        for link_id in link_ids {
            self.send_packet(link_id, &packet);
        }
    }

    fn send_packet(&mut self, link_id: i64, packet: &[u8]) {
        if packet.len() > MAX_PACKET_BYTES {
            return;
        }
        let framed = encode_framed(packet);
        let is_internet = match self.links.get(&link_id) {
            Some(link) => matches!(link.io, LinkIo::Internet),
            None => return,
        };
        if is_internet {
            if let Some(bridge) = self.internet.as_mut() {
                if bridge.outbox.len() < MAX_INTERNET_OUTBOX_FRAMES {
                    bridge.outbox.push_back(framed);
                }
            }
            return;
        }
        let Some(link) = self.links.get(&link_id) else {
            return;
        };
        if let LinkIo::Callback(io) = &link.io {
            let _ = io.write(framed);
        }
    }

    fn tick_link_verifications(&mut self, now_ms: u64) -> Vec<LinkIo> {
        let mut challenges = Vec::new();
        let mut failed = Vec::new();
        let ids: Vec<i64> = self
            .links
            .iter()
            .filter(|(_, link)| link.authenticated)
            .map(|(id, _)| *id)
            .collect();
        for id in ids {
            let Some(nonce) = random_verify_nonce() else {
                continue;
            };
            let was_verified = self.links.get(&id).is_some_and(LinkState::verified);
            let action = self
                .links
                .get_mut(&id)
                .and_then(|link| link.verify.as_mut())
                .and_then(|verifier| verifier.tick(now_ms, nonce));
            match action {
                Some(VerifyAction::SendChallenge(nonce)) => challenges.push((id, nonce)),
                Some(VerifyAction::Failed) => failed.push((id, was_verified)),
                _ => {}
            }
        }
        for (id, nonce) in challenges {
            self.send_verify_packet(id, PACKET_VERIFY, nonce);
        }
        let had_failures = !failed.is_empty();
        let mut closed = Vec::new();
        for (id, was_verified) in failed {
            let Some(io) = self.remove_link_with_verification(id, was_verified) else {
                continue;
            };
            if matches!(io, LinkIo::Internet) {
                if let Some(mut bridge) = self.internet.take() {
                    if bridge.link_id == id {
                        bridge.link.close(Instant::now());
                    } else {
                        self.internet = Some(bridge);
                    }
                }
            } else {
                closed.push(io);
            }
        }
        if !closed.is_empty() || had_failures {
            self.broadcast_local_advertisement();
        }
        closed
    }

    fn authenticated_peers(&self) -> Vec<NodeId> {
        let mut peers = BTreeSet::new();
        for link in self.links.values().filter(|link| link.verified()) {
            if let Some(peer) = link.peer {
                peers.insert(peer);
            }
        }
        peers.into_iter().collect()
    }
}

fn lock_inner(shared: &SharedSession) -> MutexGuard<'_, InnerSession> {
    match shared.inner.lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn ordered_hellos(local: Hello, peer: Hello) -> (Hello, Hello) {
    if local.node_id <= peer.node_id {
        (local, peer)
    } else {
        (peer, local)
    }
}

fn parse_preset(value: &str) -> Result<core_settings::AudioPreset, FfiError> {
    match value.trim().to_ascii_uppercase().as_str() {
        "LATENCY" => Ok(core_settings::AudioPreset::Latency),
        "BALANCED" => Ok(core_settings::AudioPreset::Balanced),
        "QUALITY" => Ok(core_settings::AudioPreset::Quality),
        other => Err(FfiError::Audio {
            reason: format!("unknown audio preset: {other}"),
        }),
    }
}

fn audio_error(error: jumpvoice_core::audio::AudioError) -> FfiError {
    FfiError::Audio {
        reason: error.to_string(),
    }
}

fn invite_error(error: InviteError) -> FfiError {
    FfiError::InvalidInvite {
        reason: error.to_string(),
    }
}

fn encode_framed(payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(4 + payload.len());
    out.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    out.extend_from_slice(payload);
    out
}

fn encode_hello(hello: &Hello) -> Vec<u8> {
    let mut out = Vec::with_capacity(HELLO_BYTES);
    out.push(PACKET_HELLO);
    out.push(hello.version);
    out.extend_from_slice(hello.group_id.as_bytes());
    out.extend_from_slice(hello.node_id.as_bytes());
    out.extend_from_slice(&hello.nonce);
    out
}

fn decode_hello(bytes: &[u8]) -> Option<Hello> {
    if bytes.len() != HELLO_BYTES - 1 {
        return None;
    }
    let version = bytes[0];
    let group_id = GroupId::from_bytes(bytes[1..17].try_into().ok()?);
    let node_id = NodeId::from_bytes(bytes[17..33].try_into().ok()?);
    let mut nonce = [0u8; 32];
    nonce.copy_from_slice(&bytes[33..65]);
    Some(Hello {
        version,
        group_id,
        node_id,
        nonce,
    })
}

fn encode_advertisement(advertisement: &LinkStateAdvertisement) -> Vec<u8> {
    let mut out =
        Vec::with_capacity(ADVERT_FIXED_BYTES + advertisement.links.len() * ADVERT_LINK_BYTES);
    out.extend_from_slice(advertisement.origin.as_bytes());
    out.extend_from_slice(&advertisement.sequence.to_be_bytes());
    out.extend_from_slice(&(advertisement.links.len() as u16).to_be_bytes());
    for link in &advertisement.links {
        out.extend_from_slice(link.peer.as_bytes());
        out.push(encode_transport(link.transport));
        out.extend_from_slice(&link.rtt_ms.to_be_bytes());
        out.extend_from_slice(&link.loss_permille.to_be_bytes());
    }
    out
}

fn decode_advertisement(bytes: &[u8]) -> Option<LinkStateAdvertisement> {
    if bytes.len() < ADVERT_FIXED_BYTES {
        return None;
    }
    let origin = NodeId::from_bytes(bytes[0..16].try_into().ok()?);
    let sequence = u64::from_be_bytes(bytes[16..24].try_into().ok()?);
    let count = u16::from_be_bytes(bytes[24..26].try_into().ok()?) as usize;
    let expected = ADVERT_FIXED_BYTES.checked_add(count.checked_mul(ADVERT_LINK_BYTES)?)?;
    if bytes.len() != expected {
        return None;
    }
    let mut links = Vec::with_capacity(count);
    for index in 0..count {
        let offset = ADVERT_FIXED_BYTES + index * ADVERT_LINK_BYTES;
        let peer = NodeId::from_bytes(bytes[offset..offset + 16].try_into().ok()?);
        let transport = decode_transport(bytes[offset + 16])?;
        let rtt_ms = u32::from_be_bytes(bytes[offset + 17..offset + 21].try_into().ok()?);
        let loss_permille = u16::from_be_bytes(bytes[offset + 21..offset + 23].try_into().ok()?);
        links.push(LinkAdvertisement::new(
            peer,
            transport,
            rtt_ms,
            loss_permille,
        ));
    }
    Some(LinkStateAdvertisement::new(origin, sequence, links))
}

fn encode_transport(transport: Transport) -> u8 {
    match transport {
        Transport::WifiDirect => 0,
        Transport::Bluetooth => 1,
        Transport::Internet => 2,
    }
}

fn decode_transport(value: u8) -> Option<Transport> {
    match value {
        0 => Some(Transport::WifiDirect),
        1 => Some(Transport::Bluetooth),
        2 => Some(Transport::Internet),
        _ => None,
    }
}

fn transport_metrics(kind: LinkKind) -> (Transport, u32, u16) {
    match kind {
        LinkKind::WifiDirect => (Transport::WifiDirect, 15, 0),
        LinkKind::BleL2cap => (Transport::Bluetooth, 45, 0),
        LinkKind::Internet => (Transport::Internet, 80, 0),
    }
}

fn random_verify_nonce() -> Option<[u8; VERIFY_NONCE_LEN]> {
    let mut nonce = [0u8; VERIFY_NONCE_LEN];
    getrandom::getrandom(&mut nonce).ok()?;
    Some(nonce)
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0)
}

fn internet_error(error: jumpvoice_core::internet::InternetError) -> FfiError {
    FfiError::Internet {
        reason: error.to_string(),
    }
}

fn internet_state_name(state: CoreInternetLinkState) -> &'static str {
    match state {
        CoreInternetLinkState::Connecting => "connecting",
        CoreInternetLinkState::Connected => "connected",
        CoreInternetLinkState::Reconnecting => "reconnecting",
        CoreInternetLinkState::Unavailable => "unavailable",
        CoreInternetLinkState::Closed => "closed",
    }
}

fn transport_rank(transport: Transport) -> u8 {
    match transport {
        Transport::WifiDirect => 0,
        Transport::Bluetooth => 1,
        Transport::Internet => 2,
    }
}

fn hex_bytes(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push_str(&format!("{byte:02x}"));
    }
    out
}

fn pairing_topic_for_key(key: &GroupKey) -> String {
    let mut mac = match HmacSha256::new_from_slice(key.as_bytes()) {
        Ok(mac) => mac,
        Err(_) => return String::new(),
    };
    mac.update(b"jumpvoice-pairing-v1");
    let digest = mac.finalize().into_bytes();
    hex_bytes(&digest[..16])
}

#[cfg(test)]
mod pairing_topic_tests {
    use super::*;

    #[test]
    fn pairing_topic_is_stable_and_group_scoped() {
        let group_a = GroupKey::from_bytes([1; 32]);
        let group_b = GroupKey::from_bytes([2; 32]);

        let topic = pairing_topic_for_key(&group_a);
        assert_eq!(topic, pairing_topic_for_key(&group_a));
        assert_eq!(topic.len(), 32);
        assert_ne!(topic, pairing_topic_for_key(&group_b));
    }

    #[test]
    fn advertisement_roundtrips_for_direct_peer() {
        let local = NodeId::from_bytes([1; 16]);
        let peer = NodeId::from_bytes([2; 16]);
        let advertisement = LinkStateAdvertisement::new(
            local,
            1,
            vec![LinkAdvertisement::new(peer, Transport::Bluetooth, 45, 0)],
        );
        let encoded = encode_advertisement(&advertisement);
        assert_eq!(encoded.len(), ADVERT_FIXED_BYTES + ADVERT_LINK_BYTES);
        assert_eq!(decode_advertisement(&encoded), Some(advertisement));
    }
}
