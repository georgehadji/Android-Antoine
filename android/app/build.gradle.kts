// The app (docs/ANDROID-PLAN.md §3.5–3.6): the job list, the runner, the foreground service and the saver.
// The screen is a temporary debug activity until step 6 builds the UI.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "antoine.app"
    compileSdk = 37

    defaultConfig {
        // the plan's proposal (§4); the owner picks the final name before the first release
        applicationId = "io.github.georgehadji.antoine"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // libffmpeg.so and libqjs.so are executables: Android must extract them to nativeLibraryDir (§3.2)
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions { allWarningsAsErrors.set(true) }
}

dependencies {
    implementation(project(":ytdlp"))
    implementation(project(":tools"))
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
