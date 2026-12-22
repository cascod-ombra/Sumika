pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Solo per QuickJS (motore JavaScript che alcune estensioni usano).
        maven(url = "https://jitpack.io") {
            content { includeGroup("com.github.zhanghai.quickjs-java") }
        }
    }
}

rootProject.name = "Sumika"
include(":app")
include(":baselineprofile")
include(":core:designsystem")
include(":source-api")
include(":samples:anime-test-extension")
include(":samples:manga-test-extension")
