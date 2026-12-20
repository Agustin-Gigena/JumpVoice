# Plan de implementación: shell Android, bindings UniFFI y primer APK

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Producir el primer APK debug instalable de JumpVoice con onboarding, creación/unión a grupos mediante invitaciones del núcleo Rust, ajustes básicos persistentes y una tubería reproducible de build Android.

**Arquitectura:** El crate `bindings/` expone el núcleo Rust a Kotlin mediante UniFFI. La app Android (`android/`) usa Kotlin 2.0.21, Jetpack Compose y Material 3; DataStore guarda los ajustes y Android Keystore cifra el código de invitación. `scripts/build-android.sh` compila las librerías Rust para `arm64-v8a` y `x86_64`, genera el binding Kotlin y ejecuta Gradle.

**Stack técnico:** Rust 1.96, UniFFI 0.33, cargo-ndk 4.1.2, Android SDK 35, NDK 27.2.12479018, AGP 8.7.3, Gradle 8.11.1, Kotlin 2.0.21, Compose BOM 2024.12.01, JNA 5.12.0 (`@aar`), DataStore 1.1.1, JDK 17.

## Restricciones globales

- Android 10+ (API 29+), `compileSdk`/`targetSdk` 35.
- El código Rust propio mantiene `#![forbid(unsafe_code)]` y no usa las APIs de memoria prohibidas. El pegamento generado por UniFFI queda aislado en `bindings/` y en el Kotlin generado.
- Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/`, `android/app/src/main/jniLibs/` ni el Kotlin generado por UniFFI.
- El spec y los planes se escriben en español; código, identificadores, comentarios, commits e issues en inglés. El `README.md` visual de GitHub será el único documento en inglés.
- La UI usa recursos de strings en inglés y español.
- Los secretos de grupo se guardan cifrados con Android Keystore; nunca en texto plano.
- Las tareas 1–3 son secuenciales. Cada tarea termina con un commit enfocado.

## Estructura de archivos

- Modificar `Cargo.toml` — agregar el miembro `bindings`.
- Crear `bindings/Cargo.toml`, `bindings/src/lib.rs`, `bindings/uniffi-bindgen.rs`, `bindings/uniffi.toml`.
- Crear `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/app/build.gradle.kts`.
- Crear `android/app/src/main/AndroidManifest.xml`.
- Crear `android/app/src/main/res/values/strings.xml` y `values-es/strings.xml`.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt`.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/data/AudioPreset.kt`, `GroupCipher.kt`, `SettingsStore.kt`.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/Theme.kt`, `JumpVoiceViewModel.kt`, `JumpVoiceApp.kt`.
- Crear `scripts/build-android.sh`.
- Modificar `.gitignore` — ignorar `jniLibs`, el Kotlin generado y build de Gradle.
- Archivos generados, no versionados: `android/app/src/main/jniLibs/<abi>/libjumpvoice_bindings.so` y `android/app/src/main/java/com/agustingigena/jumpvoice/core/jumpvoice_bindings.kt`.

---

### Tarea 1: Bindings UniFFI y pipeline nativo

**Archivos:**
- Modificar: `Cargo.toml`
- Crear: `bindings/Cargo.toml`, `bindings/src/lib.rs`, `bindings/uniffi-bindgen.rs`, `bindings/uniffi.toml`
- Modificar: `.gitignore`

**Interfaces:**
- Consume: `Invite::generate`, `Invite::parse`, `Invite::to_code`, `InviteError` de `jumpvoice-core`.
- Produce: funciones Kotlin `generateInvite() -> InviteInfo`, `parseInvite(code: String) -> InviteInfo`; record `InviteInfo { code, groupId }`; excepción `FfiException`.

- [ ] **Paso 1: Agregar el crate de bindings**

`Cargo.toml` incluye `members = ["core", "bindings"]`. `bindings/Cargo.toml` define `crate-type = ["cdylib", "lib"]`, el binario `uniffi-bindgen` (`uniffi::uniffi_bindgen_main()`), dependencias `jumpvoice-core` y `uniffi = { version = "0.33", features = ["cli"] }`. `bindings/uniffi.toml` fija `package_name = "com.agustingigena.jumpvoice.core"`.

- [ ] **Paso 2: Exportar la API de invitaciones**

`bindings/src/lib.rs` usa `uniffi::setup_scaffolding!()`, deriva `uniffi::Record` para `InviteInfo`, `uniffi::Error` para `FfiError` y exporta `generate_invite`/`parse_invite` con `#[uniffi::export]`. El campo de error se llama `reason` (no `message`) para evitar el choque del binding Kotlin con `Throwable.message`.

- [ ] **Paso 3: Verificar el binding host y el generated Kotlin**

Ejecutar `cargo test --workspace` y `cargo clippy --workspace --all-targets -- -D warnings`. El binding generado debe declarar `package com.agustingigena.jumpvoice.core` y las funciones `generateInvite`/`parseInvite`. Verificar que `.gitignore` excluya el Kotlin generado y `jniLibs/`.

- [ ] **Paso 4: Commit de Tarea 1**

```bash
git add Cargo.toml Cargo.lock bindings .gitignore
git commit -m "feat(bindings): expose group invites through UniFFI"
```

---

### Tarea 2: Shell Android, persistencia cifrada e invitaciones

**Archivos:**
- Crear el proyecto Gradle en `android/` y los archivos Kotlin listados en la estructura.
- Crear `scripts/build-android.sh`.

**Interfaces:**
- Consume: `generateInvite`, `parseInvite`, `InviteInfo`, `FfiException` del paquete `com.agustingigena.jumpvoice.core`.
- Produce: `AudioPreset { LATENCY, BALANCED, QUALITY }`, `StoredSettings`, `SettingsStore.settings`, `SettingsStore.saveOnboarding`, `saveGroup`, `clearGroup`, `setPreset`, `setBufferMs`; `AppState`, `JumpVoiceViewModel`; pantallas Compose de onboarding, inicio y ajustes.

- [ ] **Paso 1: Configurar Gradle y recursos**

Usar AGP 8.7.3, Kotlin 2.0.21 con plugin Compose, Gradle 8.11.1, `compileSdk`/`targetSdk` 35, `minSdk` 29, Compose BOM 2024.12.01, Activity Compose 1.9.3, Lifecycle 2.8.7, DataStore 1.1.1, ZXing Android Embedded 4.3.0 y JNA 5.12.0 `@aar`. El manifiesto declara `MainActivity` exportada, label `@string/app_name`, permiso `CAMERA` y `uses-feature` de cámara no obligatoria. Las strings están en `values/` (inglés) y `values-es/` (español).

- [ ] **Paso 2: Persistencia segura**

`GroupCipher` genera/usa una clave AES-256-GCM en Android Keystore (`jumpvoice_group_key_v1`), prefija el IV y devuelve Base64. `SettingsStore` guarda en DataStore: `onboarded`, `display_name`, `audio_preset`, `buffer_ms`, `group_id` e `invite_encrypted`; al leer descifra la invitación y solo expone `groupId` si el descifrado tuvo éxito. Defaults: preset `BALANCED`, buffer 20 ms.

- [ ] **Paso 3: UI Compose y ViewModel**

Onboarding pide nombre y preset. Inicio muestra estado, grupo activo (ID + invitación + copiar + QR generado con ZXing), crear grupo, unirse con código o escaneando un QR, salir y mensajes de error/éxito. El botón «Escanear QR» pide permiso de cámara y abre el escáner de ZXing; el contenido leído se pasa a `parseInvite`. Ajustes muestra nombre, preset y slider de búfer (5–100 ms) y el botón atrás del sistema vuelve a Inicio. `JumpVoiceViewModel` ejecuta las llamadas UniFFI en `Dispatchers.IO`, persiste con `SettingsStore` y expone `StateFlow<AppState>`.

- [ ] **Paso 4: Script de build**

`scripts/build-android.sh` compila `jumpvoice-bindings` con `cargo ndk -t arm64-v8a -t x86_64 -o android/app/src/main/jniLibs build -p jumpvoice-bindings --release`, genera Kotlin con `uniffi-bindgen --library target/aarch64-linux-android/release/libjumpvoice_bindings.so --language kotlin --out-dir android/app/src/main/java --no-format` y ejecuta `:app:assembleDebug`. Usa `ANDROID_HOME` y un JDK 17 con `javac`.

- [ ] **Paso 5: Commit de Tarea 2**

```bash
git add android/app/src/main/AndroidManifest.xml android/app/src/main/res android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt android/app/src/main/java/com/agustingigena/jumpvoice/data android/app/src/main/java/com/agustingigena/jumpvoice/ui android/app/build.gradle.kts android/build.gradle.kts android/gradle.properties android/settings.gradle.kts scripts/build-android.sh
git commit -m "feat(android): add Compose shell with encrypted group invites"
```

---

### Tarea 3: Construir y verificar el APK debug

**Archivos:** sin archivos fuente nuevos; el artefacto es `android/app/build/outputs/apk/debug/app-debug.apk`.

- [ ] **Paso 1: Construir el APK**

Ejecutar `bash scripts/build-android.sh`. Esperado: `BUILD SUCCESSFUL` y un APK firmado en modo debug de aproximadamente 27 MB, con `libjumpvoice_bindings.so` para `arm64-v8a` y `x86_64` y `libjnidispatch.so` de JNA.

- [ ] **Paso 2: Verificar el APK**

Ejecutar `unzip -l android/app/build/outputs/apk/debug/app-debug.apk` y `apksigner verify --verbose ...`. Esperado: APK Signature Scheme v2 válido, `minSdkVersion: 29`, `targetSdkVersion: 35`, `application-label: JumpVoice`.

- [ ] **Paso 3: Instalar y probar en emulador API 35**

Crear/arrancar un AVD `jumpvoice_api35` (imagen `system-images;android-35;google_apis;x86_64`), instalar con `adb install -r`, iniciar `com.agustingigena.jumpvoice/.MainActivity` y verificar: onboarding con nombre y preset; pantalla principal; crear grupo genera ID e invitación `jv1...` mediante el núcleo Rust; el QR se dibuja en pantalla y el botón «Escanear QR» está disponible; un código inválido muestra error; reiniciar la app conserva el grupo cifrado; no hay `FATAL EXCEPTION` en logcat. Capturar screenshots de onboarding, invitación con QR, error de invitación y reinicio.

- [ ] **Paso 4: Commit de cierre (si se ajustó algo)**

Si la verificación requirió cambios, commitear solo los archivos corregidos con un mensaje `fix(android): ...`; no commitear artefactos de build.

## Cobertura del plan

Este plan entrega el pipeline de bindings UniFFI y el primer APK debug funcional con onboarding, grupos/invitaciones del núcleo Rust, QR de invitación, escaneo de QR, persistencia cifrada y ajustes básicos. La intercomunicación de audio, el routing mesh, los transportes locales/internet, el autoarranque, los anuncios/premium y el release descriptos en el spec se implementan en los planes 3–7.
