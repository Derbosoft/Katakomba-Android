plugins {
    id("com.android.application")
}

android {
    namespace = "org.katakomba.android"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "org.katakomba.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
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
    testImplementation("junit:junit:4.13.2")
}
