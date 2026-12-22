plugins {
    alias(libs.plugins.android.application)
}

// A tiny manga extension (lib 1.6) used only to test Sumika's reader and downloads
// on a phone or emulator: pages are drawn on the device, with scripted faults and delays.
// It is not published anywhere; build it with ./gradlew :samples:manga-test-extension:assembleDebug
android {
    namespace = "io.github.cascodombra.sumika.sample.manga"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "io.github.cascodombra.sumika.sample.manga"
        minSdk = 26
        versionCode = 1
        // The lib version is in the manifest (tachiyomix.extensionLib).
        versionName = "1.6.1"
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
