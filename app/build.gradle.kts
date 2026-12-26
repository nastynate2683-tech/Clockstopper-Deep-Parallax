plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.clockstopper.deepparallax"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.clockstopper.deepparallax"
        minSdk = 27
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        ndk {
            // The target Moto G Play 2026 is ARM64; omit unused emulator/32-bit
            // native libraries from this phone-focused test APK.
            abiFilters += "arm64-v8a"
        }
    }
    buildTypes {
        getByName("debug") {
            // Keep the experimental build installable beside the existing stable app.
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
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
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.16.1")
    implementation("com.google.mediapipe:tasks-vision:1.1.1")
}
