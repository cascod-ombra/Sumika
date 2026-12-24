import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
}

// Sumika's own extension contract, reused as is (read-only). The three Android-only files are
// replaced by desktop versions in src/main/kotlin. The Android classes extensions expect are in :shim.
val sumikaSourceApi = rootDir.resolve("../../source-api/src/main/kotlin")

// Read-only copy of Sumika's source API without the files the desktop replaces.
val sumikaSources by tasks.registering(Sync::class) {
    from(sumikaSourceApi) {
        exclude(
            "eu/kanade/tachiyomi/network/NetworkHelper.kt",
            "eu/kanade/tachiyomi/network/interceptor/CloudflareInterceptor.kt", // replaced by a desktop one
            "io/github/cascodombra/sumika/sourceapi/SourceRuntime.kt",
        )
    }
    into(layout.buildDirectory.dir("sumika-source-api"))
}

kotlin {
    jvmToolchain(17)
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir(sumikaSources)
}

dependencies {
    implementation(project(":shim"))

    // Same libraries and versions Sumika gives extensions on Android.
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-brotli:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-zstd:5.5.1")
    implementation("com.squareup.zstd:zstd-kmp-okio:0.4.0")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("io.reactivex:rxjava:1.3.8")
    implementation("uy.kohesive.injekt:injekt-core:1.16.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // APK (Dalvik) -> JAR for the JVM.
    implementation("de.femtopedia.dex2jar:dex-translator:2.4.39")
    // APK signature check (v1-v4), same library Android's build tools use.
    implementation("com.android.tools.build:apksig:9.5.3")
}

application {
    mainClass.set("sumika.host.MainKt")
}

// One folder with every jar, so the Rust client can start `java -cp lib/*`.
val dist by tasks.registering(Sync::class) {
    from(tasks.named("jar"))
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("dist/lib"))
}
