# JumpVoice

[English](README.md) · **Español**

[![CI](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml/badge.svg)](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/versions)
[![License: source-available](https://img.shields.io/badge/license-source--available-orange)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Agustin-Gigena/JumpVoice)](https://github.com/Agustin-Gigena/JumpVoice/releases/latest)

<p align="center">
  <img src="docs/release/play-assets/feature-graphic-es-1024x500.png" alt="JumpVoice — Voz grupal sobre una malla multisalto" width="820">
</p>

**Voz grupal sobre una malla multisalto — sin cuentas, sin backend de la app, sin TURN.**

JumpVoice es un intercomunicador para Android para 2–4 motociclistas, equipos o
cuadrillas. Los teléfonos se conectan directamente por Wi-Fi Direct, Bluetooth
LE L2CAP o enlaces P2P por internet, reenviando voz grupal cifrada a través de
varios saltos. Un núcleo portable en Rust se comparte con una futura app para iOS.

<img src="docs/assets/user-guide/02-home-group-qr.png?v=5" alt="Pantalla de inicio de JumpVoice" width="160">

## Descarga

- **APK oficial:** [GitHub Releases](https://github.com/Agustin-Gigena/JumpVoice/releases/latest)
- **Google Play:** la versión gratuita con anuncios y la compra única de
  JumpVoice Premium por US$5 están preparadas para Google Play Billing. Los
  APK instalados fuera de Play no pueden usar Google Play Billing.

La app gratuita muestra como máximo un banner compacto en la pantalla de Inicio
mientras está inactiva. Una compra única de US$5 elimina todos los anuncios y se
restaura a través de Google Play. No hay intersticiales, anuncios de video ni
pop-ups.

## Guía de uso

- [Guía de uso (inglés)](docs/en/user-guide.md)
- [Guía de uso (español)](docs/es/user-guide.md)

Ambas guías incluyen capturas de onboarding, invitaciones de grupo y QR,
ajustes de audio, ecualización/efectos avanzados, controles de sesión,
disparadores Bluetooth y soporte premium.

## Funciones (v1)

- Android 10+ (API 29+), voz grupal full-duplex para 2–4 nodos con reenvío de
  malla multisalto.
- Procesamiento interno a 48 kHz con `cpal`, `nnnoiseless` opcional y tramas
  mono Opus de 20 ms.
- Transportes locales: Wi-Fi Direct y Bluetooth LE L2CAP CoC, probados primero.
  Internet P2P usa `str0m`, señalización SDP/ICE cifrada automática mediante un
  servicio público de rendezvous (`ntfy.sh`), STUN público y sin relay TURN.
- Disparadores de intercomunicador Bluetooth con confirmación por notificación
  (por defecto) o manos libres opt-in con servicio en primer plano.
- Cadenas DSP independientes de micrófono y reproducción: ganancia,
  supresión de ruido opcional, puerta, ecualizador paramétrico, compresor y
  limitador.
- Presets Latencia/Balanceado/Calidad, búfer de dispositivo configurable,
  búfer de jitter automático por fuente y margen de latencia de calidad de
  0–200 ms.
- Invitaciones de grupo por QR, enlace o código; tramas de grupo cifradas de
  extremo a extremo con ChaCha20-Poly1305; claves protegidas con Android
  Keystore.
- Anuncios centrados en la privacidad con consentimiento de Google UMP, ocultos
  durante onboarding, flujos de permisos, sesiones activas y para usuarios
  premium.

## Cómo funciona

El workspace de Rust contiene el núcleo portable de malla, cifrado, ruteo y
audio. UniFFI expone el núcleo a Kotlin a través del crate aislado `bindings/`.
La app de Android (`android/`) es Kotlin + Jetpack Compose y es dueña de la UI,
los permisos, el servicio en primer plano de sesión, los adaptadores de
Bluetooth/Wi-Fi Direct, Google Play Billing y los anuncios. El mismo núcleo
está pensado para respaldar una futura app SwiftUI para iOS.

## Compilar desde el código fuente

Requisitos: Rust 1.96+, `cargo-ndk`, Android SDK 36, NDK 27.2.12479018,
JDK 17 y Gradle 8.11.1 (o el wrapper de Gradle del repositorio).

```bash
bash scripts/build-android.sh
```

El APK de debug se escribe en
`android/app/build/outputs/apk/github/debug/app-github-debug.apk`. Las claves de firma de
release y los IDs de unidades de anuncios de producción se pasan por variables
de entorno y secretos de GitHub Actions; nunca se commitean.

## Documentación

- [Guía de uso (inglés)](docs/en/user-guide.md)
- [Guía de uso (español)](docs/es/user-guide.md)
- [Spec de diseño (español)](docs/superpowers/specs/2026-12-20-jumpvoice-mesh-intercom-design.md)
- [Planes de implementación (español)](docs/superpowers/plans/)
- [Política de licencia (español)](docs/release/licencia-politica.md)
- [Política de Play Store y privacidad (español)](docs/release/play-store.md)
- [Contribución y CLA (español)](CONTRIBUTING.md)

Los specs de diseño y los planes de implementación se mantienen en español. El
README y las guías de uso están disponibles en inglés y español; `LICENSE` y
`CLA.md` son los textos legales autoritativos en inglés. Los textos de la UI
están localizados en inglés y español.

## Soporte

Las donaciones son opcionales y no desbloquean funciones. Si JumpVoice te
resulta útil, podés apoyar el desarrollo en
[GitHub Sponsors](https://github.com/sponsors/Agustin-Gigena). Premium es una
compra única separada de Google Play que elimina los anuncios.

## Licencia

JumpVoice es **source-available**, no open source según la definición de OSI.
Podés leer el código, usar el APK oficial y comprar premium; no podés copiar,
modificar, redistribuir ni reempaquetar el código ni la app. Ver
[`LICENSE`](LICENSE) (inglés, autoritativo) y el
[resumen de la política en español](docs/release/licencia-politica.md). Las
contribuciones requieren aceptar [`CLA.md`](CLA.md).
