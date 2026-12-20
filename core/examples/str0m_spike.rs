use std::env;
use std::io::ErrorKind;
use std::net::UdpSocket;
use std::process;
use std::thread;
use std::time::{Duration, Instant};

use str0m::change::{SdpAnswer, SdpOffer};
use str0m::channel::{ChannelConfig, ChannelId, Reliability};
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event, Input, Output, Rtc};

const CONTROL_LABEL: &str = "spike-control";

struct Peer {
    rtc: Rtc,
    socket: UdpSocket,
}

impl Peer {
    fn new(start: Instant) -> Result<Self, String> {
        let socket = UdpSocket::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
        socket.set_nonblocking(true).map_err(|e| e.to_string())?;
        let local = socket.local_addr().map_err(|e| e.to_string())?;
        let mut rtc = Rtc::builder().set_stats_interval(None).build(start);
        rtc.add_local_candidate(Candidate::host(local, "udp").map_err(|e| e.to_string())?);
        let mut peer = Self { rtc, socket };
        peer.drain()?;
        Ok(peer)
    }

    fn drain(&mut self) -> Result<Vec<Event>, String> {
        let mut events = Vec::new();
        loop {
            match self.rtc.poll_output().map_err(|e| e.to_string())? {
                Output::Timeout(_) => break,
                Output::Transmit(transmit) => {
                    self.socket
                        .send_to(&transmit.contents, transmit.destination)
                        .map_err(|e| e.to_string())?;
                }
                Output::Event(event) => events.push(event),
            }
        }
        Ok(events)
    }

    fn advance(&mut self) -> Result<Vec<Event>, String> {
        let now = Instant::now();
        self.rtc
            .handle_input(Input::Timeout(now))
            .map_err(|e| e.to_string())?;
        self.drain()
    }

    fn handle_incoming(&mut self) -> Result<Vec<Event>, String> {
        let local = self.socket.local_addr().map_err(|e| e.to_string())?;
        let mut buf = [0u8; 2048];
        let mut events = Vec::new();
        loop {
            match self.socket.recv_from(&mut buf) {
                Ok((n, source)) => {
                    let now = Instant::now();
                    let receive = match Receive::new(Protocol::Udp, source, local, &buf[..n]) {
                        Ok(receive) => receive,
                        Err(_) => continue,
                    };
                    self.rtc
                        .handle_input(Input::Receive(now, receive))
                        .map_err(|e| e.to_string())?;
                    events.extend(self.drain()?);
                }
                Err(error) if error.kind() == ErrorKind::WouldBlock => break,
                Err(error) => return Err(error.to_string()),
            }
        }
        Ok(events)
    }
}

fn service_left(
    events: Vec<Event>,
    left: &mut Peer,
    control: &mut Option<ChannelId>,
    ping_sent: &mut bool,
) -> Result<Vec<Event>, String> {
    for event in events {
        if let Event::ChannelOpen(id, label) = event {
            if label == CONTROL_LABEL {
                *control = Some(id);
            }
        }
    }
    if !*ping_sent {
        if let Some(id) = *control {
            let accepted = {
                let mut channel = left
                    .rtc
                    .channel(id)
                    .ok_or_else(|| "control channel not ready".to_string())?;
                channel
                    .write(true, b"spike-ping")
                    .map_err(|e| e.to_string())?
            };
            if accepted {
                *ping_sent = true;
                return left.drain();
            }
        }
    }
    Ok(Vec::new())
}

fn run_self_test() -> Result<(), String> {
    let start = Instant::now();
    let mut left = Peer::new(start)?;
    let mut right = Peer::new(start)?;

    let mut api = left.rtc.sdp_api();
    api.add_channel_with_config(ChannelConfig {
        label: CONTROL_LABEL.to_string(),
        ordered: true,
        reliability: Reliability::Reliable,
        ..Default::default()
    });
    let (offer, pending) = api.apply().ok_or_else(|| "offer not created".to_string())?;
    let mut left_events = left.drain()?;

    let offer_sdp = offer.to_sdp_string();
    let parsed_offer = SdpOffer::from_sdp_string(&offer_sdp).map_err(|e| e.to_string())?;
    let answer = right
        .rtc
        .sdp_api()
        .accept_offer(parsed_offer)
        .map_err(|e| e.to_string())?;
    let _ = right.drain()?;

    let answer_sdp = answer.to_sdp_string();
    let parsed_answer = SdpAnswer::from_sdp_string(&answer_sdp).map_err(|e| e.to_string())?;
    left.rtc
        .sdp_api()
        .accept_answer(pending, parsed_answer)
        .map_err(|e| e.to_string())?;
    left_events.extend(left.drain()?);

    let mut control = None;
    let mut ping_sent = false;

    loop {
        if start.elapsed() > Duration::from_secs(5) {
            return Err("timeout".to_string());
        }

        let incoming_left = left.handle_incoming()?;
        left_events.extend(incoming_left);
        left_events.extend(left.advance()?);
        let extra = service_left(
            std::mem::take(&mut left_events),
            &mut left,
            &mut control,
            &mut ping_sent,
        )?;
        left_events.extend(extra);

        let mut right_events = right.handle_incoming()?;
        right_events.extend(right.advance()?);
        for event in right_events {
            if let Event::ChannelData(data) = event {
                if data.binary && data.data == b"spike-ping" {
                    return Ok(());
                }
            }
        }

        thread::sleep(Duration::from_millis(1));
    }
}

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.len() != 1 || args[0] != "--self-test" {
        eprintln!("usage: str0m_spike --self-test");
        process::exit(2);
    }
    match run_self_test() {
        Ok(()) => {
            println!("str0m self-test passed");
            process::exit(0);
        }
        Err(reason) => {
            println!("str0m self-test failed: {reason}");
            process::exit(1);
        }
    }
}
