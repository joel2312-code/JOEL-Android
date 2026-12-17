plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: GitHub Actions (or you) set these environment variables to sign with JOEL's own key, so a new
// APK installs over the old one. Without them the release APK is signed with the debug key (fine for trying it).
val keystore: String? = System.getenv("JOEL_KEYSTORE")

android {
    namespace = "io.github.joel2312code.joel"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.joel2312code.joel"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0.0"
    }

    signingConfigs {
        if (keystore != null) {
            create("joel") {
                storeFile = file(keystore)
                storePassword = System.getenv("JOEL_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("JOEL_KEY_ALIAS")
                keyPassword = System.getenv("JOEL_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "joel" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Google's ready-made QR scanner: no camera permission needed, the scanning screen is provided by Play services.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}
