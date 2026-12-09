// A deliberately leaky stand-in app for the zero-trust adversary probes (spec 675, DOD-14). It is a separate APK that no
// Gnomon variant depends on: it exists so every probe that Gnomon denies can be shown to succeed against something leaky.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ai.talkingrock.ztcanary"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.talkingrock.ztcanary"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}
