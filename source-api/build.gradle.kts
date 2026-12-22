plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

// Il contratto delle estensioni Tachiyomi/Mihon (lib 1.6 con i campi 1.7) e le librerie che le
// estensioni si aspettano di trovare nell'app: tutte "api", perché l'app le deve contenere.
android {
    namespace = "io.github.cascodombra.sumika.sourceapi"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-proguard.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.okhttp)
    api(libs.okhttp.brotli)
    api(libs.okhttp.zstd)
    api(libs.zstd.kmp.okio)
    api(libs.jsoup)
    api(libs.rxjava)
    api(libs.injekt)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.serialization.json.okio)
    api(libs.kotlinx.serialization.protobuf)
    api(libs.kotlinx.coroutines.android)
    api(libs.quickjs)
    api(libs.androidx.preference)
    // Local server some anime extensions start (Aniyomi lib 17 HttpServer).
    api(libs.nanohttpd)
    testImplementation(libs.junit)
}
