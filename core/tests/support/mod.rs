#![forbid(unsafe_code)]

use std::net::SocketAddr;
use std::time::Instant;

use jumpvoice_core::internet::engine::{EngineOutput, WebRtcEngine};
use jumpvoice_core::internet::LinkEvent;

pub struct VirtualNet {
    endpoints: Vec<(Vec<SocketAddr>, SocketAddr)>,
    queue: Vec<(SocketAddr, SocketAddr, Vec<u8>)>,
    pub now: Instant,
    pub drop_all: bool,
    pub reverse_order: bool,
}

impl VirtualNet {
    pub fn new(now: Instant) -> Self {
        Self {
            endpoints: Vec::new(),
            queue: Vec::new(),
            now,
            drop_all: false,
            reverse_order: false,
        }
    }

    pub fn attach(&mut self, local: SocketAddr, srflx: SocketAddr) {
        self.endpoints.push((vec![local, srflx], local));
    }

    pub fn enqueue(&mut self, from: SocketAddr, output: EngineOutput) {
        if self.drop_all {
            return;
        }
        for datagram in output.transmits {
            self.queue
                .push((from, datagram.destination, datagram.contents));
        }
    }

    pub fn deliver_once(
        &mut self,
        engines: &mut [(&mut WebRtcEngine, SocketAddr)],
    ) -> Vec<(SocketAddr, LinkEvent)> {
        let batch: Vec<_> = if self.reverse_order {
            self.queue.drain(..).rev().collect()
        } else {
            self.queue.drain(..).collect()
        };
        let mut events = Vec::new();
        for (source, destination, payload) in batch {
            for (engine, local) in engines.iter_mut() {
                let matches = self
                    .endpoints
                    .iter()
                    .any(|(addrs, own)| *own == *local && addrs.contains(&destination));
                if matches {
                    let local_addr = *local;
                    let mut out = engine.handle_datagram(self.now, source, local_addr, &payload);
                    events.extend(out.events.drain(..).map(|event| (local_addr, event)));
                    self.enqueue(local_addr, out);
                    break;
                }
            }
        }
        events
    }
}
