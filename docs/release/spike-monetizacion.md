# Spike de monetización (validación previa al release)

- Fecha: 2026-12-20
- Paquete: `com.agustingigena.jumpvoice`
- Producto: `jumpvoice_premium` (no consumible, precio base US$5)
- Versiones fijadas: `play-services-ads` 23.6.0, `user-messaging-platform` 3.1.0, `billing-ktx` 7.1.1

## Configuración verificada

- [ ] App creada en Play Console con Play App Signing y pista de pruebas internas.
- [ ] Producto `jumpvoice_premium` activo con precio base US$5 y cuenta de licenciatario de prueba.
- [ ] Formulario UMP configurado para EEA/UK/CH en AdMob > Privacidad y mensajería.
- [ ] IDs de producción de AdMob cargados en `ADMOB_APP_ID` y `ADMOB_BANNER_UNIT_ID`.
- [ ] Keystore de subida generado fuera del repo, con contraseñas en gestor de contraseñas y respaldo offline.

En el repositorio quedan configurados los IDs de prueba de AdMob por defecto para
debug (app `ca-app-pub-3940256099942544~3347511713`, banner
`ca-app-pub-3940256099942544/9214589741`), la firma de release se inyecta solo por
variables de entorno y `verifyReleaseConfig` rechaza builds release sin configuración
real. La verificación en Play Console y con dispositivos físicos es un gate de
hardware/pista que debe completarse fuera de este entorno sin dispositivos.

## Resultados observados

- [ ] Banner de prueba carga en `SpikeProbeActivity` sin errores fatales.
- [ ] Formulario UMP aparece en geografía de depuración EEA; `canRequestAds()` respeta aceptar/rechazar.
- [ ] Compra de prueba completa `PURCHASED` y se reconoce (`isAcknowledged == true`).
- [ ] Desinstalar/reinstalar desde la pista interna restaura la compra con “Query purchases”.
- [ ] Reembolsar/cancelar en Play Console quita el entitlement en la siguiente consulta.
- [ ] APK sideload no puede usar Play Billing y falla cerrado.

## Decisión

Se confirman IDs de anuncios, ID de producto y versiones de SDK. Si algún punto falla,
no continuar con la publicación hasta corregir la configuración o la versión del SDK y
repetir el spike. Los resultados de este documento deben completarse con evidencia
(fecha, dispositivo y log) antes de taggear `v1.0.0`.
