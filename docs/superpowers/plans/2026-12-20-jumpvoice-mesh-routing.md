# Plan de implementación: routing mesh y simulación determinista

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Construir sobre el núcleo seguro del Plan 1 la capa por‑source de enrutamiento link‑state, reenvío sin bucles ni duplicados, histéresis, backoff de reconexión y una red virtual determinista que valide latencia, pérdida, reordenación, duplicación, particiones, cambios de topología y cadenas multi‑salto forzadas.

**Arquitectura:** El crate `core` suma un módulo `routing` dividido por responsabilidad (`metric`, `link_state`, `tree`, `duplicate`, `router`, `backoff`) y un módulo `sim` con un planificador determinista de eventos e interfaces de enlace virtual. Cada nodo mantiene una vista de topología construida con anuncios link‑state con números de secuencia y un árbol de caminos mínimos por fuente; el router decide entrega local y siguientes saltos hijos del árbol, con TTL y caché de duplicados. La métrica es configurable y entera (EWMA de RTT/pérdida, coste por transporte y penalización por salto), y la histéresis compara el coste actual del árbol previo contra el candidato. Este plan no incluye transportes reales, audio ni UI Android.

**Stack técnico:** Rust 2021, `cargo test`, `cargo clippy`, `rustfmt`, `thiserror` (ya presente en `core`), `std::collections`, `std::time::Duration`. No se agregan dependencias nuevas.

## Restricciones globales

- Android 10+ (API 29+) es el piso de la app; la v1 apunta a 2–4 nodos, multi‑salto, audio full‑duplex, sin accounts, sin backend y sin TURN.
- El núcleo Rust es portable y compartido con una futura app iOS; los transportes locales (Wi‑Fi Direct, BLE L2CAP) y el P2P por internet (`str0m`) se implementan en planes posteriores.
- Todo crate Rust propio usa `#![forbid(unsafe_code)]`.
- Prohibido en código propio: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts`, `Vec::from_raw_parts`.
- Sin FFI escrito a mano ni punteros crudos en código propio; UniFFI queda aislado en `bindings/`.
- No se implementan transportes (Wi‑Fi Direct, BLE, `str0m`), audio (`cpal`, `nnnoiseless`, Opus), Android ni UI en este plan. La simulación es de red virtual, sin sockets ni tiempo real.
- El alcance de diseño de la v1 es 2–4 nodos: las interfaces no fijan el límite, pero los tests validan 2–4 nodos y cadenas multi‑salto forzadas.
- Specs y planes se escriben en español; código, identificadores, comentarios, mensajes de commit, issues y PRs van en inglés. El `README.md` visual de GitHub es el único documento en inglés.
- La app es gratuita con anuncios mínimos y premium único de 5 USD; la licencia es source‑available. Esas superficies quedan en planes posteriores.
- Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/`. Cada tarea termina con un commit enfocado y stagea solo los archivos listados en esa tarea.

## Secuencia de planes

Este documento es el Plan 3 y continúa el Plan 1 (seguridad del núcleo) y el Plan 2 (bindings UniFFI y shell Android). Los planes siguientes son audio (Plan 4), internet P2P (Plan 5), sesión Android/autoarranque/transportes locales (Plan 6) y monetización/licencia/release (Plan 7). Este plan no toca Android, `bindings/` ni el formato de frame del Plan 1.

## Decisiones de diseño

- **Modelo de topología dirigido:** cada nodo origina un `LinkStateAdvertisement` con su número de secuencia creciente y la lista de enlaces directos salientes con transporte, RTT EWMA y pérdida EWMA. `TopologyView` reemplaza el anuncio completo de un origen solo si la secuencia es estrictamente mayor; las secuencias viejas o repetidas se ignoran. La topología es dirigida (`origin -> peer`), lo que permite que cada nodo calcule caminos con su propio coste medido por enlace.
- **Métrica entera y determinista:** `MetricConfig::edge_cost` suma `hop_penalty`, coste del transporte, `rtt_weight * rtt_ms` y `loss_weight * loss_permille`, con saturación. Un `forced_transport` opcional excluye los demás transportes (override de sesión para forzar cadenas como A→B→C). Los pesos por defecto reproducen la preferencia Wi‑Fi Direct > Bluetooth > Internet cuando la calidad es comparable, sin impedir que un enlace directo bueno gane a una cadena local pobre.
- **Árbol por fuente y reenvío:** `ShortestPathTree` se recalcula con Dijkstra para cada nodo origen. El reenvío de audio de una fuente S solo va del padre hacia los hijos del árbol enraizado en S; un nodo descarta frames que llegan de un vecino que no es su padre y nunca reenvía hacia el padre. Esto elimina bucles y duplicados sin listas de caminos por paquete.
- **Caché de duplicados y TTL:** `DuplicateCache` tiene capacidad fija y evicción FIFO; la clave es `(source, stream, seq)`. El router verifica TTL y relación padre/hijo antes de aceptar la clave, entrega la primera copia y descarta copias repetidas antes de la capa de audio. El payload se mantiene opaco; este plan no cambia el AEAD ni el formato de frame del Plan 1.
- **Histéresis de árbol:** al aplicar un anuncio aceptado, se recalcula cada árbol por fuente. Si el árbol previo sigue siendo válido bajo la topología actual y el conjunto de nodos alcanzables no cambió, se conserva el árbol previo salvo que el candidato mejore el coste total en al menos `min_improvement`. Si un enlace del árbol previo desaparece, se adopta el candidato de inmediato.
- **Backoff de reconexión:** `ReconnectBackoff` es independiente del transporte: entrega demoras exponenciales con techo máximo, se reinicia al conectarse y devuelve `None` cuando el usuario terminó la sesión. Los adaptadores de transporte reales usarán estas interfaces en planes posteriores.
- **Simulación determinista:** `VirtualNetwork` usa un reloj virtual en milisegundos, una cola de eventos ordenada por `(at_ms, order)` y un PRNG `SplitMix64` con semilla explícita. Los perfiles de enlace modelan latencia base, pérdida, duplicación y reordenación; las particiones y cambios de topología actualizan el plano de control de forma síncrona en la simulación. No se simula tráfico criptográfico real ni convergencia temporal de anuncios: la simulación prueba routing y reenvío con cabeceras y payloads opacos.

## Estructura de archivos

- Crear `core/src/routing/mod.rs` — declara los submódulos públicos de routing.
- Crear `core/src/routing/metric.rs` — `Transport`, `LinkSnapshot`, `TransportCosts`, `MetricConfig`, `LinkQuality` con EWMA.
- Crear `core/src/routing/link_state.rs` — `LinkAdvertisement`, `LinkStateAdvertisement`, `ApplyOutcome`, `TopologyView`.
- Crear `core/src/routing/tree.rs` — `HysteresisConfig`, `ShortestPathTree`, cálculo de caminos mínimos con histéresis.
- Crear `core/src/routing/duplicate.rs` — `FrameKey`, `DuplicateCache`.
- Crear `core/src/routing/router.rs` — `RouterConfig`, `DropReason`, `ForwardDecision`, `MeshRouter`.
- Crear `core/src/routing/backoff.rs` — `BackoffConfig`, `ReconnectBackoff`.
- Crear `core/src/sim.rs` — `LinkProfile`, `DeliveredFrame`, `DroppedFrame`, `SimError`, `VirtualNetwork`.
- Modificar `core/src/lib.rs` — agregar `pub mod routing;` y `pub mod sim;`.
- Crear `core/tests/metric.rs`, `core/tests/link_state.rs`, `core/tests/route_tree.rs`, `core/tests/duplicate.rs`, `core/tests/router.rs`, `core/tests/backoff.rs`, `core/tests/sim.rs` — tests de integración por responsabilidad.

No se modifican `core/src/frame.rs`, `core/src/handshake.rs`, `core/src/ids.rs`, `core/src/invite.rs`, `bindings/`, `android/` ni `Cargo.toml`.

---

### Tarea 1: Transporte, métrica ponderada y EWMA de calidad

**Archivos:**
- Crear: `core/src/routing/mod.rs`
- Crear: `core/src/routing/metric.rs`
- Modificar: `core/src/lib.rs`
- Test: `core/tests/metric.rs`

**Interfaces:**
- Consume: nada del Plan 1 (solo `std`).
- Produce: `Transport::{WifiDirect, Bluetooth, Internet}` con `Transport::ALL`; `LinkSnapshot { transport, rtt_ms, loss_permille }`; `TransportCosts { wifi_direct, bluetooth, internet }` con `TransportCosts::cost(Transport) -> u32` y `Default`; `MetricConfig { rtt_weight, loss_weight, hop_penalty, transport_costs, forced_transport }` con `MetricConfig::edge_cost(LinkSnapshot) -> Option<u32>` y `Default`; `LinkQuality` con `new()`, `observe(u32, bool)`, `rtt_ms() -> u32`, `loss_permille() -> u16`, `samples() -> u32`, `snapshot(Transport) -> LinkSnapshot`.

- [ ] **Paso 1: Escribir los tests de métrica que fallan**

Crear `core/tests/metric.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::routing::metric::{
    LinkQuality, LinkSnapshot, MetricConfig, Transport, TransportCosts,
};

#[test]
fn ewma_tracks_rtt_and_loss() {
    let mut quality = LinkQuality::new();
    quality.observe(100, false);
    assert_eq!(quality.rtt_ms(), 100);
    assert_eq!(quality.loss_permille(), 0);

    quality.observe(200, false);
    assert_eq!(quality.rtt_ms(), 125);
    assert_eq!(quality.loss_permille(), 0);

    quality.observe(0, true);
    assert_eq!(quality.rtt_ms(), 125);
    assert_eq!(quality.loss_permille(), 250);
    assert_eq!(
        quality.snapshot(Transport::Bluetooth),
        LinkSnapshot {
            transport: Transport::Bluetooth,
            rtt_ms: 125,
            loss_permille: 250,
        }
    );
}

#[test]
fn first_loss_sample_sets_full_loss() {
    let mut quality = LinkQuality::new();
    quality.observe(80, true);
    assert_eq!(quality.rtt_ms(), 0);
    assert_eq!(quality.loss_permille(), 1000);
    assert_eq!(quality.samples(), 1);
}

#[test]
fn weighted_metric_matches_formula() {
    let config = MetricConfig {
        rtt_weight: 2,
        loss_weight: 3,
        hop_penalty: 5,
        transport_costs: TransportCosts {
            wifi_direct: 1,
            bluetooth: 7,
            internet: 11,
        },
        forced_transport: None,
    };
    let link = LinkSnapshot {
        transport: Transport::Bluetooth,
        rtt_ms: 10,
        loss_permille: 20,
    };
    assert_eq!(config.edge_cost(link), Some(5 + 7 + 20 + 60));
}

#[test]
fn forced_transport_excludes_other_links() {
    let mut config = MetricConfig::default();
    let wifi = LinkSnapshot {
        transport: Transport::WifiDirect,
        rtt_ms: 50,
        loss_permille: 0,
    };
    let internet = LinkSnapshot {
        transport: Transport::Internet,
        rtt_ms: 50,
        loss_permille: 0,
    };
    assert!(config.edge_cost(internet).unwrap() > config.edge_cost(wifi).unwrap());

    config.forced_transport = Some(Transport::Internet);
    assert_eq!(config.edge_cost(wifi), None);
    assert_eq!(config.edge_cost(internet), Some(10 + 60 + 50));
}
```

- [ ] **Paso 2: Ejecutar el test de métrica y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test metric`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::metric`.

- [ ] **Paso 3: Implementar la métrica, el EWMA y el módulo routing**

Crear `core/src/routing/mod.rs`:

```rust
pub mod metric;
```

Crear `core/src/routing/metric.rs`:

```rust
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
```

Modificar `core/src/lib.rs` para agregar `pub mod routing;`:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod frame;
pub mod handshake;
pub mod ids;
pub mod invite;
pub mod routing;

pub const PROTOCOL_VERSION: u8 = 1;
```

- [ ] **Paso 4: Ejecutar el test de métrica y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test metric
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 4 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 1**

```bash
git add core/src/routing/mod.rs core/src/routing/metric.rs core/src/lib.rs core/tests/metric.rs
git commit -m "feat(routing): add configurable transport metric and link quality EWMA"
```

---

### Tarea 2: Anuncios link‑state con secuencia y vista de topología

**Archivos:**
- Modificar: `core/src/routing/mod.rs`
- Crear: `core/src/routing/link_state.rs`
- Test: `core/tests/link_state.rs`

**Interfaces:**
- Consume: `NodeId` de `jumpvoice_core::ids`; `Transport` de `jumpvoice_core::routing::metric`.
- Produce: `LinkAdvertisement { peer, transport, rtt_ms, loss_permille }` con `LinkAdvertisement::new(NodeId, Transport, u32, u16)` y `snapshot() -> LinkSnapshot`; `LinkStateAdvertisement { origin, sequence, links }` con `new(NodeId, u64, Vec<LinkAdvertisement>)`; `ApplyOutcome::{Installed { previous_sequence: Option<u64> }, IgnoredStale { current_sequence: u64 }}`; `TopologyView` con `new()`, `apply(LinkStateAdvertisement) -> ApplyOutcome`, `advertisement(NodeId) -> Option<&LinkStateAdvertisement>`, `links_from(NodeId) -> Option<&[LinkAdvertisement]>`, `nodes() -> Vec<NodeId>`, `has_directed_link(NodeId, NodeId) -> bool`.

- [ ] **Paso 1: Escribir los tests de link‑state que fallan**

Crear `core/tests/link_state.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::routing::link_state::{
    ApplyOutcome, LinkAdvertisement, LinkStateAdvertisement, TopologyView,
};
use jumpvoice_core::routing::metric::Transport;

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn advert(origin: NodeId, sequence: u64, peers: &[u8]) -> LinkStateAdvertisement {
    LinkStateAdvertisement::new(
        origin,
        sequence,
        peers
            .iter()
            .map(|peer| LinkAdvertisement::new(node(*peer), Transport::WifiDirect, 10, 0))
            .collect(),
    )
}

#[test]
fn installs_first_advertisement() {
    let mut view = TopologyView::new();
    let (a, b) = (node(1), node(2));
    assert_eq!(
        view.apply(advert(a, 1, &[2])),
        ApplyOutcome::Installed {
            previous_sequence: None,
        }
    );
    assert_eq!(
        view.links_from(a).unwrap().to_vec(),
        vec![LinkAdvertisement::new(
            b,
            Transport::WifiDirect,
            10,
            0
        )]
    );
    assert!(view.has_directed_link(a, b));
    assert!(!view.has_directed_link(b, a));
}

#[test]
fn newer_sequence_replaces_previous_links() {
    let mut view = TopologyView::new();
    let (a, b, c) = (node(1), node(2), node(3));
    view.apply(advert(a, 1, &[2]));
    assert_eq!(
        view.apply(advert(a, 2, &[3])),
        ApplyOutcome::Installed {
            previous_sequence: Some(1),
        }
    );
    assert!(!view.has_directed_link(a, b));
    assert!(view.has_directed_link(a, c));
}

#[test]
fn stale_and_duplicate_sequences_are_ignored() {
    let mut view = TopologyView::new();
    let a = node(1);
    view.apply(advert(a, 5, &[2]));
    assert_eq!(
        view.apply(advert(a, 4, &[3])),
        ApplyOutcome::IgnoredStale {
            current_sequence: 5,
        }
    );
    assert_eq!(
        view.apply(advert(a, 5, &[3])),
        ApplyOutcome::IgnoredStale {
            current_sequence: 5,
        }
    );
    assert!(view.has_directed_link(a, node(2)));
    assert!(!view.has_directed_link(a, node(3)));
}

#[test]
fn nodes_lists_origins_and_peers_in_order() {
    let mut view = TopologyView::new();
    view.apply(advert(node(3), 1, &[1]));
    view.apply(advert(node(2), 1, &[4]));
    assert_eq!(view.nodes(), vec![node(1), node(2), node(3), node(4)]);
    assert_eq!(view.advertisement(node(2)).unwrap().sequence, 1);
}
```

- [ ] **Paso 2: Ejecutar el test de link‑state y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test link_state`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::link_state`.

- [ ] **Paso 3: Implementar anuncios, secuencia y vista de topología**

Modificar `core/src/routing/mod.rs`:

```rust
pub mod link_state;
pub mod metric;
```

Crear `core/src/routing/link_state.rs`:

```rust
use std::collections::{BTreeMap, BTreeSet};

use crate::ids::NodeId;
use crate::routing::metric::{LinkSnapshot, Transport};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkAdvertisement {
    pub peer: NodeId,
    pub transport: Transport,
    pub rtt_ms: u32,
    pub loss_permille: u16,
}

impl LinkAdvertisement {
    pub const fn new(peer: NodeId, transport: Transport, rtt_ms: u32, loss_permille: u16) -> Self {
        Self {
            peer,
            transport,
            rtt_ms,
            loss_permille,
        }
    }

    pub const fn snapshot(&self) -> LinkSnapshot {
        LinkSnapshot {
            transport: self.transport,
            rtt_ms: self.rtt_ms,
            loss_permille: self.loss_permille,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LinkStateAdvertisement {
    pub origin: NodeId,
    pub sequence: u64,
    pub links: Vec<LinkAdvertisement>,
}

impl LinkStateAdvertisement {
    pub fn new(origin: NodeId, sequence: u64, links: Vec<LinkAdvertisement>) -> Self {
        Self {
            origin,
            sequence,
            links,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ApplyOutcome {
    Installed { previous_sequence: Option<u64> },
    IgnoredStale { current_sequence: u64 },
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TopologyView {
    advertisements: BTreeMap<NodeId, LinkStateAdvertisement>,
}

impl TopologyView {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn apply(&mut self, advertisement: LinkStateAdvertisement) -> ApplyOutcome {
        if let Some(current) = self.advertisements.get(&advertisement.origin) {
            if advertisement.sequence <= current.sequence {
                return ApplyOutcome::IgnoredStale {
                    current_sequence: current.sequence,
                };
            }
            let previous_sequence = Some(current.sequence);
            self.advertisements
                .insert(advertisement.origin, advertisement);
            ApplyOutcome::Installed { previous_sequence }
        } else {
            self.advertisements
                .insert(advertisement.origin, advertisement);
            ApplyOutcome::Installed {
                previous_sequence: None,
            }
        }
    }

    pub fn advertisement(&self, origin: NodeId) -> Option<&LinkStateAdvertisement> {
        self.advertisements.get(&origin)
    }

    pub fn links_from(&self, origin: NodeId) -> Option<&[LinkAdvertisement]> {
        self.advertisements
            .get(&origin)
            .map(|advertisement| advertisement.links.as_slice())
    }

    pub fn nodes(&self) -> Vec<NodeId> {
        let mut nodes = BTreeSet::new();
        for (origin, advertisement) in &self.advertisements {
            nodes.insert(*origin);
            for link in &advertisement.links {
                nodes.insert(link.peer);
            }
        }
        nodes.into_iter().collect()
    }

    pub fn has_directed_link(&self, from: NodeId, to: NodeId) -> bool {
        self.links_from(from)
            .is_some_and(|links| links.iter().any(|link| link.peer == to))
    }
}
```

- [ ] **Paso 4: Ejecutar el test de link‑state y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test link_state
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 4 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 2**

```bash
git add core/src/routing/mod.rs core/src/routing/link_state.rs core/tests/link_state.rs
git commit -m "feat(routing): add sequenced link-state advertisements and topology view"
```

---

### Tarea 3: Árboles de caminos mínimos por fuente con histéresis

**Archivos:**
- Modificar: `core/src/routing/mod.rs`
- Crear: `core/src/routing/tree.rs`
- Test: `core/tests/route_tree.rs`

**Interfaces:**
- Consume: `NodeId`; `TopologyView`; `MetricConfig`, `Transport`, `TransportCosts`.
- Produce: `HysteresisConfig { min_improvement: u32 }` con `Default`; `ShortestPathTree` con `compute(NodeId, &TopologyView, &MetricConfig, Option<&ShortestPathTree>, &HysteresisConfig) -> ShortestPathTree`, `source() -> NodeId`, `parent(NodeId) -> Option<NodeId>`, `children(NodeId) -> Vec<NodeId>`, `cost(NodeId) -> Option<u32>`, `contains(NodeId) -> bool`, `nodes() -> Vec<NodeId>`, `total_cost() -> u32`, `is_forwarding_edge(NodeId, NodeId) -> bool`, `path(NodeId) -> Option<Vec<NodeId>>`. Ignorar anuncios cuyo `origin` no tenga enlace saliente propio: el árbol se arma recorriendo `links_from` desde la raíz.

- [ ] **Paso 1: Escribir los tests de árboles que fallan**

Crear `core/tests/route_tree.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::ids::NodeId;
use jumpvoice_core::routing::link_state::{
    LinkAdvertisement, LinkStateAdvertisement, TopologyView,
};
use jumpvoice_core::routing::metric::{MetricConfig, Transport, TransportCosts};
use jumpvoice_core::routing::tree::{HysteresisConfig, ShortestPathTree};

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn rtt_only_metric() -> MetricConfig {
    MetricConfig {
        rtt_weight: 1,
        loss_weight: 0,
        hop_penalty: 0,
        transport_costs: TransportCosts {
            wifi_direct: 0,
            bluetooth: 0,
            internet: 0,
        },
        forced_transport: None,
    }
}

fn build_topology(entries: Vec<(NodeId, u64, Vec<(NodeId, u32)>)>) -> TopologyView {
    let mut view = TopologyView::new();
    for (origin, sequence, links) in entries {
        let links = links
            .into_iter()
            .map(|(peer, rtt)| {
                LinkAdvertisement::new(peer, Transport::WifiDirect, rtt, 0)
            })
            .collect();
        view.apply(LinkStateAdvertisement::new(origin, sequence, links));
    }
    view
}

#[test]
fn builds_weighted_tree_from_source() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let tree = ShortestPathTree::compute(
        a,
        &view,
        &rtt_only_metric(),
        None,
        &HysteresisConfig::default(),
    );

    assert_eq!(tree.parent(b), Some(a));
    assert_eq!(tree.parent(c), Some(b));
    assert_eq!(tree.cost(c), Some(20));
    assert_eq!(tree.children(a), vec![b]);
    assert_eq!(tree.children(b), vec![c]);
    assert_eq!(tree.path(c), Some(vec![a, b, c]));
}

#[test]
fn trees_are_rooted_per_source() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(a, 10), (c, 10)]),
        (c, 1, vec![(a, 30), (b, 10)]),
    ]);
    let metric = rtt_only_metric();
    let from_a = ShortestPathTree::compute(a, &view, &metric, None, &HysteresisConfig::default());
    let from_c = ShortestPathTree::compute(c, &view, &metric, None, &HysteresisConfig::default());

    assert!(from_a.is_forwarding_edge(a, b));
    assert!(from_a.is_forwarding_edge(b, c));
    assert!(!from_a.is_forwarding_edge(c, b));

    assert_eq!(from_c.path(a), Some(vec![c, b, a]));
    assert!(from_c.is_forwarding_edge(c, b));
    assert!(from_c.is_forwarding_edge(b, a));
}

#[test]
fn unreachable_nodes_are_absent() {
    let (a, b, c) = (node(1), node(2), node(3));
    let view = build_topology(vec![
        (a, 1, vec![(b, 10)]),
        (b, 1, vec![(a, 10)]),
        (c, 1, vec![]),
    ]);
    let tree = ShortestPathTree::compute(
        a,
        &view,
        &rtt_only_metric(),
        None,
        &HysteresisConfig::default(),
    );

    assert!(tree.contains(a));
    assert!(tree.contains(b));
    assert!(!tree.contains(c));
    assert_eq!(tree.parent(c), None);
    assert_eq!(tree.path(c), None);
    assert_eq!(tree.nodes(), vec![a, b]);
}

#[test]
fn hysteresis_requires_minimum_improvement_before_switching() {
    let (a, b, c) = (node(1), node(2), node(3));
    let metric = rtt_only_metric();
    let initial_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 1, vec![(c, 30)]),
        (c, 1, vec![]),
    ]);
    let initial = ShortestPathTree::compute(
        a,
        &initial_view,
        &metric,
        None,
        &HysteresisConfig::default(),
    );
    assert_eq!(initial.parent(c), Some(a));

    let small_improvement_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 2, vec![(c, 1)]),
        (c, 1, vec![]),
    ]);
    let kept = ShortestPathTree::compute(
        a,
        &small_improvement_view,
        &metric,
        Some(&initial),
        &HysteresisConfig { min_improvement: 20 },
    );
    assert_eq!(kept.parent(c), Some(a));
    assert_eq!(kept.cost(c), Some(30));

    let large_improvement_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 30)]),
        (b, 3, vec![(c, 0)]),
        (c, 1, vec![]),
    ]);
    let switched = ShortestPathTree::compute(
        a,
        &large_improvement_view,
        &metric,
        Some(&kept),
        &HysteresisConfig { min_improvement: 20 },
    );
    assert_eq!(switched.parent(c), Some(b));
    assert_eq!(switched.cost(c), Some(10));
}

#[test]
fn hysteresis_switches_when_old_path_breaks() {
    let (a, b, c) = (node(1), node(2), node(3));
    let metric = rtt_only_metric();
    let initial_view = build_topology(vec![
        (a, 1, vec![(b, 10), (c, 10)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let initial = ShortestPathTree::compute(
        a,
        &initial_view,
        &metric,
        None,
        &HysteresisConfig::default(),
    );
    assert_eq!(initial.parent(c), Some(a));

    let broken_view = build_topology(vec![
        (a, 2, vec![(b, 10)]),
        (b, 1, vec![(c, 10)]),
        (c, 1, vec![]),
    ]);
    let switched = ShortestPathTree::compute(
        a,
        &broken_view,
        &metric,
        Some(&initial),
        &HysteresisConfig {
            min_improvement: 1000,
        },
    );
    assert_eq!(switched.parent(c), Some(b));
    assert_eq!(switched.cost(c), Some(20));
}
```

- [ ] **Paso 2: Ejecutar el test de árboles y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test route_tree`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::tree`.

- [ ] **Paso 3: Implementar Dijkstra, árbol por fuente e histéresis**

Modificar `core/src/routing/mod.rs`:

```rust
pub mod link_state;
pub mod metric;
pub mod tree;
```

Crear `core/src/routing/tree.rs`:

```rust
use std::cmp::Reverse;
use std::collections::{BTreeMap, BinaryHeap};

use crate::ids::NodeId;
use crate::routing::link_state::TopologyView;
use crate::routing::metric::MetricConfig;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct HysteresisConfig {
    pub min_improvement: u32,
}

impl Default for HysteresisConfig {
    fn default() -> Self {
        Self { min_improvement: 10 }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ShortestPathTree {
    source: NodeId,
    parents: BTreeMap<NodeId, NodeId>,
    costs: BTreeMap<NodeId, u32>,
}

impl ShortestPathTree {
    pub fn compute(
        source: NodeId,
        topology: &TopologyView,
        metric: &MetricConfig,
        previous: Option<&ShortestPathTree>,
        hysteresis: &HysteresisConfig,
    ) -> Self {
        let candidate = Self::compute_fresh(source, topology, metric);
        let Some(previous) = previous.filter(|tree| tree.source == source) else {
            return candidate;
        };
        let Some(previous_costs) = previous.current_costs(topology, metric) else {
            return candidate;
        };
        if candidate.costs.len() != previous.costs.len() {
            return candidate;
        }
        let previous_total = previous_costs
            .values()
            .copied()
            .fold(0u32, |acc, cost| acc.saturating_add(cost));
        let candidate_total = candidate.total_cost();
        let improvement = previous_total.saturating_sub(candidate_total);
        if candidate_total < previous_total && improvement >= hysteresis.min_improvement {
            candidate
        } else {
            ShortestPathTree {
                source: previous.source,
                parents: previous.parents.clone(),
                costs: previous_costs,
            }
        }
    }

    fn compute_fresh(source: NodeId, topology: &TopologyView, metric: &MetricConfig) -> Self {
        let mut costs: BTreeMap<NodeId, u32> = BTreeMap::new();
        let mut parents: BTreeMap<NodeId, NodeId> = BTreeMap::new();
        let mut heap: BinaryHeap<Reverse<(u32, NodeId)>> = BinaryHeap::new();
        costs.insert(source, 0);
        heap.push(Reverse((0, source)));

        while let Some(Reverse((cost, node))) = heap.pop() {
            if costs.get(&node).copied() != Some(cost) {
                continue;
            }
            let Some(links) = topology.links_from(node) else {
                continue;
            };
            for link in links {
                if link.peer == node {
                    continue;
                }
                let Some(edge_cost) = metric.edge_cost(link.snapshot()) else {
                    continue;
                };
                let next_cost = cost.saturating_add(edge_cost);
                match costs.get(&link.peer).copied() {
                    Some(existing) if existing <= next_cost => {}
                    _ => {
                        costs.insert(link.peer, next_cost);
                        parents.insert(link.peer, node);
                        heap.push(Reverse((next_cost, link.peer)));
                    }
                }
            }
        }

        ShortestPathTree {
            source,
            parents,
            costs,
        }
    }

    fn current_costs(
        &self,
        topology: &TopologyView,
        metric: &MetricConfig,
    ) -> Option<BTreeMap<NodeId, u32>> {
        let mut updated = BTreeMap::new();
        for node in self.costs.keys().copied() {
            if node == self.source {
                updated.insert(node, 0);
                continue;
            }
            let mut total = 0u32;
            let mut current = node;
            while current != self.source {
                let parent = self.parents.get(&current).copied()?;
                let links = topology.links_from(parent)?;
                let link = links.iter().find(|link| link.peer == current)?;
                let cost = metric.edge_cost(link.snapshot())?;
                total = total.saturating_add(cost);
                current = parent;
            }
            updated.insert(node, total);
        }
        Some(updated)
    }

    pub fn source(&self) -> NodeId {
        self.source
    }

    pub fn parent(&self, node: NodeId) -> Option<NodeId> {
        self.parents.get(&node).copied()
    }

    pub fn children(&self, node: NodeId) -> Vec<NodeId> {
        self.parents
            .iter()
            .filter(|(_, parent)| **parent == node)
            .map(|(child, _)| *child)
            .collect()
    }

    pub fn cost(&self, node: NodeId) -> Option<u32> {
        self.costs.get(&node).copied()
    }

    pub fn contains(&self, node: NodeId) -> bool {
        self.costs.contains_key(&node)
    }

    pub fn nodes(&self) -> Vec<NodeId> {
        self.costs.keys().copied().collect()
    }

    pub fn total_cost(&self) -> u32 {
        self.costs
            .values()
            .copied()
            .fold(0u32, |acc, cost| acc.saturating_add(cost))
    }

    pub fn is_forwarding_edge(&self, from: NodeId, to: NodeId) -> bool {
        self.parents.get(&to) == Some(&from)
    }

    pub fn path(&self, node: NodeId) -> Option<Vec<NodeId>> {
        if !self.costs.contains_key(&node) {
            return None;
        }
        let mut path = vec![node];
        let mut current = node;
        while current != self.source {
            let parent = self.parent(current)?;
            path.push(parent);
            current = parent;
        }
        path.reverse();
        Some(path)
    }
}
```

- [ ] **Paso 4: Ejecutar el test de árboles y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test route_tree
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 5 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 3**

```bash
git add core/src/routing/mod.rs core/src/routing/tree.rs core/tests/route_tree.rs
git commit -m "feat(routing): compute per-source shortest-path trees with hysteresis"
```

---

### Tarea 4: Caché de duplicados por fuente, stream y secuencia

**Archivos:**
- Modificar: `core/src/routing/mod.rs`
- Crear: `core/src/routing/duplicate.rs`
- Test: `core/tests/duplicate.rs`

**Interfaces:**
- Consume: `FrameHeader` de `jumpvoice_core::frame`; `NodeId` de `jumpvoice_core::ids`.
- Produce: `FrameKey { source: NodeId, stream: u32, seq: u64 }` con `FrameKey::new(NodeId, u32, u64)` y `FrameKey::from_header(&FrameHeader) -> FrameKey`; `DuplicateCache` con `with_capacity(usize)`, `accept(FrameKey) -> bool` (true si la clave es nueva y se inserta; false si ya estaba), `len() -> usize`.

- [ ] **Paso 1: Escribir los tests de duplicados que fallan**

Crear `core/tests/duplicate.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::frame::{FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::duplicate::{DuplicateCache, FrameKey};

fn key(stream: u32, seq: u64) -> FrameKey {
    FrameKey::new(NodeId::from_bytes([1; 16]), stream, seq)
}

#[test]
fn accepts_new_keys_and_rejects_duplicates() {
    let mut cache = DuplicateCache::with_capacity(8);
    assert!(cache.accept(key(1, 10)));
    assert!(!cache.accept(key(1, 10)));
    assert!(cache.accept(key(2, 10)));
    assert!(cache.accept(key(1, 11)));
}

#[test]
fn evicts_oldest_entry_at_capacity() {
    let mut cache = DuplicateCache::with_capacity(2);
    assert!(cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 2)));
    assert!(!cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 3)));
    assert!(!cache.accept(key(1, 2)));
    assert!(cache.accept(key(1, 1)));
    assert!(cache.accept(key(1, 2)));
}

#[test]
fn frame_key_is_derived_from_header_identity() {
    let header = FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        NodeId::from_bytes([2; 16]),
        5,
        99,
        4,
    );
    assert_eq!(
        FrameKey::from_header(&header),
        FrameKey::new(NodeId::from_bytes([2; 16]), 5, 99)
    );
}
```

- [ ] **Paso 2: Ejecutar el test de duplicados y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test duplicate`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::duplicate`.

- [ ] **Paso 3: Implementar la clave de frame y la caché FIFO acotada**

Modificar `core/src/routing/mod.rs`:

```rust
pub mod duplicate;
pub mod link_state;
pub mod metric;
pub mod tree;
```

Crear `core/src/routing/duplicate.rs`:

```rust
use std::collections::{HashSet, VecDeque};

use crate::frame::FrameHeader;
use crate::ids::NodeId;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct FrameKey {
    pub source: NodeId,
    pub stream: u32,
    pub seq: u64,
}

impl FrameKey {
    pub const fn new(source: NodeId, stream: u32, seq: u64) -> Self {
        Self {
            source,
            stream,
            seq,
        }
    }

    pub fn from_header(header: &FrameHeader) -> Self {
        Self {
            source: header.source,
            stream: header.stream,
            seq: header.seq,
        }
    }
}

#[derive(Debug)]
pub struct DuplicateCache {
    capacity: usize,
    order: VecDeque<FrameKey>,
    seen: HashSet<FrameKey>,
}

impl DuplicateCache {
    pub fn with_capacity(capacity: usize) -> Self {
        Self {
            capacity,
            order: VecDeque::new(),
            seen: HashSet::new(),
        }
    }

    pub fn accept(&mut self, key: FrameKey) -> bool {
        if self.seen.contains(&key) {
            return false;
        }
        if self.capacity == 0 {
            return false;
        }
        while self.order.len() >= self.capacity {
            if let Some(oldest) = self.order.pop_front() {
                self.seen.remove(&oldest);
            }
        }
        self.order.push_back(key);
        self.seen.insert(key);
        true
    }

    pub fn len(&self) -> usize {
        self.seen.len()
    }

    pub fn is_empty(&self) -> bool {
        self.seen.is_empty()
    }
}

impl Default for DuplicateCache {
    fn default() -> Self {
        Self::with_capacity(1024)
    }
}
```

- [ ] **Paso 4: Ejecutar el test de duplicados y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test duplicate
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 3 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 4**

```bash
git add core/src/routing/mod.rs core/src/routing/duplicate.rs core/tests/duplicate.rs
git commit -m "feat(routing): add bounded duplicate cache for mesh frames"
```

---

### Tarea 5: Router mesh, reenvío por árbol y decisiones sin bucles

**Archivos:**
- Modificar: `core/src/routing/mod.rs`
- Crear: `core/src/routing/router.rs`
- Test: `core/tests/router.rs`

**Interfaces:**
- Consume: `FrameHeader`, `FrameKind`; `NodeId`; `ApplyOutcome`, `LinkStateAdvertisement`, `TopologyView`; `MetricConfig`, `Transport`, `TransportCosts`; `HysteresisConfig`, `ShortestPathTree`; `DuplicateCache`, `FrameKey`.
- Produce: `DEFAULT_TTL: u8`; `DropReason::{TtlExpired, Duplicate, WrongNeighbor, Unreachable, Loop}`; `ForwardDecision::{Deliver { forward_ttl: u8, next_hops: Vec<NodeId> }, Drop(DropReason)}`; `RouterConfig { metric, hysteresis, duplicate_capacity }` con `Default`; `MeshRouter` con `new(NodeId, RouterConfig)`, `local() -> NodeId`, `topology() -> &TopologyView`, `tree(NodeId) -> Option<&ShortestPathTree>`, `apply_advertisement(LinkStateAdvertisement) -> ApplyOutcome`, `replace_topology(impl IntoIterator<Item = LinkStateAdvertisement>)`, `originate(&FrameHeader) -> Result<Vec<NodeId>, DropReason>`, `on_receive(NodeId, &FrameHeader) -> ForwardDecision`.

El router no toca el payload ni el AEAD: `on_receive` recibe la cabecera ya abierta/autenticada y el llamador reenvía el payload opaco a cada `next_hop` con el `forward_ttl` indicado. `originate` se usa en la fuente del frame; el TTL inicial lo fija el llamador (la simulación usa `DEFAULT_TTL`).

- [ ] **Paso 1: Escribir los tests del router que fallan**

Crear `core/tests/router.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::frame::{FrameHeader, FrameKind};
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::link_state::{
    ApplyOutcome, LinkAdvertisement, LinkStateAdvertisement,
};
use jumpvoice_core::routing::metric::{MetricConfig, Transport, TransportCosts};
use jumpvoice_core::routing::router::{DropReason, ForwardDecision, MeshRouter, RouterConfig};
use jumpvoice_core::routing::tree::HysteresisConfig;

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn header(source: NodeId, seq: u64, ttl: u8) -> FrameHeader {
    FrameHeader::new(
        FrameKind::Audio,
        GroupId::from_bytes([1; 16]),
        source,
        7,
        seq,
        ttl,
    )
}

fn advert(origin: NodeId, sequence: u64, links: Vec<(NodeId, u32)>) -> LinkStateAdvertisement {
    LinkStateAdvertisement::new(
        origin,
        sequence,
        links
            .into_iter()
            .map(|(peer, rtt_ms)| LinkAdvertisement::new(peer, Transport::WifiDirect, rtt_ms, 0))
            .collect(),
    )
}

fn chain_routers() -> (MeshRouter, MeshRouter, MeshRouter) {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut ra = MeshRouter::new(a, RouterConfig::default());
    let mut rb = MeshRouter::new(b, RouterConfig::default());
    let mut rc = MeshRouter::new(c, RouterConfig::default());
    let adverts = [
        advert(a, 1, vec![(b, 10)]),
        advert(b, 1, vec![(a, 10), (c, 10)]),
        advert(c, 1, vec![(b, 10)]),
    ];
    for advertisement in adverts {
        ra.apply_advertisement(advertisement.clone());
        rb.apply_advertisement(advertisement.clone());
        rc.apply_advertisement(advertisement);
    }
    (ra, rb, rc)
}

fn zero_metric() -> MetricConfig {
    MetricConfig {
        rtt_weight: 1,
        loss_weight: 0,
        hop_penalty: 0,
        transport_costs: TransportCosts {
            wifi_direct: 0,
            bluetooth: 0,
            internet: 0,
        },
        forced_transport: None,
    }
}

#[test]
fn forwards_to_children_and_delivers_at_leaf() {
    let (mut ra, mut rb, mut rc) = chain_routers();
    let frame = header(node(1), 1, 4);
    assert_eq!(ra.originate(&frame).unwrap(), vec![node(2)]);

    let decision = rb.on_receive(node(1), &frame);
    let ForwardDecision::Deliver {
        forward_ttl,
        next_hops,
    } = decision
    else {
        panic!("expected forward decision");
    };
    assert_eq!(forward_ttl, 3);
    assert_eq!(next_hops, vec![node(3)]);

    let mut forwarded = frame;
    forwarded.ttl = forward_ttl;
    assert_eq!(
        rc.on_receive(node(2), &forwarded),
        ForwardDecision::Deliver {
            forward_ttl: 2,
            next_hops: Vec::new(),
        }
    );

    assert_eq!(
        ra.originate(&header(node(2), 1, 4)),
        Err(DropReason::WrongNeighbor)
    );
}

#[test]
fn rejects_wrong_neighbor_and_loop_back_to_source() {
    let (mut ra, mut rb, _rc) = chain_routers();
    let frame = header(node(1), 1, 4);

    assert_eq!(
        rb.on_receive(node(3), &frame),
        ForwardDecision::Drop(DropReason::WrongNeighbor)
    );
    assert_eq!(
        ra.on_receive(node(2), &frame),
        ForwardDecision::Drop(DropReason::Loop)
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(3), 1, 4)),
        ForwardDecision::Drop(DropReason::WrongNeighbor)
    );
}

#[test]
fn drops_duplicate_frames_after_first_copy() {
    let (_ra, mut rb, _rc) = chain_routers();
    let frame = header(node(1), 1, 4);

    assert_eq!(
        rb.on_receive(node(1), &frame),
        ForwardDecision::Deliver {
            forward_ttl: 3,
            next_hops: vec![node(3)],
        }
    );
    assert_eq!(
        rb.on_receive(node(1), &frame),
        ForwardDecision::Drop(DropReason::Duplicate)
    );
}

#[test]
fn enforces_ttl_limits() {
    let (mut ra, mut rb, _rc) = chain_routers();

    assert_eq!(
        ra.originate(&header(node(1), 1, 0)),
        Err(DropReason::TtlExpired)
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(1), 2, 1)),
        ForwardDecision::Deliver {
            forward_ttl: 0,
            next_hops: Vec::new(),
        }
    );
    assert_eq!(
        rb.on_receive(node(1), &header(node(1), 3, 0)),
        ForwardDecision::Drop(DropReason::TtlExpired)
    );
}

#[test]
fn drops_frames_from_unknown_source() {
    let (_ra, mut rb, _rc) = chain_routers();
    assert_eq!(
        rb.on_receive(node(1), &header(node(9), 1, 4)),
        ForwardDecision::Drop(DropReason::Unreachable)
    );
}

#[test]
fn hysteresis_keeps_old_route_until_improvement_threshold() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut router = MeshRouter::new(
        a,
        RouterConfig {
            metric: zero_metric(),
            hysteresis: HysteresisConfig {
                min_improvement: 20,
            },
            duplicate_capacity: 16,
        },
    );
    let initial = [
        advert(a, 1, vec![(b, 10), (c, 30)]),
        advert(b, 1, vec![(c, 30)]),
        advert(c, 1, vec![]),
    ];
    for advertisement in initial {
        router.apply_advertisement(advertisement);
    }
    assert_eq!(router.tree(a).unwrap().parent(c), Some(a));

    assert_eq!(
        router.apply_advertisement(advert(b, 2, vec![(c, 1)])),
        ApplyOutcome::Installed {
            previous_sequence: Some(1),
        }
    );
    assert_eq!(router.tree(a).unwrap().parent(c), Some(a));
    assert_eq!(router.tree(a).unwrap().cost(c), Some(30));

    router.apply_advertisement(advert(b, 3, vec![(c, 0)]));
    assert_eq!(router.tree(a).unwrap().parent(c), Some(b));
    assert_eq!(router.tree(a).unwrap().cost(c), Some(10));
}
```

- [ ] **Paso 2: Ejecutar el test del router y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test router`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::router`.

- [ ] **Paso 3: Implementar el router y sus decisiones de reenvío**

Modificar `core/src/routing/mod.rs`:

```rust
pub mod duplicate;
pub mod link_state;
pub mod metric;
pub mod router;
pub mod tree;
```

Crear `core/src/routing/router.rs`:

```rust
use std::collections::BTreeMap;

use crate::frame::FrameHeader;
use crate::ids::NodeId;
use crate::routing::duplicate::{DuplicateCache, FrameKey};
use crate::routing::link_state::{ApplyOutcome, LinkStateAdvertisement, TopologyView};
use crate::routing::metric::MetricConfig;
use crate::routing::tree::{HysteresisConfig, ShortestPathTree};

pub const DEFAULT_TTL: u8 = 8;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DropReason {
    TtlExpired,
    Duplicate,
    WrongNeighbor,
    Unreachable,
    Loop,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ForwardDecision {
    Deliver { forward_ttl: u8, next_hops: Vec<NodeId> },
    Drop(DropReason),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RouterConfig {
    pub metric: MetricConfig,
    pub hysteresis: HysteresisConfig,
    pub duplicate_capacity: usize,
}

impl Default for RouterConfig {
    fn default() -> Self {
        Self {
            metric: MetricConfig::default(),
            hysteresis: HysteresisConfig::default(),
            duplicate_capacity: 1024,
        }
    }
}

#[derive(Debug)]
pub struct MeshRouter {
    local: NodeId,
    config: RouterConfig,
    topology: TopologyView,
    trees: BTreeMap<NodeId, ShortestPathTree>,
    duplicates: DuplicateCache,
}

impl MeshRouter {
    pub fn new(local: NodeId, config: RouterConfig) -> Self {
        Self {
            local,
            config,
            topology: TopologyView::new(),
            trees: BTreeMap::new(),
            duplicates: DuplicateCache::with_capacity(config.duplicate_capacity),
        }
    }

    pub fn local(&self) -> NodeId {
        self.local
    }

    pub fn topology(&self) -> &TopologyView {
        &self.topology
    }

    pub fn tree(&self, source: NodeId) -> Option<&ShortestPathTree> {
        self.trees.get(&source)
    }

    pub fn apply_advertisement(
        &mut self,
        advertisement: LinkStateAdvertisement,
    ) -> ApplyOutcome {
        let outcome = self.topology.apply(advertisement);
        if matches!(outcome, ApplyOutcome::Installed { .. }) {
            self.recompute_trees();
        }
        outcome
    }

    pub fn replace_topology(
        &mut self,
        advertisements: impl IntoIterator<Item = LinkStateAdvertisement>,
    ) {
        self.topology = TopologyView::new();
        for advertisement in advertisements {
            self.topology.apply(advertisement);
        }
        self.recompute_trees();
    }

    fn recompute_trees(&mut self) {
        let sources = self.topology.nodes();
        let mut next_trees = BTreeMap::new();
        for source in sources {
            let previous = self.trees.get(&source);
            let tree = ShortestPathTree::compute(
                source,
                &self.topology,
                &self.config.metric,
                previous,
                &self.config.hysteresis,
            );
            next_trees.insert(source, tree);
        }
        self.trees = next_trees;
    }

    pub fn originate(&mut self, header: &FrameHeader) -> Result<Vec<NodeId>, DropReason> {
        if header.source != self.local {
            return Err(DropReason::WrongNeighbor);
        }
        if header.ttl == 0 {
            return Err(DropReason::TtlExpired);
        }
        let tree = self
            .trees
            .get(&header.source)
            .ok_or(DropReason::Unreachable)?;
        Ok(tree.children(self.local))
    }

    pub fn on_receive(&mut self, incoming: NodeId, header: &FrameHeader) -> ForwardDecision {
        if header.source == self.local {
            return ForwardDecision::Drop(DropReason::Loop);
        }
        if header.ttl == 0 {
            return ForwardDecision::Drop(DropReason::TtlExpired);
        }
        let Some(tree) = self.trees.get(&header.source) else {
            return ForwardDecision::Drop(DropReason::Unreachable);
        };
        if !tree.contains(self.local) {
            return ForwardDecision::Drop(DropReason::Unreachable);
        }
        if tree.parent(self.local) != Some(incoming) {
            return ForwardDecision::Drop(DropReason::WrongNeighbor);
        }
        let next_hops = if header.ttl <= 1 {
            Vec::new()
        } else {
            tree.children(self.local)
        };
        let key = FrameKey::from_header(header);
        if !self.duplicates.accept(key) {
            return ForwardDecision::Drop(DropReason::Duplicate);
        }
        ForwardDecision::Deliver {
            forward_ttl: header.ttl.saturating_sub(1),
            next_hops,
        }
    }
}
```

- [ ] **Paso 4: Ejecutar el test del router y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test router
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 6 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 5**

```bash
git add core/src/routing/mod.rs core/src/routing/router.rs core/tests/router.rs
git commit -m "feat(routing): add loop-free mesh forwarding router"
```

---

### Tarea 6: Backoff exponencial e interfaces de reconexión

**Archivos:**
- Modificar: `core/src/routing/mod.rs`
- Crear: `core/src/routing/backoff.rs`
- Test: `core/tests/backoff.rs`

**Interfaces:**
- Consume: `std::time::Duration` (sin transportes reales).
- Produce: `BackoffConfig { initial: Duration, max: Duration, multiplier: u32 }` con `Default`; `ReconnectBackoff` con `new(BackoffConfig)`, `active() -> bool`, `next_delay() -> Duration`, `on_disconnect() -> Option<Duration>`, `on_connected()`, `end_session()`. `on_disconnect` devuelve la demora actual y avanza el backoff; devuelve `None` si la sesión fue terminada con `end_session`. `on_connected` reinicia la demora; `end_session` marca inactivo para que no se programen nuevos reintentos.

- [ ] **Paso 1: Escribir los tests de backoff que fallan**

Crear `core/tests/backoff.rs`:

```rust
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
```

- [ ] **Paso 2: Ejecutar el test de backoff y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test backoff`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::routing::backoff`.

- [ ] **Paso 3: Implementar backoff y ciclo de sesión**

Modificar `core/src/routing/mod.rs`:

```rust
pub mod backoff;
pub mod duplicate;
pub mod link_state;
pub mod metric;
pub mod router;
pub mod tree;
```

Crear `core/src/routing/backoff.rs`:

```rust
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
```

- [ ] **Paso 4: Ejecutar el test de backoff y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test backoff
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 3 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 6**

```bash
git add core/src/routing/mod.rs core/src/routing/backoff.rs core/tests/backoff.rs
git commit -m "feat(routing): add exponential reconnect backoff"
```

---

### Tarea 7: Red virtual determinista, particiones, cambios de topología y multi‑salto forzado

**Archivos:**
- Modificar: `core/src/lib.rs`
- Crear: `core/src/sim.rs`
- Test: `core/tests/sim.rs`

**Interfaces:**
- Consume: `FrameHeader`, `FrameKind`; `GroupId`, `NodeId`; `Transport`; `DropReason`, `ForwardDecision`, `MeshRouter`, `RouterConfig`, `DEFAULT_TTL`; `LinkStateAdvertisement`, `LinkAdvertisement`.
- Produce: `LinkProfile { transport, latency_ms, loss_permille, duplicate_permille, reorder_permille, reorder_extra_ms }` con `new(Transport, u32)`, `with_loss(u16)`, `with_duplication(u16)`, `with_reordering(u16, u32)`; `DeliveredFrame { at_ms, node, from, header, payload }`; `DroppedFrame { at_ms, node, from, reason }`; `SimError::{UnknownNode, LinkExists, UnknownLink, InvalidProfile, Unroutable}`; `VirtualNetwork` con `new(GroupId, u64, RouterConfig)`, `add_node(NodeId)`, `add_link(NodeId, NodeId, LinkProfile) -> Result<(), SimError>`, `remove_link(NodeId, NodeId) -> Result<(), SimError>`, `set_link_up(NodeId, NodeId, bool) -> Result<(), SimError>`, `partition(&[NodeId], &[NodeId])`, `send_audio(NodeId, u32, u64, &[u8]) -> Result<(), SimError>`, `run_until(u64)`, `now_ms() -> u64`, `path(NodeId, NodeId) -> Option<Vec<NodeId>>`, `delivered() -> &[DeliveredFrame]`, `drops() -> &[DroppedFrame]`, `transmissions() -> u64`.

La red virtual aplica el plano de control de forma síncrona: cada mutación de topología incrementa la secuencia local de cada nodo, arma su `LinkStateAdvertisement` a partir de los enlaces activos y lo aplica a los routers de su componente conectado con `replace_topology`. Los paquetes de audio sí atraviesan los enlaces virtuales con latencia, pérdida, duplicación y reordenación deterministas; la pérdida de enlace descarta paquetes antes de programar la entrega. No hay sockets, tiempo real ni cifrado real en la simulación.

- [ ] **Paso 1: Escribir los tests de simulación que fallan**

Crear `core/tests/sim.rs`:

```rust
#![forbid(unsafe_code)]

use jumpvoice_core::frame::FrameKind;
use jumpvoice_core::ids::{GroupId, NodeId};
use jumpvoice_core::routing::metric::Transport;
use jumpvoice_core::routing::router::{DropReason, RouterConfig};
use jumpvoice_core::sim::{LinkProfile, VirtualNetwork};

fn node(n: u8) -> NodeId {
    NodeId::from_bytes([n; 16])
}

fn group() -> GroupId {
    GroupId::from_bytes([1; 16])
}

fn wifi(latency_ms: u32) -> LinkProfile {
    LinkProfile::new(Transport::WifiDirect, latency_ms)
}

#[test]
fn forced_chain_delivers_multi_hop_with_latency() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 1, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_node(c);
    net.add_link(a, b, wifi(10)).unwrap();
    net.add_link(b, c, wifi(15)).unwrap();

    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    assert_eq!(net.path(c, a), Some(vec![c, b, a]));

    net.send_audio(a, 7, 1, b"opus-frame").unwrap();
    net.run_until(9);
    assert!(net.delivered().is_empty());

    net.run_until(10);
    assert_eq!(net.delivered().len(), 1);
    assert_eq!((net.delivered()[0].node, net.delivered()[0].at_ms), (b, 10));

    net.run_until(24);
    assert_eq!(net.delivered().len(), 1);

    net.run_until(25);
    let delivered = net.delivered();
    assert_eq!(delivered.len(), 2);
    assert_eq!(
        (delivered[1].node, delivered[1].from, delivered[1].at_ms),
        (c, b, 25)
    );
    assert_eq!(delivered[1].header.kind, FrameKind::Audio);
    assert_eq!(delivered[1].header.source, a);
    assert_eq!(delivered[1].header.seq, 1);
    assert_eq!(delivered[1].payload, b"opus-frame".to_vec());
    assert!(net.drops().is_empty());
    assert_eq!(net.transmissions(), 2);
}

#[test]
fn duplicate_cache_prevents_duplicate_deliveries() {
    let (a, b) = (node(1), node(2));
    let mut net = VirtualNetwork::new(group(), 2, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_link(a, b, wifi(5).with_duplication(1000))
        .unwrap();

    for seq in 0..3 {
        net.send_audio(a, 9, seq, b"audio").unwrap();
    }
    net.run_until(100);

    assert_eq!(net.delivered().len(), 3);
    let seqs: Vec<u64> = net
        .delivered()
        .iter()
        .map(|frame| frame.header.seq)
        .collect();
    assert_eq!(seqs, vec![0, 1, 2]);
    assert_eq!(net.drops().len(), 3);
    assert!(net
        .drops()
        .iter()
        .all(|frame| frame.reason == DropReason::Duplicate));
}

#[test]
fn reordering_is_seeded_and_changes_arrival_order() {
    fn run(seed: u64) -> Vec<(u64, u64)> {
        let (a, b) = (node(1), node(2));
        let mut net = VirtualNetwork::new(group(), seed, RouterConfig::default());
        net.add_node(a);
        net.add_node(b);
        net.add_link(a, b, wifi(5).with_reordering(1000, 50))
            .unwrap();
        for seq in 0..16 {
            net.send_audio(a, 3, seq, b"x").unwrap();
        }
        net.run_until(1000);
        net.delivered()
            .iter()
            .map(|frame| (frame.header.seq, frame.at_ms))
            .collect()
    }

    let first = run(7654321);
    assert_eq!(first.len(), 16);
    assert_eq!(run(7654321), first);
    assert!(
        first.windows(2).any(|pair| pair[0].0 > pair[1].0),
        "expected reordered arrivals, got {first:?}"
    );
}

#[test]
fn total_loss_drops_packets_without_router_drops() {
    let (a, b) = (node(1), node(6));
    let mut net = VirtualNetwork::new(group(), 3, RouterConfig::default());
    net.add_node(a);
    net.add_node(b);
    net.add_link(a, b, wifi(5).with_loss(1000)).unwrap();

    net.send_audio(a, 1, 1, b"audio").unwrap();
    net.run_until(100);

    assert!(net.delivered().is_empty());
    assert!(net.drops().is_empty());
}

#[test]
fn partition_removes_routes_and_healing_restores_them() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 4, RouterConfig::default());
    for n in [a, b, c] {
        net.add_node(n);
    }
    net.add_link(a, b, wifi(5)).unwrap();
    net.add_link(b, c, wifi(5)).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));

    net.send_audio(a, 1, 1, b"one").unwrap();
    net.run_until(100);
    assert_eq!(net.delivered().iter().filter(|f| f.node == c).count(), 1);

    net.partition(&[a, b], &[c]);
    assert_eq!(net.path(a, c), None);
    net.send_audio(a, 1, 2, b"two").unwrap();
    net.run_until(150);
    assert_eq!(net.delivered().iter().filter(|f| f.node == c).count(), 1);

    net.set_link_up(b, c, true).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    net.send_audio(a, 1, 3, b"three").unwrap();
    net.run_until(200);
    let at_c: Vec<u64> = net
        .delivered()
        .iter()
        .filter(|frame| frame.node == c)
        .map(|frame| frame.header.seq)
        .collect();
    assert_eq!(at_c, vec![1, 3]);
}

#[test]
fn topology_change_reroutes_from_direct_to_chain() {
    let (a, b, c) = (node(1), node(2), node(3));
    let mut net = VirtualNetwork::new(group(), 5, RouterConfig::default());
    for n in [a, b, c] {
        net.add_node(n);
    }
    net.add_link(a, b, wifi(10)).unwrap();
    net.add_link(b, c, wifi(10)).unwrap();
    net.add_link(a, c, wifi(10)).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, c]));

    net.set_link_up(a, c, false).unwrap();
    assert_eq!(net.path(a, c), Some(vec![a, b, c]));
    net.send_audio(a, 2, 1, b"rerouted").unwrap();
    net.run_until(100);

    let delivered = net.delivered();
    assert_eq!(delivered.len(), 2);
    assert_eq!(delivered[0].node, b);
    assert_eq!(delivered[1].node, c);
    assert_eq!(delivered[1].at_ms, 20);
    assert!(net.drops().is_empty());
}
```

- [ ] **Paso 2: Ejecutar el test de simulación y verificar que falla**

Ejecutar: `cargo test -p jumpvoice-core --test sim`

Esperado: FALLA al compilar con `unresolved import jumpvoice_core::sim`.

- [ ] **Paso 3: Implementar la red virtual determinista y el planificador**

Modificar `core/src/lib.rs`:

```rust
#![forbid(unsafe_code)]
#![deny(clippy::mem_forget)]

pub mod frame;
pub mod handshake;
pub mod ids;
pub mod invite;
pub mod routing;
pub mod sim;

pub const PROTOCOL_VERSION: u8 = 1;
```

Crear `core/src/sim.rs`:

```rust
use std::cmp::{Ordering, Reverse};
use std::collections::{BTreeMap, BTreeSet, BinaryHeap};

use crate::frame::{FrameHeader, FrameKind};
use crate::ids::{GroupId, NodeId};
use crate::routing::link_state::{LinkAdvertisement, LinkStateAdvertisement};
use crate::routing::metric::Transport;
use crate::routing::router::{
    DropReason, ForwardDecision, MeshRouter, RouterConfig, DEFAULT_TTL,
};

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum SimError {
    #[error("unknown node")]
    UnknownNode,
    #[error("link already exists")]
    LinkExists,
    #[error("unknown link")]
    UnknownLink,
    #[error("invalid link profile")]
    InvalidProfile,
    #[error("source has no route")]
    Unroutable,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LinkProfile {
    pub transport: Transport,
    pub latency_ms: u32,
    pub loss_permille: u16,
    pub duplicate_permille: u16,
    pub reorder_permille: u16,
    pub reorder_extra_ms: u32,
}

impl LinkProfile {
    pub const fn new(transport: Transport, latency_ms: u32) -> Self {
        Self {
            transport,
            latency_ms,
            loss_permille: 0,
            duplicate_permille: 0,
            reorder_permille: 0,
            reorder_extra_ms: 0,
        }
    }

    pub const fn with_loss(mut self, loss_permille: u16) -> Self {
        self.loss_permille = loss_permille;
        self
    }

    pub const fn with_duplication(mut self, duplicate_permille: u16) -> Self {
        self.duplicate_permille = duplicate_permille;
        self
    }

    pub const fn with_reordering(mut self, reorder_permille: u16, extra_ms: u32) -> Self {
        self.reorder_permille = reorder_permille;
        self.reorder_extra_ms = extra_ms;
        self
    }

    fn validate(&self) -> Result<(), SimError> {
        if self.loss_permille > 1000
            || self.duplicate_permille > 1000
            || self.reorder_permille > 1000
        {
            Err(SimError::InvalidProfile)
        } else {
            Ok(())
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeliveredFrame {
    pub at_ms: u64,
    pub node: NodeId,
    pub from: NodeId,
    pub header: FrameHeader,
    pub payload: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DroppedFrame {
    pub at_ms: u64,
    pub node: NodeId,
    pub from: NodeId,
    pub reason: DropReason,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
struct LinkKey(NodeId, NodeId);

impl LinkKey {
    fn new(a: NodeId, b: NodeId) -> Self {
        if a <= b {
            Self(a, b)
        } else {
            Self(b, a)
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct VirtualLink {
    profile: LinkProfile,
    up: bool,
}

#[derive(Clone, Debug)]
struct ScheduledDelivery {
    at_ms: u64,
    order: u64,
    from: NodeId,
    to: NodeId,
    header: FrameHeader,
    payload: Vec<u8>,
}

impl PartialEq for ScheduledDelivery {
    fn eq(&self, other: &Self) -> bool {
        self.at_ms == other.at_ms && self.order == other.order
    }
}

impl Eq for ScheduledDelivery {}

impl Ord for ScheduledDelivery {
    fn cmp(&self, other: &Self) -> Ordering {
        self.at_ms
            .cmp(&other.at_ms)
            .then(self.order.cmp(&other.order))
    }
}

impl PartialOrd for ScheduledDelivery {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Clone, Debug)]
struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn chance(&mut self, permille: u16) -> bool {
        if permille == 0 {
            return false;
        }
        self.next_u64() % 1000 < u64::from(permille)
    }

    fn extra_delay(&mut self, max_ms: u32) -> u32 {
        if max_ms == 0 {
            0
        } else {
            (self.next_u64() % (u64::from(max_ms) + 1)) as u32
        }
    }
}

#[derive(Debug)]
pub struct VirtualNetwork {
    group_id: GroupId,
    now_ms: u64,
    rng: SplitMix64,
    config: RouterConfig,
    routers: BTreeMap<NodeId, MeshRouter>,
    local_sequences: BTreeMap<NodeId, u64>,
    links: BTreeMap<LinkKey, VirtualLink>,
    queue: BinaryHeap<Reverse<ScheduledDelivery>>,
    next_order: u64,
    delivered: Vec<DeliveredFrame>,
    drops: Vec<DroppedFrame>,
    transmissions: u64,
}

impl VirtualNetwork {
    pub fn new(group_id: GroupId, seed: u64, config: RouterConfig) -> Self {
        Self {
            group_id,
            now_ms: 0,
            rng: SplitMix64::new(seed),
            config,
            routers: BTreeMap::new(),
            local_sequences: BTreeMap::new(),
            links: BTreeMap::new(),
            queue: BinaryHeap::new(),
            next_order: 0,
            delivered: Vec::new(),
            drops: Vec::new(),
            transmissions: 0,
        }
    }

    pub fn add_node(&mut self, node: NodeId) {
        if self.routers.contains_key(&node) {
            return;
        }
        let config = self.config;
        self.routers.insert(node, MeshRouter::new(node, config));
        self.local_sequences.insert(node, 0);
        self.sync_control_plane();
    }

    pub fn add_link(
        &mut self,
        a: NodeId,
        b: NodeId,
        profile: LinkProfile,
    ) -> Result<(), SimError> {
        if a == b {
            return Err(SimError::InvalidProfile);
        }
        self.ensure_node(a)?;
        self.ensure_node(b)?;
        profile.validate()?;
        let key = LinkKey::new(a, b);
        if self.links.contains_key(&key) {
            return Err(SimError::LinkExists);
        }
        self.links.insert(
            key,
            VirtualLink {
                profile,
                up: true,
            },
        );
        self.sync_control_plane();
        Ok(())
    }

    pub fn remove_link(&mut self, a: NodeId, b: NodeId) -> Result<(), SimError> {
        if self.links.remove(&LinkKey::new(a, b)).is_none() {
            return Err(SimError::UnknownLink);
        }
        self.sync_control_plane();
        Ok(())
    }

    pub fn set_link_up(&mut self, a: NodeId, b: NodeId, up: bool) -> Result<(), SimError> {
        let key = LinkKey::new(a, b);
        {
            let link = self.links.get_mut(&key).ok_or(SimError::UnknownLink)?;
            link.up = up;
        }
        self.sync_control_plane();
        Ok(())
    }

    pub fn partition(&mut self, side_a: &[NodeId], side_b: &[NodeId]) {
        for (key, link) in self.links.iter_mut() {
            if (side_a.contains(&key.0) && side_b.contains(&key.1))
                || (side_a.contains(&key.1) && side_b.contains(&key.0))
            {
                link.up = false;
            }
        }
        self.sync_control_plane();
    }

    pub fn send_audio(
        &mut self,
        source: NodeId,
        stream: u32,
        seq: u64,
        payload: &[u8],
    ) -> Result<(), SimError> {
        let header = FrameHeader::new(
            FrameKind::Audio,
            self.group_id,
            source,
            stream,
            seq,
            DEFAULT_TTL,
        );
        let next_hops = {
            let router = self
                .routers
                .get_mut(&source)
                .ok_or(SimError::UnknownNode)?;
            router
                .originate(&header)
                .map_err(|_| SimError::Unroutable)?
        };
        for hop in next_hops {
            self.transmit(source, hop, header, payload);
        }
        Ok(())
    }

    pub fn run_until(&mut self, deadline_ms: u64) {
        loop {
            let next_at = match self.queue.peek() {
                Some(entry) => entry.0.at_ms,
                None => break,
            };
            if next_at > deadline_ms {
                break;
            }
            let delivery = self.queue.pop().expect("peeked").0;
            self.now_ms = delivery.at_ms;
            self.process_delivery(delivery);
        }
        self.now_ms = self.now_ms.max(deadline_ms);
    }

    pub fn now_ms(&self) -> u64 {
        self.now_ms
    }

    pub fn path(&self, source: NodeId, destination: NodeId) -> Option<Vec<NodeId>> {
        let router = self.routers.get(&destination)?;
        router.tree(source)?.path(destination)
    }

    pub fn delivered(&self) -> &[DeliveredFrame] {
        &self.delivered
    }

    pub fn drops(&self) -> &[DroppedFrame] {
        &self.drops
    }

    pub fn transmissions(&self) -> u64 {
        self.transmissions
    }

    fn ensure_node(&self, node: NodeId) -> Result<(), SimError> {
        if self.routers.contains_key(&node) {
            Ok(())
        } else {
            Err(SimError::UnknownNode)
        }
    }

    fn sync_control_plane(&mut self) {
        let nodes: Vec<NodeId> = self.routers.keys().copied().collect();
        for node in &nodes {
            if let Some(sequence) = self.local_sequences.get_mut(node) {
                *sequence = sequence.saturating_add(1);
            }
        }

        let mut adverts: BTreeMap<NodeId, LinkStateAdvertisement> = BTreeMap::new();
        for node in &nodes {
            let mut links = Vec::new();
            for (key, link) in &self.links {
                if !link.up {
                    continue;
                }
                let peer = if key.0 == *node {
                    Some(key.1)
                } else if key.1 == *node {
                    Some(key.0)
                } else {
                    None
                };
                if let Some(peer) = peer {
                    links.push(LinkAdvertisement::new(
                        peer,
                        link.profile.transport,
                        link.profile.latency_ms,
                        link.profile.loss_permille,
                    ));
                }
            }
            links.sort_by_key(|link| link.peer);
            let sequence = self.local_sequences.get(node).copied().unwrap_or(0);
            adverts.insert(
                *node,
                LinkStateAdvertisement::new(*node, sequence, links),
            );
        }

        let mut updates = Vec::new();
        for node in &nodes {
            let component = self.component_of(*node);
            let component_adverts = component
                .iter()
                .filter_map(|origin| adverts.get(origin).cloned())
                .collect::<Vec<_>>();
            updates.push((*node, component_adverts));
        }
        for (node, component_adverts) in updates {
            if let Some(router) = self.routers.get_mut(&node) {
                router.replace_topology(component_adverts);
            }
        }
    }

    fn component_of(&self, start: NodeId) -> Vec<NodeId> {
        let mut seen = BTreeSet::new();
        let mut stack = vec![start];
        while let Some(node) = stack.pop() {
            if !seen.insert(node) {
                continue;
            }
            for (key, link) in &self.links {
                if !link.up {
                    continue;
                }
                let peer = if key.0 == node {
                    Some(key.1)
                } else if key.1 == node {
                    Some(key.0)
                } else {
                    None
                };
                if let Some(peer) = peer {
                    if !seen.contains(&peer) {
                        stack.push(peer);
                    }
                }
            }
        }
        seen.into_iter().collect()
    }

    fn transmit(
        &mut self,
        from: NodeId,
        to: NodeId,
        header: FrameHeader,
        payload: &[u8],
    ) {
        let Some(link) = self.links.get(&LinkKey::new(from, to)).copied() else {
            return;
        };
        if !link.up {
            return;
        }
        let profile = link.profile;
        if self.rng.chance(profile.loss_permille) {
            return;
        }
        let mut reorder_delay = 0u32;
        if self.rng.chance(profile.reorder_permille) {
            reorder_delay = self.rng.extra_delay(profile.reorder_extra_ms);
        }
        self.schedule_delivery(
            from,
            to,
            header,
            payload,
            u64::from(profile.latency_ms) + u64::from(reorder_delay),
        );
        if self.rng.chance(profile.duplicate_permille) {
            let mut duplicate_delay = 0u32;
            if self.rng.chance(profile.reorder_permille) {
                duplicate_delay = self.rng.extra_delay(profile.reorder_extra_ms);
            }
            self.schedule_delivery(
                from,
                to,
                header,
                payload,
                u64::from(profile.latency_ms) + u64::from(duplicate_delay),
            );
        }
    }

    fn schedule_delivery(
        &mut self,
        from: NodeId,
        to: NodeId,
        header: FrameHeader,
        payload: &[u8],
        delay_ms: u64,
    ) {
        let order = self.next_order;
        self.next_order = self.next_order.wrapping_add(1);
        let at_ms = self.now_ms.saturating_add(delay_ms);
        self.queue.push(Reverse(ScheduledDelivery {
            at_ms,
            order,
            from,
            to,
            header,
            payload: payload.to_vec(),
        }));
        self.transmissions = self.transmissions.saturating_add(1);
    }

    fn process_delivery(&mut self, delivery: ScheduledDelivery) {
        let ScheduledDelivery {
            at_ms,
            from,
            to,
            header,
            payload,
        } = delivery;
        let decision = match self.routers.get_mut(&to) {
            Some(router) => router.on_receive(from, &header),
            None => return,
        };
        match decision {
            ForwardDecision::Deliver {
                forward_ttl,
                next_hops,
            } => {
                self.delivered.push(DeliveredFrame {
                    at_ms,
                    node: to,
                    from,
                    header,
                    payload: payload.clone(),
                });
                if !next_hops.is_empty() {
                    let mut forwarded = header;
                    forwarded.ttl = forward_ttl;
                    for hop in next_hops {
                        self.transmit(to, hop, forwarded, &payload);
                    }
                }
            }
            ForwardDecision::Drop(reason) => {
                self.drops.push(DroppedFrame {
                    at_ms,
                    node: to,
                    from,
                    reason,
                });
            }
        }
    }
}
```

- [ ] **Paso 4: Ejecutar el test de simulación y el lint**

Ejecutar:

```bash
cargo fmt --all
cargo test -p jumpvoice-core --test sim
cargo clippy --workspace --all-targets -- -D warnings
```

Esperado: `test result: ok. 6 passed; 0 failed; 0 ignored`; Clippy termina con código 0.

- [ ] **Paso 5: Commit de la Tarea 7**

```bash
git add core/src/lib.rs core/src/sim.rs core/tests/sim.rs
git commit -m "feat(sim): add deterministic virtual mesh network for routing tests"
```

---

## Verificación final

Ejecutar desde la raíz del repositorio:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests; then
  echo "FAIL: forbidden API found"
  exit 1
else
  echo "PASS: no forbidden APIs"
fi
```

Esperado: formato y Clippy terminan con código 0; `cargo test --workspace` pasa los 17 tests existentes del Plan 1 más los 31 tests nuevos (48 tests en total), con `test result: ok` por binario; el chequeo de APIs prohibidas imprime `PASS: no forbidden APIs`.

## Criterios de aceptación

- `cargo test -p jumpvoice-core --test metric`, `link_state`, `route_tree`, `duplicate`, `router`, `backoff` y `sim` pasan con 4, 4, 5, 3, 6, 3 y 6 tests respectivamente.
- Los anuncios link‑state con secuencia creciente actualizan la topología; las secuencias viejas o repetidas no la modifican.
- La métrica ponderada combina EWMA de RTT, EWMA de pérdida, coste de transporte y penalización por salto, y el override de transporte excluye los demás enlaces.
- Cada fuente tiene un árbol de caminos mínimos propio; el reenvío sigue solo aristas padre→hijo, descarta frames de vecinos incorrectos, bucles, TTL agotado y duplicados, y un nodo nunca reenvía de vuelta al padre.
- La histéresis mantiene el árbol previo ante mejoras menores al umbral y cambia de inmediato cuando un enlace del árbol previo desaparece.
- `ReconnectBackoff` produce demoras exponenciales con techo máximo, se reinicia al conectarse y no programa reintentos después de `end_session`.
- La red virtual determinista demuestra cadena forzada A→B→C con latencia, descarte por pérdida total, duplicación absorbida por la caché, reordenación reproducible con semilla, partición con recuperación al sanar el enlace y reruteo por caída de un enlace directo, sin bucles ni entregas duplicadas.

## Cobertura del plan

Este plan cubre el routing link‑state, la métrica EWMA configurable, los árboles de caminos mínimos por fuente, el reenvío sin bucles con caché de duplicados, la histéresis de rutas, las interfaces de backoff de reconexión y la red virtual determinista del spec. No implementa transportes Wi‑Fi Direct/BLE/`str0m`, audio, Android ni UI; esos requisitos quedan asignados a los Planes 4–7.
