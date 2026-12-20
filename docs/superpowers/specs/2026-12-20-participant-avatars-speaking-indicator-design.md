# JumpVoice — Avatares de participantes e indicador de hablante

- **Fecha:** 2026-12-20
- **Estado:** Borrador para revisión del spec
- **Responsable:** Agustin Gigena
- **Repositorio objetivo:** `Agustin-Gigena/JumpVoice`
- **Idiomas:** spec en español; código y commits en inglés

## 1. Resumen

Durante una sesión activa, JumpVoice mostrará una fila compacta con los avatares de los participantes que estén conectados en ese momento. Cada avatar será un círculo con iniciales y un color determinístico derivado del `NodeId`; el hablante activo se resaltará con el color de acento. El nombre visible se compartirá cifrado dentro del grupo y el núcleo Rust detectará quién está hablando a partir del audio decodificado por nodo.

La función no agrega cuentas, fotos, permisos nuevos ni servidores. Los nodos desconectados dejan de mostrarse; no se conserva un historial de participantes.

## 2. Objetivos y no objetivos

### Objetivos

- Mostrar únicamente nodos conectados actualmente en la sesión activa, además del nodo local.
- Identificar visualmente al participante que está hablando con latencia perceptible baja.
- Compartir el nombre visible dentro del grupo sin salir del cifrado existente.
- Anunciar por voz `{alias} se unió al grupo` cuando un participante remoto se conecta, sin superponer avisos.
- Mantener el comportamiento con grupos de 2–4 nodos y reenvío multi-salto.
- Ser accesible para TalkBack y legible en tema claro y oscuro.
- No romper el audio ni la sesión cuando un nodo 1.0.0 reciba el nuevo mensaje de presencia.

### No objetivos

- Fotos de perfil, avatares personalizados, emojis elegidos por el usuario ni cuentas.
- Mostrar participantes desconectados, historial de asistencia o roster persistente.
- Estado de silencio remoto, chat, reacciones, historial o notificaciones visuales persistentes de entrada/salida.
- Cambiar el cifrado del audio o introducir un servidor de presencia.
- Mostrar la lista fuera de una sesión activa.

## 3. Comportamiento esperado

### 3.1 Participantes visibles

- **Nodo local:** se muestra mientras `SessionPhase` sea `ACTIVE`. Usa el `displayName` guardado en ajustes; si está vacío, usa el texto localizado `Vos` / `You`.
- **Nodo remoto:** se muestra solo si está conectado actualmente:
  - existe un enlace autenticado directo con ese nodo, o
  - existe un camino vigente desde ese nodo hacia el nodo local en el router de la mesh y se recibió una presencia suya dentro de `PRESENCE_TTL_MS`.
- Al desconectarse un vecino directo, su avatar se quita inmediatamente. Un nodo multi-salto sin presencia durante `PRESENCE_TTL_MS` se quita sin esperar más.
- No se guarda un roster persistente entre sesiones. Al terminar la sesión la lista queda vacía.
- El nodo local se muestra primero. Los remotos se ordenan por nombre visible (comparación sin distinguir mayúsculas) y, como desempate, por `NodeId`.
- Si un nodo remoto todavía no anunció nombre, se muestra `Nodo ABCD` con los primeros cuatro caracteres hexadecimales de su `NodeId`.

### 3.2 Avatar

- Círculo de 48 dp con iniciales de hasta dos palabras del nombre visible (primera letra de la primera y la última palabra, en mayúsculas); si no hay letras, usa `?`.
- El color de fondo se deriva determinísticamente de los bytes del `NodeId` sobre una paleta fija de seis colores con contraste suficiente para texto claro/oscuro.
- El nombre visible se muestra debajo del avatar, truncado con elipsis si no entra en el ancho disponible.
- El avatar local usa un indicador no intrusivo de identidad local (`Vos` / `You` como etiqueta si no hay nombre); no se necesita foto.

### 3.3 Hablante activo

- El núcleo detecta habla por RMS del audio decodificado de cada fuente remota y del micrófono local.
- Umbrales iniciales: `SPEAKING_RMS_START = 0.02`, `SPEAKING_RMS_HOLD = 0.01` y retención de `SPEAKING_HOLD_MS = 300 ms` después del último frame por encima del umbral. Los valores viven como constantes del núcleo y se cubren con tests.
- El nodo local nunca se marca hablando mientras está silenciado.
- Si hay varios hablantes a la vez, todos sus avatares se resaltan; la etiqueta textual lista los nombres separados por coma.
- La UI muestra el resaltado con borde/color de acento y una etiqueta `Hablando: Nombre` (inglés: `Speaking: Name`). Si nadie habla, la etiqueta se oculta.
- El estado de habla se actualiza con una cadencia de polling de `100 ms` mientras la sesión está activa; no se actualiza sincrónicamente desde el callback de audio.

### 3.4 Accesibilidad y temas

- Cada avatar tiene `contentDescription` con el nombre y si está hablando, por ejemplo `Ana, hablando`.
- Los colores de la paleta se definen para tema claro y oscuro y mantienen contraste AA para las iniciales.
- La fila usa un `Row` desplazable horizontalmente si los 2–4 participantes no entran en pantallas angostas.

### 3.5 Aviso de ingreso de un participante

- Cuando un nodo remoto pasa de no conectado a conectado, se anuncia por voz una sola vez por episodio de conexión: `{alias} se unió al grupo` (inglés: `{alias} joined the group`).
- El alias es el nombre visible normalizado del nodo. Si todavía no se recibió nombre, se espera hasta `PARTICIPANT_NAME_GRACE_MS = 2_000 ms`; si sigue vacío se usa el fallback `Nodo ABCD`. Si el nombre real llega después, el avatar se actualiza pero no se repite el anuncio.
- No se anuncia el nodo local: su ingreso lo cubre el aviso existente de sesión (`Has ingresado al grupo ...`) con su retardo configurable.
- Si el nodo se desconecta y vuelve a conectar, se considera un nuevo episodio y se vuelve a anunciar. Presencias repetidas del mismo nodo no duplican el aviso.
- Los avisos de ingreso de participantes usan la misma salida de voz/SCO que el aviso de conexión local y los avisos de fallback de transporte, se serializan en una cola compartida y no se interrumpen entre sí. Si llegan durante la espera del anuncio local, se encolan después de ese anuncio.
- Si la sesión se detiene antes de poder anunciar, se cancela el aviso pendiente.
- Si varios nodos se conectan a la vez, se anuncian en orden determinístico de conexión/`NodeId` sin superponerse.

## 4. Arquitectura

### 4.1 Núcleo Rust

1. **Presencia cifrada**
   - Agregar `FrameKind::Presence = 3` en `core/src/frame.rs`. Un nodo 1.0.0 que reciba este tipo falla al decodificar el header y descarta el frame, sin afectar audio ni control existentes.
   - El payload de presencia se cifra con el mismo AEAD de grupo y tiene el formato `[version u8 = 1][name_len u8][nombre UTF-8]`. `name_len` máximo 128 bytes; UTF-8 inválido o longitudes inconsistentes se ignoran.
   - El header usa `source = local`, `stream = PRESENCE_STREAM = 2`, `seq` de una secuencia separada y `ttl = DEFAULT_TTL`. El stream separado evita colisiones en la caché de duplicados con el stream de audio.
   - Se envía al autenticar un enlace y cada `PRESENCE_INTERVAL_MS = 2_000 ms` mientras la sesión está activa. Se reenvía por el mesh con el mismo árbol de caminos mínimos y la caché de duplicados usada por el audio.
   - El nombre se normaliza antes de encodificar: `trim`, se eliminan caracteres de control, se conservan como máximo 32 caracteres Unicode y se corta a 128 bytes UTF-8. Un nombre vacío es válido y se traduce en el fallback de UI.
2. **Roster conectado**
   - Mantener por `NodeId` el nombre, el último instante de presencia y el estado de habla; el roster se consulta contra los enlaces autenticados y el árbol de rutas del `MeshRouter`.
   - Un nodo remoto solo entra en la salida de participantes si cumple la condición de conexión actual de la sección 3.1. Al recibir `detach_link` o perder la ruta se poda; los nodos multi-salto expiran tras `PRESENCE_TTL_MS = 6_000 ms`.
   - No se persiste ningún roster en disco.
3. **Detección de habla**
   - Extender el motor de audio para calcular RMS por frame decodificado y por micrófono, sin asignaciones en callbacks de audio ni locks en el hilo de audio.
   - Mantener un snapshot de hablantes por `NodeId` en la estructura compartida de la sesión, actualizado de forma acotada desde el worker de audio.
   - Exponer `DisplayName`/`Participant` a través de UniFFI: `ParticipantInfo { node_id, display_name, is_local, is_speaking }` y `Session::participants() -> Vec<ParticipantInfo>`.
   - La lógica pura de normalización, códec de presencia, filtro de roster y máquina de habla debe vivir en un módulo Rust testeable sin `unsafe` ni FFI.

### 4.2 FFI y Android

- Agregar `ParticipantInfo` a los records UniFFI y el método `participants()` en `SessionCore`/`UniffiSessionCore`. Los fakes de tests existentes usan una implementación por defecto vacía o actualizan su contrato explícitamente.
- Añadir `participants: List<ParticipantInfo> = emptyList()` a `SessionStatus`.
- Extender `SessionAudioCue` con `playParticipantJoined(alias: String)`. `AndroidSessionAudioCue` arma el texto localizado `participant_joined` y lo encola con `TextToSpeech.QUEUE_ADD` después del anuncio en curso, conservando el anuncio local y su retardo configurable. La cola de TTS pendiente (antes de que el engine esté listo) debe preservar varios avisos en orden en lugar de sobrescribir uno con otro.
- `SessionCoordinator` mantiene un job de polling mientras `SessionPhase.ACTIVE`: cada `100 ms` lee `participants()` en el dispatcher de I/O, actualiza `SessionStatus` y lo publica en el `StateFlow`. Al salir de `ACTIVE` cancela el job y limpia la lista.
- `SessionCoordinator` detecta transiciones de cada `NodeId` remoto de no conectado a conectado para encolar el aviso de ingreso una sola vez; resetea el estado de anunciado cuando el nodo deja de estar conectado. La espera de nombre y el fallback de `Nodo ABCD` se resuelven antes de encolar el aviso.
- `JumpVoiceViewModel` expone el estado actualizado en `AppState.session.participants`; no agrega lógica de negocio.

### 4.3 UI Compose

- Crear `ParticipantAvatars` en un archivo/Composable nuevo bajo `ui/` y usarlo dentro de la tarjeta de `SessionControls` solo si la sesión está activa.
- Extraer funciones puras testeables para:
  - iniciales a partir del nombre visible;
  - índice de color determinístico a partir de `NodeId`;
  - texto del hablante activo y descripción accesible.
- La fila muestra solo lo que entregue `SessionStatus.participants`; no consulta el core directamente.
- Añadir strings en inglés y español para fallbacks, etiqueta de hablante y anuncio de ingreso (`%1$s se unió al grupo` / `%1$s joined the group`); no duplicar lógica de idioma en el núcleo.
- La animación, si existe, se limita a cambios de borde/alpha sin nuevas dependencias ni cambios de layout grandes.

## 5. Manejo de errores y bordes

- Presencia con nombre demasiado largo, caracteres de control o UTF-8 inválido: se rechaza o se normaliza sin cerrar la sesión.
- Nodo 1.0.0 en el mesh: ignora presencia; los nodos nuevos muestran su fallback `Nodo ABCD` si no reciben nombre.
- Nodo que se desconecta abruptamente: se elimina por `detach_link` si es vecino directo o por expiración de presencia si es multi-salto.
- Sesión detenida: se cancela el polling y se limpia la lista; no quedan avatares residuales.
- Varios nodos conectándose juntos o durante el retardo del anuncio local: los avisos se encolan y no se pisan; un nodo que se va antes de la espera de nombre no genera anuncio.
- Micrófono local silenciado: su avatar no se marca hablando, aunque el RMS del micrófono sea alto.
- Sin audio/permisos de captura: no hay hablante local; los avatares remotos siguen funcionando.
- Varios hablantes simultáneos: la UI resalta todos y la etiqueta los enumera.

## 6. Pruebas y aceptación

### Rust

- Normalización de nombres: espacios, 33+ caracteres, caracteres de control, vacío y UTF-8 válido.
- Códec de presencia: round-trip, tamaño máximo, `name_len` inválido y UTF-8 inválido.
- Compatibilidad: un frame de presencia recibido como `FrameKind` desconocido por el parser viejo se rechaza sin consumir audio.
- Roster: solo nodos conectados/directos/ruta vigente; poda por `detach_link` y por vencimiento; nodo local incluido; nodos viejos sin presencia usan fallback.
- Habla: umbral de inicio, histéresis, retención de 300 ms, múltiples fuentes, mute local y timestamps determinísticos.
- `cargo test` y `cargo clippy` sin `unsafe` ni patrones prohibidos.

### Android

- Tests Kotlin de iniciales, color determinístico y texto de hablante.
- Tests de `SessionCoordinator` con un `SessionCore` falso que devuelve participantes; verificar polling, actualización de `SessionStatus`, limpieza al detener y cancelación del job.
- Tests de anuncios: un nodo remoto nuevo llama `playParticipantJoined` una sola vez con su nombre; presencias repetidas no lo repiten; si se desconecta y reconecta se vuelve a anunciar; nombre desconocido usa el fallback tras la espera; no se anuncia el nodo local; los avisos no interrumpen el anuncio local.
- Verificación en emulador: sesión activa con participantes simulados/dos nodos, avatar local primero, cambio de hablante, desconexión que elimina el avatar y TalkBack leyendo la descripción.

### Criterios de aceptación

- Con la sesión activa, ningún nodo desconectado aparece en la fila.
- Al menos un nodo local/remoto se resalta como hablante antes de 500 ms de iniciar el habla y deja de resaltarse después del timeout de retención.
- Los nombres llegan por el grupo cifrado; no se crea tráfico de presencia hacia servidores externos.
- Un nodo 1.0.0 puede seguir participando en la sesión sin que el audio se interrumpa; su nombre cae a `Nodo ABCD` y su ingreso se anuncia con ese alias tras la espera de nombre.
- Cada participante remoto conectado genera una sola locución `{alias} se unió al grupo` por episodio de conexión, sin cortar otros anuncios.
- No se agregan permisos nuevos ni dependencias de imágenes/avatares.
