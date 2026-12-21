# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Motociclistas con intercomunicador Bluetooth que necesitan hablar en grupo
mientras viajan. El caso típico es un grupo de 2–4 motos que usa el
intercomunicador de cada moto como micrófono y auricular y quiere mantener una
conversación grupal full-duplex sin cuentas ni infraestructura propia.

## Product Purpose

JumpVoice es una app Android de intercomunicación grupal full-duplex para 2–4
nodos. Conecta teléfonos mediante una mesh multi-salto sobre Wi‑Fi Direct,
Bluetooth LE L2CAP e internet P2P sin servidor, y usa el intercomunicador
Bluetooth de la moto como dispositivo de audio y como disparador de inicio
automático. El éxito de la v1 es una conversación grupal estable con audio
controlable, invitaciones simples por QR/código y funcionamiento sin cuentas ni
backend de la aplicación.

## Positioning

Intercom grupal multi-salto sin cuentas, sin backend propio y sin relay TURN,
con autoarranque por intercomunicador Bluetooth y control fino de las cadenas
de audio de micrófono y reproducción. El teléfono se integra al intercomunicador
que el motociclista ya usa en lugar de pedirle un hardware nuevo.

## Operating Context

- Uso principal en moto con intercomunicador Bluetooth emparejado; el teléfono
  suele estar guardado y la pantalla no es el punto de interacción durante la
  conversación.
- Grupos pequeños de 2–4 participantes; puede haber varios saltos cuando no hay
  enlace directo.
- Los enlaces locales se intentan primero por Wi‑Fi Direct o Bluetooth LE L2CAP;
  internet P2P se usa cuando los teléfonos no están cerca.
- La app se configura una vez (nombre, preset de audio, permisos, grupo y, si
  aplica, disparador Bluetooth) y después se usa con controles mínimos de
  iniciar, silenciar y detener sesión.
- El audio pasa por un intercomunicador Bluetooth en modo llamada (HFP/SCO), que
  suele imponer audio mono de 8/16 kHz y una latencia variable según el modelo.
- La distribución es source-available: APK oficial gratuito con publicidad
  mínima y compra única premium para quitar anuncios; el código se puede leer,
  pero no reutilizar ni redistribuir.

## Capabilities and Constraints

- Android 10+ (API 29+); v1 solo audio full-duplex grupal de 2–4 nodos, sin chat,
  archivos, ubicación ni cuentas.
- Transportes: Wi‑Fi Direct, Bluetooth LE L2CAP CoC e internet P2P con `str0m`,
  ICE/STUN y emparejamiento automático cifrado por servicio público (`ntfy.sh`)
  usando el código de grupo; sin TURN ni relay de audio.
- Procesamiento interno a 48 kHz, Opus en tramas mono de 20 ms, cadenas DSP
  independientes de micrófono y reproducción (ganancia, supresión de ruido
  opcional, puerta, EQ paramétrico, compresor, limitador).
- Presets Latencia / Balanceado / Calidad, búfer del dispositivo configurable
  (5–100 ms), búfer de jitter automático por fuente y latencia extra de calidad
  de 0–200 ms.
- Invitaciones de grupo por QR, enlace o código; secretos de grupo cifrados con
  Android Keystore; frames de grupo con ChaCha20-Poly1305.
- Autoarranque por intercomunicador Bluetooth en dos modos: confirmación por
  notificación (por defecto) o manos libres con servicio en primer plano
  persistente opt-in.
- El inicio manual debe funcionar con el audio del teléfono cuando no hay
  intercomunicador/SCO disponible; los disparadores Bluetooth sí exigen el
  enlace SCO y detienen la sesión si se pierde, sin pasar al altavoz.
- Límite conocido: sin cancelación de eco acústico; full-duplex requiere
  auricular o intercomunicador Bluetooth.
- La app se localiza en inglés y español; el repo usa Conventional Commits y
  prohíbe `unsafe` y trucos de memoria en el código Rust propio.

## Brand Commitments

- Nombre: JumpVoice.
- Licencia source-available con copyright de Agustin Gigena; las contribuciones
  requieren CLA.
- Dirección visual solicitada por el usuario: references vinculantes a la
  estética de producto de https://itsfree.dev/es y a la paleta de
  https://omp.sh/. El mundo visual concreto, tipografía y componentes se
  definen en `DESIGN.md`/`new-work`, no en este archivo.
- El APK oficial gratuito incluye publicidad mínima; premium es una compra
  única de 5 USD que quita anuncios. Las donaciones son opcionales y no
  desbloquean funciones.

## Evidence on Hand

- Especificación de diseño:
  `docs/superpowers/specs/2026-12-20-jumpvoice-mesh-intercom-design.md`.
- Guías de uso con capturas:
  `docs/en/user-guide.md`, `docs/es/user-guide.md` y
  `docs/assets/user-guide/`.
- README visual: `README.md`.
- Planes de implementación: `docs/superpowers/plans/`.
- APK debug 1.0.0 publicado como pre-release `v1.0.0`.
- No hay aún logotipo, assets de marca ni `DESIGN.md`; no hay testimonios,
  métricas de usuarios ni estudios de mercado que se puedan citar.

## Product Principles

1. La conversación y el intercomunicador mandan: la interfaz debe exigir la
   menor atención posible durante la moto y el audio debe ser predecible.
2. Sin cuentas ni backend de la aplicación: pertenecer al grupo es poseer la
   invitación; el usuario controla sus dispositivos y su audio.
3. La red se adapta al contexto: enlace local cuando existe, internet directo
   cuando no, y estados explícitos cuando una ruta no es possible.
4. El control de audio es una función de producto, no un extra: presets y
   cadenas avanzadas deben ser comprensibles y persistentes.
5. Privacidad y costes explícitos: publicidad mínima, permisos justificados y
   límites técnicos declarados sin promesas que la app no pueda cumplir.

## Accessibility & Inclusion

La app usa recursos localizados en inglés y español y un tema claro/oscuro de
alto contraste. El escáner QR queda bloqueado en vertical. No hay un estándar
de accesibilidad formal confirmado para la v1.
