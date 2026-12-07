// Throwaway spike for docs/ANDROID-PLAN.md step 3: yt-dlp on Chaquopy, with our ffmpeg and QuickJS-NG.
// A separate Gradle build so the `core` tests stay plain JVM. Run it with the wrapper one folder up, from android/:
//   gradlew.bat -p spike :app:assembleDebug -PbuildPython=<python 3.13 executable>
rootProject.name = "antoine-spike"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":app")
