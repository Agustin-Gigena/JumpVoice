# Checklist de aceptación y release v1 de JumpVoice

- **Fecha:** 2026-12-20
- **Versión:** 1.0.0 (`versionCode` 1)
- **Paquete:** `com.agustingigena.jumpvoice`
- **Referencias:** spec §11.4 y §12; `docs/release/spike-monetizacion.md`, `docs/release/licencia-politica.md`, `docs/release/play-store.md`.
- **Regla:** ninguna casilla de gate bloqueante se marca sin evidencia (prueba, log, captura o enlace) y fecha. No publicar en Play Store hasta completar todos los gates legales y de política.

## 1. Gates bloqueantes legales, de licencia y Play Store

- [ ] Revisión legal formal de `LICENSE`, `CLA.md` y del nombre/marca/dominio `JumpVoice` aprobada por profesional legal; registrar fecha y evidencia.
- [ ] `LICENSE` en inglés autoritativo y política source-available en español revisados; `README.md` es el único documento de proyecto en inglés; specs, planes y docs de release están en español; UI en inglés (`values/`) y español (`values-es/`).
- [ ] Política de privacidad `docs/release/privacidad.md` publicada en la URL de Play y accesible sin login; texto vigente y coherente con la app.
- [ ] Gates de `docs/release/play-store.md` completados: anuncios, billing, donaciones, permisos/servicios en primer plano, Data Safety, clasificación de contenido, audiencia 13+, assets de ficha y requisito vigente de target API.
- [ ] Requisito vigente de closed testing de Play Console para la cuenta verificado y cumplido, si corresponde; registrar fechas y cantidad de testers.
- [ ] Play App Signing habilitado; AAB firmado del workflow `Release` subido a la pista de pruebas; instalación desde Play verificada en dispositivo.
- [ ] Sin keystores, contraseñas, credenciales de Play Console ni secretos de anuncios en el repo ni en logs: `git ls-files | grep -E '(\.jks|\.keystore|keystore\.properties)$'` sin salida; backup del upload key fuera del repo.

## 2. Monetización y donaciones

- [ ] En build gratuita instalada desde Play, como máximo un banner compacto aparece en Inicio mientras no hay sesión activa.
- [ ] El banner está oculto durante onboarding, flujos de permisos, sesiones activas y para usuarios premium; no hay intersticiales, anuncios de vídeo, pop‑ups ni anuncios sobre controles.
- [ ] UMP muestra el formulario de consentimiento en EEA/UK/CH; sin consentimiento no se inicializan anuncios; el refresco usa el valor por defecto del SDK (sin refresco manual).
- [ ] Producto `jumpvoice_premium` no consumible de US$5 (precio localizado desde Play) elimina todos los anuncios tras la compra y reconoce la compra pendiente.
- [ ] La compra se restaura desde la cuenta de Google Play después de desinstalar/reinstalar la build de Play; no requiere cuenta ni servidor de JumpVoice.
- [ ] APK sideload de GitHub Releases no permite comprar con Play Billing, muestra el aviso correspondiente y no falla; el APK de Play sí permite comprar/restaurar.
- [ ] Donaciones: `.github/FUNDING.yml` con `github: Agustin-Gigena`, enlace en `README.md` y enlace en `SupportScreen`; las donaciones no modifican premium ni desbloquean funciones; política vigente de Play verificada.
- [ ] Spike de `docs/release/spike-monetizacion.md` completado y checkboxes marcados con resultados reales.

## 3. CI, laboratorio y release engineering

- [ ] Job `rust` en verde: `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace` y rechazo de APIs prohibidas (`unsafe`, `Box::leak`, `mem::forget`, `transmute`, `ptr::read/write`, `ManuallyDrop::drop`, `from_raw_parts`).
- [ ] Job `hygiene` en verde: sin material de firma ni `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/` versionados.
- [ ] Job `android` en verde: `bash scripts/build-android.sh`, `./gradlew :app:lintDebug :app:testDebugUnitTest` y APK debug subido como artefacto.
- [ ] Job `android-emulator` en verde para API 29, 34 y 35 con KVM y pruebas instrumentadas de los Planes 2–6.
- [ ] Workflow `Device Lab` validado en runner self-hosted con 2–4 dispositivos físicos, sin trigger de `pull_request`, restringido a `Agustin-Gigena/JumpVoice` y rama `main`; logs archivados.
- [ ] Workflow `Release` disparado por tag `v1.0.0`: APK firmado verificado con `apksigner`, `SHA256SUMS.txt` adjunto en GitHub Releases, AAB como artefacto `jumpvoice-play-aab`, keystore temporal borrado.
- [ ] `sha256sum -c SHA256SUMS.txt` pasa sobre el APK descargado del GitHub Release.

## 4. Aceptación funcional v1 (spec §12)

- [ ] Las builds Android 10+ se instalan y completan el onboarding en los dispositivos de prueba.
- [ ] Se crea un grupo, se invita por QR/enlace/código, se guarda, se une y se reutiliza con disparadores; una clave incorrecta se rechaza.
- [ ] Dos nodos sostienen audio grupal full-duplex por enlace local; tres nodos se comunican mediante una cadena multi-salto forzada A→B→C; cuatro nodos están soportados en la matriz validada.
- [ ] El arranque automático funciona en modo notificación y en modo manos libres cuando el servicio persistente está armado; la desconexión del intercomunicador detiene la sesión sin pasar al altavoz del teléfono; el reinicio muestra el recordatorio de rearme.
- [ ] Las cadenas de micrófono y reproducción son independientes e incluyen ganancia, supresión de ruido opcional, puerta, EQ paramétrico, compresor y limitador, con orden fijo.
- [ ] Los presets funcionan y Balanceado es el valor por defecto tras la elección inicial; el búfer del dispositivo es configurable, el búfer de jitter se adapta automáticamente y la latencia extra para calidad funciona en 0 ms y en valores mayores.
- [ ] Se respetan el orden de preferencia de transporte y el override por sesión; las sesiones muestran estado de ruta/transporte, manejan pérdida de enlace y fallo de NAT/ICE sin fallar y sin fallback TURN.
- [ ] Soak de 30 minutos con 2–4 dispositivos completado; registrar latencia, cortes, CPU y observaciones de batería.
- [ ] Verificados en dispositivos físicos: selección de group owner/cliente Wi‑Fi Direct, enlaces BLE L2CAP, éxito/fallo de ICE por internet, ambos modos de autoarranque y reinicio/rearme.
- [ ] El build `./gradlew :app:assembleDebug` produce `android/app/build/outputs/apk/debug/app-debug.apk`; el APK se instala y arranca en un emulador o dispositivo Android 10+.

## 5. Ejecución final del release

1. Confirmar versiones y gates:
```bash
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
cd ..
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```
Esperado: todos los comandos terminan sin errores; el APK debug existe en `android/app/build/outputs/apk/debug/app-debug.apk`.

2. Confirmar que no hay secretos ni artefactos versionados:
```bash
git status --short
git ls-files | grep -E '(\.jks|\.keystore|keystore\.properties|^dist/|^device-lab-logs/)' && exit 1 || true
```
Esperado: solo cambios esperados del release; `grep` sin coincidencias.

3. Crear y pushear el tag (solo después de los gates):
```bash
git tag -a v1.0.0 -m "JumpVoice v1.0.0"
git push origin v1.0.0
```
Esperado: el workflow `Release` se ejecuta y adjunta `jumpvoice-v1.0.0.apk` y `SHA256SUMS.txt` al GitHub Release; el artefacto `jumpvoice-play-aab` queda disponible para Play Console.

4. Descargar el APK del release y verificar:
```bash
sha256sum -c SHA256SUMS.txt
```
Esperado: `jumpvoice-v1.0.0.apk: OK`. Verificar con `apksigner verify --verbose` que la firma sea válida; no publicar si falla.

5. Subir el AAB `jumpvoice-play-aab` a Play Console, completar la pista de pruebas y verificar en dispositivo instalado desde Play el onboarding, UMP, banner, compra y restauración. Promover a producción solo con la sección 1 completa.

## 6. Registro de publicación

- Fecha de publicación:
- Tag y commit:
- URL de Google Play:
- URL de GitHub Release:
- Responsable de la verificación:
- Incidencias abiertas:

## Nota de alcance

El APK publicado en GitHub Releases es la build gratuita con anuncios para instalación directa; Play Billing y premium solo funcionan en la build distribuida por Google Play. Las builds modificadas pueden técnicamente quitar anuncios o eludir la compra, pero la licencia source-available lo prohíbe y la app no afirma tener DRM.
