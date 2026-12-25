plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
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
        versionCode = 2
        versionName = "0.2.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
            // Prototype : clé de débogage de ce PC.  Une vraie clé viendra
            // avec une vraie publication.
            signingConfig = signingConfigs.getByName("debug")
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
            keepDebugSymbols += listOf("**/libTor.so", "**/libpontwg.so")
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
