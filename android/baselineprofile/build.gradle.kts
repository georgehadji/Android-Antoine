// The Baseline Profile and the startup Macrobenchmark (docs/ANDROID-PLAN.md step 9, §6).
// Profile: ./gradlew :app:generateBaselineProfile. Benchmark: ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest.
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "antoine.baselineprofile"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        minSdk = 29
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":app"
}

// the connected device or emulator, not a Gradle-managed one
baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.junit)
    implementation(libs.uiautomator)
    implementation(libs.benchmark.macro)
}
