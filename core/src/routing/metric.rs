#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Transport {
    WifiDirect,
    Bluetooth,
    Internet,
}

impl Transport {
    pub const ALL: [Transport; 3] = [Self::WifiDirect, Self::Bluetooth, Self::Internet];
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkSnapshot {
    pub transport: Transport,
    pub rtt_ms: u32,
    pub loss_permille: u16,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TransportCosts {
    pub wifi_direct: u32,
    pub bluetooth: u32,
    pub internet: u32,
}

impl Default for TransportCosts {
    fn default() -> Self {
        Self {
            wifi_direct: 0,
            bluetooth: 30,
            internet: 60,
        }
    }
}

impl TransportCosts {
    pub fn cost(&self, transport: Transport) -> u32 {
        match transport {
            Transport::WifiDirect => self.wifi_direct,
            Transport::Bluetooth => self.bluetooth,
            Transport::Internet => self.internet,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MetricConfig {
    pub rtt_weight: u32,
    pub loss_weight: u32,
    pub hop_penalty: u32,
    pub transport_costs: TransportCosts,
    pub forced_transport: Option<Transport>,
}

impl Default for MetricConfig {
    fn default() -> Self {
        Self {
            rtt_weight: 1,
            loss_weight: 5,
            hop_penalty: 10,
            transport_costs: TransportCosts::default(),
            forced_transport: None,
        }
    }
}

impl MetricConfig {
    pub fn edge_cost(&self, link: LinkSnapshot) -> Option<u32> {
        if matches!(self.forced_transport, Some(forced) if link.transport != forced) {
            return None;
        }
        Some(
            self.hop_penalty
                .saturating_add(self.transport_costs.cost(link.transport))
                .saturating_add(self.rtt_weight.saturating_mul(link.rtt_ms))
                .saturating_add(
                    self.loss_weight
                        .saturating_mul(u32::from(link.loss_permille)),
                ),
        )
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct LinkQuality {
    rtt_ms_ewma: u32,
    loss_permille_ewma: u16,
    samples: u32,
}

impl LinkQuality {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn observe(&mut self, rtt_ms: u32, lost: bool) {
        let loss_sample: u16 = if lost { 1000 } else { 0 };
        if self.samples == 0 {
            self.rtt_ms_ewma = if lost { 0 } else { rtt_ms };
            self.loss_permille_ewma = loss_sample;
            self.samples = 1;
            return;
        }
        let next_rtt = if lost { self.rtt_ms_ewma } else { rtt_ms };
        self.rtt_ms_ewma = (self.rtt_ms_ewma.saturating_mul(3).saturating_add(next_rtt)) / 4;
        let loss = u32::from(self.loss_permille_ewma) * 3 + u32::from(loss_sample);
        self.loss_permille_ewma = (loss / 4).min(1000) as u16;
        self.samples = self.samples.saturating_add(1);
    }

    pub fn rtt_ms(&self) -> u32 {
        self.rtt_ms_ewma
    }

    pub fn loss_permille(&self) -> u16 {
        self.loss_permille_ewma
    }

    pub fn samples(&self) -> u32 {
        self.samples
    }

    pub fn snapshot(&self, transport: Transport) -> LinkSnapshot {
        LinkSnapshot {
            transport,
            rtt_ms: self.rtt_ms_ewma,
            loss_permille: self.loss_permille_ewma,
        }
    }
}
