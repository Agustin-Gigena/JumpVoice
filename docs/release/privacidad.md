# Política de Privacidad de JumpVoice

- **Fecha de vigencia:** 2026-12-21
- **Paquete Android:** `com.agustingigena.jumpvoice`
- **Responsable:** Agustin Gigena (JumpVoice)
- **Contacto de privacidad:** https://github.com/Agustin-Gigena/JumpVoice/issues

## 1. Resumen

JumpVoice es una aplicación de intercomunicación de voz en grupo para Android 10 o
superior. No tiene cuentas de usuario, no opera un backend de aplicación, no usa
relay TURN y no sincroniza datos con la nube. La app no vende datos personales.
La publicidad se sirve a través de Google Mobile Ads con consentimiento gestionado
por Google UMP, y las compras premium se procesan exclusivamente con Google Play
Billing.

## 2. Datos guardados en tu dispositivo

La app guarda localmente en el dispositivo: tu nombre visible, preset de audio,
búfer del dispositivo, preferencias de transporte, grupos guardados (con contenido de
invitación cifrado con Android Keystore), disparadores Bluetooth configurados,
diagnósticos locales y una caché del estado de premium. Esta información no se
sube a servidores de JumpVoice y se elimina al desinstalar la app. `allowBackup`
está desactivado en el manifiesto.

### Reportes anónimos de errores

La app no envía diagnósticos automáticamente. La primera vez que ocurre un error,
JumpVoice pregunta si querés compartir información técnica anónima para ayudar a
mejorar la aplicación. Si aceptás, la app prepara un reporte con versión de la app,
modelo del dispositivo, versión de Android, permisos, detalles técnicos de la
sesión y diagnósticos recientes, y lo abre como issue de GitHub para que vos lo
envíes. El reporte no incluye tu nombre, audio, cuenta, códigos de invitación, IDs
de grupo ni direcciones Bluetooth: esos valores se redactan automáticamente. Si
rechazás la opción, no se comparte nada y la decisión queda guardada; podés
cambiarla en **Ajustes → Compartir diagnósticos anónimos**. GitHub procesa el issue
según su propia política de privacidad.

## 3. Micrófono, audio y sesiones de voz

Cuando iniciás o aceptás una sesión, la app usa el micrófono para capturar tu voz
y procesarla localmente para la sesión grupal. El audio se codifica con Opus y se
cifra de extremo a extremo con la clave del grupo; los nodos intermedios reenvían
frames cifrados sin descifrarlos. El audio se transmite a los demás miembros del
grupo por Wi‑Fi Direct, Bluetooth LE L2CAP o enlaces P2P por internet, no a
servidores operados por JumpVoice. La app no graba ni almacena tus conversaciones
y no envía audio al desarrollador.

## 4. Permisos

- **Micrófono:** captura de voz durante sesiones activas. Si se deniega, no se
  pueden iniciar sesiones de voz.
- **Bluetooth y dispositivos cercanos / ubicación:** descubrimiento y conexión de
  pares por Bluetooth y Wi‑Fi Direct. En Android 10–12 la ubicación es requerida
  por la plataforma para el descubrimiento Wi‑Fi Direct; la app no usa esa
  ubicación para rastrearte ni la envía al desarrollador.
- **Notificaciones:** notificación del servicio de sesión y recordatorio de rearme
  cuando corresponde.
- **Servicio en primer plano (micrófono y dispositivo conectado):** modo manos
  libres opt‑in que solo se inicia con la app visible y muestra una notificación
  permanente; la app no graba hasta que se conecta el dispositivo configurado.

Si denegás un permiso, la app explica qué función queda desactivada y no falla
silenciosamente.

## 5. Publicidad

La versión gratuita muestra como máximo un banner compacto en la pantalla de
Inicio cuando no hay sesión activa. Los anuncios se ocultan durante onboarding,
flujos de permisos, sesiones activas y para usuarios premium. No hay anuncios
intersticiales, de vídeo, pop‑ups ni anuncios sobre controles.

Google Mobile Ads SDK puede tratar identificadores del dispositivo (incluido el
identificador de publicidad cuando está disponible), datos de interacción con
anuncios y datos técnicos para servir y medir anuncios, conforme a las políticas
de Google. En el Espacio Económico Europeo, Reino Unido y Suiza se muestra el
formulario de consentimiento de Google UMP antes de solicitar anuncios
personalizados; podés cambiar tu elección desde la configuración de privacidad de
Google o del dispositivo. La app no inicializa el SDK de anuncios hasta que UMP
indica que se pueden solicitar anuncios. Más información:
https://policies.google.com/privacy y
https://support.google.com/admob/answer/10113207.

La compra única de JumpVoice Premium elimina todos los anuncios en esa cuenta de
Google Play y no requiere crear una cuenta de JumpVoice.

## 6. Compras

Las compras premium se procesan mediante Google Play Billing. JumpVoice no recibe
ni almacena datos de tarjetas o medios de pago; solo recibe de Google Play el
identificador del producto, el estado de la compra y el token de compra para
reconocerla y restaurarla en tu cuenta de Google Play. La app guarda localmente
una caché booleana del entitlement para mostrar el estado cuando Play no está
disponible. La gestión y el reembolso de compras se realizan desde Google Play.

## 7. Donaciones

El enlace a GitHub Sponsors abre el navegador o la app de GitHub. GitHub procesa
esas donaciones según sus propias políticas; JumpVoice no recibe datos de pago ni
las donaciones desbloquean funciones de la app.

## 8. Retención y eliminación

No hay cuentas ni servidores de JumpVoice que contengan datos personales. Los
datos locales descritos en la sección 2 se eliminan al desinstalar la app o
borrar sus datos desde Android. Las compras premium permanecen asociadas a tu
cuenta de Google Play y se pueden restaurar en cualquier instalación oficial
desde Play.

## 9. Seguridad

Las claves de grupo se guardan cifradas con Android Keystore y nunca se escriben
en logs ni se incluyen en analítica. Los frames de grupo usan cifrado autenticado
ChaCha20‑Poly1305 y protección anti‑replay. La app no afirma tener DRM; la
protección de licencia es legal, no técnica.

## 10. Menores

JumpVoice no está dirigida a menores de 13 años. No solicitamos ni recopilamos
deliberadamente datos personales de menores.

## 11. Cambios y contacto

Podemos actualizar esta política cuando cambie la app o la normativa; la fecha de
vigencia se actualizará en este documento. Para consultas de privacidad usá
https://github.com/Agustin-Gigena/JumpVoice/issues.
