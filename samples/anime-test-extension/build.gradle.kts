plugins {
    alias(libs.plugins.android.application)
}

// A tiny anime extension (Aniyomi format, lib 14) used only to test Sumika's anime side and player
// on a phone or emulator: public test streams (MP4, HLS with subtitles and audio tracks, DASH).
// It is not published anywhere; build it with ./gradlew :samples:anime-test-extension:assembleDebug
android {
    namespace = "io.github.cascodombra.sumika.sample.anime"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "io.github.cascodombra.sumika.sample.anime"
        minSdk = 26
        versionCode = 3
        // Aniyomi reads the extension lib from versionName: 14.x = lib 14.
        versionName = "14.3"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Provided by the app at runtime, exactly like real extensions.
    compileOnly(project(":source-api"))
}

// Like real extensions, the APK must not carry its own Kotlin runtime: Sumika loads extension classes
// first (child-first class loader), so a bundled kotlin-stdlib would clash with the app's copy.
configurations.matching { it.name.endsWith("RuntimeClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin")
    exclude(group = "org.jetbrains", module = "annotations")
}
