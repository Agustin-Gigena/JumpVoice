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
- **Group history** keeps the groups you created or joined on this device, with invite codes encrypted. The group name is shown first and its ID appears as secondary text. **Switch** returns to an earlier group; **Remove** deletes it from history after confirmation.
- **Leave group** clears the current group from the home card, but keeps it in **Group history** so you can return later. **New group** replaces the current group with a fresh key and invitation.

<img src="../assets/user-guide/02-home-group-qr.png?v=5" alt="Home screen with invite QR" width="160">

Share the QR or the invite code only with people you want in the group. Anyone who has the invite can join and decrypt the group audio. The current version uses a group key without forward secrecy; removing a member requires creating a new group.

## Start a voice session

Use the session controls on the home screen to start, arm or stop a session.

<img src="../assets/user-guide/05-session-controls.png?v=5" alt="Session controls" width="160">

- **Start session** opens the microphone and joins the active group. Full-duplex audio starts once links are available.
- **Mute** stops sending your microphone while you keep listening to other participants.
- **Stop session** closes audio, links and the foreground service.
- The status area shows the active transport and connection state. JumpVoice supports 2–4 nodes in v1 and forwards audio across multiple hops when no direct link exists.
- **Automatic connection order** is Wi-Fi Direct → Bluetooth → Internet P2P; if no local link appears, JumpVoice opens Internet P2P automatically.

If you are the only participant, the session stays active and shows
“Waiting for teammates…”. JumpVoice keeps trying Wi-Fi Direct, Bluetooth and
Internet P2P silently, retrying higher-priority transports every 30 seconds.
A link is only shown as connected after both devices verify it with
bidirectional verification packets and periodic ping/ack checks.

Wi-Fi Direct can show Android's **“Invitation to connect”** system dialog on the other phone. Android does not allow third-party apps to accept that dialog automatically, so tap **Accept** on the receiving phone to use Wi-Fi Direct. If nobody accepts it, JumpVoice continues with Bluetooth and Internet P2P.

Bluetooth links use BLE L2CAP CoC and require Bluetooth turned on plus Nearby devices permissions granted on both phones (location on Android 10–11). If Bluetooth permission is denied, JumpVoice reports that BLE links are disabled and skips that step. Bluetooth SCO is used when the selected communication device is a Bluetooth intercom. JumpVoice does not fall back to the phone speaker during a session: if the intercom disconnects or SCO is lost, the session stops and the microphone is muted.

### Internet P2P

Internet transport is direct, account-free and has no TURN relay. When both phones are in the same group and have an active session, they pair automatically using only the group/session code; there is no extra offer/answer code to exchange and no button to tap:

1. Both participants start a session with the same group invitation code.
2. JumpVoice tries Wi-Fi Direct, then Bluetooth, and activates Internet P2P automatically after the local timeout.
3. Each phone derives the same secret rendezvous topic from the group key and exchanges encrypted WebRTC offer/answer codes through a public signaling service (`ntfy.sh`). Audio travels directly between the phones with STUN-discovered addresses.

The Settings → Internet P2P screen only shows the link status; pairing never requires creating offers or scanning codes.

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
- **Automatic connection** — Wi-Fi Direct → Bluetooth → Internet P2P.
- **Device buffer** — 5–100 ms. Lower values reduce delay but increase the risk of underruns.
- **Advanced settings** — opens the microphone/playback chains and extra latency.

### Microphone and sound test

After the first onboarding, when a device configured as a Bluetooth trigger connects for the first time, and from **Settings → Microphone and sound test**, JumpVoice opens a guided test:

1. Say a phrase three times in your normal voice, about one hand away from the microphone.
2. JumpVoice measures the actual capture level using the same audio path as a session and calculates the microphone gain.
3. Three beeps play to check sound output.

You can tap **Skip and use defaults** at any time. When finished, the calculated gain is saved in the profile for the device used for the test.

### Advanced

<img src="../assets/user-guide/04-advanced-audio.png?v=5" alt="Advanced audio settings" width="160">

Gain, equalizer, effects, extra latency and connection announcement are saved in **separate audio profiles per device**. Under **Advanced settings → Audio profile**, choose **Phone (no device)** for the built-in microphone or a paired Bluetooth device for its profile. Sessions started by a Bluetooth trigger load that device's profile; sessions without a device use the built-in profile.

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

The **Support JumpVoice** screen also links to the privacy policy, which explains how device data, ads and purchases are handled.

The first time an error occurs, JumpVoice asks whether you want to share anonymous technical error information. You can decline; the choice is stored on the device and can be changed later under **Settings → Share anonymous diagnostics**.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Invite code is rejected | The code must start with `jv1` and be for the same app version. Paste the complete code or scan its QR. |
| No internet link | Both phones need active sessions with the same group code and a direct ICE route. Restrictive NATs can still block direct routing because JumpVoice has no TURN relay. Try local Wi-Fi Direct/BLE or another network. |
| Wi-Fi Direct never connects locally | Accept Android's **“Invitation to connect”** dialog on the receiving phone. Android does not allow JumpVoice to accept it automatically; without acceptance the app falls back to Bluetooth and Internet P2P. |
| Bluetooth fallback does not connect | Check that Bluetooth is on and Nearby devices permissions are granted on both phones (location on Android 10–11). If denied, the Permissions panel reports that BLE links are disabled and JumpVoice skips Bluetooth. |
| No voice from the motorcycle intercom | Confirm the intercom is paired as a communication device (HFP/SCO) and grant microphone permission. Bluetooth SCO quality depends on the intercom. |
| Session stops when the intercom disconnects | This is intentional: JumpVoice does not fall back to the phone speaker. Reconnect the intercom and start again. |
| Auto-start does not work after reboot | Android requires the app to become visible once to arm the microphone foreground service. Open JumpVoice and check the armed state. |
| Background session is killed by the manufacturer | Allow JumpVoice to run in the background or disable battery optimization for the app in the system settings. Behavior varies by manufacturer. |
| High latency or underruns | Select the Latency preset, lower the extra latency to 0 ms, and increase the device buffer only if you hear dropouts. |

## Limits of version 1

- 2–4 nodes, full-duplex group audio, no accounts, no chat/files/location.
- Internet pairing uses a public encrypted rendezvous service (`ntfy.sh`); audio never passes through it. No TURN relay, so internet P2P works only when ICE finds a direct route.
- No acoustic echo cancellation; use an earpiece or Bluetooth intercom for full-duplex use.
- Group key uses a shared secret without forward secrecy; create a new group to remove or rotate membership.
- Wi-Fi Direct may require accepting Android's system **“Invitation to connect”** dialog on the receiving phone; third-party apps cannot approve it automatically. Bluetooth and Internet P2P fallback remain automatic.
- Physical radio behavior (Wi-Fi Direct, BLE L2CAP, SCO and auto-start) must be validated on real Android phones; emulators cannot exercise those radios.
