# JumpVoice — Mesh Intercom Design

- **Date:** 2026-12-20
- **Status:** Approved for implementation planning
- **Owner:** Agustin Gigena
- **Target repository:** `Agustin-Gigena/JumpVoice`
- **Primary repository language:** English
- **Documentation languages:** English (authoritative) and Spanish

## 1. Summary

JumpVoice is an Android app for full-duplex group voice intercom over a multi-hop mesh. Nodes connect over Wi-Fi Direct, Bluetooth LE L2CAP, and serverless peer-to-peer internet links. Version 1 targets Android 10+ (API 29+) and groups of 2–4 nodes. iOS is a future target that will share the Rust core.

The app is free and ad-supported. A one-time US$5 in-app purchase removes advertising. Donations are optional. The repository is public and source-available: anyone may read the code and use the official APK, but may not reuse, modify, or redistribute the code or publish a separate build.

## 2. Goals and non-goals

### Goals

- Full-duplex, low-latency group voice with real multi-hop forwarding between nodes.
- Automatic transport selection across Wi-Fi Direct, Bluetooth LE L2CAP, and internet P2P, with a user-defined preference order and per-session override.
- Bluetooth-connected intercom as both an automatic session trigger and the audio input/output device (HFP/SCO).
- Deep but well-organized audio customization: separate microphone and playback chains, presets, manual device buffer, explicit quality-latency trade-off.
- Group access protected by an invite key and end-to-end encryption, with no accounts and no application backend.
- A portable Rust core shared between Android and a future iOS app.
- Zero `unsafe` code and no memory-management escape hatches in project-owned code.
- Minimal advertising, a simple premium purchase, optional donations, and a clear source-available license policy.
- Bilingual documentation (English and Spanish), with English as the primary repository language.

### Non-goals for v1

- iOS implementation (the architecture must preserve portability, but v1 ships Android only).
- Text chat, file transfer, location sharing, or other non-audio traffic.
- TURN relay or any application-operated server for media or signaling.
- User accounts, cloud storage, or server-side contact discovery.
- Pitch-shifting, reverb, or other voice-changing effects.
- Certified support for more than four nodes; the protocol must not be hard-coded to four, but only 2–4 nodes are validated in v1.
- Multiple simultaneously active groups on one device.
- Handsfree speakerphone without echo cancellation; full-duplex intercom assumes a headset or Bluetooth intercom.

## 3. Key decisions

| Area | Decision |
|---|---|
| Android app | Kotlin, Jetpack Compose, Android 10+ (minSdk 29), foreground service for active sessions and optional auto-start. |
| Shared core | Rust, exposed to Kotlin through UniFFI; generated bindings isolated in a separate crate. Future iOS uses SwiftUI and the same core. |
| Audio I/O | `cpal` safe Rust API over AAudio (Android) and CoreAudio (iOS), with internal processing at 48 kHz. |
| Codec | Opus through a safe Rust wrapper, 20 ms frames, mono. |
| Noise suppression | `nnnoiseless` (pure Rust RNNoise implementation), optional, 10 ms frames at 48 kHz. |
| Internet P2P | Rust `str0m` WebRTC stack (SDP, ICE, DTLS, SCTP data channels), plus project-owned UDP sockets, public STUN candidate gathering, and manual signaling. No TURN. |
| Local transports | Wi-Fi Direct for high bandwidth; Bluetooth LE L2CAP CoC for discovery and low-power links. |
| Group crypto | Shared 32-byte group key delivered in the invite; HMAC-SHA256 handshake; ChaCha20-Poly1305 AEAD for group frames; HKDF-SHA256 per-link key derivation. |
| Auto-start | Per-Bluetooth-device trigger with two user-selectable modes: persistent foreground service (hands-free) or notification confirmation (default). |
| Ads and premium | One compact banner on the idle Home screen; no ads during sessions or onboarding. US$5 non-consumable Google Play Billing product removes all ads. |
| License | Source-available, custom view-and-use-official-APK license; legal review required before public release. |

## 4. Architecture

### 4.1 Components and boundaries

1. **Rust core (`core/`)** — portable, platform-agnostic logic:
   - group protocol and session state;
   - handshake, key derivation, AEAD framing, replay protection;
   - link-state routing, forwarding, duplicate suppression;
   - jitter buffers, mixing, DSP chains, Opus encode/decode;
   - audio engine I/O through `cpal`;
   - internet P2P transport using `str0m`, UDP socket management, STUN candidate gathering, and manual SDP/ICE signaling.
2. **Rust bindings (`bindings/`)** — UniFFI annotations and generated Kotlin/Swift glue. This is the only place where generated FFI marshalling code lives; project-owned Rust logic does not use `unsafe`.
3. **Android app (`android/`)** — Kotlin and Compose:
   - UI, permission flows, persistence, secure key storage;
   - foreground service and session lifecycle;
   - Bluetooth trigger monitoring and audio routing (`AudioManager`, SCO/communication device);
   - link adapters for Wi-Fi Direct and BLE L2CAP that only establish links, move bytes, and report link state to the core;
   - Google Play Billing, ads, and donation links.
4. **iOS app (future)** — SwiftUI shell with CoreBluetooth/MultipeerConnectivity/Network.framework adapters, Keychain storage, and the same Rust core.

The Rust core owns all mesh, crypto, routing, and media decisions. Platform adapters do not implement mesh logic.

### 4.2 Data flow

- **Microphone:** Bluetooth SCO microphone → platform audio I/O → resample to 48 kHz → input DSP chain → Opus encode → AEAD encrypt → mesh header → selected next hops.
- **Playback:** incoming link → AEAD verify/decrypt → per-source jitter buffer → Opus decode → mix → output DSP chain → resample to device rate → platform audio I/O → Bluetooth SCO earpiece.
- **Control plane:** link establishment → authenticated handshake → neighbor/link-state exchange → route computation → forwarding.
- **Transport adapters:** provide byte-oriented links and link metadata to the core; Wi-Fi Direct and BLE adapters are Android-specific, while the internet link is implemented in Rust.

### 4.3 Real-time and safety rules

- Audio callbacks must not allocate, block on locks, perform file/network I/O, or log.
- Use preallocated buffers and safe lock-free ring buffers between audio, DSP, and network threads.
- Project-owned Rust crates use `#![forbid(unsafe_code)]`.
- In project-owned code, the following are forbidden: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts`, and `Vec::from_raw_parts`.
- CI runs `cargo clippy` with restriction lints for `mem::forget` and `Box::leak`, and a check that rejects the forbidden patterns in project-owned code.
- Generated UniFFI glue and audited dependency internals may contain `unsafe`; they are isolated from core logic. No hand-written FFI or raw-pointer code is allowed in project-owned code.

## 5. Network and mesh

### 5.1 Local transports

- **Wi-Fi Direct:** primary high-bandwidth local transport. Version 1 assumes a node has at most one active P2P group membership (group owner or client); concurrent P2P groups are not assumed. Group-owner selection is deterministic to avoid duplicate negotiations.
- **Bluetooth LE L2CAP CoC:** API 29+; used for service discovery and low-power links. Throughput is limited, so it is a fallback and carries at most a small number of audio sources. The router applies backpressure and avoids forwarding multiple streams over a saturated BLE link.
- **Discovery:** BLE advertising and Wi-Fi Direct service discovery use a rotating tag derived from the group key. The group key is never broadcast. Local discovery only finds peers that already possess the invite.

### 5.2 Internet P2P

- `str0m` provides SDP, ICE, DTLS, and SCTP data channels. It is Sans-I/O: it does not provide sockets, STUN candidate gathering, or TURN.
- The Rust core supplies UDP sockets, gathers host and server-reflexive (`srflx`) candidates through a public STUN server, and exchanges SDP offers/answers through manual pairing codes or QR codes.
- Mesh traffic uses two WebRTC data channels: an unreliable, unordered channel for audio frames and a reliable, ordered channel for control frames (handshake, link-state, keepalive). The core's end-to-end AEAD framing remains in place on top of DTLS.
- No TURN relay is used. If ICE cannot establish a direct path, the internet link is reported unavailable; the app does not silently fall back to a server relay.
- One internet link between a node and any existing group member is sufficient for that node to reach the rest of the mesh through forwarding; every peer pair does not need a direct internet connection.
- Pairing codes are authenticated with the group key so a non-member cannot inject a valid offer/answer. For remote pairing, users exchange an offer code and an answer code through any out-of-band channel (QR when co-located, or copy/paste through a messaging app).

### 5.3 Routing and forwarding

- **Topology:** nodes flood link-state advertisements with sequence numbers. Each node builds a topology view and computes shortest paths using a configurable weighted metric: measured RTT/loss (EWMA), transport cost, and hop penalty.
- **Group audio forwarding:** for each source, each node computes a shortest-path tree rooted at that source. The source sends to its direct neighbors; each relay forwards only to neighbors whose path back to the source passes through it. This avoids duplicates and forwarding loops without per-packet path lists.
- **Safety:** frames carry a TTL and a per-source sequence number; duplicate caches and TTL limit damage during topology transitions. Late or duplicate audio frames are discarded before the jitter buffer.
- **Route stability:** hysteresis and a minimum improvement threshold prevent route flapping due to transient jitter. On link down or sustained quality degradation, routes are recomputed from the updated topology.
- **Recovery:** temporary gaps during route changes are handled by the per-source jitter buffer and Opus packet-loss concealment. The session remains active if at least one peer is reachable; otherwise the UI reports no connection.

### 5.4 Transport preference and override

- A user-configurable order controls which transports are attempted first and breaks route ties when measured quality is comparable. Default order: **Wi-Fi Direct > Bluetooth > Internet**.
- Measured link quality takes precedence when it differs materially, so a good direct internet link can be preferred over a poor multi-hop local route.
- A per-session override restricts the session to one transport (Wi-Fi Direct, Bluetooth, or Internet). Forced chains such as A→B→C are used for multi-hop testing.
- Manual links use exponential backoff for reconnection and stop retrying when the user leaves the session.

## 6. Audio

### 6.1 Device and routing

- Bluetooth intercoms operate in call mode (HFP/SCO), usually mono at 8 or 16 kHz. JumpVoice does not claim hi-fi audio; the intercom hardware caps quality.
- Android's `AudioManager` selects the communication device and manages SCO. The Rust audio engine uses `cpal` to open capture and playback streams; on iOS the same API maps to CoreAudio.
- Internal processing runs at 48 kHz. Platform edges resample from/to the device rate using a streaming resampler, avoiding a fixed full-frame delay where possible.
- If the intercom disconnects or SCO fails, the session stops and the microphone is muted. The app does not fall back to the phone speaker while a session is active.

### 6.2 DSP chains

Both microphone and playback chains expose independent parameters and a fixed processor order in v1:

1. input gain;
2. noise suppression (`nnnoiseless`, optional; 10 ms frames at 48 kHz);
3. noise gate;
4. parametric EQ (multiple bands, per-band gain/Q/frequency);
5. compressor;
6. limiter.

For the microphone chain, the processed signal is encoded with Opus (20 ms mono frames) and encrypted. For the playback chain, the input is the mix of decoded remote streams; noise suppression and gate are bypassed by default on playback but remain available.

- Changing chain parameters takes effect without restarting the session.
- Processor order is fixed; v1 does not provide a drag-and-drop chain builder.
- No acoustic echo cancellation in v1. Full-duplex use requires a headset or Bluetooth intercom; speakerphone use is explicitly unsupported and warned against.

### 6.3 Buffers, presets, and latency

- **Network jitter buffer:** automatic and per source. It starts at the minimum safe depth and grows only when measured jitter or loss requires it. It is not user-configurable.
- **Device audio buffer:** user-configurable (frames or milliseconds). If the value is too low for the device, the app warns about dropouts. The minimum selectable value is limited to what the platform reports as viable.
- **Presets:** Latency, Balanced (default), and Quality. On first launch the user chooses one; it can be changed later. Presets adjust Opus frame/complexity settings, FEC, and jitter tolerance.
- **Extra latency for quality:** 0–200 ms. At 0, the engine targets the lowest latency achievable with the current settings and measured network. Higher values add explicit margin and may enable stronger quality measures (for example, FEC or a larger Opus frame).
- There is no hard millisecond latency guarantee: Bluetooth SCO, Android scheduling, and the audio device dominate total latency. Latency is measured on target hardware and reported in diagnostics.

### 6.4 Mixing

- Decode each active remote stream independently.
- Sum active sources with headroom and apply the final limiter to avoid clipping.
- Per-source jitter buffers and sequence checks happen before mixing; duplicates and malformed frames never reach the mixer.

## 7. Groups, security, session, and auto-start

### 7.1 Groups and invites

- Multiple groups may be saved; only one group is active at a time.
- Creating a group generates a group identifier and a random 32-byte group key.
- The invite (QR code, link, or text code) contains the group identifier and key. A saved group can be reused for automatic connections.
- Group keys are stored encrypted with Android Keystore; the iOS port will use Keychain. Keys never appear in logs or analytics.
- Removing a member requires creating a new group key (new invite). Version 1 does not attempt in-place forward secrecy or key rotation.

### 7.2 Authentication and encryption

- Each install has a node identifier and a display name. On a new link, peers exchange protocol version, group ID, node ID, display name, random nonces, and an HMAC-SHA256 transcript using the group key. A failed check closes the link.
- A per-link key derived with HKDF-SHA256 protects link-local heartbeat/keepalive frames. Group media and control frames use ChaCha20-Poly1305 with the group key and the authenticated header as AAD; relays forward encrypted payloads unchanged. Each frame uses a fresh random 96-bit nonce, and replay protection uses per-sender sequence numbers with a sliding window.
- Relay nodes forward encrypted payloads without decrypting audio. Group membership is the trust boundary: members share the group key.
- Without accounts or a backend, authorization means possession of the invite key. There is no anonymity or identity verification beyond that.

### 7.3 Session lifecycle

- A session binds one device to one saved group and one active audio configuration.
- Joining can happen through local discovery, an invite, or manual internet pairing. Leaving stops audio, tears down links, and returns to the armed/idle state.
- Starting a different group closes the current session.
- A local mute control silences the microphone while keeping the session and playback active.

### 7.4 Bluetooth triggers and auto-start

Each paired Bluetooth device can have a trigger with:

- enabled/disabled state;
- target group;
- action: join the last used group, or create a new group as host;
- auto-start mode.

Trigger action details:

- “Join last group” requires a saved group. If none exists, the trigger posts a configuration notification and does not create a group silently.
- “Create new group” generates a new group key and starts the session as host; the invite is shown so other members can join.

Auto-start modes:

1. **Notification confirmation (default):** if the app/session service is not already active, Android shows a notification. Tapping it starts the session. This works within Android's background restrictions without a persistent service.
2. **Hands-free (persistent foreground service):** when the user enables auto-start while the app is visible, JumpVoice starts a persistent foreground service with `microphone` and `connectedDevice` types and a permanent notification. The service is armed but does not record until the configured Bluetooth device connects. On connection, it starts the session automatically. This mode explains its notification and battery cost to the user.

Android platform constraints:

- Android 14+ does not allow creating a microphone foreground service from the background. The hands-free service must be started while the app is visible.
- After a reboot, Android does not allow restarting the microphone foreground service from `BOOT_COMPLETED`. JumpVoice posts a normal reminder notification; the user opens the app once to re-arm.
- Companion Device Manager may assist with device presence but does not remove the microphone while-in-use restriction; it is not used as the primary guarantee of hands-free capture.
- On trigger disconnect, the session stops and the microphone is muted. The app does not switch to the phone speaker.
- Aggressive OEM battery management can still kill background work. The app provides guidance; it does not request privileged exemptions.

### 7.5 Persistence

- DataStore/Room stores groups, triggers, audio profiles, transport preferences, and diagnostics settings.
- Group keys are encrypted with Android Keystore; no secrets are stored in plain text.
- No cloud sync, accounts, or server-side backup.

## 8. User interface

- **Onboarding:** explains why each permission is needed, asks for the initial audio preset, and sets the display name.
- **Home:** state (disarmed, armed, active), active group, current route/transport and hop count, mute, leave, invite (QR/link), and auto-start status.
- **Basic settings:** groups, Bluetooth triggers, audio preset, device buffer, transport preference, and per-session transport override.
- **Advanced settings:** microphone and playback chains (gain, noise suppression, gate, EQ, compressor, limiter), extra latency for quality, buffer size, and diagnostics (links, RTT, loss, jitter, underruns, protocol version).
- **Permissions by Android version:**
  - Android 10–12: location for Wi-Fi Direct discovery, in addition to Bluetooth permissions.
  - Android 12+: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`.
  - Android 13+: nearby Wi-Fi devices and notifications.
  - Runtime: microphone.
- If a permission is denied, the UI explains which feature is disabled; it does not crash or silently degrade.

## 9. Monetization, licensing, and repository policy

### 9.1 Advertising and premium

- Free builds show at most one compact banner ad on the Home screen while no session is active.
- Ads are hidden during onboarding, permission flows, active sessions, and for premium users.
- No interstitials, video ads, pop-ups, or ads over controls. Refresh rate stays low and within the ad network's policy.
- Ad personalization uses the ad SDK's consent flow (Google UMP).
- Premium is a single non-consumable Google Play Billing product priced at US$5. It removes all ads, is restored through the user's Google Play account, and requires no JumpVoice account or server. A sideloaded APK cannot use Play Billing.
- Because the source is public, a modified build can technically remove ads or bypass the purchase. The license prohibits this; the app does not claim DRM-level enforcement.
- This ads and billing policy must be validated against current Google Play policies before release.

### 9.2 Donations

- GitHub Sponsors is enabled through `FUNDING.yml`; the README and an in-app “Support” screen link to the donation page.
- Donations do not unlock digital features, so they are not tied to Play Billing. The final in-app link must comply with Google Play policy at release time.

### 9.3 License policy

- The project is **source-available**, not OSI open source.
- Permitted: viewing the source; downloading and using the official compiled APK for lawful purposes; buying premium.
- Not permitted: copying, modifying, reusing, or distributing the source; publishing a derivative app or a separate build; removing ads or repackaging the official APK.
- A custom license and copyright notice will be added before public release. Legal review is a release gate. The English license text is authoritative; a Spanish translation is informational only.
- Contributions require a contributor license agreement so the owner can continue to license the project.

### 9.4 Languages and documentation

- English is the primary repository language: code identifiers, comments, commit messages, issues, pull requests, and primary documentation.
- Documentation is maintained in English and Spanish: `README.md` / `README.es.md`, and mirrored documents with `.es.md` suffixes (for example, this design and its `.es.md` counterpart).
- App UI strings use Android string resources, with English and Spanish in v1.
- Legal texts remain in English as the authoritative version.

### 9.5 Publication

- Target repository: `Agustin-Gigena/JumpVoice`.
- The previous name `MeshIntercom` was rejected because “Mesh Intercom” is a Sena product/feature and there is a similar GitHub repository.
- `JumpVoice` had no exact match on GitHub or Google Play in the pre-publication search. Trademark and domain checks remain release gates before a Play Store launch.
- No signing keys, keystores, Play Console credentials, or ad network secrets are committed.

## 10. Error handling

| Condition | Behavior |
|---|---|
| Bluetooth intercom or SCO disconnect | Stop the session, mute the microphone, notify the user, stay armed if applicable. No speaker fallback. |
| Trigger fires while service is not armed | Notification confirmation mode shows a start action; hands-free mode cannot start capture from the background by design. |
| Permission denied | Explain the disabled feature; block arming/session start only for the affected capability. |
| Link loss | Mark the neighbor down, recompute routes with hysteresis, reconnect with exponential backoff. Session continues if other peers remain reachable. |
| Internet ICE failure | Report the internet link as unavailable. No TURN fallback; suggest a local link or retrying pairing. |
| Audio underruns | Report underruns in diagnostics and warn that the manual device buffer is too small; suggest a larger value. |
| Jitter/loss | Automatic jitter buffer growth, late-frame drop, Opus packet-loss concealment. |
| Invalid, replayed, or looping frames | Drop before DSP; enforce size limits, TTL, replay windows, and control-plane rate limits. |
| Wrong or missing group key | Reject the invite/handshake; never expose key material in errors. |
| Keystore/storage failure | Fail closed; do not persist keys in plain text. |
| Reboot with auto-start armed | Post a normal reminder notification; user opens the app to re-arm. |
| OEM background killing | Explain battery-optimization settings; never promise immunity from OEM behavior. |

## 11. Testing and CI

### 11.1 Rust tests

- Unit tests for crypto framing (tampering, replay, wrong key), handshake, invite parsing, opus framing, DSP blocks, and jitter behavior.
- Deterministic network simulation with virtual links: latency, loss, reordering, duplication, partition, route changes, and forced multi-hop topologies. Verify shortest-path-tree forwarding has no loops and no duplicate delivery.
- `unsafe`/memory-rule checks: compile with `#![forbid(unsafe_code)]` and run Clippy/forbidden-pattern checks.

### 11.2 Android tests

- JVM/Robolectric tests for persistence, invite parsing, trigger configuration, permission gating, and UI state.
- Instrumented tests on emulators for onboarding, permissions, invite flow, session service lifecycle, and auto-start logic using fake link, audio, and Bluetooth-trigger adapters.
- Real radio behavior cannot be validated in an emulator: Wi-Fi Direct multi-device links, BLE L2CAP CoC throughput, Bluetooth SCO audio, real auto-start, and real multi-hop require physical devices.

### 11.3 GitHub Actions tiers

1. **Every pull request (GitHub-hosted runner):**
   - Rust format, Clippy, unit tests, and forbidden-API checks;
   - Android lint, unit tests, Robolectric tests, and debug builds;
   - native cross-compilation for Android targets.
2. **Emulator instrumentation job:** API 29, 34, and 35 using a KVM-enabled emulator action. Covers non-radio flows with fake adapters.
3. **Physical-device lab (self-hosted runner):** 2–4 Android phones connected via USB. Runs radio, SCO, auto-start, forced A→B→C multi-hop, soak, and latency tests. Triggered manually or nightly on protected branches; fork pull requests must never run on this runner.
4. **No dependency on Firebase Test Lab:** it is deprecated and scheduled for shutdown in 2027.

### 11.4 Manual release checks

- Verify both auto-start modes on physical devices, including reboot/re-arm behavior.
- Verify Wi-Fi Direct group-owner/client selection, BLE L2CAP links, and internet ICE success/failure cases.
- Verify ads are hidden during active sessions and that premium purchase/restore removes them.
- Run a 30-minute 2–4 device soak test and record latency, dropouts, CPU, and battery observations.

## 12. Acceptance criteria for v1

- Android 10+ builds install and complete onboarding on the test devices.
- A group can be created, invited by QR/link/code, saved, joined, and reused by triggers; an incorrect key is rejected.
- Two nodes sustain full-duplex group audio over a local link; three nodes communicate through a forced A→B→C multi-hop chain; four nodes are supported in the validated matrix.
- Automatic start works in notification mode, and in hands-free mode when the persistent service is armed. Intercom disconnect stops the session without switching to the phone speaker. Reboot shows the re-arm reminder.
- Microphone and playback chains are independent and include gain, optional noise suppression, gate, parametric EQ, compressor, and limiter.
- Presets work, Balanced is the default after first-run selection, device buffer is configurable, jitter buffer adapts automatically, and extra latency for quality works at 0 ms and at nonzero values.
- Transport preference order and per-session override are honored.
- An ad never appears during onboarding, permissions, or an active session. Premium purchase removes all ads and restores correctly on a Play-installed build.
- No project-owned Rust code uses `unsafe` or any forbidden memory-management construct; CI is green.
- Sessions show explicit route/transport state, handle link loss and NAT failure without crashing, and survive a 30-minute soak test.

## 13. Risks and mitigations

| Risk | Mitigation |
|---|---|
| `str0m` is not CI-tested on Android/iOS and provides no sockets, STUN, or TURN | Early Rust spike for UDP sockets, STUN `srflx`, manual SDP exchange, and DataChannels on physical Android devices. Keep an `InternetLink` interface so platform WebRTC SDKs can replace it without changing core logic. |
| Android 14+ microphone foreground-service restrictions and OEM background killing | Offer notification mode by default; hands-free mode is opt-in with explicit explanation; do not start microphone services from the background; document OEM guidance. |
| Wi-Fi Direct concurrency differs by device | Assume one P2P group membership per node in v1; use BLE/internet for additional links and let routing adapt. |
| BLE L2CAP throughput cannot carry many forwarded streams | Use BLE as discovery/fallback, apply backpressure, and prefer higher-capacity links for multiple streams. |
| `cpal` may not expose every AAudio tuning knob needed for minimum latency | Validate latency on target devices early; use a safe wrapper or safe crate alternative if needed; never introduce project-owned `unsafe`. |
| Bluetooth SCO latency and audio quality vary by headset/phone | Measure on target hardware; make no fixed latency promise; expose diagnostics and presets. |
| Public source allows ad/IAP bypass in modified builds | Accept as a licensing/business risk; legal terms prohibit it; no technical enforcement claimed. |
| License and product name lack formal legal clearance | Legal review and trademark/domain checks are release gates before a Play Store launch. |
| iOS port requires substantial platform work | Keep platform logic out of the Rust core and define interfaces; treat iOS as a separate future implementation phase. |

## 14. Future work (not v1)

- iOS app using SwiftUI, CoreAudio through the Rust audio engine, and iOS radio adapters.
- Chat, file sharing, and location sharing over the same mesh, if added later.
- Optional key rotation/forward secrecy and richer group administration.
- Support and validation beyond four nodes.
- Any optional relay fallback would be a separate product decision and is explicitly excluded from v1.
