// The hostile co-resident app of the zero-trust probes (spec 675, DOD-14): a separate APK, its own uid, installed by the
// emulator harness only. No Gnomon variant depends on it.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "ai.talkingrock.ztadversary"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.talkingrock.ztadversary"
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
