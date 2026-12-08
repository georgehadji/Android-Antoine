// The Android app's Gradle build (docs/ANDROID-PLAN.md, §2). `core` is plain Kotlin/JVM; `ytdlp` is an Android
// library with Chaquopy. `tools` and `app` are added in later steps.
rootProject.name = "antoine-android"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":core")
include(":ytdlp")
