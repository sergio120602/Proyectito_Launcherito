import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// La versión sale del archivo VERSION de la raíz del repositorio, la misma que la del .exe.
val appVersion = rootDir.resolve("../VERSION").readText().trim()
// 1.9.1 → 10901: cada parte con dos cifras, para que Android sepa qué versión es más nueva.
val appVersionCode = appVersion.split('.').map { it.toInt() }.let { (it + listOf(0, 0, 0)).take(3) }
    .fold(0) { code, part -> code * 100 + part }

// Clave con la que se firma la app publicada. Tiene que ser siempre la misma: si cambia, Android no deja
// actualizar a quien ya la tiene. Va fuera del repositorio, en la carpeta del usuario.
val releaseKey = File(System.getProperty("user.home"), ".launcherito/launcherito.keystore")
val releaseKeyPassword = "android"
val releaseKeyAlias = "androiddebugkey"
val releaseKeyFingerprint = "97ca0bdd1fdfdbd85468ba91cba9536d87fbc41fc1378c2dd626e599de253d0c"   // SHA-256 del certificado

android {
    namespace = "io.github.sergio120602.launcherito"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.sergio120602.launcherito"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        create("release") {
            storeFile = releaseKey
            storePassword = releaseKeyPassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

// Antes de compilar la versión publicada se mira que la clave está y es la de siempre (la de depuración
// de Android es distinta en cada ordenador, y así salió mal firmada la primera 1.14).
val checkReleaseKey = tasks.register("checkReleaseKey") {
    doLast {
        if (!releaseKey.exists()) throw GradleException("Falta la clave de Launcherito: cópiala en $releaseKey")
        val store = KeyStore.getInstance("PKCS12")
        releaseKey.inputStream().use { store.load(it, releaseKeyPassword.toCharArray()) }
        val certificate = store.getCertificate(releaseKeyAlias)?.encoded ?: ByteArray(0)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate).joinToString("") { "%02x".format(it) }
        if (fingerprint != releaseKeyFingerprint) {
            throw GradleException("$releaseKey no es la clave de Launcherito: con ella nadie podría actualizar la app")
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkReleaseKey) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Actualización diaria de las playlists del momento a las 7:00, aunque la app esté cerrada.
    implementation("androidx.work:work-runtime-ktx:2.10.1")

    // Reproductor de los .mp3, con notificación y controles en la pantalla de bloqueo.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")

    // Portadas y fotos de Deezer, y las peticiones a Deezer, Spotify y YouTube.
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
}
