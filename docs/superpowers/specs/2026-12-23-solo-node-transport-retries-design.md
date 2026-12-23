# JumpVoice — Diseño de sesión sola y reintento periódico de transportes

- **Fecha:** 2026-12-23
- **Estado:** Aprobado para planificación de implementación
- **Responsable:** Agustin Gigena
- **Repositorio objetivo:** `Agustin-Gigena/JumpVoice`
- **Idioma de specs:** español

## 1. Problema

Cuando un usuario inicia una sesión y no hay ningún otro dispositivo del
grupo, JumpVoice prueba Wi‑Fi Direct, Bluetooth LE L2CAP e Internet P2P. Ningún
transporte se conecta, porque no hay pares, y el estado actual queda como
“Conectando…” con avisos de fallback. Además, el intento de Internet P2P se
realiza una sola vez: si falla el arranque de la oferta o el emparejamiento no
se rearma, no se vuelve a intentar mientras la sesión siga activa.

La sesión debe seguir activa aunque el nodo esté solo, sin tratar la ausencia de
pares como un error, y debe reintentar periódicamente los transportes superiores
para mejorar la conexión si aparece un par o una ruta mejor.

## 2. Objetivos

- Mantener la sesión en estado `ACTIVE` indefinidamente cuando no hay pares.
- Mostrar un estado claro de espera: **“Esperando compañeros…”**.
- Respetar la jerarquía **Wi‑Fi Direct > Bluetooth LE L2CAP > Internet P2P**.
- Reintentar los transportes superiores cada **30 segundos** mientras haya un
  transporte inferior activo o no haya ninguno.
- Probar transportes superiores como candidatos breves sin cortar el audio del
  transporte activo.
- Al establecerse un transporte superior, detener inmediatamente el transporte
  inferior y usarlo como único portador activo.
- Reintentar en silencio la oferta y el emparejamiento de Internet P2P cuando
  fallen o no haya red.
- No emitir errores, notificaciones ni anuncios de voz por los reintentos
  periódicos.

## 3. No objetivos

- Cambiar el stack de audio, el códec o la lógica de mesh del core Rust.
- Soporte de transporte múltiple simultáneo como portador de audio.
- Cambiar el orden de preferencia configurado ni la UI de ajustes avanzados.
- Agregar timeout de sesión o cierre automático cuando no hay pares.
- Implementar un backend, cuentas o señalización distinta de `ntfy.sh`.

## 4. Decisiones clave

| Área | Decisión |
|---|---|
| Orden de transporte | Wi‑Fi Direct (prioridad 0), Bluetooth LE L2CAP (prioridad 1), Internet P2P (prioridad 2). |
| Sesión sola | La sesión permanece `ACTIVE`; nunca se llama a `postSessionFailure` ni se detiene el core por falta de pares. |
| Portador activo | Hay como máximo un transporte portador de audio a la vez. |
| Candidatos | Los transportes superiores pueden iniciarse brevemente como candidatos mientras el portador actual sigue activo. |
| Promoción | Cuando un candidato obtiene un enlace autenticado, se detiene el portador inferior y se promueve el candidato. |
| Reintento | Ciclo periódico de 30 s para probar transportes superiores y rearmar Internet si corresponde. |
| Ventanas de sondeo | Wi‑Fi Direct: 8 s. Si no conecta y el portador es inferior, Bluetooth: 7 s. |
| Silencio en espera | Sin TTS, notificaciones ni errores por sondeos o reintentos; solo cambia el estado visual. |
| UI principal | Sin transportes conectados en sesión activa: “Esperando compañeros…”. Con enlace: “Conectado · …”. |
| Internet P2P | Si `startInternetOffer` falla o no hay red, se reintenta en el siguiente ciclo; no se reporta fallo de sesión. |

## 5. Arquitectura y componentes

### 5.1 Política pura de transportes

Nuevo archivo `android/app/src/main/java/com/agustingigena/jumpvoice/session/TransportPolicy.kt`.

Responsabilidad: concentrar la jerarquía, los tiempos y las decisiones puras
sobre qué transporte corresponde como portador, candidato o siguiente paso.
No conoce Android, adaptadores ni coroutines.

Contendrá:

- Orden de prioridad `WIFI_DIRECT`, `BLE_L2CAP`, `INTERNET`.
- Constantes de tiempo:
  - gracia inicial para Bluetooth: 8 s;
  - gracia inicial para Internet: 15 s;
  - intervalo de reintento: 30 s;
  - ventana de sondeo Wi‑Fi Direct: 8 s;
  - ventana de sondeo Bluetooth: 7 s.
- Funciones puras para:
  - obtener el siguiente transporte inferior ante una caída;
  - listar los transportes superiores al portador actual;
  - decidir si debe iniciarse un ciclo de sondeo según el portador y el tiempo
    transcurrido;
  - indicar si un portador debe promoverse al estar presente en
    `connectedLinkKinds()`.

### 5.2 Supervisor en `SessionCoordinator`

`SessionCoordinator` deja de usar los flags de fallback de una sola pasada
(`bleFallbackStarted`, `internetFallbackTriggered`) y pasa a manejar un único
job supervisado por sesión.

Responsabilidades del coordinador:

- Iniciar el transporte de mayor prioridad disponible al comenzar la sesión.
- Mantener el estado `transportStates` y `connectedTransports` actualizados.
- Ejecutar el ciclo de 30 s:
  - si el portador es Wi‑Fi Direct, no probar superiores;
  - si el portador es Bluetooth, probar solo Wi‑Fi Direct;
  - si el portador es Internet o no hay portador, probar Wi‑Fi Direct (8 s) y
    luego Bluetooth (7 s), manteniendo Internet o el estado de espera sin
    cortar la sesión.
- Al iniciar un candidato, registrar el adaptador y su estado, sin modificar el
  portador actual.
- Al detectar en `core.connectedLinkKinds()` que el candidato tiene un enlace
  autenticado:
  - detener el adaptador del portador inferior y cualquier otro candidato;
  - cerrar el emparejamiento de Internet si correspondía;
  - fijar el candidato como nuevo portador;
  - limpiar avisos de fallback y publicar el estado.
- Al finalizar la ventana de sondeo sin enlace del candidato:
  - detener el adaptador candidato;
  - mantener el portador actual y publicar el estado;
  - programar el siguiente ciclo 30 s después del inicio del anterior.
- Ante la caída del portador activo:
  - descender de inmediato al siguiente transporte inferior disponible;
  - si el portador era Internet, rearmar la oferta de Internet;
  - reanudar el ciclo de mejora de 30 s.

Todos los cambios de portador y de adaptadores se ejecutan bajo el `Mutex` del
coordinador. Las callbacks de transporte solo notifican y reprograman la
evaluación, igual que el patrón actual.

### 5.3 Internet P2P

- `startInternetFallback` se convierte en una operación idempotente de
  aseguramiento:
  - si `core.internetState()` ya es `connecting`, `reconnecting` o `connected`,
    no se crea otra oferta;
  - si es `none`, `unavailable` o `closed`, se intenta crear una oferta nueva;
  - si `startInternetOffer()` lanza una excepción o devuelve vacío, se registra
    solo en diagnóstico y se reintenta en el próximo ciclo de 30 s.
- `InternetPairing` conserva su stream de `ntfy.sh` y su reconexión interna
  mientras la oferta siga activa.
- Cuando Internet es candidato y se promueve, el `InternetPairing` se conserva
  asociado al enlace activo hasta que se cierre la sesión o se promueva un
  transporte local superior.
- Cuando se detiene Internet como portador o candidato, se cierra el
  emparejamiento anterior para evitar suscripciones duplicadas.

### 5.4 UI y textos

- `SessionControls.kt` cambia `connectionStatusText`:
  - sesión activa sin `connectedTransports`: `R.string.connection_status_waiting`;
  - sesión activa con transportes: `R.string.connection_status_connected` como
    hoy.
- Nuevos strings en `values/strings.xml` y `values-es/strings.xml`:
  - inglés: `Waiting for teammates…`
  - español: `Esperando compañeros…`
- Los reintentos no modifican `transportFallback` ni `transportNotice`, por lo
  que no parpadea un aviso de error cada 30 s.
- Mientras no hay ningún enlace activo, el coordinador no emite
  `playTransportFallback` ni notificaciones de fallback. Se mantiene el
  comportamiento de aviso solo al perder un enlace que estaba activo.
- La pantalla de Internet P2P sigue mostrando el estado técnico de la sesión,
  pero no muestra un error rojo por estar a la espera de pares.

## 6. Flujo de estados

### 6.1 Inicio en solitario

1. Sesión `ACTIVE`; se inicia Wi‑Fi Direct.
2. A los 8 s sin enlace, se detiene Wi‑Fi Direct y se inicia Bluetooth LE L2CAP.
3. A los 15 s sin enlace, se detiene Bluetooth y se inicia Internet P2P.
4. Sin pares, `connectedTransports` permanece vacío y la UI muestra
   **“Esperando compañeros…”**.
5. Cada 30 s se ejecuta un ciclo de sondeo: Wi‑Fi Direct 8 s → Bluetooth 7 s →
   vuelta a Internet si no hubo enlace.
6. Si aparece un par durante cualquier ventana, se promueve el transporte que
   consiguió el enlace y se detiene el inferior.

### 6.2 Internet conectado y aparece Wi‑Fi Direct

1. Internet sigue siendo el portador activo y transmitiendo audio.
2. En el siguiente ciclo de 30 s se inicia Wi‑Fi Direct como candidato por 8 s.
3. Si no conecta, se detiene el candidato y se prueba Bluetooth por 7 s.
4. Si Wi‑Fi Direct conecta, su enlace aparece en `connectedLinkKinds()`; se
   detiene el adaptador de Internet, se cierra su emparejamiento y Wi‑Fi Direct
   pasa a ser el único portador.
5. Si Bluetooth conecta, se detiene Internet y Bluetooth es el portador; en el
   siguiente ciclo de 30 s se sigue probando solo Wi‑Fi Direct.

### 6.3 Caída de un portador

1. Wi‑Fi Direct activo cae: se inicia Bluetooth y se sigue el flujo inferior
   hacia Internet si no conecta.
2. Bluetooth activo cae: se inicia Internet.
3. Internet activo cae: se rearma la oferta en el siguiente intento y la sesión
   continúa en espera.
4. En todos los casos, el ciclo de mejora de 30 s se mantiene activo y la sesión
   no se cierra.

## 7. Manejo de errores y casos límite

- **Sin permisos de Wi‑Fi Direct o Bluetooth:** ese transporte se marca
  `PERMISSION_DENIED` y se continúa con el siguiente; la sesión sigue activa y
  el ciclo vuelve a consultar los permisos en intentos posteriores.
- **Adaptador no disponible o excepción al iniciar:** se marca `UNAVAILABLE`, se
  detiene el candidato si quedó iniciado y se continúa; no se publica fallo de
  sesión.
- **Sin red o error de `ntfy.sh`:** se registra en diagnóstico y se reintenta en
  el próximo ciclo; no se corta la sesión ni se muestra error rojo.
- **Usuario pulsa Detener:** se cancela el job de transporte, se cierran todos
  los adaptadores y el emparejamiento de Internet, y se limpia el estado como
  hoy.
- **Touch/background:** el ciclo de 30 s sigue bajo el mismo ámbito de sesión
  que el servicio en primer plano; no requiere un nuevo servicio.
- **Promoción durante sondeo:** si el candidato conecta justo cuando vence la
  ventana, gana el enlace autenticado y se cancela el cierre del candidato.

## 8. Pruebas

### 8.1 Tests puros de política

Archivo nuevo `android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportPolicyTest.kt`:

- orden de prioridad y transporte inferior siguiente;
- lista de superiores para cada portador;
- decisión de sondeo según portador y tiempo;
- no sondear superiores si el portador es Wi‑Fi Direct.

### 8.2 Tests del coordinador

En `SessionCoordinatorTest.kt`, usando adaptadores falsos con registro de
inicio/detención y un `FakeCore` que permita simular `connectedLinkKinds()`:

- sesión sola permanece `ACTIVE`, sin `postSessionFailure`;
- secuencia inicial Wi‑Fi Direct → Bluetooth → Internet y un solo portador
  activo por vez;
- a los 30 s con Internet conectado se inicia Wi‑Fi Direct como candidato sin
  detener Internet;
- candidato Wi‑Fi Direct sin enlace se detiene a los 8 s y se prueba Bluetooth
  7 s, sin cambiar de portador;
- candidato Wi‑Fi Direct con enlace autenticado detiene Internet y lo promueve;
- Bluetooth conectado sondea solo Wi‑Fi Direct;
- Internet falla al crear oferta y se reintenta en el siguiente ciclo;
- caída de Wi‑Fi Direct baja a Bluetooth; caída de Bluetooth baja a Internet;
- detener sesión cancela el ciclo y detiene todos los adaptadores;
- los sondeos de espera no disparan `playTransportFallback` ni notificaciones de
  fallo.

Actualizar los tests existentes de fallback (`fallbackStartsBluetoothAfterGraceWithoutLocalLink`,
`fallbackStartsInternetOnceAutomatically`, etc.) para reflejar la nueva
semántica de portador único y reintento.

## 9. Archivos afectados

- Nuevo: `android/app/src/main/java/com/agustingigena/jumpvoice/session/TransportPolicy.kt`
- Modificado: `android/app/src/main/java/com/agustingigena/jumpvoice/session/SessionCoordinator.kt`
- Modificado: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/SessionControls.kt`
- Modificado: `android/app/src/main/res/values/strings.xml`
- Modificado: `android/app/src/main/res/values-es/strings.xml`
- Nuevo: `android/app/src/test/java/com/agustingigena/jumpvoice/session/TransportPolicyTest.kt`
- Modificado: `android/app/src/test/java/com/agustingigena/jumpvoice/session/SessionCoordinatorTest.kt`
- Sin cambios en `core/` ni `bindings/`.
