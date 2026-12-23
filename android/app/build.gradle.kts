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

// Prefetch Robolectric's Android jars so tests do not fetch Maven Central at runtime.
val robolectricAndroidAll11 = configurations.create("robolectricAndroidAll11") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val robolectricAndroidAll15 = configurations.create("robolectricAndroidAll15") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val prepareRobolectricAndroidAll = tasks.register<Sync>("prepareRobolectricAndroidAll") {
    from(robolectricAndroidAll11, robolectricAndroidAll15)
    into(layout.buildDirectory.dir("robolectric-android-all"))
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricAndroidAll)
    systemProperty(
        "robolectric.dependency.dir",
        layout.buildDirectory.dir("robolectric-android-all").get().asFile.absolutePath,
    )
}

android {
    namespace = "com.agustingigena.jumpvoice"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.agustingigena.jumpvoice"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "1.2.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["admobAppId"] = debugAdmobAppId
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            buildConfigField("boolean", "UPDATER_ENABLED", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "UPDATER_ENABLED", "false")
        }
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
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                debugSymbolLevel = "FULL"
            }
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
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
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("net.java.dev.jna:jna:5.12.0@aar")
    implementation("com.google.android.gms:play-services-ads:23.6.0")
    implementation("com.google.android.ump:user-messaging-platform:3.1.0")
    implementation("com.android.billingclient:billing-ktx:8.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    robolectricAndroidAll11("org.robolectric:android-all-instrumented:11-robolectric-6757853-i7")
    robolectricAndroidAll15("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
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

tasks.matching {
    (it.name.startsWith("assemble") || it.name.startsWith("bundle")) &&
        it.name.endsWith("Release")
}.configureEach {
    dependsOn("verifyReleaseConfig")
}
