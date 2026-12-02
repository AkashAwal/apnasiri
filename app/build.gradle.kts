plugins {
    id("com.android.application")
}

android {
    namespace = "com.apnasiri"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.apnasiri"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.3"
    }
    buildTypes {
        release {
            // Signed with the local debug key for now. Updates must be signed with the same key,
            // so back up ~/.android/debug.keystore or switch to your own release key before sharing widely.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            // Real phones are ARM; leaving out the x86 emulator libraries makes the file much smaller.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
