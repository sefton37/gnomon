plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "ai.talkingrock.gnomon"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.talkingrock.gnomon"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Release ships arm64 only; the debug build below adds x86_64 for the emulator.
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // The chat model rides in one install-time asset pack: no permission, no library, no network.
    assetPacks += listOf(":modelpack")

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
        }
        // The pseudolocales en-XA (accented, expanded, bracketed) and ar-XB (mirrored) exist in debug builds only, so
        // a hard-coded string, a clipped label or a layout that does not mirror shows up on a test phone.
        debug {
            isPseudoLocalesEnabled = true
            ndk { abiFilters += "x86_64" }
        }
    }

    // The per-app language list (Android 13 and later) is generated from the resource folders: at G0 that is
    // English only, and each language joins it when its values folder lands. Gnomon stores no language itself.
    androidResources {
        generateLocaleConfig = true
    }

    // Language, direction and layout mistakes fail the lint run instead of warning.
    lint {
        error += setOf("MissingTranslation", "StringFormatMatches", "StringFormatInvalid", "RtlHardcoded", "RtlEnabled")
        // The manifest names a library receiver only to remove it (tools:node="remove"). Lint cannot see that class from
        // the app's own classpath and calls it missing. The report keeps listing it; it no longer fails the run.
        informational += "MissingClass"
        // Zero trust (spec 675): exported components, backup rules, world-accessible files and unsafe intents fail lint.
        error += setOf(
            "ExportedService", "ExportedReceiver", "ExportedContentProvider", "DataExtractionRules", "FullBackupContent",
            "HardcodedDebugMode", "WorldReadableFiles", "WorldWriteableFiles", "UnsafeIntentLaunch",
            "MutableImplicitPendingIntent", "UnspecifiedImmutableFlag", "SetJavaScriptEnabled", "UnprotectedSMSBroadcastReceiver",
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }

    // The crisis card (src/main/assets/crisis-card.json) is read through the class loader, so the safety reply needs no
    // Context and the same file serves the phone and the unit tests. The assets folder is added as a resource folder and
    // every other asset is kept out of the resources, so only that one file is shipped twice.
    sourceSets.getByName("main").resources.srcDir("src/main/assets")

    // Keeps the release manifest small and free of tooling receivers.
    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/places_*.tsv")
        }
    }

    testOptions {
        unitTests { isReturnDefaultValues = true }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.activity)
    implementation(libs.core.ktx)
    implementation(libs.sqlcipher.android)
    implementation(libs.sqlite.ktx)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // Test only: the plain JVM has no android.icu, which the word segmenter and the date line use.
    testImplementation(libs.robolectric)
    // Test only (spec K1, S31): the Play kernel's SQL runs on a plain SQLite with FTS5 on the JVM; Robolectric's native SQLite has no FTS5.
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
}
