# Guía de uso de JumpVoice

[Volver al README](../../README.md) · [User Guide in English](../en/user-guide.md)

JumpVoice es una app de intercomunicación grupal para Android 10 o superior. Conecta dispositivos mediante una mesh multi-salto por Wi-Fi Direct, Bluetooth o un enlace P2P por internet sin servidor, y admite intercomunicadores Bluetooth de moto para el audio y el inicio automático de la sesión.

## Instalación

1. Descargá el APK desde la sección **Releases** del repositorio de GitHub.
2. Abrí el APK en el teléfono y permití la instalación desde ese origen si Android lo pide. El APK oficial es el publicado en este repositorio; las builds instaladas desde otros orígenes no reciben actualizaciones ni soporte de Play Billing.
3. La primera vez que abrís la app, Android puede pedir permisos. JumpVoice solo solicita los necesarios para cada función (micrófono, notificaciones, dispositivos cercanos, ubicación en Android 10–12 y cámara para leer QR).

<img src="../assets/user-guide/01-onboarding.png?v=5" alt="Pantalla de bienvenida" width="160">

## Primer inicio

Elegí un nombre visible y un preset inicial de audio:

- **Latencia** — menor demora y búfer de jitter más chico.
- **Balanceado** — opción recomendada por defecto.
- **Calidad** — más tolerancia a pérdidas, con algo más de demora.

El preset se puede cambiar después en Ajustes. Todos los ajustes se guardan localmente en el dispositivo y los secretos de grupo se cifran con Android Keystore.

## Crear o unirse a un grupo

Desde la pantalla principal podés crear un grupo o unirte a uno.

- **Crear grupo** genera un ID de grupo y un código de invitación (`jv1...`). La invitación también se dibuja como código QR.
- **Copiar** copia el código de invitación. También podés mostrar el QR a otro teléfono.
- **Unirse a un grupo** acepta el código pegado en el campo o escaneado con **Escanear QR**. El escáner usa la cámara trasera y queda en vertical.
- **Historial de grupos** guarda los grupos que creaste o a los que te uniste en este dispositivo, con los códigos de invitación cifrados. El nombre del grupo se muestra primero y su ID aparece como texto secundario. **Cambiar** vuelve a un grupo anterior; **Quitar** lo elimina del historial después de confirmar.
- **Salir del grupo** limpia el grupo actual de la tarjeta principal, pero lo mantiene en el **Historial de grupos** para poder volver más tarde. **Nuevo grupo** reemplaza el grupo actual por una clave e invitación nuevas.

<img src="../assets/user-guide/02-home-group-qr.png?v=5" alt="Pantalla principal con QR de invitación" width="160">

Compartí el QR o el código solo con las personas que querés en el grupo. Cualquiera que tenga la invitación puede unirse y descifrar el audio del grupo. Esta versión usa una clave de grupo sin forward secrecy; para sacar a un miembro hay que crear un grupo nuevo.

## Iniciar una sesión de voz

Usá los controles de sesión de la pantalla principal para iniciar, armar o detener una sesión.

<img src="../assets/user-guide/05-session-controls.png?v=5" alt="Controles de sesión" width="160">

- **Iniciar sesión** abre el micrófono y se une al grupo activo. El audio full-duplex empieza en cuanto hay enlaces disponibles.
- **Silenciar** deja de enviar tu micrófono mientras seguís escuchando a los demás.
- **Detener sesión** cierra el audio, los enlaces y el servicio en primer plano.
- El estado muestra el transporte activo y la conexión. JumpVoice admite 2–4 nodos en la v1 y reenvía el audio por varios saltos cuando no hay un enlace directo.
- **Orden de conexión automático**: Wi-Fi Direct → Bluetooth → Internet P2P; si no aparece un enlace local, JumpVoice abre Internet P2P automáticamente.

Si sos el único participante, la sesión sigue activa y muestra
“Esperando compañeros…”. JumpVoice sigue probando Wi-Fi Direct, Bluetooth e
Internet P2P en silencio y reintenta los transportes de mayor prioridad cada
30 segundos. Un enlace solo se muestra como conectado después de que ambos
dispositivos lo verifican con paquetes bidireccionales y ping/ack periódicos.

Wi-Fi Direct puede mostrar en el otro teléfono el diálogo de sistema de Android **“Invitación para conectarse”**. Android no permite que una app de terceros acepte ese diálogo automáticamente, así que hay que tocar **Aceptar** en el teléfono que lo recibe para usar Wi-Fi Direct. Si nadie lo acepta, JumpVoice continúa con Bluetooth e Internet P2P.

Los enlaces Bluetooth usan BLE L2CAP CoC y requieren Bluetooth encendido y permisos de Dispositivos cercanos otorgados en ambos teléfonos (ubicación en Android 10–11). Si se deniega el permiso de Bluetooth, JumpVoice informa que los enlaces BLE están desactivados y omite ese paso. Se usa Bluetooth SCO cuando el dispositivo de comunicación seleccionado es un intercomunicador Bluetooth. JumpVoice no pasa al altavoz del teléfono durante una sesión: si el intercomunicador se desconecta o se pierde SCO, la sesión se detiene y el micrófono se silencia.

### Internet P2P

El transporte por internet es directo, sin cuentas ni relay TURN. Cuando los dos teléfonos están en el mismo grupo y tienen una sesión activa, se emparejan automáticamente usando solo el código de grupo/sesión; no hay que intercambiar códigos de oferta/respuesta ni tocar ningún botón:

1. Los dos participantes inician una sesión con el mismo código de invitación del grupo.
2. JumpVoice intenta Wi-Fi Direct, después Bluetooth y activa Internet P2P automáticamente al vencer el tiempo de espera local.
3. Cada teléfono deriva el mismo topic secreto de rendezvous desde la clave del grupo e intercambia códigos WebRTC de oferta/respuesta cifrados mediante un servicio público de señalización (`ntfy.sh`). El audio viaja directo entre los teléfonos con direcciones obtenidas por STUN.

La pantalla Ajustes → Internet P2P solo muestra el estado del enlace; el emparejamiento no requiere crear ofertas ni escanear códigos.

Si las redes impiden una ruta directa, JumpVoice informa el enlace de internet como no disponible en lugar de relayar audio por un servidor de terceros. Cuando los teléfonos están cerca, Wi-Fi Direct o Bluetooth local siguen disponibles.

## Autoarranque por Bluetooth

Ajustes → **Disparadores Bluetooth** permite elegir dispositivos emparejados, como un intercomunicador de moto, que inician o se unen a un grupo automáticamente.

<img src="../assets/user-guide/06-triggers.png?v=5" alt="Disparadores Bluetooth" width="160">

- Cada disparador se puede activar o desactivar y asociar al grupo guardado actual.
- **Confirmación por notificación** es el modo por defecto: cuando se conecta el dispositivo Bluetooth elegido, JumpVoice publica una notificación. Tocarla inicia la sesión dentro de las restricciones de segundo plano de Android.
- **Manos libres** es opcional: JumpVoice mantiene un servicio en primer plano armado para iniciar la sesión apenas se conecta el dispositivo configurado. Muestra una notificación permanente mientras está armado y consume más batería.
- Después de reiniciar el teléfono, Android no permite que la app rearme sola el servicio de micrófono. Abrí JumpVoice una vez tras el reinicio para volver a armarlo; se muestra una notificación recordatoria.

Cuando el intercomunicador configurado se desconecta, la sesión se detiene y el micrófono se silencia.

## Ajustes de audio

### Básicos

<img src="../assets/user-guide/03-settings.png?v=5" alt="Pantalla de Ajustes" width="160">

- **Preset de audio** — Latencia, Balanceado o Calidad.
- **Conexión automática** — Wi-Fi Direct → Bluetooth → Internet P2P.
- **Búfer del dispositivo** — 5–100 ms. Valores más bajos reducen la demora pero aumentan el riesgo de underruns.
- **Ajustes avanzados** — abre las cadenas de micrófono/reproducción y la latencia extra.

### Prueba de micrófono y sonido

Al completar el primer onboarding, al conectar por primera vez un dispositivo Bluetooth configurado como disparador y desde **Ajustes → Prueba de micrófono y sonido** se abre una prueba guiada:

1. Decí una frase tres veces, a voz normal y a una mano del micrófono.
2. JumpVoice mide el nivel real de captura con la misma ruta de audio que usa la sesión y calcula la ganancia del micrófono.
3. Se reproducen tres pitidos para comprobar la salida de sonido.

Podés tocar **Omitir y usar valores por defecto** en cualquier momento. Al finalizar, la ganancia calculada se guarda en el perfil del dispositivo con el que se hizo la prueba.

### Avanzados

<img src="../assets/user-guide/04-advanced-audio.png?v=5" alt="Ajustes avanzados de audio" width="160">

La ganancia, la ecualización, los efectos, la latencia extra y el aviso de conexión se guardan en **perfiles de audio separados por dispositivo**. En **Ajustes avanzados → Perfil de audio** elegí **Teléfono (sin dispositivo)** para el micrófono integrado o un dispositivo Bluetooth emparejado para su perfil. Las sesiones iniciadas por un trigger Bluetooth cargan el perfil de ese dispositivo; las sesiones sin dispositivo usan el perfil integrado.

La pantalla avanzada tiene pestañas separadas de **Micrófono** y **Reproducción**. Cada cadena respeta este orden fijo:

1. Ganancia de entrada (−24 a +24 dB).
2. Supresión de ruido (opcional).
3. Puerta de ruido (umbral, ataque y liberación).
4. Ecualizador paramétrico: activar/desactivar, añadir hasta seis bandas y ajustar frecuencia, ganancia y Q por banda.
5. Compresor (umbral, relación, ataque, liberación y ganancia de compensación).
6. Limitador (techo y liberación).

También están disponibles:

- **Latencia extra para calidad** — 0–200 ms. En 0 se busca la menor latencia posible; los valores altos agregan margen de jitter y FEC de Opus.
- **Restaurar valores** — vuelve las cadenas de audio y la latencia extra a sus valores por defecto.
- El **búfer del dispositivo** está en Ajustes básicos; al cambiarlo se reabre el stream de audio. El búfer de jitter es automático por fuente y no se expone.

Los cambios se guardan en el dispositivo y se aplican a las sesiones de audio. El enlace SCO Bluetooth y el hardware determinan la latencia real de punta a punta; JumpVoice no promete un valor fijo en milisegundos.

## Anuncios, premium y donaciones

El APK gratuito muestra como máximo un banner compacto en la pantalla principal mientras no hay una sesión activa. El banner se oculta durante el onboarding, los flujos de permisos, las sesiones activas y para usuarios premium. No hay intersticiales, anuncios de vídeo ni pop-ups.

<img src="../assets/user-guide/07-support-premium.png?v=5" alt="Soporte y premium" width="160">

**Premium** es una compra única no consumible (5 USD) mediante Google Play Billing que elimina todos los anuncios. Se restaura con la cuenta de Google Play y no requiere cuenta ni servidor de JumpVoice. Un APK instalado por sideload no puede usar Play Billing.

Las donaciones opcionales están disponibles mediante GitHub Sponsors. Las donaciones no desbloquean funciones digitales y son independientes de la compra premium.

La pantalla **Apoyar a JumpVoice** también enlaza la política de privacidad, que explica cómo se tratan los datos del dispositivo, los anuncios y las compras.

La primera vez que ocurre un error, JumpVoice pregunta si querés compartir información técnica anónima del error. Podés rechazarlo; la decisión queda guardada en el dispositivo y se puede cambiar después en **Ajustes → Compartir diagnósticos anónimos**.

## Solución de problemas

| Síntoma | Qué revisar |
| --- | --- |
| El código de invitación no se acepta | El código debe empezar con `jv1` y corresponder a la misma versión de la app. Pegá el código completo o escaneá su QR. |
| No aparece el enlace por internet | Los dos teléfonos necesitan sesiones activas con el mismo código de grupo y una ruta ICE directa. Algunos NAT restrictivos la bloquean porque JumpVoice no tiene relay TURN. Probá Wi-Fi Direct/BLE local u otra red. |
| Wi-Fi Direct nunca conecta en local | Aceptá el diálogo **“Invitación para conectarse”** de Android en el teléfono que lo recibe. Android no permite que JumpVoice lo acepte automáticamente; sin aceptación, la app pasa a Bluetooth e Internet P2P. |
| El fallback a Bluetooth no conecta | Verificá que Bluetooth esté encendido y que los permisos de Dispositivos cercanos estén otorgados en ambos teléfonos (ubicación en Android 10–11). Si se deniegan, el panel de Permisos indica que los enlaces BLE están desactivados y JumpVoice omite Bluetooth. |
| No se oye el intercomunicador de moto | Confirmá que el intercomunicador esté emparejado como dispositivo de comunicación (HFP/SCO) y otorgá permiso de micrófono. La calidad de SCO depende del intercomunicador. |
| La sesión se detiene al desconectarse el intercomunicador | Es intencional: JumpVoice no pasa al altavoz del teléfono. Reconectá el intercomunicador e iniciá de nuevo. |
| El autoarranque no funciona tras reiniciar | Android exige que la app se muestre una vez para armar el servicio de micrófono en primer plano. Abrí JumpVoice y verificá el estado armado. |
| El fabricante mata la sesión en segundo plano | Permití que JumpVoice funcione en segundo plano o desactivá la optimización de batería para la app. El comportamiento varía según el fabricante. |
| Mucha latencia o underruns | Elegí el preset Latencia, bajá la latencia extra a 0 ms y aumentá el búfer del dispositivo solo si escuchás cortes. |

## Límites de la versión 1

- 2–4 nodos, audio grupal full-duplex, sin cuentas, chat, archivos ni ubicación.
- El emparejamiento por internet usa un servicio público cifrado de rendezvous (`ntfy.sh`); el audio no pasa por ese servicio. Sin relay TURN, el internet P2P funciona solo cuando ICE encuentra una ruta directa.
- Sin cancelación de eco acústico; para full-duplex usá auricular o intercomunicador Bluetooth.
- La clave de grupo es secreta compartida sin forward secrecy; creá un grupo nuevo para quitar o rotar miembros.
- Wi-Fi Direct puede requerir aceptar el diálogo de sistema **“Invitación para conectarse”** de Android en el teléfono que lo recibe; las apps de terceros no pueden aprobarlo automáticamente. El fallback a Bluetooth e Internet P2P sigue siendo automático.
- El comportamiento real de las radios (Wi-Fi Direct, BLE L2CAP, SCO y autoarranque) debe validarse en teléfonos Android físicos; los emuladores no ejercitan esas radios.
