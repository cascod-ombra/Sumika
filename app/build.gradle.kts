import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing: the key never lives in the repository. Set these in local.properties (git-ignored)
// or as environment variables (CI): SUMIKA_STORE_FILE, SUMIKA_STORE_PASSWORD, SUMIKA_KEY_ALIAS, SUMIKA_KEY_PASSWORD.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun secret(name: String): String? = localProps.getProperty(name) ?: System.getenv(name)

android {
    namespace = "io.github.cascodombra.sumika"
    // Compose 2026 richiede l'SDK 37.1 o successivo per compilare (37.2 come Mihon).
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.cascodombra.sumika"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.10(alpha)"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val storeFile = secret("SUMIKA_STORE_FILE")
    if (storeFile != null) {
        signingConfigs {
            create("release") {
                this.storeFile = file(storeFile)
                storePassword = secret("SUMIKA_STORE_PASSWORD")
                keyAlias = secret("SUMIKA_KEY_ALIAS")
                keyPassword = secret("SUMIKA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a key the release APK stays unsigned (it cannot be installed until it is signed).
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        // Release code without shrinking, signed with the debug key: used only to record the
        // Baseline Profile (class names must stay readable). Never published.
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".benchmark"
            matchingFallbacks += listOf("release")
        }
        // The real release build, signed with the debug key: to measure speed and memory on a device.
        create("staging") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".staging"
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The same small videos for the tests on the PC and on a device.
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")
}

// Schema del database salvato nel repository: serve a scrivere e controllare le migrazioni.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.profileinstaller)
    implementation(project(":core:designsystem"))
    implementation(project(":source-api"))
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.telephoto.coil3)
    implementation(libs.androidx.work)
    implementation(libs.androidx.datastore)
    // Anime player. Only touched once the anime engine starts (see anime/AnimeEngine.kt).
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.session)
    implementation(libs.media3.ui.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.biometric)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)
    coreLibraryDesugaring(libs.android.desugar)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
