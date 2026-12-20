plugins {
    alias(libs.plugins.android.test)
}

// Records the Baseline Profile: opens Sumika's "benchmark" build on a device or emulator (API 33+),
// walks the main screens and saves which code runs. Not part of the app.
// Run: ./gradlew :baselineprofile:connectedBenchmarkAndroidTest
// then copy the produced *-baseline-prof.txt into app/src/main/baseline-prof.txt.
android {
    namespace = "io.github.cascodombra.sumika.baselineprofile"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro)
}

androidComponents {
    beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
}
