# JumpVoice

**English** · [Español](README.es.md)

[![CI](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml/badge.svg)](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/versions)
[![License: source-available](https://img.shields.io/badge/license-source--available-orange)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Agustin-Gigena/JumpVoice)](https://github.com/Agustin-Gigena/JumpVoice/releases/latest)

<p align="center">
  <img src="docs/release/play-assets/feature-graphic-1024x500.png" alt="JumpVoice — Group voice over a multi-hop mesh" width="820">
</p>

**Group voice over a multi-hop mesh — no accounts, no app backend, no TURN.**

JumpVoice is an Android intercom for 2–4 riders, teams or field crews. Phones
connect directly over Wi-Fi Direct, Bluetooth LE L2CAP or peer-to-peer internet
links, forwarding encrypted group voice across multiple hops. A portable Rust
core is shared with a future iOS app.

<img src="docs/assets/user-guide/02-home-group-qr.png?v=5" alt="JumpVoice home screen" width="160">

## Download

- **Official APK:** [GitHub Releases](https://github.com/Agustin-Gigena/JumpVoice/releases/latest)
- **Google Play:** the free ad-supported build and the US$5 one-time premium purchase are prepared for Google Play Billing; sideloaded APKs cannot use Play Billing.

The free app shows at most one compact banner on the Home screen while idle.
A one-time US$5 premium purchase removes all ads and restores through Google
Play. There are no interstitials, video ads or pop-ups.

## User guide

- [User Guide (English)](docs/en/user-guide.md)
- [User Guide (Spanish)](docs/es/user-guide.md)

Both guides include screenshots of onboarding, group invitations and QR,
audio settings, advanced equalizer/effects, session controls, Bluetooth
triggers and premium support.

## Features (v1)

- Android 10+ (API 29+), full-duplex group voice for 2–4 nodes with multi-hop
  mesh forwarding.
- Internal 48 kHz processing with `cpal`, optional `nnnoiseless` and Opus
  20 ms mono frames.
- Local transports: Wi-Fi Direct and Bluetooth LE L2CAP CoC, tried first.
  Internet P2P uses `str0m`, automatic encrypted SDP/ICE signaling through a
  public rendezvous service (`ntfy.sh`), public STUN and no TURN relay.
- Bluetooth intercom triggers with notification confirmation (default) or
  opt-in hands-free foreground service.
- Independent microphone and playback DSP chains: gain, optional noise
  suppression, gate, parametric EQ, compressor and limiter.
- Latency/Balanced/Quality presets, configurable device buffer, automatic
  per-source jitter buffer and 0–200 ms quality latency margin.
- Group invitations by QR, link or code; end-to-end ChaCha20-Poly1305 group
  frames; keys protected with Android Keystore.
- Privacy-first ads with Google UMP consent, hidden during onboarding,
  permission flows, active sessions and for premium users.

## How it works

The Rust workspace contains the portable mesh, crypto, routing and audio core.
UniFFI exposes the core to Kotlin through the isolated `bindings/` crate. The
Android app (`android/`) is Kotlin + Jetpack Compose and owns the UI,
permissions, session foreground service, Bluetooth/Wi-Fi Direct adapters,
Google Play Billing and ads. The same core is intended to back a future
SwiftUI iOS app.

## Build from source

Prerequisites: Rust 1.96+, `cargo-ndk`, Android SDK 36, NDK 27.2.12479018,
JDK 17 and Gradle 8.11.1 (or the repository Gradle wrapper).

```bash
bash scripts/build-android.sh
```

The debug APK is written to
`android/app/build/outputs/apk/github/debug/app-github-debug.apk`. Release signing keys and
production ad unit IDs are provided through environment variables and GitHub
Actions secrets; they are never committed.

## Documentation

- [User Guide (English)](docs/en/user-guide.md)
- [User Guide (Spanish)](docs/es/user-guide.md)
- [Design spec (Spanish)](docs/superpowers/specs/2026-12-20-jumpvoice-mesh-intercom-design.md)
- [Implementation plans (Spanish)](docs/superpowers/plans/)
- [License policy (Spanish)](docs/release/licencia-politica.md)
- [Play Store policy and privacy checks (Spanish)](docs/release/play-store.md)
- [Contributing and CLA (Spanish)](CONTRIBUTING.md)

Design specs and implementation plans are maintained in Spanish. The README and
the user guides are available in English and Spanish; `LICENSE` and `CLA.md`
are the authoritative legal texts in English. UI strings are localized in
English and Spanish.

## Support

Donations are optional and do not unlock any features. If JumpVoice is useful
to you, support development through
[GitHub Sponsors](https://github.com/sponsors/Agustin-Gigena). Premium is a
separate one-time Google Play purchase that removes ads.

## License

JumpVoice is **source-available**, not open source under the OSI definition.
You may read the source, use the official APK and buy premium; you may not
copy, modify, redistribute or repackage the source or the app. See
[`LICENSE`](LICENSE) (English, authoritative) and the
[Spanish policy summary](docs/release/licencia-politica.md). Contributions
require agreeing to [`CLA.md`](CLA.md).
