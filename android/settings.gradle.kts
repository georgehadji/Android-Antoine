// The Android app's Gradle build (docs/ANDROID-PLAN.md, §2). `core` is plain Kotlin/JVM;
// `tools`, `ytdlp` and `app` are added in later steps.
rootProject.name = "antoine-android"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(":core")
