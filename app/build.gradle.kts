plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.scan3.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.scan3.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "0.6.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    val ks = rootProject.file("3scan-debug.keystore")
    if (ks.exists()) {
        signingConfigs {
            create("fixed") {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        buildTypes {
            getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("onnx") }
}

dependencies {
    implementation("com.google.ar:core:1.44.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
}
