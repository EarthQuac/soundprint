import groovy.json.JsonSlurper
import java.security.MessageDigest

val ciDebugKeystorePath = System.getenv("SOUNDPRINT_DEBUG_KEYSTORE_PATH")
val ciDebugKeystorePassword = System.getenv("SOUNDPRINT_DEBUG_KEYSTORE_PASSWORD")
val ciDebugKeyAlias = System.getenv("SOUNDPRINT_DEBUG_KEY_ALIAS")
val ciDebugKeyPassword = System.getenv("SOUNDPRINT_DEBUG_KEY_PASSWORD")
// Generated with the ONNX artifact after validation on Android-matching ONNX Runtime 1.22.0 at 1s, 6s, 20s and 30s.
val clapModelSha256 = rootProject.file("clapmodels/model.sha256").readText().trim()
// Compute once per build. A manual asset edit must invalidate stale classifications
// even if the exporter was bypassed. Only the vocal axis affects per-window evidence.
fun clapDigest(text: String) = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
val clapAssets = listOf("mood_embeddings", "clap_non_music", "clap_dimensions").map {
    file("src/main/assets/$it.json").readText().replace("\r\n", "\n")
}
val clapScoringSha = clapDigest(clapAssets.joinToString("\n"))
val clapVocals = (JsonSlurper().parseText(clapAssets.last()) as Map<*, *>)["vocals"] as Map<*, *>
val clapVocalSha = clapDigest(listOf("high", "low").flatMap { clapVocals[it] as List<*> }
    .joinToString(",") { (it as Number).toDouble().toFloat().toRawBits().toString() })

val hasCiDebugSigning = listOf(
    ciDebugKeystorePath,
    ciDebugKeystorePassword,
    ciDebugKeyAlias,
    ciDebugKeyPassword
).all { !it.isNullOrBlank() }

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "digital.anchorstudio.soundprint"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.anchorstudios.soundprint"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "0.1.6"
        buildConfigField("String", "CLAP_SCORING_SHA", "\"$clapScoringSha\"")
        buildConfigField("String", "CLAP_VOCAL_SHA", "\"$clapVocalSha\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "CLAP_MODEL_SHA256", "\"$clapModelSha256\"")
    }

    if (hasCiDebugSigning) {
        signingConfigs.getByName("debug") {
            storeFile = file(ciDebugKeystorePath!!)
            storePassword = ciDebugKeystorePassword
            keyAlias = ciDebugKeyAlias
            keyPassword = ciDebugKeyPassword
        }
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("boolean", "PLAYER_STYLES_ENABLED", "true")
            buildConfigField("boolean", "RADIO_BUILDER_ENABLED", "true")
        }
        getByName("release") {
            buildConfigField("boolean", "PLAYER_STYLES_ENABLED", "false")
            buildConfigField("boolean", "RADIO_BUILDER_ENABLED", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    androidResources {
        noCompress += "onnx"
    }

    assetPacks += listOf(":clapmodels")

    sourceSets {
        // Standalone debug APKs (Appetize/device testing) carry the same model in the base APK.
        // Play releases receive these same files only through the install-time asset pack.
        getByName("debug").assets.srcDir(rootProject.file("clapmodels/src/main/assets"))
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("com.android.billingclient:billing:8.3.0")
    implementation("com.google.android.play:app-update:2.1.0")
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)

    implementation(platform("io.github.jan-tennert.supabase:bom:3.2.3"))
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.ktor:ktor-client-android:3.2.3")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    // Fallback Google account flow when the device has no Credential Manager provider.
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    // OpenTelemetry SDK; telemetry is initialized only after explicit user opt-in.
    implementation(platform("io.opentelemetry:opentelemetry-bom:1.69.1"))
    implementation("io.opentelemetry:opentelemetry-sdk")

    implementation("androidx.core:core:1.17.0") // NotificationCompat progress notifications
    implementation("androidx.palette:palette-ktx:1.0.0") // Apache 2.0 album-art colour extraction
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.documentfile:documentfile:1.1.0")
    // Android-compatible jaudiotagger fork: writes metadata without decoding or re-encoding audio.
    implementation("com.github.AdrienPoupa:jaudiotagger:2.2.3")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // Single-source Lucide icon pack for every app UI icon.
    implementation("com.composables:icons-lucide-android:2.2.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    add("testDebugImplementation", "androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}


// Robolectric reads the SDK repository from the test JVM, independently of Gradle.
// Root-project task configuration does not reach the Android variant test tasks.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}

tasks.matching { it.name == "mergeDebugAssets" || (it.name.startsWith("assetPack") && it.name.endsWith("PreBundleTask")) || it.name == "bundleRelease" }.configureEach {
    dependsOn(rootProject.tasks.named("prepareClapModelAssets"))
}
