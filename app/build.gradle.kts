import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Clé de publication, hors du dépôt.  Sans elle, l'APK est signé avec la clé de
// débogage : bon pour essayer, impossible à installer par-dessus une version publiée.
val signature = Properties().apply {
    val f = File(
        System.getenv("KATAKOMBA_SIGNATURE")
            ?: (System.getProperty("user.home") + "/Android/cles/signature.properties")
    )
    if (f.exists()) f.inputStream().use(::load)
}

android {
    namespace = "org.katakomba.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "org.katakomba.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "0.5.4"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        if (!signature.isEmpty) create("publication") {
            storeFile = file(signature.getProperty("fichier"))
            storePassword = signature.getProperty("motdepasse")
            keyAlias = signature.getProperty("alias")
            keyPassword = signature.getProperty("motdepasse")
        }
    }
    // Liste des dépendances, chiffrée pour Google : illisible par l'utilisateur.
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
            signingConfig = signingConfigs.findByName("publication") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // Tor et le pont sont des exécutables : ils doivent être posés sur le
        // disque à l'installation, pas lus dans l'APK.
        jniLibs {
            useLegacyPackaging = true
            // wg et wg-quick : pour téléphones rootés, inutiles ici.
            excludes += listOf("**/libwg.so", "**/libwg-quick.so")
            keepDebugSymbols += listOf("**/libTor.so", "**/libpontwg.so", "**/libportetor.so")
        }
    }
    lint { abortOnError = true }
}

dependencies {
    // wireguard-go officiel ; seule sa bibliothèque native est utilisée.
    implementation("com.wireguard.android:tunnel:1.0.20260102")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")

    // Lecture des QR codes, sans les services Google.
    implementation("com.google.zxing:core:3.6.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")

    testImplementation("junit:junit:4.13.2")
}
