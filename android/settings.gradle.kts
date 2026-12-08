// The Android app's Gradle build (docs/ANDROID-PLAN.md, §2). `core` is plain Kotlin/JVM; `ytdlp` is an Android
// library with Chaquopy; `tools` holds the two natives; `app` is the app.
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
include(":tools")
include(":app")
include(":baselineprofile")
