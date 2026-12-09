// The app (docs/ANDROID-PLAN.md §3.5–3.6): the job list, the runner, the foreground service and the saver.
// The screen is MainActivity in Compose (step 6); DebugActivity stays in debug builds for adb.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "antoine.app"
    // Compose 1.13 needs a minor SDK release (37.1 or later); targetSdk stays 37
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // the plan's proposal (§4); the owner picks the final name before the first release
        applicationId = "io.github.georgehadji.antoine"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // one APK per ABI (§7.5): the updater fetches the one for the phone, and each stays inside the size budget
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    // libffmpeg.so and libqjs.so are executables: Android must extract them to nativeLibraryDir (§3.2)
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        // en-XA (long, accented) and ar-XB (right to left) in debug builds, for the string pass (step 9)
        debug { isPseudoLocalesEnabled = true }
        // R8: Compose runs much slower unoptimised (§6 speed). Python's callbacks are kept by :ytdlp's consumer rules
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures { compose = true }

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
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    // installs the Baseline Profile on devices without Play's cloud profiles (step 9)
    implementation(libs.profileinstaller)
    "baselineProfile"(project(":baselineprofile"))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.compose.ui.test.accessibility)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
