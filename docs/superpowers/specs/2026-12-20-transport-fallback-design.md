# JumpVoice — Fallback automático de transportes

- **Fecha:** 2026-12-20
- **Estado:** Borrador para revisión del spec
- **Responsable:** Agustin Gigena
- **Repositorio objetivo:** `Agustin-Gigena/JumpVoice`
- **Idiomas:** spec en español; código y commits en inglés

## 1. Resumen

Los tres transportes de JumpVoice no serán opciones excluyentes elegidas por el usuario. La sesión usará una cadena fija de fallback, de mayor a menor prioridad:

**Wi‑Fi Direct → Bluetooth LE L2CAP → Internet P2P**

Se elimina el selector de “transporte preferido” de Ajustes. El router del núcleo mantiene la prioridad de coste ya existente (`Wi‑Fi Direct` < `Bluetooth` < `Internet`). Si no aparece ningún par conectado por transporte local después de un tiempo de espera, la app abrirá automáticamente la pantalla de Internet P2P con un código de oferta listo para compartir.

## 2. Objetivos y no objetivos

### Objetivos

- Quitar la elección manual de transporte de la configuración.
- Intentar primero Wi‑Fi Direct, luego Bluetooth LE L2CAP y, por último, Internet P2P.
- Preferir Wi‑Fi Direct sobre Bluetooth y Bluetooth sobre Internet cuando hay más de un enlace disponible.
- Cuando no haya enlace local, ofrecer Internet P2P sin que el usuario tenga que buscar manualmente el generador de oferta.
- Avisar por voz y por texto cuando se haga fallback a otro método de transporte.
- Mantener el comportamiento de multi-salto y la posibilidad de usar más de un enlace si están disponibles.

### No objetivos

- Agregar un servidor de señalización, relay TURN o conexión automática a Internet sin intercambio de oferta/respuesta.
- Agregar perfiles de preferencia por sesión o por grupo.
- Cambiar el protocolo de audio, la criptografía del grupo o el formato de los códigos de Internet P2P.
- Quitar la pantalla manual de Internet P2P para unirse a una oferta o ingresar una respuesta.

## 3. Comportamiento esperado

### 3.1 Orden y selección de transportes

- La cadena de intentos es siempre la misma y no depende de un ajuste del usuario:
  1. **Wi‑Fi Direct**
  2. **Bluetooth LE L2CAP**
  3. **Internet P2P**
- Al iniciar una sesión se arranca primero el adaptador Wi‑Fi Direct.
  - Si Wi‑Fi Direct no tiene permiso o devuelve `UNAVAILABLE`, se arranca Bluetooth inmediatamente.
  - Si Wi‑Fi Direct arranca pero no hay ningún enlace autenticado con un par local dentro de `LOCAL_BLE_GRACE_MS = 8_000 ms`, se arranca Bluetooth como fallback, manteniendo Wi‑Fi Direct activo para no perder un enlace que pueda aparecer después.
  - Si Wi‑Fi Direct establece un enlace autenticado antes de ese plazo, no se arranca Bluetooth en ese momento. Si más tarde se pierde el último enlace local, el ciclo de fallback vuelve a intentar Bluetooth.
- Una vez arrancados, los adaptadores locales siguen activos hasta detener la sesión; el router elige Wi‑Fi Direct sobre Bluetooth cuando ambos ofrecen un camino al mismo par.
- El coste de transporte del núcleo se mantiene con la prioridad existente: `Wi‑Fi Direct = 0`, `Bluetooth = 30`, `Internet = 60` en `LinkSnapshot`, sin introducir un `forced_transport` desde la UI.

### 3.2 Fallback a Internet P2P

- Si después de `LOCAL_INTERNET_FALLBACK_MS = 15_000 ms` desde el inicio de la sesión no existe ningún enlace local autenticado (ni Wi‑Fi Direct ni Bluetooth), y la sesión sigue activa:
  - se genera una oferta de Internet con el mismo flujo del núcleo (`startInternetOffer()`), una sola vez por sesión;
  - se abre automáticamente la pantalla **Internet P2P** con el código de oferta y su QR ya visibles para compartir;
  - los adaptadores Wi‑Fi Direct y Bluetooth continúan activos por si aparece un par local.
- Si ya existe una oferta o un enlace de Internet activo, no se genera otra oferta automáticamente.
- Si el usuario cierra la pantalla de Internet P2P tras el fallback automático, no se le vuelve a abrir sola en la misma sesión; puede entrar manualmente desde Ajustes.
- Si `startInternetOffer()` falla, se muestra el error existente de Internet y no se reintenta en bucle; el usuario puede reintentar manualmente.
- Si un par local se conecta antes de `LOCAL_INTERNET_FALLBACK_MS`, no se genera la oferta automática.

### 3.3 Avisos de fallback

- Cada vez que el coordinador cambia a un método de menor prioridad por falta de enlace, emite un aviso por voz y uno de texto, una sola vez por destino y por sesión.
- Al iniciar Bluetooth como fallback se usa el texto localizado:
  - español: `Sin enlace Wi‑Fi Direct. Probando Bluetooth.`;
  - inglés: `No Wi-Fi Direct link. Trying Bluetooth.`
- Al abrir Internet P2P como fallback se usa:
  - español: `Sin conexión local. Abriendo Internet P2P.`;
  - inglés: `No local connection. Opening Internet P2P.`
- El aviso de texto se muestra en la pantalla de Inicio junto a `SessionControls` y también en `InternetScreen` si esa pantalla está abierta; se conserva mientras dure la sesión y se limpia al detenerla o iniciar una nueva.
- La locución usa la misma salida de voz/SCO y la misma cola serializada que el anuncio de ingreso al grupo y los avisos `{alias} se unió al grupo`. No debe cortar un anuncio en curso ni superponerse con otro.
- No se emite aviso si el transporte ya estaba activo, si no hubo fallback o si un par local se conectó antes del cambio.

### 3.4 Configuración

- Eliminar el selector de tres botones de radio de “Transporte preferido” en `SettingsScreen`.
- En su lugar mostrar una tarjeta informativa no interactiva con el texto localizado:
  - español: `Conexión automática: Wi‑Fi Direct → Bluetooth → Internet P2P`;
  - inglés: `Automatic connection: Wi‑Fi Direct → Bluetooth → Internet P2P`.
- Eliminar `TransportPreference` del modelo de ajustes, `SessionPreferences`, `AppState` y las llamadas `setTransportPreference`.
- El valor antiguo del DataStore puede quedar ignorado; no se requiere migración ni romper el almacenamiento existente.

## 4. Arquitectura

### 4.1 Núcleo Rust

- Mantener la prioridad existente de `core/src/routing/metric.rs`: `Wi‑Fi Direct` tiene menor coste que `Bluetooth`, y `Bluetooth` menor que `Internet`. El router ya elige el camino de menor coste entre los enlaces disponibles.
- Agregar una consulta de solo lectura al núcleo/FFI para que Android sepa qué enlaces autenticados existen por transporte, por ejemplo `authenticated_link_kinds()` en `Session`, expuesta como `connectedLinkKinds()` en `SessionCore`. Debe devolver únicamente los transportes con enlaces autenticados actuales, sin exponer detalle de pares ni credenciales.
- No se modifica el formato de los códigos de oferta/respuesta de Internet ni el protocolo de audio.
- No se agrega señalización automática de Internet: el intercambio de oferta/respuesta sigue siendo responsabilidad del flujo existente.

### 4.2 Android: coordinación de transportes

- `SessionCoordinator.startTransportsLocked` deja de recibir `TransportPreference` y pasa a ejecutar el fallback fijo:
  - iniciar Wi‑Fi Direct;
  - programar el inicio de Bluetooth a los `LOCAL_BLE_GRACE_MS` si no hay enlace local autenticado;
  - si el adaptador falla o no tiene permiso, avanzar inmediatamente al siguiente;
  - mantener un job de vigilancia mientras la sesión esté activa para detectar ausencia de enlaces locales y disparar el fallback de Internet a los `LOCAL_INTERNET_FALLBACK_MS`.
- Los jobs de fallback se cancelan al detener la sesión, al cambiar de estado y al iniciarse una nueva sesión. No deben quedar timers ni coroutines huérfanas.
- El fallback de Internet llama una sola vez a `startInternetOffer()` y publica el código resultante en el estado de la sesión/UI; no llama al núcleo desde el hilo principal.
- `SessionStatus`/estado de UI debe exponer un evento consumible de “abrir Internet P2P” con el código de oferta disponible, y limpiarlo después de que la UI lo atienda para no reabrir la pantalla en cada recomposición.
- La navegación a la pantalla Internet P2P se hace desde `JumpVoiceApp` al observar ese evento, sin meter navegación en el coordinador.
- Extender `SessionAudioCue` con un aviso de fallback de transporte que use la cola TTS compartida (`QUEUE_ADD`) y extender el estado de sesión/UI con el aviso de texto localizado; el ViewModel mapea el tipo de fallback a los recursos de idioma y lo expone a `SessionControls` e `InternetScreen`.
- Mantener los permisos actuales: si faltan permisos Wi‑Fi Direct/BLE, se registra `PERMISSION_DENIED` y se avanza al siguiente transporte; el flujo de permisos existente sigue siendo el punto para concederlos.

### 4.3 UI y textos

- Quitar de `SettingsScreen` el `TransportPreference.entries.forEach`, `TransportOption`, `transportTitle` y `transportDescription` basados en selección.
- Agregar una tarjeta estática de orden de conexión con título/descripción en inglés y español.
- Mostrar el aviso de texto de fallback en `SessionControls` y en `InternetScreen`; agregar strings localizados de los textos de la sección 3.3.
- `InternetScreen` debe mostrar el código de oferta generado automáticamente y permitir copiar/compartir el QR como hoy; no duplicar el flujo de oferta.
- Mantener la tarjeta de Ajustes para abrir Internet P2P manualmente (crear oferta, unirse o ingresar respuesta).

## 5. Manejo de errores y bordes

- Sin permiso Wi‑Fi Direct: no bloquear la sesión; se pasa a Bluetooth y, si tampoco está disponible, a la oferta de Internet.
- Bluetooth no disponible: se mantiene Wi‑Fi Direct activo y se ofrece Internet tras el timeout si no hay enlaces locales.
- Wi‑Fi Direct y Bluetooth disponibles pero ningún par conectado: el aviso de Internet se dispara una sola vez; no se repite cada 15 s.
- Un par local se conecta justo antes del timeout: se cancela el fallback automático de Internet.
- La oferta de Internet se genera solo con sesión activa; si la sesión se detiene mientras se genera, se ignora el resultado y se limpia el estado.
- Si el usuario ya inició el flujo de Internet manualmente, el fallback automático no crea una segunda oferta.
- Si se pierde un enlace local después de haber descartado Bluetooth, el vigilante vuelve a iniciar el siguiente transporte siguiendo la cadena.
- Un fallback no duplica su aviso si el transporte ya estaba activo o si se reintenta el mismo destino en la misma sesión; los avisos de voz y texto se limpian al detener la sesión.
- La UI nunca muestra los tres transportes como opciones seleccionables simultáneas; la tarjeta informativa no es clickeable.

## 6. Pruebas y aceptación

### Android

- Test de `SessionCoordinator` con reloj/coroutine de test y `SessionCore` falso:
  - Wi‑Fi Direct arranca primero;
  - Bluetooth arranca al vencer `LOCAL_BLE_GRACE_MS` sin enlace local;
  - Bluetooth arranca inmediatamente si Wi‑Fi Direct devuelve `PERMISSION_DENIED`/`UNAVAILABLE`;
  - si Wi‑Fi Direct tiene un enlace autenticado antes del plazo, Bluetooth no se inicia;
  - a los `LOCAL_INTERNET_FALLBACK_MS` sin enlaces locales se llama `startInternetOffer()` una sola vez y se publica el evento de abrir Internet;
  - con un enlace local conectado antes del timeout no se llama a `startInternetOffer()`;
  - al detener la sesión se cancelan los jobs y se limpia el evento.
- Test de avisos de fallback: Bluetooth emite `playTransportFallback` una vez; Internet lo emite una vez; no se emite si no hubo fallback; ambos avisos se encolan sin cortar el anuncio local/de participante; el estado de texto se publica y se limpia al terminar.
- Test de `SettingsStore`/ViewModel: guardar una preferencia antigua no rompe la carga; la UI no usa `TransportPreference`.
- Verificación en emulador: Ajustes muestra la tarjeta informativa sin radios; con una sesión activa sin pares locales se abre Internet P2P con el código de oferta/QR visible; al conceder/denegar permisos se comporta según la cadena.
- `./android/gradlew -p android :app:testDebugUnitTest` (o los tests específicos afectados) en verde.

### Criterios de aceptación

- No existe ninguna opción de “transporte preferido” en Ajustes.
- La cadena de intentos observada es Wi‑Fi Direct, Bluetooth y luego Internet P2P.
- Si hay enlaces locales disponibles, no se genera automáticamente una oferta de Internet.
- Si no hay enlaces locales tras 15 s, la pantalla Internet P2P se abre una vez con oferta lista para compartir.
- Cada fallback a Bluetooth o Internet produce un aviso de voz y un aviso de texto localizado, sin interrumpir otros anuncios.
- El comportamiento de Internet manual y los códigos existentes siguen funcionando.
