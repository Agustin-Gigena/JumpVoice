# Plan de implementación: monetización, licencia, documentación y release v1 de JumpVoice

> **Para agentes que ejecutan el plan:** SUB‑SKILL OBLIGATORIA: usá `superpowers:subagent-driven-development` (recomendada) o `superpowers:executing-plans` para implementar este plan tarea por tarea. Los pasos usan casillas (`- [ ]`) para seguimiento.

**Objetivo:** Implementar y publicar la superficie de release de JumpVoice v1: banner mínimo en Inicio con consentimiento UMP, premium único de 5 USD mediante Google Play Billing con restauración, enlaces de GitHub Sponsors, licencia source‑available con CLA, README en inglés, CI Android con emulador y laboratorio físico, APK firmado en GitHub Releases, gates de Play Store y checklist final de aceptación.

**Arquitectura:** La monetización vive en el paquete Kotlin `monetization/`. Una política pura y testeable (`MonetizationPolicy`) decide si se muestra el banner de Inicio y si corresponde pedir consentimiento; `MonetizationViewModel` orquesta UMP, Play Billing y una caché local de entitlement en DataStore, usada solo como respaldo visual cuando Play no responde. Solo `HomeScreen` monta `HomeAdBanner`, condicionado por la política. La firma de release se inyecta por variables de entorno/secretos de GitHub; el workflow de tags publica el APK oficial y deja el AAB como artefacto para subir a Play Console. La documentación legal y de Play vive en español bajo `docs/release/`, salvo `README.md` en inglés y los textos legales autoritativos `LICENSE`/`CLA.md` en inglés.

**Stack técnico:** Kotlin 2.0.21, Jetpack Compose (BOM 2024.12.01), AGP 8.7.3, Gradle 8.11.1, Android SDK 35 (`minSdk` 29), Google Mobile Ads SDK 23.6.0, Google UMP 3.1.0, Play Billing Library 7.1.1, DataStore 1.1.1, JUnit 4, Robolectric 4.14.1, GitHub Actions, Android Emulator Runner, Rust 1.96 + UniFFI 0.33 + cargo-ndk 4.1.2 + NDK 27.2.12479018.

## Restricciones globales

- Android 10+ (API 29+), `compileSdk`/`targetSdk` 35.
- La versión 1 apunta a 2–4 nodos, solo audio full‑duplex multi‑salto, sin cuentas, sin backend de la aplicación, sin TURN, sin chat, sin archivos y sin ubicación. iOS queda para una fase futura sobre el mismo núcleo Rust.
- El código Rust propio mantiene `#![forbid(unsafe_code)]` y prohíbe `unsafe`, `std::mem::forget`, `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`, `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`. Sin FFI escrito a mano: UniFFI únicamente.
- Anuncios: como máximo **un** banner compacto en la pantalla de Inicio mientras no hay sesión activa; oculto durante onboarding, flujos de permisos, sesiones activas y para usuarios premium. Sin intersticiales, anuncios de vídeo, pop‑ups ni anuncios sobre controles. Refresco bajo y dentro de la política de la red publicitaria. Personalización con el flujo de consentimiento de Google UMP.
- Premium: un único producto no consumible de Google Play Billing con precio de 5 USD. Elimina todos los anuncios, se restaura mediante la cuenta de Google Play del usuario y no requiere cuenta ni servidor de JumpVoice. Un APK instalado por sideload no puede usar Play Billing. Como el código es público, una build modificada puede quitar anuncios o saltarse la compra: la licencia lo prohíbe y la app no afirma tener DRM.
- Donaciones: GitHub Sponsors se habilita con `.github/FUNDING.yml`; el README y una pantalla “Apoyar” dentro de la app enlazan a la página de donación. Las donaciones no desbloquean funciones digitales, no se procesan con Play Billing y el enlace in‑app debe cumplir la política vigente de Google Play en el momento del lanzamiento.
- Licencia: el proyecto es **source‑available**, no open source según OSI. Permitido: ver el código, usar el APK oficial y comprar premium. Prohibido: copiar, modificar, reutilizar o distribuir el código; publicar apps derivadas o compilaciones separadas; quitar anuncios o reempaquetar el APK oficial. El texto inglés de `LICENSE` es el autoritativo; la traducción o resumen en español es solo informativo. Las contribuciones requieren CLA. La revisión legal formal de licencia, CLA y nombre/marca es un gate bloqueante de publicación.
- Idiomas: `README.md` es el único documento de proyecto en inglés; specs, planes, políticas de release, privacidad y checklist se escriben en español. `LICENSE` y `CLA.md` se mantienen en inglés por ser instrumentos legales autoritativos. Código, identificadores, comentarios, commits, issues y pull requests van en inglés. Los textos de UI usan recursos Android en inglés (`values/`) y español (`values-es/`).
- Repositorio objetivo: `Agustin-Gigena/JumpVoice`. Las comprobaciones de marca registrada y dominio de `JumpVoice` son requisitos de lanzamiento. Nunca se suben al repo claves de firma, keystores, credenciales de Play Console ni secretos de redes publicitarias.
- Nunca stagear ni commitear `.agents/`, `skills-lock.json`, `.scratch/`, `.superpowers/`, `android/app/src/main/jniLibs/`, el Kotlin generado por UniFFI ni artefactos de build.
- La CI no usa Firebase Test Lab. Los pull requests de forks nunca se ejecutan en el runner self‑hosted.
- Cada tarea termina con un commit enfocado. Stagear solo los archivos listados en esa tarea.

## Contexto y contrato con los planes anteriores

Este es el Plan 7 de la secuencia definida en el spec. Asume implementados los Planes 1–6: núcleo Rust, bindings UniFFI, shell Android, routing mesh, motor de audio, internet P2P y sesión Android con transportes locales/autoarranque. Este plan no reimplementa funciones de esos planes.

Contrato de integración que este plan fija para la navegación raíz de `JumpVoiceApp.kt`:

- La raíz conoce si la pantalla actual es Inicio (`homeVisible`), si se muestra onboarding, si se muestra el flujo de permisos (`permissionsVisible`) y si hay una sesión de voz activa (`sessionActive`). `homeVisible` es verdadero solo cuando Inicio es la pantalla actual y no hay sesión activa.
- El cálculo de `AdScreenState` se hace en un único lugar de la raíz, con los nombres definidos en la Tarea 2. Las pantallas de onboarding, permisos y sesión de los Planes 3–6 no llaman a publicidad ni a billing.
- `HomeScreen` recibe `showBanner: Boolean` y es la única pantalla que compone `HomeAdBanner`.
- Las pantallas de sesión/permissions existentes se conservan; al integrar este plan se reemplazan sus nombres reales en el `when` raíz, pero no se modifica la lógica de `shouldShowHomeBanner`.

## Estructura de archivos

- Modificar `.gitignore` — ignorar keystores, `keystore.properties`, artefactos APK/AAB y `dist/`.
- Generar `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.properties`, `android/gradle/wrapper/gradle-wrapper.jar` — wrapper Gradle 8.11.1.
- Modificar `android/app/build.gradle.kts` — dependencias de ads/UMP/billing, `buildConfig`, IDs de AdMob por build type, firma de release desde entorno, verificación de configuración de release, `versionName` 1.0.0 en la Tarea 11.
- Modificar `android/app/src/main/AndroidManifest.xml` — meta‑data de AdMob con `${admobAppId}`.
- Modificar `scripts/build-android.sh` — preferir el wrapper `android/gradlew`.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicy.kt` — estado de pantalla y decisión pura de banner/consentimiento.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/AdsConsentManager.kt` — UMP y arranque de Mobile Ads solo tras consentimiento.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicy.kt` — ID de producto y decisión pura sobre compras.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/BillingManager.kt` — conexión Play Billing, consulta de producto, compra, reconocimiento y restauración.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt` — estado de monetización y orquestación de UMP/billing/caché.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/HomeAdBanner.kt` — banner compacto de AdMob.
- Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt` — premium, restauración y enlace de donación.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt` — caché local `premium_owned`.
- Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`, `MainActivity.kt` y `res/values*/strings.xml` — integración de banner, consentimiento, pantalla Apoyar y premium.
- Crear `android/app/src/test/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicyTest.kt` y `PremiumPurchasePolicyTest.kt`.
- Crear `docs/release/spike-monetizacion.md`, `docs/release/licencia-politica.md`, `docs/release/privacidad.md`, `docs/release/play-store.md`, `docs/release/checklist-v1.md`.
- Crear `LICENSE`, `CLA.md`, `CONTRIBUTING.md`, `README.md`, `.github/FUNDING.yml`.
- Modificar `.github/workflows/ci.yml`; crear `.github/workflows/device-lab.yml`, `.github/workflows/release.yml`, `scripts/device-lab.sh`.

---

### Tarea 1: Spike de validación de AdMob/UMP/Play Billing en pista de pruebas y base de firma

**Archivos:**
- Modificar: `.gitignore`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, `scripts/build-android.sh`
- Crear (generados por Gradle): `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.properties`, `android/gradle/wrapper/gradle-wrapper.jar`
- Crear temporalmente: `android/app/src/debug/AndroidManifest.xml`, `android/app/src/debug/java/com/agustingigena/jumpvoice/SpikeProbeActivity.kt`
- Crear: `docs/release/spike-monetizacion.md`

**Interfaces:**
- Consume: proyecto Android del Plan 2 (`android/app/build.gradle.kts`, `AndroidManifest.xml`, `scripts/build-android.sh`).
- Produce: wrapper `android/gradlew`; dependencias fijadas `play-services-ads:23.6.0`, `user-messaging-platform:3.1.0`, `billing-ktx:7.1.1`; variables de entorno de firma `JUMPVOICE_KEYSTORE_PATH`, `JUMPVOICE_KEYSTORE_PASSWORD`, `JUMPVOICE_KEY_ALIAS`, `JUMPVOICE_KEY_PASSWORD`; variables de AdMob `ADMOB_APP_ID`, `ADMOB_BANNER_UNIT_ID`; `BuildConfig.ADMOB_BANNER_UNIT_ID`; IDs de prueba de AdMob; producto Play `jumpvoice_premium`; tarea Gradle `verifyReleaseConfig`.

- [ ] **Paso 1: Generar el wrapper Gradle y actualizar `.gitignore` y `scripts/build-android.sh`**

Ejecutar desde `android/` con Gradle 8.11.1 disponible en la máquina:

```bash
cd android
gradle wrapper --gradle-version 8.11.1 --distribution-type bin
chmod +x gradlew
cd ..
```

Esperado: se crean `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.properties` y `android/gradle/wrapper/gradle-wrapper.jar`.

Agregar a `.gitignore`:

```gitignore
*.jks
*.keystore
keystore.properties
android/keystore.properties
android/app/release/
dist/
*.apk
*.aab
```

Modificar `scripts/build-android.sh` para preferir el wrapper y conservar el fallback local. Reemplazar el bloque de detección de `GRADLE` por:

```bash
GRADLE="${GRADLE:-$ROOT/android/gradlew}"
if [ ! -x "$GRADLE" ]; then
  for candidate in /hdd/Linux/agigena/tools/gradle-8.11.1/bin/gradle "$(command -v gradle 2>/dev/null || true)"; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
      GRADLE="$candidate"
      break
    fi
  done
fi
```

- [ ] **Paso 2: Configurar dependencias, IDs de AdMob por build type y firma de release desde entorno**

Reemplazar `android/app/build.gradle.kts` por:

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val debugAdmobAppId = "ca-app-pub-3940256099942544~3347511713"
val debugBannerUnitId = "ca-app-pub-3940256099942544/9214589741"

fun envOrProperty(name: String): String? =
    System.getenv(name) ?: providers.gradleProperty(name).orNull

val admobAppId = envOrProperty("ADMOB_APP_ID")
val admobBannerUnitId = envOrProperty("ADMOB_BANNER_UNIT_ID")
val releaseKeystorePath = System.getenv("JUMPVOICE_KEYSTORE_PATH")
val releaseKeystorePassword = System.getenv("JUMPVOICE_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("JUMPVOICE_KEY_ALIAS")
val releaseKeyPassword = System.getenv("JUMPVOICE_KEY_PASSWORD")

android {
    namespace = "com.agustingigena.jumpvoice"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.agustingigena.jumpvoice"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["admobAppId"] = debugAdmobAppId
    }

    signingConfigs {
        if (!releaseKeystorePath.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            manifestPlaceholders["admobAppId"] = debugAdmobAppId
            buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$debugBannerUnitId\"")
        }
        release {
            isMinifyEnabled = false
            manifestPlaceholders["admobAppId"] = admobAppId ?: debugAdmobAppId
            buildConfigField(
                "String",
                "ADMOB_BANNER_UNIT_ID",
                "\"${admobBannerUnitId ?: debugBannerUnitId}\"",
            )
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("net.java.dev.jna:jna:5.12.0@aar")
    implementation("com.google.android.gms:play-services-ads:23.6.0")
    implementation("com.google.android.ump:user-messaging-platform:3.1.0")
    implementation("com.android.billingclient:billing-ktx:7.1.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.register("verifyReleaseConfig") {
    doLast {
        val missing = buildList {
            if (releaseKeystorePath.isNullOrBlank()) add("JUMPVOICE_KEYSTORE_PATH")
            if (releaseKeystorePassword.isNullOrBlank()) add("JUMPVOICE_KEYSTORE_PASSWORD")
            if (releaseKeyAlias.isNullOrBlank()) add("JUMPVOICE_KEY_ALIAS")
            if (releaseKeyPassword.isNullOrBlank()) add("JUMPVOICE_KEY_PASSWORD")
            if (admobAppId.isNullOrBlank() || admobAppId == debugAdmobAppId) add("ADMOB_APP_ID")
            if (admobBannerUnitId.isNullOrBlank() || admobBannerUnitId == debugBannerUnitId) {
                add("ADMOB_BANNER_UNIT_ID")
            }
        }
        if (missing.isNotEmpty()) {
            error("Missing or test-only release config: ${missing.joinToString()}")
        }
    }
}

tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    dependsOn("verifyReleaseConfig")
}
```

Agregar el meta‑data de AdMob dentro de `<application>` de `android/app/src/main/AndroidManifest.xml`, conservando las actividades/servicios/permisos que agreguen los Planes 3–6:

```xml
        <meta-data
            android:name="com.google.android.gms.ads.APPLICATION_ID"
            android:value="${admobAppId}" />
```

- [ ] **Paso 3: Crear el probe temporal de la pista de pruebas**

Crear `android/app/src/debug/AndroidManifest.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <activity
            android:name=".SpikeProbeActivity"
            android:exported="true" />
    </application>
</manifest>
```

Crear `android/app/src/debug/java/com/agustingigena/jumpvoice/SpikeProbeActivity.kt`:

```kotlin
package com.agustingigena.jumpvoice

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentForm
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters

class SpikeProbeActivity : Activity(), PurchasesUpdatedListener {
    private lateinit var billing: BillingClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val adView = AdView(this).apply {
            setAdSize(AdSize.BANNER)
            adUnitId = "ca-app-pub-3940256099942544/9214589741"
        }
        layout.addView(adView)

        layout.addView(Button(this).apply {
            text = "UMP consent"
            setOnClickListener {
                val info = ConsentInformation.getInstance(this@SpikeProbeActivity)
                val debugSettings = ConsentDebugSettings.Builder(this@SpikeProbeActivity)
                    .setDebugGeography(ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA)
                    .build()
                val params = ConsentRequestParameters.Builder()
                    .setConsentDebugSettings(debugSettings)
                    .build()
                info.requestConsentInfoUpdate(
                    this@SpikeProbeActivity,
                    params,
                    {
                        ConsentForm.loadAndShowConsentFormIfRequired(this@SpikeProbeActivity) { error ->
                            Log.i("SpikeProbe", "UMP canRequestAds=${info.canRequestAds()} error=$error")
                            if (info.canRequestAds()) {
                                MobileAds.initialize(this@SpikeProbeActivity)
                                adView.loadAd(AdRequest.Builder().build())
                            }
                        }
                    },
                    { error -> Log.e("SpikeProbe", "UMP update failed: $error") },
                )
            }
        })

        layout.addView(Button(this).apply {
            text = "Buy premium"
            setOnClickListener {
                val product = QueryProductDetailsParams.Product.newBuilder()
                    .setProductId("jumpvoice_premium")
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build()
                val params = QueryProductDetailsParams.newBuilder()
                    .setProductList(listOf(product))
                    .build()
                billing.queryProductDetailsAsync(params) { result, details ->
                    Log.i("SpikeProbe", "query=${result.responseCode} details=${details.size}")
                    val selected = details.firstOrNull() ?: return@queryProductDetailsAsync
                    val flow = BillingFlowParams.newBuilder()
                        .setProductDetailsParamsList(
                            listOf(
                                BillingFlowParams.ProductDetailsParams.newBuilder()
                                    .setProductDetails(selected)
                                    .build(),
                            ),
                        )
                        .build()
                    billing.launchBillingFlow(this@SpikeProbeActivity, flow)
                }
            }
        })

        layout.addView(Button(this).apply {
            text = "Query purchases"
            setOnClickListener {
                val params = QueryPurchasesParams.newBuilder()
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build()
                billing.queryPurchasesAsync(params) { result, purchases ->
                    Log.i("SpikeProbe", "purchases=${result.responseCode} count=${purchases.size}")
                }
            }
        })

        setContentView(layout)
        billing = BillingClient.newBuilder(this)
            .setListener(this)
            .enableAutoServiceReconnection()
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder().enableOneTimeProducts().build(),
            )
            .build()
        billing.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                Log.i("SpikeProbe", "billing setup=${result.responseCode}")
            }

            override fun onBillingServiceDisconnected() = Unit
        })
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        Log.i("SpikeProbe", "updated=${result.responseCode} purchases=${purchases?.map { it.products to it.purchaseState }}")
        purchases?.forEach { purchase ->
            if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED && !purchase.isAcknowledged) {
                val params = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()
                billing.acknowledgePurchase(params) { ack ->
                    Log.i("SpikeProbe", "ack=${ack.responseCode}")
                }
            }
        }
    }
}
```

- [ ] **Paso 4: Configurar Play Console, AdMob y keystore fuera del repo**

Fuera del repositorio, en `~/keys/` (nunca dentro del repo):

```bash
mkdir -p ~/keys
keytool -genkeypair -v -keystore ~/keys/jumpvoice-upload.jks -alias jumpvoice-upload -keyalg RSA -keysize 2048 -validity 10000
```

Guardar las contraseñas en el gestor de contraseñas y respaldar `jumpvoice-upload.jks`. En Play Console crear la app `com.agustingigena.jumpvoice` con Play App Signing habilitado; crear en Monetización > Productos > Productos de pago el producto no consumible `jumpvoice_premium` con precio base 5 USD y activarlo; agregar una cuenta de licenciatario de prueba; subir el AAB firmado a la pista de pruebas internas. En AdMob crear la app `JumpVoice` y las unidades de anuncio banner de producción; anotar `ADMOB_APP_ID` y `ADMOB_BANNER_UNIT_ID`. En AdMob > Privacidad y mensajería crear el mensaje de consentimiento para EEA/UK/CH.

Construir el AAB firmado apuntando a la pista de pruebas internas:

```bash
export JUMPVOICE_KEYSTORE_PATH="$HOME/keys/jumpvoice-upload.jks"
export JUMPVOICE_KEYSTORE_PASSWORD="$(cat "$HOME/keys/jumpvoice-keystore-password.txt")"
export JUMPVOICE_KEY_ALIAS="jumpvoice-upload"
export JUMPVOICE_KEY_PASSWORD="$(cat "$HOME/keys/jumpvoice-key-password.txt")"
export ADMOB_APP_ID="$(cat "$HOME/keys/admob-app-id.txt")"
export ADMOB_BANNER_UNIT_ID="$(cat "$HOME/keys/admob-banner-unit-id.txt")"
bash scripts/build-android.sh
cd android && ./gradlew :app:bundleRelease
```

Guardar contraseñas e IDs en archivos fuera del repo (por ejemplo `~/keys/*.txt` con `chmod 600`) o cargarlos desde el gestor de contraseñas; los nombres de archivo usados en el bloque anterior son solo archivos locales fuera del repositorio. Subir `android/app/build/outputs/bundle/release/app-release.aab` a la pista interna y esperar la revisión. Instalar el enlace de la pista en un dispositivo con la cuenta de licenciatario, nunca por sideload, para la prueba de compra.

- [ ] **Paso 5: Ejecutar la validación del spike en dispositivo físico**

Instalar también el APK debug por sideload (`adb install -r android/app/build/outputs/apk/debug/app-debug.apk`) y abrir `SpikeProbeActivity` con `adb shell am start -n com.agustingigena.jumpvoice/.SpikeProbeActivity`. Verificar y registrar en `docs/release/spike-monetizacion.md`:

1. Banner de prueba carga en el probe con IDs de prueba y no hay `FATAL EXCEPTION` en `adb logcat`.
2. En la build de Play con geoprueba EEA del probe, el formulario UMP aparece; tras aceptar, `canRequestAds()` es `true` y el banner carga; tras rechazar, no se cargan anuncios.
3. “Buy premium” consulta `jumpvoice_premium`, abre el flujo de Play, completa una compra de prueba con tarjeta de prueba y el log muestra `PURCHASED` y `ack=0`.
4. Desinstalar y reinstalar desde el enlace de pruebas internas: “Query purchases” devuelve la compra y el usuario permanece premium.
5. Reembolsar/cancelar la compra en Play Console: la siguiente consulta deja de devolverla.
6. El APK debug instalado por sideload no permite comprar: `billing setup` devuelve error de servicio no disponible.

- [ ] **Paso 6: Registrar el resultado, borrar el probe y commitear**

Crear `docs/release/spike-monetizacion.md`:

```markdown
# Spike de monetización (validación previa al release)

- Fecha: 2026-12-20
- Paquete: `com.agustingigena.jumpvoice`
- Producto: `jumpvoice_premium` (no consumible, precio base US$5)
- Versiones fijadas: `play-services-ads` 23.6.0, `user-messaging-platform` 3.1.0, `billing-ktx` 7.1.1

## Configuración verificada
- App creada en Play Console con Play App Signing y pista de pruebas internas.
- Producto `jumpvoice_premium` activo con precio base US$5 y cuenta de licenciatario de prueba.
- Formulario UMP configurado para EEA/UK/CH en AdMob > Privacidad y mensajería.
- IDs de producción de AdMob cargados en `ADMOB_APP_ID` y `ADMOB_BANNER_UNIT_ID`.
- Keystore de subida generado fuera del repo, con contraseñas en gestor de contraseñas y respaldo offline.

## Resultados observados
- [ ] Banner de prueba carga en `SpikeProbeActivity` sin errores fatales.
- [ ] Formulario UMP aparece en geografía de depuración EEA; `canRequestAds()` respeta aceptar/rechazar.
- [ ] Compra de prueba completa `PURCHASED` y se reconoce (`isAcknowledged == true`).
- [ ] Desinstalar/reinstalar desde la pista interna restaura la compra con “Query purchases”.
- [ ] Reembolsar/cancelar en Play Console quita el entitlement en la siguiente consulta.
- [ ] APK sideload no puede usar Play Billing y falla cerrado.

## Decisión
Se confirman IDs de anuncios, ID de producto y versiones de SDK. Si algún punto falla, no continuar con las Tareas 2–11 hasta corregir la configuración o la versión del SDK y repetir el spike.
```

Marcar los checkboxes con los resultados reales del dispositivo. Si un resultado obliga a cambiar versiones o configuración, actualizar el documento y la configuración antes de continuar.

Borrar los archivos temporales del probe:

```bash
rm android/app/src/debug/AndroidManifest.xml
rm android/app/src/debug/java/com/agustingigena/jumpvoice/SpikeProbeActivity.kt
```

- [ ] **Paso 7: Commit de Tarea 1**

```bash
git add .gitignore android/gradlew android/gradlew.bat android/gradle/wrapper/gradle-wrapper.properties android/gradle/wrapper/gradle-wrapper.jar android/app/build.gradle.kts android/app/src/main/AndroidManifest.xml scripts/build-android.sh docs/release/spike-monetizacion.md
git commit -m "chore(android): set up monetization SDKs, release signing and test-track spike"
```

---

### Tarea 2: Política de anuncios, consentimiento UMP y banner compacto en Inicio

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicy.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/AdsConsentManager.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/HomeAdBanner.kt`
- Crear: `android/app/src/test/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicyTest.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`, `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt`

**Interfaces:**
- Consume: navegación raíz y pantallas de Planes 2–6; `BuildConfig.ADMOB_BANNER_UNIT_ID` de la Tarea 1; `showBanner` en `HomeScreen`.
- Produce: `data class AdScreenState(homeVisible, onboardingVisible, permissionsVisible, sessionActive, premium, adsAllowedByConsent)`; `shouldShowHomeBanner(AdScreenState): Boolean`; `shouldRequestAdConsent(AdScreenState): Boolean`; `AdsConsentManager.requestConsent(Activity): Boolean` (suspend); `MonetizationState(premium=false, adsAllowed=false, consentRequested=false)`; `MonetizationViewModel.requestConsent(Activity)`; `HomeAdBanner(adUnitId: String, modifier: Modifier)`.

- [ ] **Paso 1: Escribir el test de la política de visibilidad**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicyTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetizationPolicyTest {
    private val eligibleIdleHome = AdScreenState(
        homeVisible = true,
        onboardingVisible = false,
        permissionsVisible = false,
        sessionActive = false,
        premium = false,
        adsAllowedByConsent = true,
    )

    @Test
    fun showsBannerOnlyOnIdleFreeHomeWithConsent() {
        assertTrue(shouldShowHomeBanner(eligibleIdleHome))
    }

    @Test
    fun hidesBannerOutsideHome() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(homeVisible = false)))
    }

    @Test
    fun hidesBannerDuringOnboarding() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(onboardingVisible = true)))
    }

    @Test
    fun hidesBannerDuringPermissionsFlow() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(permissionsVisible = true)))
    }

    @Test
    fun hidesBannerDuringActiveSession() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(sessionActive = true)))
    }

    @Test
    fun hidesBannerForPremiumUsers() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(premium = true)))
    }

    @Test
    fun hidesBannerWithoutAdConsent() {
        assertFalse(shouldShowHomeBanner(eligibleIdleHome.copy(adsAllowedByConsent = false)))
    }

    @Test
    fun requestsConsentOnlyOnIdleFreeHomeWithoutConsent() {
        assertTrue(shouldRequestAdConsent(eligibleIdleHome.copy(adsAllowedByConsent = false)))
        assertFalse(shouldRequestAdConsent(eligibleIdleHome))
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, onboardingVisible = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, permissionsVisible = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, sessionActive = true),
            ),
        )
        assertFalse(
            shouldRequestAdConsent(
                eligibleIdleHome.copy(adsAllowedByConsent = false, premium = true),
            ),
        )
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.agustingigena.jumpvoice.monetization.MonetizationPolicyTest"`

Esperado: FALLA al compilar con referencias sin resolver a `AdScreenState`, `shouldShowHomeBanner` y `shouldRequestAdConsent`.

- [ ] **Paso 3: Implementar la política, el gestor de consentimiento UMP y el ViewModel de consentimiento**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicy.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

data class AdScreenState(
    val homeVisible: Boolean,
    val onboardingVisible: Boolean,
    val permissionsVisible: Boolean,
    val sessionActive: Boolean,
    val premium: Boolean,
    val adsAllowedByConsent: Boolean,
)

fun shouldShowHomeBanner(state: AdScreenState): Boolean =
    state.homeVisible &&
        !state.onboardingVisible &&
        !state.permissionsVisible &&
        !state.sessionActive &&
        !state.premium &&
        state.adsAllowedByConsent

fun shouldRequestAdConsent(state: AdScreenState): Boolean =
    state.homeVisible &&
        !state.onboardingVisible &&
        !state.permissionsVisible &&
        !state.sessionActive &&
        !state.premium &&
        !state.adsAllowedByConsent
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/AdsConsentManager.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentForm
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class AdsConsentManager(private val context: Context) {
    private val consentInformation = ConsentInformation.getInstance(context)

    suspend fun requestConsent(activity: Activity): Boolean =
        suspendCancellableCoroutine { continuation ->
            val params = ConsentRequestParameters.Builder().build()
            consentInformation.requestConsentInfoUpdate(
                activity,
                params,
                {
                    ConsentForm.loadAndShowConsentFormIfRequired(activity) {
                        val allowed = consentInformation.canRequestAds()
                        if (allowed) {
                            MobileAds.initialize(context)
                        }
                        if (continuation.isActive) {
                            continuation.resume(allowed)
                        }
                    }
                },
                {
                    if (continuation.isActive) {
                        continuation.resume(false)
                    }
                },
            )
        }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MonetizationState(
    val premium: Boolean = false,
    val adsAllowed: Boolean = false,
    val consentRequested: Boolean = false,
)

class MonetizationViewModel(application: Application) : AndroidViewModel(application) {
    private val consentManager = AdsConsentManager(application)
    private val _state = MutableStateFlow(MonetizationState())
    val state: StateFlow<MonetizationState> = _state.asStateFlow()

    fun requestConsent(activity: Activity) {
        if (_state.value.consentRequested) return
        _state.update { it.copy(consentRequested = true) }
        viewModelScope.launch {
            val allowed = consentManager.requestConsent(activity)
            _state.update { it.copy(adsAllowed = allowed) }
        }
    }
}
```

- [ ] **Paso 4: Ejecutar el test y verificar que pasa**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.agustingigena.jumpvoice.monetization.MonetizationPolicyTest"`

Esperado: PASS; 8 tests ejecutados, 0 fallos.

- [ ] **Paso 5: Implementar `HomeAdBanner` y cablear la raíz y `MainActivity`**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/HomeAdBanner.kt`:

```kotlin
package com.agustingigena.jumpvoice.ui.monetization

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView

@Composable
fun HomeAdBanner(adUnitId: String, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            AdView(context).apply {
                setAdSize(AdSize.BANNER)
                this.adUnitId = adUnitId
                loadAd(AdRequest.Builder().build())
            }
        },
        onRelease = { adView -> adView.destroy() },
    )
}
```

En `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`:

1. Agregar imports de `BuildConfig`, `androidx.compose.runtime.LaunchedEffect`, `com.agustingigena.jumpvoice.monetization.AdScreenState`, `shouldRequestAdConsent`, `shouldShowHomeBanner`, `HomeAdBanner`, `MonetizationViewModel`.
2. Cambiar la firma raíz para recibir `monetizationViewModel: MonetizationViewModel = viewModel()` y `onRequestConsent: () -> Unit = {}`.
3. Calcular `AdScreenState` una sola vez en la raíz usando las pantallas/flags existentes de los Planes 2–6. El bloque exacto de decisión es:

```kotlin
    val monetization by monetizationViewModel.state.collectAsState()
    val adState = AdScreenState(
        homeVisible = homeVisible,
        onboardingVisible = onboardingVisible,
        permissionsVisible = permissionsVisible,
        sessionActive = sessionActive,
        premium = monetization.premium,
        adsAllowedByConsent = monetization.adsAllowed,
    )
    val showBanner = shouldShowHomeBanner(adState)
    LaunchedEffect(shouldRequestAdConsent(adState)) {
        if (shouldRequestAdConsent(adState)) {
            onRequestConsent()
        }
    }
```

Definir los cuatro booleanos a partir de la navegación existente: `homeVisible` es verdadero solo en la rama de `HomeScreen` cuando `!sessionActive`; `onboardingVisible` es verdadero en la rama de onboarding; `permissionsVisible` es verdadero en la rama del flujo de permisos de los Planes 3–6; `sessionActive` es el estado de sesión activa de los Planes 3–6. Si el estado de los Planes 3–6 ya expone nombres equivalentes, mapearlos acá y no crear otra fuente de verdad.

Pasar `showBanner` a `HomeScreen` y cambiar su firma a `private fun HomeScreen(state: AppState, viewModel: JumpVoiceViewModel, showBanner: Boolean, onOpenSettings: () -> Unit)`. En el `Scaffold` de `HomeScreen`, agregar:

```kotlin
        bottomBar = {
            if (showBanner) {
                HomeAdBanner(adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID)
            }
        },
```

No agregar ningún otro punto de carga de anuncios. El SDK mantiene su refresco por defecto; no se implementa refresco manual.

En `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt`, obtener el ViewModel y pasar la lambda de consentimiento:

```kotlin
package com.agustingigena.jumpvoice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.agustingigena.jumpvoice.monetization.MonetizationViewModel
import com.agustingigena.jumpvoice.ui.JumpVoiceApp
import com.agustingigena.jumpvoice.ui.JumpVoiceTheme

class MainActivity : ComponentActivity() {
    private val monetizationViewModel: MonetizationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            JumpVoiceTheme {
                JumpVoiceApp(
                    monetizationViewModel = monetizationViewModel,
                    onRequestConsent = { monetizationViewModel.requestConsent(this) },
                )
            }
        }
    }
}
```

- [ ] **Paso 6: Verificar compilación y commit de Tarea 2**

Run: `bash scripts/build-android.sh`

Esperado: `BUILD SUCCESSFUL` y APK debug en `android/app/build/outputs/apk/debug/app-debug.apk`.

- [ ] **Paso 7: Commit de Tarea 2**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/monetization android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt android/app/src/test/java/com/agustingigena/jumpvoice/monetization/MonetizationPolicyTest.kt
git commit -m "feat(android): gate home banner behind idle state and UMP consent"
```

---

### Tarea 3: Premium único de Google Play Billing con compra, restauración y UI de Apoyar

**Archivos:**
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicy.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/BillingManager.kt`
- Crear: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt`
- Crear: `android/app/src/test/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicyTest.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt`
- Modificar: `android/app/src/main/res/values/strings.xml`, `android/app/src/main/res/values-es/strings.xml`

**Interfaces:**
- Consume: `jumpvoice_premium` definido en Play Console (Tarea 1); `AdsConsentManager` y `MonetizationViewModel` de la Tarea 2; `SettingsStore` del Plan 2; `JumpVoiceApp` raíz.
- Produce: `PREMIUM_PRODUCT_ID = "jumpvoice_premium"`; `PremiumPurchaseSnapshot(productIds, isPurchased, isAcknowledged)`; `PremiumPurchaseAction { IGNORE, ACKNOWLEDGE_AND_GRANT, GRANT }`; `decidePremiumPurchase(PremiumPurchaseSnapshot?): PremiumPurchaseAction`; `BillingManager` con `premium: StateFlow<Boolean?>`, `available: StateFlow<Boolean>`, `priceLabel: StateFlow<String?>`, `message: StateFlow<PremiumMessage?>`, `start()`, `buy(Activity)`, `restore()`, `refreshEntitlement()`, `clearMessage()`, `close()`; `MonetizationViewModel.buyPremium(Activity)`, `restorePremium()`, `refreshEntitlement()`, `clearMessage()`; `SupportScreen(...)`; `SettingsStore.setPremiumOwned(Boolean)` y `StoredSettings.premiumOwned`.

- [ ] **Paso 1: Escribir el test de decisión de compra**

Crear `android/app/src/test/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicyTest.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

import org.junit.Assert.assertEquals
import org.junit.Test

class PremiumPurchasePolicyTest {
    @Test
    fun ignoresMissingPurchase() {
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(null))
    }

    @Test
    fun ignoresOtherProducts() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf("other_product"),
            isPurchased = true,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(snapshot))
    }

    @Test
    fun ignoresPendingPurchase() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = false,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.IGNORE, decidePremiumPurchase(snapshot))
    }

    @Test
    fun acknowledgesUnacknowledgedPremiumPurchaseAndGrantsIt() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = true,
            isAcknowledged = false,
        )
        assertEquals(PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT, decidePremiumPurchase(snapshot))
    }

    @Test
    fun grantsAlreadyAcknowledgedPremiumPurchase() {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = listOf(PREMIUM_PRODUCT_ID),
            isPurchased = true,
            isAcknowledged = true,
        )
        assertEquals(PremiumPurchaseAction.GRANT, decidePremiumPurchase(snapshot))
    }
}
```

- [ ] **Paso 2: Ejecutar el test y verificar que falla**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.agustingigena.jumpvoice.monetization.PremiumPurchasePolicyTest"`

Esperado: FALLA al compilar con referencias sin resolver a `PremiumPurchaseSnapshot`, `PremiumPurchaseAction`, `PREMIUM_PRODUCT_ID` y `decidePremiumPurchase`.

- [ ] **Paso 3: Implementar la política de compra y el `BillingManager`**

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicy.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

const val PREMIUM_PRODUCT_ID = "jumpvoice_premium"

data class PremiumPurchaseSnapshot(
    val productIds: List<String>,
    val isPurchased: Boolean,
    val isAcknowledged: Boolean,
)

enum class PremiumPurchaseAction {
    IGNORE,
    ACKNOWLEDGE_AND_GRANT,
    GRANT,
}

fun decidePremiumPurchase(snapshot: PremiumPurchaseSnapshot?): PremiumPurchaseAction = when {
    snapshot == null -> PremiumPurchaseAction.IGNORE
    PREMIUM_PRODUCT_ID !in snapshot.productIds -> PremiumPurchaseAction.IGNORE
    !snapshot.isPurchased -> PremiumPurchaseAction.IGNORE
    !snapshot.isAcknowledged -> PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT
    else -> PremiumPurchaseAction.GRANT
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/BillingManager.kt`:

```kotlin
package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface PremiumMessage {
    data object PurchaseSucceeded : PremiumMessage
    data object Restored : PremiumMessage
    data object NothingToRestore : PremiumMessage
    data object Cancelled : PremiumMessage
    data object PurchasePending : PremiumMessage
    data class Error(val responseCode: Int) : PremiumMessage
}

class BillingManager(context: Context) : PurchasesUpdatedListener {
    private val client = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enableAutoServiceReconnection()
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build(),
        )
        .build()

    private val purchasesParams = QueryPurchasesParams.newBuilder()
        .setProductType(BillingClient.ProductType.INAPP)
        .build()

    private val _premium = MutableStateFlow<Boolean?>(null)
    val premium: StateFlow<Boolean?> = _premium.asStateFlow()
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()
    private val _priceLabel = MutableStateFlow<String?>(null)
    val priceLabel: StateFlow<String?> = _priceLabel.asStateFlow()
    private val _message = MutableStateFlow<PremiumMessage?>(null)
    val message: StateFlow<PremiumMessage?> = _message.asStateFlow()

    private var productDetails: ProductDetails? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _available.value = true
                    queryProduct()
                    queryEntitlement(announce = false, restored = false)
                } else {
                    _available.value = false
                }
            }

            override fun onBillingServiceDisconnected() {
                _available.value = false
                started = false
            }
        })
    }

    fun refreshEntitlement() {
        if (!client.isReady) {
            start()
            return
        }
        queryEntitlement(announce = false, restored = false)
    }

    fun restore() {
        if (!client.isReady) {
            start()
            return
        }
        queryEntitlement(announce = true, restored = true)
    }

    fun buy(activity: Activity) {
        val details = productDetails
        if (!client.isReady || details == null) {
            _message.value = PremiumMessage.Error(BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE)
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build(),
                ),
            )
            .build()
        val result = client.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _message.value = PremiumMessage.Error(result.responseCode)
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun close() {
        client.endConnection()
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when {
            result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null -> {
                purchases.forEach { handlePurchase(it, announce = true, restored = false) }
            }
            result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED -> {
                _message.value = PremiumMessage.Cancelled
            }
            else -> _message.value = PremiumMessage.Error(result.responseCode)
        }
    }

    private fun queryProduct() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PREMIUM_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()
        client.queryProductDetailsAsync(params) { result, productDetailsList ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                productDetails = productDetailsList.firstOrNull { it.productId == PREMIUM_PRODUCT_ID }
                _priceLabel.value = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
            }
        }
    }

    private fun queryEntitlement(announce: Boolean, restored: Boolean) {
        if (!client.isReady) {
            start()
            return
        }
        client.queryPurchasesAsync(purchasesParams) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                if (announce) {
                    _message.value = PremiumMessage.Error(result.responseCode)
                }
                return@queryPurchasesAsync
            }
            val purchase = purchases.firstOrNull { candidate ->
                candidate.products.contains(PREMIUM_PRODUCT_ID) &&
                    candidate.purchaseState == Purchase.PurchaseState.PURCHASED
            }
            if (purchase == null) {
                _premium.value = false
                if (announce) {
                    _message.value = PremiumMessage.NothingToRestore
                }
            } else {
                handlePurchase(purchase, announce = announce, restored = restored)
            }
        }
    }

    private fun handlePurchase(purchase: Purchase, announce: Boolean, restored: Boolean) {
        val snapshot = PremiumPurchaseSnapshot(
            productIds = purchase.products,
            isPurchased = purchase.purchaseState == Purchase.PurchaseState.PURCHASED,
            isAcknowledged = purchase.isAcknowledged,
        )
        when (decidePremiumPurchase(snapshot)) {
            PremiumPurchaseAction.IGNORE -> {
                if (announce && purchase.purchaseState == Purchase.PurchaseState.PENDING) {
                    _message.value = PremiumMessage.PurchasePending
                }
            }
            PremiumPurchaseAction.ACKNOWLEDGE_AND_GRANT -> {
                val params = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()
                client.acknowledgePurchase(params) { acknowledgement ->
                    if (acknowledgement.responseCode == BillingClient.BillingResponseCode.OK) {
                        grant(announce = announce, restored = restored)
                    } else {
                        _message.value = PremiumMessage.Error(acknowledgement.responseCode)
                    }
                }
            }
            PremiumPurchaseAction.GRANT -> grant(announce = announce, restored = restored)
        }
    }

    private fun grant(announce: Boolean, restored: Boolean) {
        _premium.value = true
        if (announce) {
            _message.value = if (restored) {
                PremiumMessage.Restored
            } else {
                PremiumMessage.PurchaseSucceeded
            }
        }
    }
}
```

Modificar `android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt` para persistir la caché local de premium. Agregar `premiumOwned: Boolean = false` a `StoredSettings`, mapearlo desde `Keys.PREMIUM_OWNED`, agregar la clave y el método:

```kotlin
data class StoredSettings(
    val onboarded: Boolean,
    val displayName: String,
    val preset: AudioPreset,
    val bufferMs: Int,
    val groupId: String?,
    val inviteCode: String?,
    val premiumOwned: Boolean = false,
)
```

En el `map` de `settings` agregar:

```kotlin
            premiumOwned = preferences[Keys.PREMIUM_OWNED] ?: false,
```

Agregar el método:

```kotlin
    suspend fun setPremiumOwned(owned: Boolean) {
        context.jumpVoiceDataStore.edit { it[Keys.PREMIUM_OWNED] = owned }
    }
```

En `Keys` agregar:

```kotlin
        val PREMIUM_OWNED = booleanPreferencesKey("premium_owned")
```

- [ ] **Paso 4: Ejecutar el test de política de compra y verificar que pasa**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.agustingigena.jumpvoice.monetization.PremiumPurchasePolicyTest"`

Esperado: PASS; 5 tests ejecutados, 0 fallos.

- [ ] **Paso 5: Integrar Play Billing en `MonetizationViewModel` y crear `SupportScreen`**

Reemplazar `android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt` por:

```kotlin
package com.agustingigena.jumpvoice.monetization

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agustingigena.jumpvoice.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MonetizationState(
    val premium: Boolean = false,
    val billingAvailable: Boolean = false,
    val priceLabel: String? = null,
    val adsAllowed: Boolean = false,
    val consentRequested: Boolean = false,
    val message: PremiumMessage? = null,
)

class MonetizationViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val consentManager = AdsConsentManager(application)
    private val billing = BillingManager(application)
    private val _state = MutableStateFlow(MonetizationState())
    val state: StateFlow<MonetizationState> = _state.asStateFlow()
    private var playPremium: Boolean? = null

    init {
        viewModelScope.launch {
            store.settings.collect { stored ->
                _state.update { it.copy(premium = playPremium ?: stored.premiumOwned) }
            }
        }
        viewModelScope.launch {
            billing.premium.filterNotNull().collect { premium ->
                playPremium = premium
                _state.update { it.copy(premium = premium) }
                store.setPremiumOwned(premium)
            }
        }
        viewModelScope.launch {
            billing.available.collect { available ->
                _state.update { it.copy(billingAvailable = available) }
            }
        }
        viewModelScope.launch {
            billing.priceLabel.collect { priceLabel ->
                _state.update { it.copy(priceLabel = priceLabel) }
            }
        }
        viewModelScope.launch {
            billing.message.collect { message ->
                _state.update { it.copy(message = message) }
            }
        }
        billing.start()
    }

    fun requestConsent(activity: Activity) {
        if (_state.value.consentRequested) return
        _state.update { it.copy(consentRequested = true) }
        viewModelScope.launch {
            val allowed = consentManager.requestConsent(activity)
            _state.update { it.copy(adsAllowed = allowed) }
        }
    }

    fun refreshEntitlement() {
        billing.refreshEntitlement()
    }

    fun buyPremium(activity: Activity) {
        billing.buy(activity)
    }

    fun restorePremium() {
        billing.restore()
    }

    fun clearMessage() {
        billing.clearMessage()
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        billing.close()
        super.onCleared()
    }
}
```

Crear `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt`:

```kotlin
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui.monetization

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.monetization.MonetizationState
import com.agustingigena.jumpvoice.monetization.PremiumMessage

const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.agustingigena.jumpvoice"

@Composable
fun SupportScreen(
    state: MonetizationState,
    onBack: () -> Unit,
    onBuy: () -> Unit,
    onRestore: () -> Unit,
    onClearMessage: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.support_title)) },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text(stringResource(R.string.back))
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.premium_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            when {
                state.premium -> Text(
                    text = stringResource(R.string.premium_active),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                state.billingAvailable -> {
                    Text(
                        text = stringResource(R.string.premium_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    val priceLabel = state.priceLabel
                    Button(
                        onClick = onBuy,
                        enabled = priceLabel != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (priceLabel != null) {
                                stringResource(R.string.premium_remove_ads_price, priceLabel)
                            } else {
                                stringResource(R.string.premium_loading)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRestore,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.premium_restore))
                    }
                }
                else -> {
                    Text(
                        text = stringResource(R.string.premium_play_only),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { uriHandler.openUri(PLAY_STORE_URL) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.premium_open_play))
                    }
                }
            }
            state.message?.let { message ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = premiumMessageText(message),
                    color = if (message is PremiumMessage.Error) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                TextButton(onClick = onClearMessage) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        }
    }
}

@Composable
private fun premiumMessageText(message: PremiumMessage): String = stringResource(
    when (message) {
        PremiumMessage.PurchaseSucceeded -> R.string.premium_purchase_success
        PremiumMessage.Restored -> R.string.premium_restored
        PremiumMessage.NothingToRestore -> R.string.premium_nothing_to_restore
        PremiumMessage.Cancelled -> R.string.premium_cancelled
        PremiumMessage.PurchasePending -> R.string.premium_pending
        is PremiumMessage.Error -> R.string.premium_error
    },
)
```

- [ ] **Paso 6: Cablear `SupportScreen`, premium y refresco al reanudar en `JumpVoiceApp`/`MainActivity`**

En `JumpVoiceApp.kt`:

1. Agregar `onBuyPremium: () -> Unit = {}` a la firma raíz.
2. Agregar `var showSupport by rememberSaveable { mutableStateOf(false) }`.
3. En el `when` raíz, antes de `showSettings`, agregar la rama de la pantalla Apoyar cuando `showSupport` sea verdadero (con onboarding/loading previos):
```kotlin
        showSupport -> SupportScreen(
            state = monetization,
            onBack = { showSupport = false },
            onBuy = onBuyPremium,
            onRestore = monetizationViewModel::restorePremium,
            onClearMessage = monetizationViewModel::clearMessage,
        )
```
4. Pasar `onOpenSupport = { showSupport = true }` a `SettingsScreen` y agregar el parámetro `onOpenSupport: () -> Unit` a su firma.
5. En `SettingsScreen`, antes de la nota de seguridad, agregar:
```kotlin
            Spacer(Modifier.height(24.dp))
            OutlinedButton(
                onClick = onOpenSupport,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.support_entry))
            }
```
6. No agregar ningún otro punto de entrada de compra ni de restauración fuera de `SupportScreen`.

Reemplazar `MainActivity.kt` por:

```kotlin
package com.agustingigena.jumpvoice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.agustingigena.jumpvoice.monetization.MonetizationViewModel
import com.agustingigena.jumpvoice.ui.JumpVoiceApp
import com.agustingigena.jumpvoice.ui.JumpVoiceTheme

class MainActivity : ComponentActivity() {
    private val monetizationViewModel: MonetizationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            JumpVoiceTheme {
                JumpVoiceApp(
                    monetizationViewModel = monetizationViewModel,
                    onRequestConsent = { monetizationViewModel.requestConsent(this) },
                    onBuyPremium = { monetizationViewModel.buyPremium(this) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        monetizationViewModel.refreshEntitlement()
    }
}
```

- [ ] **Paso 7: Agregar strings en inglés y español**

Agregar a `android/app/src/main/res/values/strings.xml`:

```xml
    <string name="support_entry">Support JumpVoice</string>
    <string name="support_title">Support JumpVoice</string>
    <string name="premium_title">JumpVoice Premium</string>
    <string name="premium_description">One-time purchase. Removes all ads from JumpVoice.</string>
    <string name="premium_active">Premium active — ads removed.</string>
    <string name="premium_remove_ads_price">Remove ads — %1$s</string>
    <string name="premium_loading">Loading price…</string>
    <string name="premium_restore">Restore purchase</string>
    <string name="premium_play_only">Premium purchases require the Google Play version of JumpVoice. This sideloaded APK cannot use Play Billing.</string>
    <string name="premium_open_play">Open Google Play</string>
    <string name="premium_purchase_success">Premium active — ads removed.</string>
    <string name="premium_restored">Purchase restored.</string>
    <string name="premium_nothing_to_restore">No purchase found for this Google account.</string>
    <string name="premium_cancelled">Purchase cancelled.</string>
    <string name="premium_pending">Purchase pending.</string>
    <string name="premium_error">Google Play Billing is unavailable right now.</string>
    <string name="dismiss">Dismiss</string>
```

Agregar a `android/app/src/main/res/values-es/strings.xml`:

```xml
    <string name="support_entry">Apoyar a JumpVoice</string>
    <string name="support_title">Apoyar a JumpVoice</string>
    <string name="premium_title">JumpVoice Premium</string>
    <string name="premium_description">Compra única. Elimina todos los anuncios de JumpVoice.</string>
    <string name="premium_active">Premium activo: anuncios eliminados.</string>
    <string name="premium_remove_ads_price">Quitar anuncios — %1$s</string>
    <string name="premium_loading">Cargando precio…</string>
    <string name="premium_restore">Restaurar compra</string>
    <string name="premium_play_only">La compra de premium requiere la versión de JumpVoice desde Google Play. Este APK instalado por sideload no puede usar Play Billing.</string>
    <string name="premium_open_play">Abrir Google Play</string>
    <string name="premium_purchase_success">Premium activo: anuncios eliminados.</string>
    <string name="premium_restored">Compra restaurada.</string>
    <string name="premium_nothing_to_restore">No se encontró una compra en esta cuenta de Google.</string>
    <string name="premium_cancelled">Compra cancelada.</string>
    <string name="premium_pending">Compra pendiente.</string>
    <string name="premium_error">Google Play Billing no está disponible en este momento.</string>
    <string name="dismiss">Cerrar</string>
```

- [ ] **Paso 8: Ejecutar tests, compilar y commitear**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests "com.agustingigena.jumpvoice.monetization.*"`

Esperado: PASS para `MonetizationPolicyTest` y `PremiumPurchasePolicyTest`.

Run: `bash scripts/build-android.sh`

Esperado: `BUILD SUCCESSFUL`.

- [ ] **Paso 9: Commit de Tarea 3**

```bash
git add android/app/src/main/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicy.kt android/app/src/main/java/com/agustingigena/jumpvoice/monetization/BillingManager.kt android/app/src/main/java/com/agustingigena/jumpvoice/monetization/MonetizationViewModel.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt android/app/src/main/java/com/agustingigena/jumpvoice/data/SettingsStore.kt android/app/src/main/java/com/agustingigena/jumpvoice/ui/JumpVoiceApp.kt android/app/src/main/java/com/agustingigena/jumpvoice/MainActivity.kt android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml android/app/src/test/java/com/agustingigena/jumpvoice/monetization/PremiumPurchasePolicyTest.kt
git commit -m "feat(android): add one-time Play Billing premium with restore"
```

---

### Tarea 4: GitHub Sponsors y enlace de donación dentro de la app

**Archivos:**
- Crear: `.github/FUNDING.yml`
- Modificar: `android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt`
- Modificar: `android/app/src/main/res/values/strings.xml`, `android/app/src/main/res/values-es/strings.xml`

**Interfaces:**
- Consume: `SupportScreen` de la Tarea 3; `LocalUriHandler` ya importado en esa pantalla.
- Produce: `.github/FUNDING.yml` con `github: Agustin-Gigena`; constante `SPONSORS_URL = "https://github.com/sponsors/Agustin-Gigena"`; sección de donación en `SupportScreen`. La donación no modifica `MonetizationState.premium`, no llama a `BillingManager` y no desbloquea funciones.

- [ ] **Paso 1: Crear `.github/FUNDING.yml`**

```yaml
github: Agustin-Gigena
```

- [ ] **Paso 2: Agregar la sección de donación en `SupportScreen.kt`**

Agregar junto a `PLAY_STORE_URL`:

```kotlin
const val SPONSORS_URL = "https://github.com/sponsors/Agustin-Gigena"
```

En la columna de `SupportScreen`, después del bloque `when` del premium y antes de `state.message?.let`, insertar:

```kotlin
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.support_donation_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.support_donation_body),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { uriHandler.openUri(SPONSORS_URL) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.support_sponsors_button))
            }
```

- [ ] **Paso 3: Agregar strings de donación**

En `values/strings.xml`:

```xml
    <string name="support_donation_title">Donate with GitHub Sponsors</string>
    <string name="support_donation_body">Donations are optional and do not unlock any features. JumpVoice stays free with ads, and premium is purchased through Google Play.</string>
    <string name="support_sponsors_button">Open GitHub Sponsors</string>
```

En `values-es/strings.xml`:

```xml
    <string name="support_donation_title">Donar con GitHub Sponsors</string>
    <string name="support_donation_body">Las donaciones son opcionales y no desbloquean funciones. JumpVoice sigue siendo gratis con anuncios, y premium se compra mediante Google Play.</string>
    <string name="support_sponsors_button">Abrir GitHub Sponsors</string>
```

- [ ] **Paso 4: Verificar y commitear**

Run: `cat .github/FUNDING.yml`

Esperado: `github: Agustin-Gigena`.

Run: `bash scripts/build-android.sh`

Esperado: `BUILD SUCCESSFUL`.

- [ ] **Paso 5: Commit de Tarea 4**

```bash
git add .github/FUNDING.yml android/app/src/main/java/com/agustingigena/jumpvoice/ui/monetization/SupportScreen.kt android/app/src/main/res/values/strings.xml android/app/src/main/res/values-es/strings.xml
git commit -m "feat: add GitHub Sponsors donations link"
```

---

### Tarea 5: Licencia source-available, CLA y política legal (gate de revisión legal)

**Archivos:**
- Crear: `LICENSE`
- Crear: `CLA.md`
- Crear: `CONTRIBUTING.md`
- Crear: `docs/release/licencia-politica.md`

**Interfaces:**
- Consume: decisión de licencia del spec §9.3 y §9.4; nombre y titular del proyecto.
- Produce: `LICENSE` en inglés autoritativo con licencia source-available; `CLA.md` en inglés; `CONTRIBUTING.md` en español; `docs/release/licencia-politica.md` en español. El texto legal debe pasar revisión legal formal antes de publicar en Play Store; el gate se registra en la Tarea 11.

- [ ] **Paso 1: Crear `LICENSE`**

```markdown
JumpVoice Source-Available License

Version 1.0 — Effective 2026-12-20

Copyright (c) 2026 Agustin Gigena. All rights reserved.

This repository and the software contained in it (the "Software") are made
available under this source-available license. The Software is not open source
software as defined by the Open Source Initiative. By accessing, viewing, or
using the Software, you agree to be bound by this License.

1. Definitions

"Licensor" means Agustin Gigena, the copyright holder of the Software.
"Official App" means an unmodified binary build of the Software distributed by
the Licensor through the official GitHub repository releases or the official
Google Play listing.
"You" means any individual or legal entity accessing the Software.

2. Limited Grant

Subject to Your strict compliance with this License, the Licensor grants You a
limited, non-exclusive, non-transferable, non-sublicensable, revocable license
to: (a) view and read the source code of the Software; (b) download and use the
Official App on devices You own or control for lawful, personal, or internal
purposes; and (c) purchase premium features through the Official App.

3. Restrictions

You shall not, and shall not permit any person to: (a) copy, reproduce, modify,
adapt, translate, or create derivative works of the source code; (b)
redistribute, sublicense, publish, sell, lease, or otherwise make available the
source code or any derivative work of it; (c) compile, build, publish,
distribute, or make available any application or binary derived from the source
code; (d) remove, disable, bypass, alter, or circumvent advertising, billing,
licensing, or attribution features of the Official App; or (e) repackage,
decompile, modify, or distribute modified versions of the Official App, except
to the extent any such restriction is expressly prohibited by applicable law.

4. Ownership and Third-Party Components

The Licensor retains all right, title, and interest in and to the Software,
including all copyrights and other intellectual property rights. This License
does not transfer any ownership rights. Third-party components included in or
used by the Software remain subject to their own licenses; this License grants
no rights to third-party components beyond the rights granted by their
respective owners.

5. No Trademark License

This License does not grant permission to use the names, trademarks, service
marks, or logos of the Licensor, except as necessary for truthful reference to
the Official App.

6. Disclaimer of Warranty

THE SOFTWARE AND THE OFFICIAL APP ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE, AND NON-INFRINGEMENT. THE
LICENSOR DOES NOT WARRANT THAT THE SOFTWARE WILL BE UNINTERRUPTED, ERROR-FREE,
OR FREE OF HARMFUL COMPONENTS.

7. Limitation of Liability

TO THE MAXIMUM EXTENT PERMITTED BY APPLICABLE LAW, IN NO EVENT SHALL THE
LICENSOR BE LIABLE FOR ANY INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL, OR
PUNITIVE DAMAGES, OR FOR ANY LOSS OF DATA, PROFITS, OR GOODWILL, ARISING OUT OF
OR RELATED TO THE SOFTWARE, THE OFFICIAL APP, OR THIS LICENSE, EVEN IF ADVISED
OF THE POSSIBILITY OF SUCH DAMAGES.

8. Termination

This License terminates automatically if You breach any of its terms. Upon
termination, You must immediately stop using the Software and delete any copies
of the Software and the Official App in Your possession or control. Sections 3
through 10 survive termination.

9. Changes

The Licensor may publish a new version of this License for future releases. A
new version does not retroactively change the terms applicable to a release
already distributed under this version unless the Licensor states otherwise.

10. Contact

For licensing inquiries, contact the Licensor through
https://github.com/Agustin-Gigena/JumpVoice/issues.

LEGAL REVIEW REQUIRED: This license text is a project draft and must be reviewed
by qualified legal counsel before public release or Play Store publication.
```

- [ ] **Paso 2: Crear `CLA.md`**

```markdown
JumpVoice Contributor License Agreement

Version 1.0 — Effective 2026-12-20

By submitting a pull request, patch, issue attachment, or any other contribution
to the JumpVoice repository (a "Contribution"), You agree to this Contributor
License Agreement (the "CLA") with Agustin Gigena (the "Project Owner").

1. Definitions

"You" means the individual or legal entity making a Contribution. "Contribution"
means any code, documentation, text, or other work intentionally submitted by
You to the Project Owner for inclusion in JumpVoice.

2. Copyright License

You grant the Project Owner a perpetual, worldwide, non-exclusive, royalty-free,
irrevocable, sublicensable, and transferable license to reproduce, prepare
derivative works of, publicly display, publicly perform, distribute, and
otherwise use Your Contribution and derivative works of it, including the right
to relicense the Contribution under the JumpVoice Source-Available License or
another license.

3. Patent License

You grant the Project Owner and recipients of the software a perpetual,
worldwide, non-exclusive, royalty-free license to make, use, sell, offer for
sale, import, and otherwise transfer the Contribution, where such license
applies only to patent claims licensable by You that are necessarily infringed
by Your Contribution alone or by its combination with the project.

4. Representations

You represent that: (a) You are legally entitled to grant the licenses above;
(b) the Contribution is Your original work or You have sufficient rights to
submit it; (c) the Contribution does not violate any third-party rights; and
(d) if Your employer has rights to the Contribution, You have received
permission to make the Contribution or Your employer has waived such rights.

5. No Obligation

The Project Owner is not obligated to accept, use, or maintain any Contribution.
You are not entitled to compensation for any Contribution.

6. Disclaimer

Unless required by applicable law or agreed in writing, Contributions are
provided "AS IS", without warranty of any kind, including warranties of
merchantability, fitness for a particular purpose, and non-infringement.

7. Governing Law

This CLA is governed by the laws applicable at the Project Owner's domicile,
without regard to conflict-of-laws principles.

LEGAL REVIEW REQUIRED: This CLA is a project draft and must be reviewed by
qualified legal counsel before public release or Play Store publication.
```

- [ ] **Paso 3: Crear `CONTRIBUTING.md` (español) y `docs/release/licencia-politica.md`**

Crear `CONTRIBUTING.md`:

```markdown
# Contribuir a JumpVoice

JumpVoice es un proyecto **source-available**: el código es público para consulta,
pero no es open source según OSI. Leé `LICENSE` y `CLA.md` antes de contribuir.

## Acuerdo de licencia de contribuyente (CLA)

Toda contribución (código, documentación, pruebas o parches) requiere aceptar
`CLA.md`. Al abrir un pull request que incluya una contribución, agregá este
comentario en el PR:

> I have read and agree to the JumpVoice CLA (`CLA.md`).

El mantenedor puede rechazar contribuciones sin este consentimiento registrado.

## Idioma

- Código, identificadores, comentarios, mensajes de commit, issues y pull
  requests: inglés.
- `README.md`: inglés.
- Specs, planes y documentos de proyecto bajo `docs/`: español.
- `LICENSE` y `CLA.md`: inglés autoritativo.
- Textos de UI Android: inglés en `values/` y español en `values-es/`.

## Reglas técnicas

- Rust propio: `#![forbid(unsafe_code)]` y prohibido `unsafe`, `std::mem::forget`,
  `Box::leak`, `std::mem::transmute`, `std::ptr::write`, `std::ptr::read`,
  `ManuallyDrop::drop`, `String::from_raw_parts` y `Vec::from_raw_parts`.
- Sin FFI escrito a mano; los bindings usan UniFFI.
- Android 10+ (API 29+), Kotlin/Compose; no agregar cuentas, backend de app,
  TURN, chat, archivos ni ubicación en v1.
- Ejecutá `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets -- -D warnings`,
  `cargo test --workspace` y las tareas de Android afectadas antes de abrir un PR.
- No commitees keystores, contraseñas, credenciales de Play Console ni secretos de
  anuncios. No commitees `.agents/`, `skills-lock.json`, `.scratch/` ni
  `.superpowers/`.

## Issues y revisiones

Usá el issue tracker local descripto en `docs/agents/issue-tracker.md` para el
flujo de trabajo del proyecto. Las contribuciones aceptadas se incorporan bajo
la licencia source-available del proyecto.
```

Crear `docs/release/licencia-politica.md`:

```markdown
# Política de licencia y contribuciones de JumpVoice

- **Estado:** borrador sujeto a revisión legal obligatoria antes de publicar.
- **Texto autoritativo:** `LICENSE` (inglés).
- **CLA:** `CLA.md` (inglés).
- **Naturaleza:** source-available; no es open source según la definición de OSI.
- **Fecha:** 2026-12-20.

## Qué permite la licencia

- Ver y leer el código fuente del repositorio.
- Descargar y usar el APK oficial del repositorio o la app oficial de Google Play
  para fines lícitos.
- Comprar la función premium dentro de la app oficial.

## Qué prohíbe la licencia

- Copiar, modificar, adaptar, traducir o crear obras derivadas del código fuente.
- Redistribuir, publicar o poner a disposición el código fuente o sus derivados.
- Compilar o publicar aplicaciones o binarios derivados del código.
- Quitar, deshabilitar, eludir o alterar anuncios, billing, licencia o atribución
  de la app oficial.
- Reempaquetar o distribuir versiones modificadas del APK oficial.

## Traducción y revisión legal

El texto inglés de `LICENSE` es el único autoritativo. Este documento y cualquier
resumen en español son informativos y no reemplazan el texto inglés. La revisión
legal formal de `LICENSE`, `CLA.md` y de la marca/nombre `JumpVoice` es un
requisito de lanzamiento bloqueante: debe quedar registrada en
`docs/release/checklist-v1.md` antes de publicar en Play Store. La licencia no
otorga DRM ni pretende impedir técnicamente builds modificadas; es un acuerdo
legal.

## Contribuciones

Toda contribución requiere aceptación de `CLA.md` según `CONTRIBUTING.md`. El CLA
permite al titular seguir licenciando el proyecto y mantener la licencia
source-available.
```

- [ ] **Paso 4: Verificar archivos y commitear**

Run: `test -f LICENSE && test -f CLA.md && test -f CONTRIBUTING.md && test -f docs/release/licencia-politica.md && echo OK`

Esperado: `OK`.

No publicar el proyecto ni subir la app a Play Store hasta que la revisión legal de `LICENSE`, `CLA.md` y marca esté aprobada y registrada en la Tarea 11.

- [ ] **Paso 5: Commit de Tarea 5**

```bash
git add LICENSE CLA.md CONTRIBUTING.md docs/release/licencia-politica.md
git commit -m "docs: add source-available license, CLA and legal policy draft"
```

---

### Tarea 6: README.md visual en inglés y convención de documentación en español

**Archivos:**
- Crear: `README.md`

**Interfaces:**
- Consume: `LICENSE`, `CLA.md`, `CONTRIBUTING.md`, `.github/FUNDING.yml`, workflow `ci.yml` y enlaces de descarga de GitHub Releases/Play Store de las tareas anteriores y posteriores.
- Produce: `README.md` en inglés como único documento de proyecto en inglés, con badge de CI, enlaces de descarga, funciones v1, build, documentación en español, donaciones y licencia. No duplicar specs/planes en inglés.

- [ ] **Paso 1: Crear `README.md`**

```markdown
# JumpVoice

[![CI](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml/badge.svg)](https://github.com/Agustin-Gigena/JumpVoice/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/Agustin-Gigena/JumpVoice)](https://github.com/Agustin-Gigena/JumpVoice/releases/latest)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com/versions)
[![License: source-available](https://img.shields.io/badge/license-source--available-orange)](LICENSE)

**Group voice over a multi-hop mesh — no accounts, no app backend, no TURN.**

JumpVoice is an Android intercom for 2–4 riders, teams, or field crews. It
connects phones directly over Wi‑Fi Direct, Bluetooth LE L2CAP, and peer-to-peer
internet links, forwarding encrypted group voice across multiple hops. A
portable Rust core is shared with a future iOS app.

## Download

- **Google Play:** https://play.google.com/store/apps/details?id=com.agustingigena.jumpvoice
- **Official APK:** https://github.com/Agustin-Gigena/JumpVoice/releases/latest

The free app shows at most one compact banner on the Home screen while idle.
A one-time US$5 premium purchase removes all ads and restores through Google
Play. The GitHub release APK is the free, ad-supported build; Google Play
Billing and premium purchase are only available in the Google Play version.

## Features (v1)

- Android 10+ (API 29+), full-duplex group voice for 2–4 nodes.
- Internal 48 kHz processing with `cpal`, optional `nnnoiseless`, and Opus
  20 ms mono frames.
- Local transports: Wi‑Fi Direct and Bluetooth LE L2CAP CoC. Internet P2P uses
  `str0m` with manual SDP/ICE signaling, public STUN, and no TURN relay.
- Automatic transport selection with configurable preference order
  (Wi‑Fi Direct > Bluetooth > Internet) and per-session transport override.
- Bluetooth intercom triggers with notification confirmation or opt-in
  hands-free foreground service.
- Independent microphone and playback DSP chains: gain, optional noise
  suppression, gate, parametric EQ, compressor, and limiter.
- Latency/Balanced/Quality presets, configurable device buffer, automatic
  per-source jitter buffer, and 0–200 ms quality latency margin.
- Group invitations by QR, link, or code; end-to-end ChaCha20-Poly1305 group
  frames; keys protected with Android Keystore.
- Privacy-first ads: consent via Google UMP, no interstitials, no video ads,
  no pop-ups, and no ads during onboarding, permissions, active sessions, or
  for premium users.

## How it works

The Rust workspace contains the portable mesh, crypto, routing, and audio core.
UniFFI exposes the core to Kotlin through the isolated `bindings/` crate. The
Android app (`android/`) is Kotlin + Jetpack Compose and owns UI, permissions,
the session foreground service, Bluetooth/Wi‑Fi Direct adapters, Google Play
Billing, and ads. The same core is intended to back a future SwiftUI iOS app.

## Build from source

Prerequisites: Rust 1.96+, `cargo-ndk` 4.1.2, Android SDK 35, NDK
27.2.12479018, JDK 17, and Gradle 8.11.1 (the repository includes the Gradle
wrapper).

```bash
bash scripts/build-android.sh
cd android && ./gradlew :app:assembleDebug
```

The debug APK is written to
`android/app/build/outputs/apk/debug/app-debug.apk`. Release signing keys and
production ad unit IDs are provided through environment variables and GitHub
Actions secrets; they are never committed.

## Documentation

- [Design spec (Spanish)](docs/superpowers/specs/2026-12-20-jumpvoice-mesh-intercom-design.md)
- [Implementation plans (Spanish)](docs/superpowers/plans/)
- [Contributing and CLA (Spanish)](CONTRIBUTING.md)
- [License policy (Spanish)](docs/release/licencia-politica.md)
- [Play Store policy, data safety and privacy checks (Spanish)](docs/release/play-store.md)

Design specs and implementation plans are maintained in Spanish; this README is
the only English project document, aside from the authoritative legal texts
`LICENSE` and `CLA.md`. UI strings are localized in English and Spanish.

## Support

Donations are optional and do not unlock any features. If JumpVoice is useful
to you, you can support development through
[GitHub Sponsors](https://github.com/sponsors/Agustin-Gigena). Premium is a
separate one-time Google Play purchase that removes ads.

## License

JumpVoice is **source-available**, not open source under the OSI definition.
You may read the source, use the official APK, and buy premium; you may not
copy, modify, redistribute, or repackage the source or the app. See
[`LICENSE`](LICENSE) (English, authoritative) and the
[Spanish policy summary](docs/release/licencia-politica.md). Contributions
require agreeing to [`CLA.md`](CLA.md).
```

- [ ] **Paso 2: Verificar enlaces clave y commitear**

Run: `test -f README.md && grep -q "github.com/sponsors/Agustin-Gigena" README.md && grep -q "docs/superpowers/specs" README.md && echo OK`

Esperado: `OK`.

Revisar manualmente que `README.md` no contenga párrafos en español y que los
specs/planes sigan en español.

- [ ] **Paso 3: Commit de Tarea 6**

```bash
git add README.md
git commit -m "docs: add English README with downloads, donations and license"
```

---

### Tarea 7: CI Android con lint, tests JVM/Robolectric, build debug y emulador API 29/34/35

**Archivos:**
- Modificar: `.github/workflows/ci.yml`

**Interfaces:**
- Consume: `android/gradlew` y dependencias de la Tarea 1; `scripts/build-android.sh`; tests unitarios/Robolectric de las Tareas 2–3 y de los Planes 2–6; tests instrumentados de los Planes 2–6 con adaptadores falsos.
- Produce: job `android` (lint, unit tests, debug APK y artefacto) y job `android-emulator` (matriz API 29, 34, 35 con KVM); job `hygiene` que rechaza material de firma y archivos locales de agentes; `permissions: contents: read`.

- [ ] **Paso 1: Reemplazar `.github/workflows/ci.yml`**

```yaml
name: CI

on:
  push:
    branches: [main]
  pull_request:

permissions:
  contents: read

jobs:
  rust:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: dtolnay/rust-toolchain@stable
        with:
          components: rustfmt, clippy
      - run: cargo fmt --all -- --check
      - run: cargo clippy --workspace --all-targets -- -D warnings
      - run: cargo test --workspace
      - name: Reject forbidden memory APIs
        run: |
          if grep -RInE '\bunsafe\b|Box::leak|mem::forget|transmute|ptr::(read|write)|ManuallyDrop::drop|from_raw_parts' core/src core/tests; then
            echo "Forbidden API found in project code"
            exit 1
          fi

  hygiene:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - name: Reject committed signing material
        run: |
          if git ls-files | grep -E '(\.jks|\.keystore|keystore\.properties)$'; then
            echo "Signing material must not be committed"
            exit 1
          fi
      - name: Reject local agent scaffolding
        run: |
          if git ls-files | grep -E '^(\.agents/|skills-lock\.json$|\.scratch/|\.superpowers/)'; then
            echo "Local agent files must not be committed"
            exit 1
          fi

  android:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android,x86_64-linux-android
      - uses: taiki-e/install-action@v2
        with:
          tool: cargo-ndk@4.1.2
      - uses: nttld/setup-ndk@v1
        id: setup-ndk
        with:
          ndk-version: r27b
      - name: Build native libraries and debug APK
        env:
          ANDROID_NDK_HOME: ${{ steps.setup-ndk.outputs.ndk-path }}
        run: bash scripts/build-android.sh
      - name: Android lint and JVM tests
        run: cd android && ./gradlew :app:lintDebug :app:testDebugUnitTest
      - uses: actions/upload-artifact@v4
        with:
          name: jumpvoice-debug-apk
          path: android/app/build/outputs/apk/debug/app-debug.apk

  android-emulator:
    runs-on: ubuntu-latest
    timeout-minutes: 60
    strategy:
      fail-fast: false
      matrix:
        api-level: [29, 34, 35]
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android,x86_64-linux-android
      - uses: taiki-e/install-action@v2
        with:
          tool: cargo-ndk@4.1.2
      - uses: nttld/setup-ndk@v1
        id: setup-ndk
        with:
          ndk-version: r27b
      - name: Build native libraries and test APKs
        env:
          ANDROID_NDK_HOME: ${{ steps.setup-ndk.outputs.ndk-path }}
        run: |
          bash scripts/build-android.sh
          cd android && ./gradlew :app:assembleDebugAndroidTest
      - name: Enable KVM
        run: |
          echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
          sudo udevadm control --reload-rules
          sudo udevadm trigger --name-match=kvm
      - uses: reactivecircus/android-emulator-runner@v2
        with:
          api-level: ${{ matrix.api-level }}
          target: google_apis
          arch: x86_64
          profile: pixel_6
          disable-animations: true
          emulator-options: -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim
          script: cd android && ./gradlew :app:connectedDebugAndroidTest
      - uses: actions/upload-artifact@v4
        if: always()
        with:
          name: emulator-api-${{ matrix.api-level }}-reports
          path: |
            android/app/build/reports/androidTests/connected/
            android/app/build/outputs/androidTest-results/connected/
```

El job de emulador ejecuta las pruebas instrumentadas de los Planes 2–6 con adaptadores falsos de enlace/audio/disparador; el emulador usa imágenes `google_apis` sin Play Store, por lo que la compra real de Play Billing se valida en la Tarea 1, en pista de pruebas y en el dispositivo físico, no en este job. Los jobs de CI no reciben secretos de firma ni de anuncios.

- [ ] **Paso 2: Validar sintaxis YAML y commitear**

Run: `python3 -c "import yaml; yaml.safe_load(open('.github/workflows/ci.yml')); print('OK')"`

Esperado: `OK`.

- [ ] **Paso 3: Commit de Tarea 7**

```bash
git add .github/workflows/ci.yml
git commit -m "ci: add Android build, lint and emulator matrix"
```

---

### Tarea 8: Laboratorio de dispositivos físicos self-hosted

**Archivos:**
- Crear: `scripts/device-lab.sh`
- Crear: `.github/workflows/device-lab.yml`

**Interfaces:**
- Consume: `scripts/build-android.sh`, `android/gradlew`, APK/test APK de los Planes 2–6 y sus pruebas instrumentadas con adaptadores reales o controladas por ADB.
- Produce: `scripts/device-lab.sh` que exige 2–4 dispositivos autorizados con API >= 29, pasa sus seriales a las pruebas como argumento de instrumentación `deviceLabSerials` (separados por coma) y archiva el logcat final de cada dispositivo en `device-lab-logs/device-lab-<serial>.log`; workflow `Device Lab` con `workflow_dispatch` y ejecución nocturna en `main`, restringido al repositorio oficial y a labels `[self-hosted, linux, jumpvoice-device-lab]`, sin trigger de `pull_request`.

- [ ] **Paso 1: Crear `scripts/device-lab.sh`**

```bash
#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

mapfile -t SERIALS < <(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')
if [ "${#SERIALS[@]}" -lt 2 ] || [ "${#SERIALS[@]}" -gt 4 ]; then
  echo "Expected 2-4 authorized devices, found ${#SERIALS[@]}" >&2
  exit 1
fi

for serial in "${SERIALS[@]}"; do
  api="$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [ "$api" -lt 29 ]; then
    echo "Device $serial runs API $api; Android 10+ (API 29+) is required" >&2
    exit 1
  fi
  echo "Device lab: $serial (API $api)"
done

LOG_DIR="$ROOT/device-lab-logs"
mkdir -p "$LOG_DIR"
trap 'for serial in "${SERIALS[@]}"; do adb -s "$serial" logcat -d > "$LOG_DIR/device-lab-${serial}.log" || true; done' EXIT

SERIAL_LIST="$(IFS=,; echo "${SERIALS[*]}")"
cd android
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.deviceLabSerials="$SERIAL_LIST"
```

- [ ] **Paso 2: Crear `.github/workflows/device-lab.yml`**

```yaml
name: Device Lab

on:
  workflow_dispatch:
  schedule:
    - cron: "0 3 * * *"

permissions:
  contents: read

concurrency:
  group: jumpvoice-device-lab
  cancel-in-progress: false

jobs:
  device-lab:
    if: github.repository == 'Agustin-Gigena/JumpVoice' && github.ref == 'refs/heads/main'
    runs-on: [self-hosted, linux, jumpvoice-device-lab]
    timeout-minutes: 120
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android,x86_64-linux-android
      - uses: taiki-e/install-action@v2
        with:
          tool: cargo-ndk@4.1.2
      - uses: nttld/setup-ndk@v1
        id: setup-ndk
        with:
          ndk-version: r27b
      - name: Build debug APK and test APK
        env:
          ANDROID_NDK_HOME: ${{ steps.setup-ndk.outputs.ndk-path }}
        run: |
          bash scripts/build-android.sh
          cd android && ./gradlew :app:assembleDebugAndroidTest
      - name: Run device lab
        run: bash scripts/device-lab.sh
      - uses: actions/upload-artifact@v4
        if: always()
        with:
          name: device-lab-logs
          path: device-lab-logs/
```

Prerrequisitos del runner self-hosted (documentados en la configuración del runner, no en el repo): Linux con KVM/ADB, `ANDROID_HOME` con SDK 35 y build-tools, JDK 17, 2–4 teléfonos Android 10+ conectados por USB con depuración autorizada y labels `self-hosted`, `linux`, `jumpvoice-device-lab`. El workflow no usa secretos, no se dispara por `pull_request` y falla si el repositorio o la rama no son los oficiales, para que ningún fork ejecute código en el runner. Las pruebas de radio/SCO/autoarranque/multi-salto/soak viven en los Planes 2–6 y consumen `deviceLabSerials` cuando necesitan coordinar dispositivos; este workflow es el punto de ejecución, no una segunda suite de pruebas de radio.

- [ ] **Paso 3: Validar script y YAML, y commitear**

Run: `chmod +x scripts/device-lab.sh && bash -n scripts/device-lab.sh && python3 -c "import yaml; yaml.safe_load(open('.github/workflows/device-lab.yml')); print('OK')"`

Esperado: `OK`.

- [ ] **Paso 4: Commit de Tarea 8**

```bash
git add scripts/device-lab.sh .github/workflows/device-lab.yml
git commit -m "ci: add self-hosted Android device lab workflow"
```

---

### Tarea 9: Workflow de release en tags, APK firmado en GitHub Releases y secretos de firma

**Archivos:**
- Crear: `.github/workflows/release.yml`

**Interfaces:**
- Consume: `verifyReleaseConfig` y firma de release de la Tarea 1; `scripts/build-android.sh`; wrapper `android/gradlew`; IDs de AdMob de producción de la Tarea 1.
- Produce: workflow `Release` disparado por tags `v*` que compila `:app:bundleRelease` y `:app:assembleRelease`, verifica el APK con `apksigner`, publica en GitHub Releases `dist/jumpvoice-<tag>.apk` y `dist/SHA256SUMS.txt`, deja `dist/jumpvoice-<tag>.aab` como artefacto `jumpvoice-play-aab` para Play Console y borra el keystore decodificado en un paso `always()`.

- [ ] **Paso 1: Crear `.github/workflows/release.yml`**

```yaml
name: Release

on:
  push:
    tags:
      - "v*"

permissions:
  contents: write

jobs:
  release:
    runs-on: ubuntu-latest
    timeout-minutes: 60
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"
      - uses: dtolnay/rust-toolchain@stable
        with:
          targets: aarch64-linux-android,x86_64-linux-android
      - uses: taiki-e/install-action@v2
        with:
          tool: cargo-ndk@4.1.2
      - uses: nttld/setup-ndk@v1
        id: setup-ndk
        with:
          ndk-version: r27b
      - name: Decode upload keystore
        env:
          ANDROID_KEYSTORE_BASE64: ${{ secrets.ANDROID_KEYSTORE_BASE64 }}
        run: |
          umask 077
          echo "$ANDROID_KEYSTORE_BASE64" | base64 --decode > "$RUNNER_TEMP/jumpvoice-upload.jks"
          echo "JUMPVOICE_KEYSTORE_PATH=$RUNNER_TEMP/jumpvoice-upload.jks" >> "$GITHUB_ENV"
      - name: Build signed release artifacts
        env:
          JUMPVOICE_KEYSTORE_PASSWORD: ${{ secrets.JUMPVOICE_KEYSTORE_PASSWORD }}
          JUMPVOICE_KEY_ALIAS: ${{ secrets.JUMPVOICE_KEY_ALIAS }}
          JUMPVOICE_KEY_PASSWORD: ${{ secrets.JUMPVOICE_KEY_PASSWORD }}
          ADMOB_APP_ID: ${{ vars.ADMOB_APP_ID }}
          ADMOB_BANNER_UNIT_ID: ${{ vars.ADMOB_BANNER_UNIT_ID }}
          ANDROID_NDK_HOME: ${{ steps.setup-ndk.outputs.ndk-path }}
        run: |
          bash scripts/build-android.sh
          cd android
          ./gradlew :app:bundleRelease :app:assembleRelease
      - name: Verify artifacts and generate checksum
        run: |
          APK="android/app/build/outputs/apk/release/app-release.apk"
          AAB="android/app/build/outputs/bundle/release/app-release.aab"
          test -f "$APK"
          test -f "$AAB"
          APKSIGNER="$(find "$ANDROID_HOME/build-tools" -name apksigner -type f | sort | tail -n 1)"
          "$APKSIGNER" verify --verbose "$APK"
          mkdir -p dist
          cp "$APK" "dist/jumpvoice-${GITHUB_REF_NAME}.apk"
          cp "$AAB" "dist/jumpvoice-${GITHUB_REF_NAME}.aab"
          (cd dist && sha256sum "jumpvoice-${GITHUB_REF_NAME}.apk" > SHA256SUMS.txt)
      - uses: actions/upload-artifact@v4
        with:
          name: jumpvoice-play-aab
          path: dist/*.aab
      - uses: softprops/action-gh-release@v2
        with:
          files: |
            dist/jumpvoice-${{ github.ref_name }}.apk
            dist/SHA256SUMS.txt
          body: |
            Official JumpVoice APK for Android 10+.

            This GitHub release APK is the free, ad-supported build distributed outside Google Play. Google Play Billing and premium purchase are only available in the Google Play version. The APK is licensed under the JumpVoice Source-Available License (see `LICENSE`).

            Donations are optional: https://github.com/sponsors/Agustin-Gigena
      - name: Remove decoded keystore
        if: always()
        run: rm -f "$RUNNER_TEMP/jumpvoice-upload.jks"
```

- [ ] **Paso 2: Configurar secretos y variables del repositorio sin exponerlos**

En GitHub → Settings → Secrets and variables → Actions:

- Secrets: `ANDROID_KEYSTORE_BASE64` (contenido de `base64 -w0 ~/keys/jumpvoice-upload.jks`), `JUMPVOICE_KEYSTORE_PASSWORD`, `JUMPVOICE_KEY_ALIAS`, `JUMPVOICE_KEY_PASSWORD`.
- Variables: `ADMOB_APP_ID`, `ADMOB_BANNER_UNIT_ID`.

Reglas de secrecía de firma:

- El keystore de subida se genera y respalda fuera del repo y nunca se commitea; `.gitignore` y el job `hygiene` lo bloquean.
- Play App Signing debe estar habilitado; la app signing key queda en Google y el upload key se puede rotar si se filtra.
- No se imprime ninguna contraseña ni el contenido Base64 en logs; el workflow usa `umask 077`, decodifica solo en `$RUNNER_TEMP` y lo elimina en `if: always()`.
- El build de release nunca usa la clave de debug: `verifyReleaseConfig` falla si faltan variables o si se intentan usar IDs de anuncio de prueba.
- Verificar antes de taggear que no haya material sensible versionado:

```bash
git ls-files | grep -E '(\.jks|\.keystore|keystore\.properties)$'
```

Esperado: salida vacía (código de salida 1 de `grep`).

- [ ] **Paso 3: Validar sintaxis YAML y commitear**

Run: `python3 -c "import yaml; yaml.safe_load(open('.github/workflows/release.yml')); print('OK')"`

Esperado: `OK`.

- [ ] **Paso 4: Commit de Tarea 9**

```bash
git add .github/workflows/release.yml
git commit -m "ci: publish signed release APK on version tags"
```

---

### Tarea 10: Política de privacidad, Data Safety y checks de política de Play Store

**Archivos:**
- Crear: `docs/release/privacidad.md`
- Crear: `docs/release/play-store.md`

**Interfaces:**
- Consume: comportamiento real de la app (sin cuentas/backend/TURN; audio P2P/mesh; AdMob + UMP; Play Billing; GitHub Sponsors), IDs de producto y configuración de la Tarea 1, y docs de licencia de la Tarea 5.
- Produce: política de privacidad en español con URL pública estable; documento operativo de Play Console con listing en inglés/español, declaración de anuncios, justificación de permisos, borrador de Data Safety, checks de política y gates bloqueantes de publicación.

- [ ] **Paso 1: Crear `docs/release/privacidad.md`**

```markdown
# Política de Privacidad de JumpVoice

- **Fecha de vigencia:** 2026-12-20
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
búfer del dispositivo, preferencias de transporte, grupos guardados (contenido de
invitación cifrado con Android Keystore), disparadores Bluetooth configurados,
diagnósticos locales y una caché del estado de premium. Esta información no se
sube a servidores de JumpVoice y se elimina al desinstalar la app. `allowBackup`
está desactivado en el manifiesto.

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
- **Notificaciones:** notificación del servicio de sesión y recordatorio de
  rearme cuando corresponde.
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
```

- [ ] **Paso 2: Crear `docs/release/play-store.md`**

```markdown
# Play Store: listing, Data Safety, permisos y gates de política

- **App:** JumpVoice
- **Paquete:** `com.agustingigena.jumpvoice`
- **Repositorio:** `Agustin-Gigena/JumpVoice`
- **Política de privacidad:** https://github.com/Agustin-Gigena/JumpVoice/blob/main/docs/release/privacidad.md
- **Estado:** borrador de trabajo; todos los gates de la sección 6 deben completarse antes de enviar a producción.
- **Referencias:** `docs/release/spike-monetizacion.md`, `docs/release/licencia-politica.md`, `docs/release/checklist-v1.md`.

## 1. Identidad y listing

- **Nombre:** JumpVoice (no usar “Mesh Intercom”; ver check de marca en la sección 6).
- **Categoría sugerida:** Comunicación.
- **Audiencia objetivo:** 13 años o más; no dirigida a niños.
- **Sitio web / política de privacidad:** URL de GitHub indicada arriba; verificar que sea accesible sin login en ventana privada. Si Play rechaza la URL, publicar el mismo contenido en GitHub Pages y actualizar la URL antes de enviar.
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
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Modo manos libres opt-in | Servicio iniciado solo con la app visible, con notificación permanente; el modo por defecto es confirmación por notificación. |

Completar en Play Console las declaraciones de servicio en primer plano y, si Play lo solicita, el vídeo de justificación. No declarar ubicación en segundo plano ni exenciones de batería privilegiadas.

## 4. Borrador de Data Safety

Responder en Play Console según la definición vigente y verificar cada fila contra la guía de Data Safety de Google Mobile Ads y el manifiesto final del SDK. El borrador inicial es:

| Categoría | ¿Recopilado por el desarrollador? | ¿Compartido? | Notas para la declaración |
|---|---|---|---|
| Información personal (nombre, email, etc.) | No | No | No hay cuentas ni backend; el nombre visible se guarda localmente. |
| Ubicación | No | No | El permiso de ubicación solo existe en Android 10–12 para descubrimiento Wi‑Fi Direct; no se almacena ni se envía al desarrollador. |
| Mensajes / audio | No | No | El audio de voz se transmite en tiempo real a los pares del grupo por la mesh/P2P, cifrado; no se almacena ni se envía a servidores del desarrollador. Confirmar definición de “recopilado” con la guía de Play al enviar. |
| Información financiera | No | No | Google Play Billing procesa el pago; la app no recibe datos de tarjeta. |
| Identificadores del dispositivo u otros IDs | Sí, mediante AdMob (verificar alcance exacto del SDK) | Sí, con Google para publicidad (verificar) | Declarar el tratamiento del SDK de anuncios y el consentimiento UMP; premium elimina anuncios. |
| Actividad de la app / interacciones con anuncios | Verificar con la guía del SDK | Verificar | No hay analítica propia ni backend; declarar lo que el SDK de anuncios reporte. |
| Diagnósticos / fallos | No por el desarrollador | No | Diagnósticos de sesión son locales; confirmar si el SDK de anuncios reporta diagnósticos. |
| Compras | No por el desarrollador | No | Play Billing gestiona la compra; la app solo consulta el entitlement. |

- **Cifrado en tránsito:** sí para el tráfico de anuncios/billing y para los frames de audio (DTLS de WebRTC + cifrado AEAD de grupo). No hay tráfico al desarrollador.
- **Eliminación de datos:** no hay cuentas ni servidor; desinstalar borra los datos locales. Las compras se gestionan en Google Play.
- **Solicitud de eliminación de cuenta:** no aplica; no hay creación de cuentas.

## 5. Pruebas y pista de lanzamiento

1. Subir el AAB firmado del workflow `Release` a la pista de pruebas internas.
2. Verificar en la build instalada desde Play: UMP en EEA, banner solo en Inicio inactivo, oculto en onboarding/permisos/sesión/premium, compra/restauración con cuenta de licenciatario y reembolso de prueba.
3. No hacer clic en anuncios de producción durante las pruebas; usar dispositivos de prueba de AdMob o la pista con IDs de prueba cuando corresponda.
4. Completar closed testing si la cuenta de Play lo exige antes de producción; registrar la fecha y cantidad de testers requerida en `docs/release/checklist-v1.md`.
5. Promover a producción solo con todos los gates de la sección 6 aprobados.

## 6. Gates bloqueantes de Play Store

- [ ] Revisión legal formal de `LICENSE`, `CLA.md` y política de marca/dominio `JumpVoice` aprobada y registrada en `docs/release/checklist-v1.md`.
- [ ] URL de privacidad accesible públicamente sin login, con el contenido de `docs/release/privacidad.md` vigente.
- [ ] Check de política de anuncios: banner único en Inicio inactivo, sin intersticiales/vídeo/pop‑ups, UMP operativo, sin anuncios en onboarding/permisos/sesión/premium; verificado en dispositivo.
- [ ] Check de política de billing: premium solo con Play Billing; restauración verificada; sideload sin cobro; sin enlaces externos que eludan Play Billing.
- [ ] Donaciones: enlace de GitHub Sponsors en `FUNDING.yml`, README y SupportScreen; las donaciones no desbloquean funciones; política vigente de Play verificada y registrada.
- [ ] Data Safety completado y coherente con el SDK de anuncios, UMP y Play Billing; declaración de “contiene anuncios” y compras marcadas.
- [ ] Cuestionario de clasificación de contenido y audiencia 13+ completos; sin funciones de niños.
- [ ] Declaraciones de permisos y servicios en primer plano completas; `RECORD_AUDIO`, BLE/Wi‑Fi Direct y notificaciones justificados.
- [ ] Requisito vigente de target API de Play verificado; si Play exige un target mayor que 35, actualizar `compileSdk`/`targetSdk` y repetir CI antes de enviar.
- [ ] Requisito vigente de closed testing para cuentas nuevas verificado y cumplido, si aplica.
- [ ] Icono 512×512, gráfico de funciones 1024×500 y capturas de teléfono cargados en Play Console.
- [ ] Play App Signing habilitado; AAB firmado por el workflow `Release` subido; APK de GitHub Releases verificado con `apksigner`; sin keystores ni secretos versionados.
- [ ] Revisión de la ficha en inglés y español sin afirmar que el proyecto es open source ni usar el nombre “Mesh Intercom”.
```

- [ ] **Paso 3: Verificar archivos y commitear**

Run: `test -f docs/release/privacidad.md && test -f docs/release/play-store.md && grep -q "com.agustingigena.jumpvoice" docs/release/play-store.md && echo OK`

Esperado: `OK`.

- [ ] **Paso 4: Commit de Tarea 10**

```bash
git add docs/release/privacidad.md docs/release/play-store.md
git commit -m "docs: add privacy policy and Play Store policy checklist"
```

---

### Tarea 11: Checklist final de aceptación v1, versión 1.0.0 y ejecución del release

**Archivos:**
- Modificar: `android/app/build.gradle.kts` — `versionName = "1.0.0"` (mantener `versionCode = 1`).
- Crear: `docs/release/checklist-v1.md`.

**Interfaces:**
- Consume: todas las tareas 1–10, Planes 1–6, spec §11.4 y §12.
- Produce: `docs/release/checklist-v1.md` en español con gates legales/Play, aceptación funcional v1, comprobaciones de monetización, CI/laboratorio, firma y pasos de publicación; versión de la app lista para tag `v1.0.0`.

- [ ] **Paso 1: Cambiar la versión a 1.0.0**

En `android/app/build.gradle.kts` cambiar:

```kotlin
        versionCode = 1
        versionName = "1.0.0"
```

- [ ] **Paso 2: Crear `docs/release/checklist-v1.md`**

```markdown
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
- [ ] Sin keystores, contraseñas, credenciales de Play Console ni secretos de anuncios en el repo ni en logs: `git ls-files | grep -E '(\\.jks|\\.keystore|keystore\\.properties)$'` sin salida; backup del upload key fuera del repo.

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
git ls-files | grep -E '(\\.jks|\\.keystore|keystore\\.properties|^dist/|^device-lab-logs/)' && exit 1 || true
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
```

- [ ] **Paso 3: Verificar versión y commit de Tarea 11**

Run: `grep -n 'versionName' android/app/build.gradle.kts && test -f docs/release/checklist-v1.md && echo OK`

Esperado: se ve `versionName = "1.0.0"` y luego `OK`.

- [ ] **Paso 4: Commit de Tarea 11**

```bash
git add android/app/build.gradle.kts docs/release/checklist-v1.md
git commit -m "chore(release): prepare JumpVoice 1.0.0 acceptance checklist"
```

No crear el tag ni publicar en esta tarea: el tag `v1.0.0`, la subida a Play Console y la promoción a producción se ejecutan únicamente después de completar y firmar todos los gates de `docs/release/checklist-v1.md`.

---

## Cobertura del plan

Este plan cubre la superficie de release del spec: anuncios mínimos con UMP y gate de visibilidad (Tareas 1–2), premium no consumible de 5 USD con compra y restauración (Tareas 1 y 3), donaciones GitHub Sponsors en README y app (Tareas 4 y 6), licencia source-available, política y CLA con gate legal (Tarea 5), README en inglés y convención de docs en español (Tareas 5, 6, 10), CI Android con lint/tests/emulador API 29/34/35 (Tarea 7), laboratorio self-hosted (Tarea 8), APK firmado en GitHub Releases y secrecía de firma (Tareas 1 y 9), checks de Play Store/Data Safety/privacidad (Tarea 10) y checklist final de aceptación v1 (Tarea 11). Las funciones de voz, mesh, transportes y sesión provienen de los Planes 1–6 y se validan en la aceptación; este plan no las reimplementa.
