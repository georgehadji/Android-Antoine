// Our two executables, libffmpeg.so and libqjs.so, as an Android library (docs/ANDROID-PLAN.md §3.2). yt-dlp runs
// them from nativeLibraryDir; the app sets useLegacyPackaging, so Android extracts them there. Run ./fetch.sh first.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "antoine.tools"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
    }
}
