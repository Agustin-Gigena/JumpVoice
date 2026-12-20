# JumpVoice — Diseño de intercomunicador mesh

- **Fecha:** 2026-12-20
- **Estado:** Aprobado para planificación de implementación
- **Responsable:** Agustin Gigena
- **Repositorio objetivo:** `Agustin-Gigena/JumpVoice`
- **Idioma principal del repositorio:** inglés
- **Idiomas de la documentación:** specs y planes en español; README visual de GitHub en inglés

## 1. Resumen

JumpVoice es una app Android para intercomunicación grupal de voz full‑duplex sobre una mesh multi‑salto. Los nodos se conectan por Wi‑Fi Direct, Bluetooth LE L2CAP y enlaces peer‑to‑peer por internet sin servidor. La versión 1 apunta a Android 10+ (API 29+) y grupos de 2–4 nodos. iOS es un objetivo futuro que compartirá el núcleo Rust.

La app es gratuita y tiene anuncios. Una compra única de 5 USD elimina la publicidad. Las donaciones son opcionales. El repositorio es público y *source‑available*: cualquiera puede leer el código y usar el APK oficial, pero no reutilizar, modificar ni redistribuir el código ni publicar una compilación aparte.

## 2. Objetivos y no objetivos

### Objetivos

- Voz grupal full‑duplex de baja latencia con reenvío multi‑salto real entre nodos.
- Selección automática de transporte entre Wi‑Fi Direct, Bluetooth LE L2CAP e internet P2P, con orden de preferencia configurable y override por sesión.
- Intercomunicador Bluetooth como disparador automático de sesión y como dispositivo de entrada/salida de audio (HFP/SCO).
- Personalización profunda pero ordenada del audio: cadenas separadas de micrófono y reproducción, presets, búfer de dispositivo manual y compromiso calidad‑latencia explícito.
- Acceso al grupo protegido por invitación con clave y cifrado de extremo a extremo, sin cuentas ni backend de la aplicación.
- Núcleo Rust portable compartido entre Android y una futura app iOS.
- Cero `unsafe` y cero atajos de gestión de memoria en código propio.
- Publicidad mínima, compra premium simple, donaciones opcionales y una política de licencia clara de tipo source‑available.
- Specs y planes en español; `README.md` visual de GitHub en inglés; código, commits e issues en inglés.

### No objetivos para v1

- Implementación iOS (la arquitectura debe conservar la portabilidad, pero v1 solo publica Android).
- Chat de texto, envío de archivos, ubicación u otro tráfico que no sea audio.
- Relay TURN o cualquier servidor operado por la aplicación para medios o señalización.
- Cuentas de usuario, almacenamiento en la nube o descubrimiento de contactos del lado servidor.
- Cambio de tono, reverb u otros efectos de voz.
- Soporte certificado para más de cuatro nodos; el protocolo no debe estar limitado a cuatro, pero en v1 solo se validan 2–4 nodos.
- Varios grupos activos a la vez en un mismo dispositivo.
- Manos libres por altavoz sin cancelación de eco; el intercom full‑duplex asume auricular o intercomunicador Bluetooth.

## 3. Decisiones clave

| Área | Decisión |
|---|---|
| App Android | Kotlin, Jetpack Compose, Android 10+ (minSdk 29), servicio en primer plano para sesiones activas y autoarranque opcional. |
| Núcleo compartido | Rust, expuesto a Kotlin mediante UniFFI; bindings generados aislados en un crate separado. El futuro iOS usa SwiftUI y el mismo núcleo. |
| E/S de audio | API segura de Rust `cpal` sobre AAudio (Android) y CoreAudio (iOS), con procesamiento interno a 48 kHz. |
| Códec | Opus mediante un wrapper seguro de Rust, tramas de 20 ms, mono. |
| Supresión de ruido | `nnnoiseless` (implementación de RNNoise en Rust puro), opcional, tramas de 10 ms a 48 kHz. |
| Internet P2P | Stack WebRTC de Rust `str0m` (SDP, ICE, DTLS, canales de datos SCTP), más sockets UDP propios, obtención de candidatos por STUN público y señalización manual. Sin TURN. |
| Transportes locales | Wi‑Fi Direct para mayor ancho de banda; Bluetooth LE L2CAP CoC para descubrimiento y enlaces de bajo consumo. |
| Cripto de grupo | Clave de grupo compartida de 32 bytes entregada en la invitación; handshake con HMAC‑SHA256; AEAD ChaCha20‑Poly1305 para frames de grupo; derivación de claves por enlace con HKDF‑SHA256. |
| Autoarranque | Disparador por dispositivo Bluetooth con dos modos seleccionables: servicio en primer plano persistente (manos libres) o confirmación por notificación (por defecto). |
| Anuncios y premium | Un único banner compacto en la pantalla de inicio cuando no hay sesión; sin anuncios durante sesiones ni onboarding. Producto no consumible de Google Play Billing de 5 USD que elimina toda la publicidad. |
| Licencia | Source‑available, licencia propia que permite ver el código y usar el APK oficial; se requiere revisión legal antes de publicar. |

## 4. Arquitectura

### 4.1 Componentes y límites

1. **Núcleo Rust (`core/`)** — lógica portable e independiente de la plataforma:
   - protocolo de grupo y estado de sesión;
   - handshake, derivación de claves, framing AEAD y protección anti‑replay;
   - enrutamiento link‑state, reenvío y supresión de duplicados;
   - búferes de jitter, mezcla, cadenas DSP y codificación/decodificación Opus;
   - E/S del motor de audio mediante `cpal`;
   - transporte P2P por internet con `str0m`, gestión de sockets UDP, obtención de candidatos STUN y señalización manual SDP/ICE.
2. **Bindings Rust (`bindings/`)** — anotaciones UniFFI y pegamento generado para Kotlin/Swift. Es el único lugar donde vive el código de marshalling FFI generado; la lógica Rust propia no usa `unsafe`.
3. **App Android (`android/`)** — Kotlin y Compose:
   - UI, flujos de permisos, persistencia y almacenamiento seguro de claves;
   - servicio en primer plano y ciclo de vida de la sesión;
   - monitoreo de disparadores Bluetooth y enrutado de audio (`AudioManager`, SCO/dispositivo de comunicación);
   - adaptadores de enlace para Wi‑Fi Direct y BLE L2CAP que solo establecen enlaces, mueven bytes e informan el estado al núcleo;
   - Google Play Billing, anuncios y enlaces de donación.
4. **App iOS (futura)** — shell SwiftUI con adaptadores CoreBluetooth/MultipeerConnectivity/Network.framework, almacenamiento en Keychain y el mismo núcleo Rust.

El núcleo Rust es dueño de todas las decisiones de mesh, cripto, enrutamiento y medios. Los adaptadores de plataforma no implementan lógica de mesh.

### 4.2 Flujo de datos

- **Micrófono:** micrófono SCO Bluetooth → E/S de audio de plataforma → remuestreo a 48 kHz → cadena DSP de entrada → codificación Opus → cifrado AEAD → cabecera de mesh → siguientes saltos elegidos.
- **Reproducción:** enlace entrante → verificación/descifrado AEAD → búfer de jitter por fuente → decodificación Opus → mezcla → cadena DSP de salida → remuestreo a la tasa del dispositivo → E/S de audio de plataforma → auricular SCO Bluetooth.
- **Plano de control:** establecimiento de enlace → handshake autenticado → intercambio de vecinos/link‑state → cálculo de rutas → reenvío.
- **Adaptadores de transporte:** entregan al núcleo enlaces orientados a bytes y metadatos del enlace; los adaptadores Wi‑Fi Direct y BLE son específicos de Android, mientras que el enlace por internet está implementado en Rust.

### 4.3 Reglas de tiempo real y seguridad

- Los callbacks de audio no deben asignar memoria, bloquearse en locks, hacer E/S de archivo/red ni escribir logs.
- Usar búferes preasignados y ring buffers lock‑free seguros entre los hilos de audio, DSP y red.
- Los crates Rust propios usan `#![forbid(unsafe_code)]`.
- En código propio están prohibidos: `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- La CI ejecuta `cargo clippy` con lints de restricción para `mem::forget` y `Box::leak`, y una comprobación que rechaza los patrones prohibidos en código propio.
- El pegamento generado por UniFFI y los internals auditados de dependencias pueden contener `unsafe`; están aislados de la lógica del núcleo. No se permite FFI escrito a mano ni código de punteros crudos en código propio.

## 5. Red y mesh

### 5.1 Transportes locales

- **Wi‑Fi Direct:** transporte local principal de alto ancho de banda. La versión 1 asume que un nodo tiene como máximo una pertenencia activa a un grupo P2P (group owner o cliente); no se asumen grupos P2P concurrentes. La elección de group owner es determinista para evitar negociaciones duplicadas.
- **Bluetooth LE L2CAP CoC:** API 29+; se usa para descubrimiento de servicios y enlaces de bajo consumo. El caudal es limitado, por lo que es una alternativa y transporta como máximo unas pocas fuentes de audio. El router aplica backpressure y evita reenviar varios streams por un enlace BLE saturado.
- **Descubrimiento:** BLE advertising y service discovery de Wi‑Fi Direct usan una etiqueta rotatoria derivada de la clave del grupo. La clave del grupo nunca se anuncia. El descubrimiento local solo encuentra pares que ya poseen la invitación.

### 5.2 Internet P2P

- `str0m` aporta SDP, ICE, DTLS y canales de datos SCTP. Es Sans‑I/O: no aporta sockets, obtención de candidatos STUN ni TURN.
- El núcleo Rust aporta los sockets UDP, obtiene candidatos `host` y server‑reflexive (`srflx`) mediante un servidor STUN público e intercambia ofertas/respuestas SDP mediante códigos de emparejamiento manuales o códigos QR.
- El tráfico del mesh usa dos canales de datos WebRTC: un canal no fiable y sin orden para frames de audio y un canal fiable y ordenado para frames de control (handshake, link-state, keepalive). El framing AEAD de extremo a extremo del núcleo se mantiene por encima de DTLS.
- No se usa relay TURN. Si ICE no logra establecer una ruta directa, el enlace por internet se informa como no disponible; la app no cae silenciosamente a un relay de servidor.
- Un enlace por internet entre un nodo y cualquier miembro existente del grupo basta para que ese nodo alcance al resto de la mesh mediante reenvío; no hace falta una conexión directa por internet entre cada par de pares.
- Los códigos de emparejamiento se autentican con la clave del grupo para que un no miembro no pueda inyectar una oferta/respuesta válida. Para el emparejamiento remoto, los usuarios intercambian un código de oferta y uno de respuesta por cualquier canal fuera de banda (QR si están juntos, o copiar/pegar por una app de mensajería).

### 5.3 Enrutamiento y reenvío

- **Topología:** los nodos inundan anuncios link‑state con números de secuencia. Cada nodo construye una vista de topología y calcula caminos mínimos con una métrica ponderada configurable: RTT/pérdida medidas (EWMA), coste del transporte y penalización por salto.
- **Reenvío de audio grupal:** para cada fuente, cada nodo calcula un árbol de caminos mínimos enraizado en esa fuente. La fuente envía a sus vecinos directos; cada relay reenvía solo a los vecinos cuyo camino de vuelta a la fuente pasa por él. Esto evita duplicados y bucles de reenvío sin listas de caminos por paquete.
- **Seguridad:** los frames llevan TTL y un número de secuencia por fuente; las cachés de duplicados y el TTL limitan el daño durante transiciones de topología. Los frames de audio tardíos o duplicados se descartan antes del búfer de jitter.
- **Estabilidad de rutas:** histéresis y un umbral mínimo de mejora evitan el flapping de rutas por jitter transitorio. Ante caída de enlace o degradación sostenida de calidad, las rutas se recalculan con la topología actualizada.
- **Recuperación:** los huecos temporales durante cambios de ruta los absorbe el búfer de jitter por fuente y la ocultación de pérdidas de Opus. La sesión sigue activa si al menos un par es alcanzable; si no, la UI informa que no hay conexión.

### 5.4 Preferencia de transporte y override

- Un orden configurable por el usuario controla qué transportes se intentan primero y desempata rutas cuando la calidad medida es comparable. Orden por defecto: **Wi‑Fi Direct > Bluetooth > Internet**.
- La calidad medida del enlace tiene prioridad cuando difiere materialmente, de modo que un buen enlace directo por internet puede preferirse a una ruta local multi‑salto pobre.
- Un override por sesión restringe la sesión a un transporte (Wi‑Fi Direct, Bluetooth o Internet). Las cadenas forzadas como A→B→C se usan para probar el multi‑salto.
- Los enlaces manuales usan backoff exponencial para reconexión y dejan de reintentar cuando el usuario sale de la sesión.

## 6. Audio

### 6.1 Dispositivo y enrutado

- Los intercomunicadores Bluetooth operan en modo llamada (HFP/SCO), normalmente mono a 8 o 16 kHz. JumpVoice no promete audio hi‑fi; el hardware del intercomunicador limita la calidad.
- `AudioManager` de Android selecciona el dispositivo de comunicación y gestiona SCO. El motor de audio Rust usa `cpal` para abrir los streams de captura y reproducción; en iOS la misma API se mapea a CoreAudio.
- El procesamiento interno corre a 48 kHz. Los bordes de plataforma remuestrean desde/hacia la tasa del dispositivo con un remuestreador de streaming, evitando en lo posible una demora fija de trama completa.
- Si el intercomunicador se desconecta o falla SCO, la sesión se detiene y el micrófono se silencia. La app no pasa al altavoz del teléfono mientras hay una sesión activa.

### 6.2 Cadenas DSP

Tanto la cadena de micrófono como la de reproducción exponen parámetros independientes y un orden de procesadores fijo en v1:

1. ganancia de entrada;
2. supresión de ruido (`nnnoiseless`, opcional; tramas de 10 ms a 48 kHz);
3. puerta de ruido;
4. EQ paramétrico (varias bandas, ganancia/Q/frecuencia por banda);
5. compresor;
6. limitador.

Para la cadena de micrófono, la señal procesada se codifica con Opus (tramas mono de 20 ms) y se cifra. Para la cadena de reproducción, la entrada es la mezcla de los streams remotos decodificados; la supresión de ruido y la puerta están desactivadas por defecto en reproducción, pero siguen disponibles.

- Cambiar parámetros de la cadena surte efecto sin reiniciar la sesión.
- El orden de los procesadores es fijo; v1 no incluye un constructor de cadena por arrastrar y soltar.
- Sin cancelación de eco acústico en v1. El uso full‑duplex requiere auricular o intercomunicador Bluetooth; el uso por altavoz del teléfono no está soportado y se advierte explícitamente.

### 6.3 Búferes, presets y latencia

- **Búfer de jitter de red:** automático y por fuente. Arranca en la profundidad mínima segura y crece solo cuando el jitter o la pérdida medidos lo requieren. No es configurable por el usuario.
- **Búfer de audio del dispositivo:** configurable por el usuario (tramas o milisegundos). Si el valor es demasiado bajo para el dispositivo, la app avisa de posibles cortes. El valor mínimo seleccionable se limita a lo que la plataforma informa como viable.
- **Presets:** Latencia, Balanceado (por defecto) y Calidad. En el primer arranque el usuario elige uno; puede cambiarlo después. Los presets ajustan la configuración de trama/complejidad de Opus, FEC y tolerancia a jitter.
- **Latencia extra para calidad:** 0–200 ms. En 0, el motor busca la latencia mínima alcanzable con la configuración actual y la red medida. Valores mayores añaden margen explícito y pueden habilitar medidas de mayor calidad (por ejemplo, FEC o una trama Opus más grande).
- No hay garantía dura de milisegundos: SCO Bluetooth, la planificación de Android y el dispositivo de audio dominan la latencia total. La latencia se mide en hardware objetivo y se informa en diagnósticos.

### 6.4 Mezcla

- Decodificar cada stream remoto activo de forma independiente.
- Sumar las fuentes activas con headroom y aplicar el limitador final para evitar saturación.
- Los búferes de jitter por fuente y las comprobaciones de secuencia ocurren antes de la mezcla; los frames duplicados y malformados nunca llegan al mezclador.

## 7. Grupos, seguridad, sesión y autoarranque

### 7.1 Grupos e invitaciones

- Se pueden guardar varios grupos; solo hay un grupo activo a la vez.
- Crear un grupo genera un identificador de grupo y una clave aleatoria de 32 bytes.
- La invitación (código QR, enlace o código de texto) contiene el identificador y la clave del grupo. Un grupo guardado se puede reutilizar para conexiones automáticas.
- Las claves de grupo se guardan cifradas con Android Keystore; el port a iOS usará Keychain. Las claves nunca aparecen en logs ni analítica.
- Quitar a un miembro requiere crear una nueva clave de grupo (nueva invitación). La versión 1 no intenta forward secrecy ni rotación de claves in situ.

### 7.2 Autenticación y cifrado

- Cada instalación tiene un identificador de nodo y un nombre visible. En un enlace nuevo, los pares intercambian versión de protocolo, ID de grupo, ID de nodo, nombre visible, nonces aleatorios y un transcript HMAC‑SHA256 con la clave del grupo. Una comprobación fallida cierra el enlace.
- Una clave por enlace derivada con HKDF‑SHA256 protege los frames heartbeat/keepalive locales del enlace. Los frames de medios y control del grupo usan ChaCha20‑Poly1305 con la clave del grupo y la cabecera autenticada como AAD; los relays reenvían los payloads cifrados sin cambios. Cada frame usa un nonce aleatorio nuevo de 96 bits, y la protección anti‑replay usa números de secuencia por emisor con ventana deslizante.
- Los nodos relay reenvían payloads cifrados sin descifrar el audio. La pertenencia al grupo es el límite de confianza: los miembros comparten la clave del grupo.
- Sin cuentas ni backend, la autorización significa poseer la clave de invitación. No hay anonimato ni verificación de identidad más allá de eso.

### 7.3 Ciclo de vida de la sesión

- Una sesión vincula un dispositivo con un grupo guardado y una configuración de audio activa.
- Se puede unir por descubrimiento local, invitación o emparejamiento manual por internet. Salir detiene el audio, cierra los enlaces y vuelve al estado armado/inactivo.
- Iniciar otro grupo cierra la sesión actual.
- Un control local de silencio silencia el micrófono manteniendo activos la sesión y la reproducción.

### 7.4 Disparadores Bluetooth y autoarranque

Cada dispositivo Bluetooth emparejado puede tener un disparador con:

- estado activado/desactivado;
- grupo destino;
- acción: unirse al último grupo usado o crear un grupo nuevo como anfitrión;
- modo de autoarranque.

Detalles de la acción del disparador:

- “Unirse al último grupo” requiere un grupo guardado. Si no existe, el disparador publica una notificación de configuración y no crea un grupo en silencio.
- “Crear grupo nuevo” genera una clave de grupo nueva e inicia la sesión como anfitrión; la invitación se muestra para que otros miembros puedan unirse.

Modos de autoarranque:

1. **Confirmación por notificación (por defecto):** si la app/servicio de sesión no está ya activo, Android muestra una notificación. Tocarla inicia la sesión. Funciona dentro de las restricciones de segundo plano de Android sin un servicio persistente.
2. **Manos libres (servicio en primer plano persistente):** cuando el usuario activa el autoarranque con la app visible, JumpVoice inicia un servicio en primer plano persistente con tipos `microphone` y `connectedDevice` y una notificación permanente. El servicio está armado pero no graba hasta que se conecta el dispositivo Bluetooth configurado. Al conectarse, inicia la sesión automáticamente. Este modo explica al usuario su notificación y su coste de batería.

Restricciones de la plataforma Android:

- Android 14+ no permite crear un servicio en primer plano de micrófono desde segundo plano. El servicio de manos libres debe iniciarse con la app visible.
- Tras reiniciar, Android no permite reiniciar el servicio en primer plano de micrófono desde `BOOT_COMPLETED`. JumpVoice publica una notificación normal de recordatorio; el usuario abre la app una vez para rearmar.
- Companion Device Manager puede ayudar con la presencia del dispositivo, pero no elimina la restricción de micrófono “mientras está en uso”; no se usa como garantía principal de captura manos libres.
- Al desconectarse el disparador, la sesión se detiene y el micrófono se silencia. La app no pasa al altavoz del teléfono.
- La gestión agresiva de batería de algunos fabricantes puede matar trabajo en segundo plano. La app ofrece orientación; no solicita exenciones privilegiadas.

### 7.5 Persistencia

- DataStore/Room almacena grupos, disparadores, perfiles de audio, preferencias de transporte y ajustes de diagnóstico.
- Las claves de grupo se cifran con Android Keystore; no se guardan secretos en texto plano.
- Sin sincronización en la nube, cuentas ni copias de seguridad del lado servidor.

## 8. Interfaz de usuario

- **Onboarding:** explica por qué se necesita cada permiso, pide el preset de audio inicial y configura el nombre visible.
- **Inicio:** estado (desarmado, armado, activo), grupo activo, ruta/transporte actual y cantidad de saltos, silenciar, salir, invitar (QR/enlace) y estado del autoarranque.
- **Ajustes básicos:** grupos, disparadores Bluetooth, preset de audio, búfer del dispositivo, preferencia de transporte y override de transporte por sesión.
- **Ajustes avanzados:** cadenas de micrófono y reproducción (ganancia, supresión de ruido, puerta, EQ, compresor, limitador), latencia extra para calidad, tamaño de búfer y diagnósticos (enlaces, RTT, pérdida, jitter, underruns, versión de protocolo).
- **Permisos según la versión de Android:**
  - Android 10–12: ubicación para descubrimiento Wi‑Fi Direct, además de permisos Bluetooth.
  - Android 12+: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`.
  - Android 13+: dispositivos Wi‑Fi cercanos y notificaciones.
  - En tiempo de ejecución: micrófono.
- Si se deniega un permiso, la UI explica qué función queda desactivada; no falla ni degrada silenciosamente.

## 9. Monetización, licencia y política del repositorio

### 9.1 Anuncios y premium

- Las compilaciones gratuitas muestran como máximo un banner compacto en la pantalla de inicio mientras no hay sesión activa.
- Los anuncios se ocultan durante onboarding, flujos de permisos, sesiones activas y para usuarios premium.
- Sin intersticiales, anuncios de vídeo, pop‑ups ni anuncios sobre controles. La frecuencia de refresco se mantiene baja y dentro de la política de la red publicitaria.
- La personalización de anuncios usa el flujo de consentimiento del SDK (Google UMP).
- Premium es un único producto no consumible de Google Play Billing con precio de 5 USD. Elimina todos los anuncios, se restaura mediante la cuenta de Google Play del usuario y no requiere cuenta ni servidor de JumpVoice. Un APK instalado por sideload no puede usar Play Billing.
- Como el código fuente es público, una compilación modificada puede técnicamente quitar anuncios o saltarse la compra. La licencia lo prohíbe; la app no afirma tener DRM.
- Esta política de anuncios/billing debe validarse contra las políticas vigentes de Google Play antes de publicar.

### 9.2 Donaciones

- GitHub Sponsors se habilita mediante `FUNDING.yml`; el README y una pantalla “Apoyar” dentro de la app enlazan a la página de donación.
- Las donaciones no desbloquean funciones digitales, por lo que no están ligadas a Play Billing. El enlace final dentro de la app debe cumplir la política de Google Play en el momento del lanzamiento.

### 9.3 Política de licencia

- El proyecto es **source‑available**, no open source según OSI.
- Permitido: ver el código fuente; descargar y usar el APK compilado oficial para fines lícitos; comprar premium.
- No permitido: copiar, modificar, reutilizar o distribuir el código fuente; publicar una app derivada o una compilación separada; quitar anuncios o reempaquetar el APK oficial.
- Antes de publicar se añadirá una licencia propia y el aviso de copyright. La revisión legal es un requisito de lanzamiento. El texto inglés de la licencia es el autoritativo; una traducción al español es solo informativa.
- Las contribuciones requieren un acuerdo de licencia de contribuyente (CLA) para que el titular pueda seguir licenciando el proyecto.

### 9.4 Idiomas y documentación

- El inglés es el idioma principal del repositorio para código, identificadores, comentarios, mensajes de commit, issues y pull requests.
- El `README.md` es el documento visual de GitHub y se mantiene en inglés.
- Los specs y los planes de implementación se escriben solo en español, sin duplicados en inglés.
- Los textos de la UI usan recursos de strings de Android, con inglés y español en v1.
- La licencia se mantiene en inglés como texto legal autoritativo; no es un documento de diseño.

### 9.5 Publicación

- Repositorio objetivo: `Agustin-Gigena/JumpVoice`.
- El nombre anterior `MeshIntercom` se descartó porque “Mesh Intercom” es un producto/función de Sena y existe un repositorio de GitHub similar.
- `JumpVoice` no tenía coincidencia exacta en GitHub ni en Google Play en la búsqueda previa a la publicación. Las comprobaciones de marca registrada y dominio siguen siendo requisitos de lanzamiento antes de salir en Play Store.
- No se suben al repo claves de firma, keystores, credenciales de Play Console ni secretos de redes publicitarias.

## 10. Manejo de errores

| Condición | Comportamiento |
|---|---|
| Desconexión del intercomunicador Bluetooth o fallo de SCO | Detener la sesión, silenciar el micrófono, notificar al usuario y quedar armado si aplica. Sin fallback al altavoz. |
| El disparador se activa con el servicio desarmado | El modo de confirmación por notificación muestra una acción para iniciar; el modo manos libres no puede iniciar captura desde segundo plano por diseño. |
| Permiso denegado | Explicar la función desactivada; bloquear el armado/inicio de sesión solo para la capacidad afectada. |
| Pérdida de enlace | Marcar al vecino como caído, recalcular rutas con histéresis y reconectar con backoff exponencial. La sesión sigue si quedan otros pares alcanzables. |
| Fallo de ICE por internet | Informar el enlace por internet como no disponible. Sin fallback TURN; sugerir un enlace local o reintentar el emparejamiento. |
| Underruns de audio | Informar underruns en diagnósticos y avisar que el búfer manual del dispositivo es demasiado pequeño; sugerir un valor mayor. |
| Jitter/pérdida | Crecimiento automático del búfer de jitter, descarte de frames tardíos y ocultación de pérdidas de Opus. |
| Frames inválidos, repetidos o en bucle | Descartar antes del DSP; aplicar límites de tamaño, TTL, ventanas anti‑replay y rate limits en el plano de control. |
| Clave de grupo incorrecta o ausente | Rechazar la invitación/handshake; no exponer material de claves en errores. |
| Fallo de Keystore/almacenamiento | Fallar cerrado; no guardar claves en texto plano. |
| Reinicio con autoarranque armado | Publicar una notificación normal de recordatorio; el usuario abre la app para rearmar. |
| Muerte de procesos en segundo plano por fabricante | Explicar ajustes de optimización de batería; no prometer inmunidad al comportamiento del fabricante. |

## 11. Pruebas y CI

### 11.1 Pruebas Rust

- Tests unitarios de framing cripto (manipulación, replay, clave incorrecta), handshake, parseo de invitaciones, framing Opus, bloques DSP y comportamiento del jitter.
- Simulación de red determinista con enlaces virtuales: latencia, pérdida, reordenación, duplicación, partición, cambios de ruta y topologías multi‑salto forzadas. Verificar que el reenvío por árbol de caminos mínimos no tiene bucles ni entregas duplicadas.
- Comprobaciones de `unsafe`/reglas de memoria: compilar con `#![forbid(unsafe_code)]` y ejecutar Clippy/comprobaciones de patrones prohibidos.

### 11.2 Pruebas Android

- Tests JVM/Robolectric de persistencia, parseo de invitaciones, configuración de disparadores, gating de permisos y estado de UI.
- Tests instrumentados en emulador de onboarding, permisos, flujo de invitación, ciclo de vida del servicio de sesión y lógica de autoarranque usando adaptadores falsos de enlace, audio y disparador Bluetooth.
- El comportamiento real de las radios no se puede validar en emulador: enlaces Wi‑Fi Direct entre dispositivos, caudal BLE L2CAP CoC, audio Bluetooth SCO, autoarranque real y multi‑salto real requieren dispositivos físicos.

### 11.3 Niveles de GitHub Actions

1. **En cada pull request (runner alojado en GitHub):**
   - formato Rust, Clippy, tests unitarios y comprobaciones de APIs prohibidas;
   - lint Android, tests unitarios, tests Robolectric y builds debug;
   - compilación cruzada nativa para targets Android.
2. **Job de instrumentación en emulador:** API 29, 34 y 35 usando una action de emulador con KVM. Cubre flujos no radio con adaptadores falsos.
3. **Laboratorio de dispositivos físicos (runner self‑hosted):** 2–4 teléfonos Android conectados por USB. Ejecuta pruebas de radios, SCO, autoarranque, multi‑salto forzado A→B→C, soak y latencia. Se dispara manualmente o de noche en ramas protegidas; los pull requests de forks nunca deben ejecutarse en este runner.
4. **Sin dependencia de Firebase Test Lab:** está deprecado y su cierre está previsto para 2027.

### 11.4 Comprobaciones manuales de release

- Verificar ambos modos de autoarranque en dispositivos físicos, incluido el reinicio/rearme.
- Verificar selección de group owner/cliente Wi‑Fi Direct, enlaces BLE L2CAP y casos de éxito/fallo de ICE por internet.
- Verificar que los anuncios se ocultan durante sesiones activas y que la compra/restauración de premium los elimina.
- Ejecutar un soak de 30 minutos con 2–4 dispositivos y registrar latencia, cortes, CPU y observaciones de batería.

## 12. Criterios de aceptación para v1

- Las builds Android 10+ se instalan y completan el onboarding en los dispositivos de prueba.
- Se puede crear un grupo, invitarlo por QR/enlace/código, guardarlo, unirse y reutilizarlo con disparadores; una clave incorrecta se rechaza.
- Dos nodos sostienen audio grupal full‑duplex por enlace local; tres nodos se comunican mediante una cadena multi‑salto forzada A→B→C; cuatro nodos están soportados en la matriz validada.
- El arranque automático funciona en modo notificación y en modo manos libres cuando el servicio persistente está armado. La desconexión del intercomunicador detiene la sesión sin pasar al altavoz del teléfono. El reinicio muestra el recordatorio de rearme.
- Las cadenas de micrófono y reproducción son independientes e incluyen ganancia, supresión de ruido opcional, puerta, EQ paramétrico, compresor y limitador.
- Los presets funcionan, Balanceado es el valor por defecto tras la elección inicial, el búfer del dispositivo es configurable, el búfer de jitter se adapta automáticamente y la latencia extra para calidad funciona en 0 ms y en valores mayores.
- Se respetan el orden de preferencia de transporte y el override por sesión.
- Nunca aparece un anuncio durante onboarding, permisos o una sesión activa. La compra premium elimina todos los anuncios y se restaura correctamente en una build instalada desde Play.
- Ningún código Rust propio usa `unsafe` ni constructos prohibidos de gestión de memoria; la CI está en verde.
- Las sesiones muestran explícitamente el estado de ruta/transporte, manejan pérdida de enlace y fallo de NAT sin fallar, y sobreviven a un soak de 30 minutos.
- El build `./gradlew :app:assembleDebug` produce `android/app/build/outputs/apk/debug/app-debug.apk`; el APK se instala y arranca en un emulador o dispositivo Android 10+.

## 13. Riesgos y mitigaciones

| Riesgo | Mitigación |
|---|---|
| `str0m` no está probado en CI en Android/iOS y no aporta sockets, STUN ni TURN | Spike temprano en Rust de sockets UDP, STUN `srflx`, intercambio SDP manual y DataChannels en dispositivos Android físicos. Mantener una interfaz `InternetLink` para que los SDK WebRTC de plataforma puedan reemplazarlo sin cambiar la lógica del núcleo. |
| Restricciones de servicio en primer plano de micrófono en Android 14+ y muerte de procesos por fabricantes | Ofrecer el modo notificación por defecto; manos libres es opt‑in con explicación explícita; no iniciar servicios de micrófono desde segundo plano; documentar orientación por fabricante. |
| La concurrencia de Wi‑Fi Direct varía por dispositivo | Asumir una pertenencia a grupo P2P por nodo en v1; usar BLE/internet para enlaces adicionales y dejar que el enrutamiento se adapte. |
| El caudal de BLE L2CAP no soporta muchos streams reenviados | Usar BLE como descubrimiento/alternativa, aplicar backpressure y preferir enlaces de mayor capacidad para múltiples streams. |
| `cpal` podría no exponer todos los ajustes de AAudio necesarios para latencia mínima | Validar latencia en dispositivos objetivo pronto; usar un wrapper seguro o un crate seguro alternativo si hace falta; nunca introducir `unsafe` propio. |
| La latencia y calidad de SCO Bluetooth varían por auricular/teléfono | Medir en hardware objetivo; no prometer latencia fija; exponer diagnósticos y presets. |
| El código público permite quitar anuncios/IAP en builds modificadas | Aceptarlo como riesgo de licencia/negocio; los términos legales lo prohíben; no se afirma aplicación técnica. |
| Falta de revisión legal formal de licencia y nombre | La revisión legal y las comprobaciones de marca/dominio son requisitos de lanzamiento antes de Play Store. |
| El port a iOS requiere trabajo sustancial de plataforma | Mantener la lógica de plataforma fuera del núcleo Rust y definir interfaces; tratar iOS como una fase futura separada. |

## 14. Trabajo futuro (no v1)

- App iOS con SwiftUI, CoreAudio a través del motor de audio Rust y adaptadores de radio de iOS.
- Chat, envío de archivos y ubicación compartida sobre la misma mesh, si se añaden más adelante.
- Rotación de claves/forward secrecy opcional y administración de grupos más rica.
- Soporte y validación más allá de cuatro nodos.
- Cualquier fallback opcional a relay sería una decisión de producto separada y queda explícitamente excluido de v1.
