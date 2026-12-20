# JumpVoice User Guide

[Back to README](../../README.md) · [Guía de uso en español](../es/user-guide.md)

JumpVoice is a group voice intercom for Android 10 and newer. It connects devices over a multi-hop mesh using Wi-Fi Direct, Bluetooth or a serverless internet P2P link, and supports Bluetooth motorcycle intercoms for audio and automatic session start.

## Install

1. Download the APK from the **Releases** page of the GitHub repository.
2. Open the APK on the phone and allow installation from that source if Android asks. The official APK is the one published in this repository; builds installed from other sources do not receive updates or Play Billing support.
3. The first time you open the app, Android may ask for permissions. JumpVoice only requests the permissions needed for each feature (microphone, notifications, nearby devices, location on Android 10–12 and camera for QR scanning).

<img src="../assets/user-guide/01-onboarding.png?v=5" alt="Onboarding screen" width="160">

## First launch

Choose a display name and an initial audio preset:

- **Latency** — lowest delay, smaller jitter buffer.
- **Balanced** — recommended default.
- **Quality** — more resilience to loss, slightly higher delay.

The preset can be changed later in Settings. All settings are stored locally on the device with Android Keystore encryption for group secrets.

## Create or join a group

From the home screen you can create a group or join one.

- **Create group** generates a group ID and an invite code (`jv1...`). The invite is also drawn as a QR code.
- **Copy** copies the invite code. You can also show the QR code to another phone.
- **Join a group** accepts the code pasted into the text field or scanned with **Scan QR**. Scanning uses the rear camera and stays in portrait.
- **Leave group** removes the saved group from this device. **New group** replaces the current group with a fresh key and invitation.

<img src="../assets/user-guide/02-home-group-qr.png?v=5" alt="Home screen with invite QR" width="160">

Share the QR or the invite code only with people you want in the group. Anyone who has the invite can join and decrypt the group audio. The current version uses a group key without forward secrecy; removing a member requires creating a new group.

## Start a voice session

Use the session controls on the home screen to start, arm or stop a session.

<img src="../assets/user-guide/05-session-controls.png?v=5" alt="Session controls" width="160">

- **Start session** opens the microphone and joins the active group. Full-duplex audio starts once links are available.
- **Mute** stops sending your microphone while you keep listening to other participants.
- **Stop session** closes audio, links and the foreground service.
- The status area shows the active transport and connection state. JumpVoice supports 2–4 nodes in v1 and forwards audio across multiple hops when no direct link exists.
- **Preferred transport** in Settings chooses which link is tried first when several are available: Wi-Fi Direct, Bluetooth or Internet P2P.

Local links use Wi-Fi Direct group connections and BLE L2CAP CoC. Bluetooth SCO is used when the selected communication device is a Bluetooth intercom. JumpVoice does not fall back to the phone speaker during a session: if the intercom disconnects or SCO is lost, the session stops and the microphone is muted.

### Internet P2P

Internet transport is serverless and direct. There is no account and no TURN relay:

<img src="../assets/user-guide/08-internet-p2p.png?v=5" alt="Internet P2P screen" width="160">

1. One participant creates an internet offer and shows the offer code or QR.
2. The other participant scans/enters the offer and returns the answer code or QR.
3. The first participant scans/enters the answer. Both phones connect directly over WebRTC/ICE with STUN-discovered addresses.

If the networks prevent a direct route, JumpVoice reports the internet link as unavailable instead of relaying audio through a third-party server. Local Wi-Fi Direct or Bluetooth can still be used when the phones are near each other.

## Bluetooth auto-start

Settings → **Bluetooth triggers** lets you choose paired devices, such as a motorcycle intercom, that start or join a group automatically.

<img src="../assets/user-guide/06-triggers.png?v=5" alt="Bluetooth triggers" width="160">

- Each trigger can be enabled or disabled and can be tied to the current saved group.
- **Notification confirmation** is the default: when the selected Bluetooth device connects, JumpVoice posts a notification. Tapping it starts the session inside Android's background restrictions.
- **Hands-free** is opt-in: JumpVoice keeps a foreground service armed so the session starts as soon as the configured device connects. It shows a persistent notification while armed and uses more battery.
- After a phone reboot, Android does not allow the app to re-arm the microphone service on its own. Open JumpVoice once after reboot to re-arm it; a reminder notification is shown.

When the configured intercom disconnects, the session stops and the microphone is muted.

## Audio settings

### Basic

<img src="../assets/user-guide/03-settings.png?v=5" alt="Settings screen" width="160">

- **Audio preset** — Latency, Balanced or Quality.
- **Preferred transport** — Wi-Fi Direct, Bluetooth or Internet P2P.
- **Device buffer** — 5–100 ms. Lower values reduce delay but increase the risk of underruns.
- **Advanced settings** — opens the microphone/playback chains and extra latency.

### Advanced

<img src="../assets/user-guide/04-advanced-audio.png?v=5" alt="Advanced audio settings" width="160">

The advanced screen has separate **Microphone** and **Playback** tabs. Each chain has the same fixed processing order:

1. Input gain (−24 to +24 dB).
2. Noise suppression (optional).
3. Noise gate (threshold, attack and release).
4. Parametric equalizer: enable/disable, add up to six bands, and adjust frequency, gain and Q per band.
5. Compressor (threshold, ratio, attack, release and makeup gain).
6. Limiter (ceiling and release).

Also available:

- **Extra latency for quality** — 0–200 ms. Zero targets the lowest possible latency; higher values add jitter margin and Opus FEC.
- **Restore defaults** — returns the audio chains and extra latency to their defaults.
- The **device buffer** is on the basic settings screen and requires reopening the audio stream when changed. The jitter buffer is automatic per source and is not exposed.

Changes are saved on the device and applied to audio sessions. The Bluetooth SCO link and hardware determine the real end-to-end latency; JumpVoice does not promise a fixed millisecond figure.

## Ads, premium and donations

The free APK shows at most one compact banner on the home screen while no session is active. The banner is hidden during onboarding, permission flows, active sessions and for premium users. There are no interstitials, video ads or pop-ups.

<img src="../assets/user-guide/07-support-premium.png?v=5" alt="Support and premium" width="160">

**Premium** is a one-time non-consumable purchase (5 USD) through Google Play Billing that removes all ads. It restores through the Google Play account and requires no JumpVoice account or server. An APK installed by sideload cannot use Play Billing.

Optional donations are available through GitHub Sponsors. Donations do not unlock digital features and are separate from the premium purchase.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Invite code is rejected | The code must start with `jv1` and be for the same app version. Paste the complete code or scan its QR. |
| No internet link | Both phones need a direct ICE route. Restrictive NATs can block it because JumpVoice has no TURN relay. Try local Wi-Fi Direct/BLE or another network. |
| No voice from the motorcycle intercom | Confirm the intercom is paired as a communication device (HFP/SCO) and grant microphone permission. Bluetooth SCO quality depends on the intercom. |
| Session stops when the intercom disconnects | This is intentional: JumpVoice does not fall back to the phone speaker. Reconnect the intercom and start again. |
| Auto-start does not work after reboot | Android requires the app to become visible once to arm the microphone foreground service. Open JumpVoice and check the armed state. |
| Background session is killed by the manufacturer | Allow JumpVoice to run in the background or disable battery optimization for the app in the system settings. Behavior varies by manufacturer. |
| High latency or underruns | Select the Latency preset, lower the extra latency to 0 ms, and increase the device buffer only if you hear dropouts. |

## Limits of version 1

- 2–4 nodes, full-duplex group audio, no accounts, no chat/files/location.
- No TURN relay; internet P2P works only when ICE finds a direct route.
- No acoustic echo cancellation; use an earpiece or Bluetooth intercom for full-duplex use.
- Group key uses a shared secret without forward secrecy; create a new group to remove or rotate membership.
- Physical radio behavior (Wi-Fi Direct, BLE L2CAP, SCO and auto-start) must be validated on real Android phones; emulators cannot exercise those radios.
