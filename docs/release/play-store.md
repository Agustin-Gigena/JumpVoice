# Play Store: listing, Data Safety, permisos y gates de política

- **App:** JumpVoice
- **Paquete:** `com.agustingigena.jumpvoice`
- **Repositorio:** `Agustin-Gigena/JumpVoice`
- **Política de privacidad:** https://github.com/Agustin-Gigena/JumpVoice/blob/main/docs/release/privacidad.md
- **Estado:** preparado para primera publicación; todos los gates de la sección 7 deben completarse antes de enviar a producción.
- **Referencias:** `docs/release/spike-monetizacion.md`, `docs/release/licencia-politica.md`, `docs/release/checklist-v1.md`.

## 1. Identidad y listing

- **Nombre:** JumpVoice (no usar “Mesh Intercom”; ver check de marca en la sección 7).
- **Categoría sugerida:** Comunicación.
- **Audiencia objetivo:** 13 años o más; no dirigida a niños.
- **Sitio web / política de privacidad:** URL de GitHub indicada arriba; verificar que sea accesible sin login en ventana privada. La app también abre esta URL desde **Ajustes → Apoyar a JumpVoice → Política de privacidad**. Si Play rechaza la URL, publicar el mismo contenido en GitHub Pages y actualizar la URL antes de enviar.
- **Contacto de desarrollador:** el email público configurado en la cuenta de Play Console. No inventar un email en el repo.
- **Anuncios:** declarar **“La app contiene anuncios”** (sí). No declarar compras dentro de la app como únicas: hay un producto de pago único; ambos aparecen en el formulario correspondiente.
- **Acceso a la app:** no hay login ni cuentas; no se requiere instrucción especial de acceso.

### Texto de ficha (inglés)

**Título:** JumpVoice

**Descripción corta:** Group voice over a multi-hop mesh. No accounts, no TURN.

**Descripción completa:**
JumpVoice is a full-duplex group intercom for 2–4 riders, teams, or field crews on Android 10+. It connects phones over Wi‑Fi Direct, Bluetooth LE L2CAP, and peer-to-peer internet links, forwarding encrypted group voice across multiple hops. No accounts, no app backend, no TURN relay, and no chat/files/location.

Features include Bluetooth intercom triggers (notification confirmation or opt-in hands-free foreground service), independent microphone and playback audio chains, Latency/Balanced/Quality presets, configurable device buffer, automatic jitter buffer, and group invitations by QR, link, or code. Group audio is encrypted end-to-end and keys are protected with Android Keystore.

The free app shows at most one compact banner on the Home screen while idle; ads are hidden during onboarding, permission flows, active sessions, and for JumpVoice Premium users. JumpVoice Premium is a one-time US$5 purchase through Google Play that removes all ads and restores with your Google Play account. Optional donations through GitHub Sponsors do not unlock features.

### Texto de ficha (español)

**Título:** JumpVoice

**Descripción corta:** Voz grupal sobre una mesh multi-salto. Sin cuentas ni TURN.

**Descripción completa:**
JumpVoice es un intercomunicador grupal full-duplex para 2–4 motociclistas, equipos o cuadrillas en Android 10 o superior. Conecta teléfonos por Wi‑Fi Direct, Bluetooth LE L2CAP y enlaces P2P por internet, reenviando voz grupal cifrada a través de varios saltos. Sin cuentas, sin backend de la aplicación, sin relay TURN y sin chat, archivos ni ubicación.

Incluye disparadores de intercomunicador Bluetooth (confirmación por notificación o manos libres opt-in con servicio en primer plano), cadenas de audio independientes de micrófono y reproducción, presets Latencia/Balanceado/Calidad, búfer de dispositivo configurable, búfer de jitter automático e invitaciones de grupo por QR, enlace o código. El audio grupal se cifra de extremo a extremo y las claves se protegen con Android Keystore.

La app gratuita muestra como máximo un banner compacto en la pantalla de Inicio mientras está inactiva; los anuncios se ocultan durante onboarding, flujos de permisos, sesiones activas y para usuarios de JumpVoice Premium. JumpVoice Premium es una compra única de US$5 mediante Google Play que elimina todos los anuncios y se restaura con la cuenta de Google Play. Las donaciones opcionales mediante GitHub Sponsors no desbloquean funciones.

## 2. Producto de pago y política de billing

- Producto no consumible: `jumpvoice_premium`, precio base US$5, precio localizado mostrado desde `ProductDetails.oneTimePurchaseOfferDetails.formattedPrice`.
- Implementación actualizada a Play Billing Library 8.0.0 (`billing-ktx`), cumpliendo el requisito vigente de Google Play para apps nuevas y actualizaciones desde el 31/08/2026. La app compila con `compileSdk`/`targetSdk` 36 (Android 16), también exigido desde esa fecha.
- La app solo usa Google Play Billing para premium. No hay enlace externo de compra para funciones digitales, ni cuenta/servidor de JumpVoice.
- Restauración: `queryPurchasesAsync` sobre `INAPP` al iniciar, al reanudar y desde el botón “Restaurar compra”; reconocimiento con `acknowledgePurchase` si está pendiente.
- APK sideload (GitHub Releases): no puede usar Play Billing; la UI muestra “Premium purchases require the Google Play version…” y un enlace a la ficha de Play, sin intentar cobrar.
- Donaciones: GitHub Sponsors solo abre una página externa; no desbloquea funciones ni se usa para comprar premium. Verificar en el lanzamiento la política vigente de Play sobre enlaces de donación externos; si no cumple, no enviar la app y ajustar antes de publicar.

## 3. Permisos y servicios en primer plano

| Permiso / servicio | Uso en JumpVoice | Justificación para Play |
|---|---|---|
| `RECORD_AUDIO` | Captura de voz en sesiones | Función principal de intercomunicador; se pide en tiempo de ejecución con explicación. |
| `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE` (Android 12+) | Descubrimiento y enlaces BLE / intercomunicador Bluetooth | Descubrir y conectar pares con la invitación del grupo; no se usa para publicidad. |
| `ACCESS_FINE_LOCATION` (Android 10–12) | Requerido por la plataforma para descubrimiento Wi‑Fi Direct | Solo para descubrimiento local; no se almacena ni se envía a servidores del desarrollador; explicar en el flujo de permisos. |
| `NEARBY_WIFI_DEVICES` (Android 13+) | Wi‑Fi Direct | Conexión con pares cercanos; sin ubicación. |
| `POST_NOTIFICATIONS` (Android 13+) | Notificación de sesión y recordatorio de rearme | Servicio en primer plano y confirmación de disparadores. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Internet P2P, anuncios y Play Billing | Transporte P2P directo, SDK de anuncios y compras; sin backend de JumpVoice. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Sesión de voz activa y modo manos libres opt-in | `microphone` solo mientras el usuario tiene una sesión activa capturando audio; `connectedDevice` en modo manos libres armado o activo esperando/conectado al intercomunicador Bluetooth. Siempre con notificación permanente. |

Completar en Play Console las declaraciones de servicio en primer plano y, si Play lo solicita, el vídeo de justificación. El video de demostración está en [`play-assets/foreground-service-demo.mp4`](play-assets/foreground-service-demo.mp4); subirlo como video no listado de YouTube o Google Drive y pegar el enlace en Play Console. No declarar ubicación en segundo plano ni exenciones de batería privilegiadas.

## 4. Borrador de Data Safety

Responder en Play Console según la definición vigente y verificar cada fila contra la guía de Data Safety de Google Mobile Ads y el manifiesto final del SDK. El borrador inicial es:

| Categoría | ¿Recopilado por el desarrollador? | ¿Compartido? | Notas para la declaración |
|---|---|---|---|
| Información personal (nombre, email, etc.) | No | No | No hay cuentas ni backend; el nombre visible se guarda localmente. |
| Ubicación | No | No | El permiso de ubicación solo existe en Android 10–12 para descubrimiento Wi‑Fi Direct; no se almacena ni se envía al desarrollador. |
| Mensajes / audio | No | No | El audio de voz se transmite en tiempo real a los pares del grupo por la mesh/P2P, cifrado; no se almacena ni se envía a servidores del desarrollador. Confirmar definición de “recopilado” con la guía de Play al enviar. |
| Información financiera | No | No | Google Play Billing procesa el pago; la app no recibe datos de tarjeta. |
| Identificadores del dispositivo u otros IDs | Sí, mediante Google Mobile Ads SDK | Sí, con Google | Incluye Advertising ID, app set ID e identificadores de cuenta cuando corresponda; fines de publicidad, analítica y prevención de fraude. |
| Actividad de la app / interacciones | Sí, mediante Google Mobile Ads SDK | Sí, con Google | Incluye lanzamiento de app, toques e interacciones de producto; fines de publicidad, analítica y prevención de fraude. |
| Diagnósticos / rendimiento | Sí, mediante Google Mobile Ads SDK | Sí, con Google | Incluye crash logs, tiempo de inicio, cuelgues y consumo de energía reportados por el SDK; no hay backend de JumpVoice. |
| Compras | No por el desarrollador | No | Play Billing gestiona la compra; la app solo consulta el entitlement. |

- **Cifrado en tránsito:** sí para el tráfico de anuncios/billing y para los frames de audio (DTLS de WebRTC + cifrado AEAD de grupo). No hay tráfico al desarrollador.
- **Reportes anónimos de errores:** no se envían automáticamente; la primera vez que ocurre un error la app pide consentimiento y el usuario puede rechazarlo. Solo con consentimiento se ofrece el reporte técnico redactado como issue de GitHub; no incluye nombre, audio, invitaciones, IDs de grupo ni direcciones Bluetooth. La preferencia se puede cambiar en Ajustes.
- **Eliminación de datos:** no hay cuentas ni servidor; desinstalar borra los datos locales. Las compras se gestionan en Google Play.
- **Solicitud de eliminación de cuenta:** no aplica; no hay creación de cuentas.
- **Referencia oficial de AdMob:** https://developers.google.com/admob/android/privacy/play-data-disclosure (el SDK también puede describir IP address; declarar los tipos equivalentes que muestre Play Console).

## 5. Pruebas y pista de lanzamiento

1. Subir el AAB firmado del workflow `Release` a la pista de pruebas internas.
2. Verificar en la build instalada desde Play: UMP en EEA, banner solo en Inicio inactivo, oculto en onboarding/permisos/sesión/premium, compra/restauración con cuenta de licenciatario y reembolso de prueba.
3. No hacer clic en anuncios de producción durante las pruebas; usar dispositivos de prueba de AdMob o la pista con IDs de prueba cuando corresponda.
4. Completar closed testing si la cuenta de Play lo exige antes de producción; registrar la fecha y cantidad de testers requerida en `docs/release/checklist-v1.md`.
5. Promover a producción solo con todos los gates de la sección 7 aprobados.

## 6. Publicación automática desde GitHub Actions

### Asistente interactivo recomendado

Desde la raíz del repo:

```bash
bash scripts/play-store-setup.sh
```

El asistente abre las URLs de Play Console, Google Cloud y AdMob, explica cada declaración, captura la ruta local de la clave de service account y configura `PLAY_SERVICE_ACCOUNT_JSON`, `PLAY_TRACK` y `PLAY_RELEASE_STATUS` en GitHub sin imprimir el JSON. Requiere `gh` autenticado (`gh auth status`).

El workflow `Release` puede subir el AAB firmado a Google Play automáticamente al crear un tag `v*` o al ejecutarlo manualmente con `workflow_dispatch`. Si el secreto no está configurado, el paso se omite y el resto del release sigue funcionando.

### Configuración única en Google Cloud y Play Console

1. En Play Console creá la app `com.agustingigena.jumpvoice`. La API de Play no crea la ficha de la app: la primera creación de la ficha se hace desde Play Console. Después sí se pueden subir versiones nuevas por API.
2. En Play Console entrá a **Configuración → Acceso a la API** y vinculá un proyecto de Google Cloud. Habilitá **Google Play Android Developer API** en ese proyecto.
3. Creá una **cuenta de servicio** en Google Cloud con una clave JSON nueva. Guardá el JSON fuera del repo.
4. En Play Console, invitá el email de la cuenta de servicio en **Usuarios y permisos** y dale permisos para administrar releases de la app (como mínimo **Release manager**; **Admin** si la consola exige más permisos para la primera edición).
5. Cargá el JSON crudo como secreto del repositorio:
   ```bash
   gh secret set PLAY_SERVICE_ACCOUNT_JSON < service-account.json
   ```
6. Opcionalmente elegí la pista y el estado del release con variables del repositorio:
   ```bash
   gh variable set PLAY_TRACK --body closed
   gh variable set PLAY_RELEASE_STATUS --body draft
   ```
   - `PLAY_TRACK`: selector para subidas por tag: `internal`, `closed`, `open` o `production`. `closed` se mapea a la pista `alpha` de la API de Play y `open` a `beta`; el valor por defecto es `closed`.
   - `PLAY_RELEASE_STATUS`: `draft` por defecto (queda para revisar y enviar desde Play Console) o `completed` para enviarlo automáticamente.
7. Para publicar la versión actual desde `main`, ejecutá el workflow manualmente. En GitHub Actions podés elegir la pista en el selector **play_track**; por CLI:
   ```bash
   gh workflow run release.yml --ref main -f play_track=closed
   ```
   El workflow vuelve a compilar el AAB firmado y lo sube a la pista elegida (`internal`, `closed`, `open` o `production`). Si preferís no reconstruir, descargá el artefacto `jumpvoice-play-aab` de un run anterior y subilo manualmente desde Play Console.

### Promover una versión ya subida

Si la versión ya existe en una pista (por ejemplo, `v1.2.5` está en `internal`) y querés pasarla a `closed` (`alpha`) sin reconstruir ni aumentar el `versionCode`, ejecutá:

```bash
gh workflow run promote-play.yml --ref main \
  -f source_track=internal \
  -f target_track=closed \
  -f status=completed
```

El workflow lee la versión más nueva de la pista origen, consulta la versión actual de la pista destino y solo la actualiza si la origen es más nueva. Un `versionCode` ya usado en la app no se vuelve a subir: se referencia desde la biblioteca de Play. El workflow `Release` también ejecuta esta promoción automáticamente hacia `alpha` después de subir una versión.

Las notas de versión localizadas que sube el workflow viven en
`docs/release/play-release-notes/` y usan el formato `whatsnew-<locale>`:
`whatsnew-en-US`, `whatsnew-es-419`, `whatsnew-es-ES` y `whatsnew-es-US`.
Los tres locales en español comparten el mismo texto.

El secreto `PLAY_SERVICE_ACCOUNT_JSON` nunca se imprime en los logs ni se guarda en el repositorio. Si se filtra, revocá la clave JSON en Google Cloud y creá una nueva.

### Flujo recomendado desde cero

1. Crear la app en Play Console (`JumpVoice`, idioma predeterminado inglés de EE. UU., gratis) y completar la ficha con `docs/release/play-store.md` y `docs/release/play-assets/`.
2. Completar **App content**: política de privacidad, anuncios = Sí, acceso sin login, audiencia 13+, clasificación de contenido y Data safety.
3. Crear **Monetize with Play → Products → One-time products** con Product ID `jumpvoice_premium` y precio base USD 5.00; activar y configurar license testers.
4. En AdMob, verificar los IDs de producción y publicar los mensajes UMP (European regulations y US state regulations si corresponde).
5. Crear la service account de Google Cloud, habilitar Google Play Android Developer API e invitarla en Play Console con permisos de release (Admin o Release manager).
6. Configurar el secreto `PLAY_SERVICE_ACCOUNT_JSON` y las variables `PLAY_TRACK=closed`, `PLAY_RELEASE_STATUS=completed`; ejecutar `gh workflow run release.yml --ref main -f play_track=closed`.
7. Probar la build de la pista cerrada (anuncio, compra de prueba, restauración y APK sideload sin Play Billing); para una prueba rápida previa podés usar `internal` con `-f play_track=internal`.
8. Para cuentas personales creadas después del 13/11/2023: crear closed testing con al menos **12 testers opt-in continuos durante 14 días**, luego **Apply for production** en el Dashboard. La revisión puede tardar hasta ~7 días. Para una prueba rápida previa podés ejecutar el workflow con `-f play_track=internal`; la pista cerrada se usa con `-f play_track=closed`.
9. Recién con acceso a producción aprobado, crear el release en Production y usar `PLAY_TRACK=production` (o `-f play_track=production`) para futuras subidas por API.

## 7. Gates bloqueantes de Play Store

- [ ] Revisión legal formal de `LICENSE`, `CLA.md` y política de marca/dominio `JumpVoice` aprobada y registrada en `docs/release/checklist-v1.md`.
- [ ] URL de privacidad accesible públicamente sin login, con el contenido de `docs/release/privacidad.md` vigente.
- [ ] Check de política de anuncios: banner único en Inicio inactivo, sin intersticiales/vídeo/pop‑ups, UMP operativo, sin anuncios en onboarding/permisos/sesión/premium; verificado en dispositivo.
- [ ] Check de política de billing: premium solo con Play Billing; restauración verificada; sideload sin cobro; sin enlaces externos que eludan Play Billing.
- [ ] Donaciones: enlace de GitHub Sponsors en `FUNDING.yml`, README y SupportScreen; las donaciones no desbloquean funciones; política vigente de Play verificada y registrada.
- [ ] Data Safety completado y coherente con el SDK de anuncios, UMP y Play Billing; declaración de “contiene anuncios” y compras marcadas.
- [ ] Cuestionario de clasificación de contenido y audiencia 13+ completos; sin funciones de niños.
- [ ] Declaraciones de permisos y servicios en primer plano completas; `RECORD_AUDIO`, BLE/Wi‑Fi Direct y notificaciones justificados.
- [x] Requisito vigente de target API verificado el 2026-12-21: API 36 obligatoria desde el 31/08/2026; build 1.2.1 usa `compileSdk`/`targetSdk` 36 y Billing 8.0.0.
- [ ] Requisito vigente de closed testing para cuentas personales nuevas (12 testers opt-in continuos por 14 días) cumplido antes de pedir acceso a producción.
- [ ] Icono 512×512, gráfico de funciones 1024×500 y capturas de teléfono 1080×2400 cargados en Play Console desde `docs/release/play-assets/`.
- [ ] Play App Signing habilitado; AAB firmado por el workflow `Release` subido; APK de GitHub Releases verificado con `apksigner`; sin keystores ni secretos versionados.
- [ ] Revisión de la ficha en inglés y español sin afirmar que el proyecto es open source ni usar el nombre “Mesh Intercom”.
