// yt-dlp in-process on Chaquopy: the MediaSource adapter (docs/ANDROID-PLAN.md §3.3). The only module with Python.
// Run ./fetch.sh first: it puts the pinned yt-dlp release in src/main/assets. Pass -PbuildPython=<python 3.13>
// when no python3.13 is on the PATH. The bridge's own tests: see src/test/python/test_bridge.py.
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.chaquopy)
}

android {
    namespace = "antoine.ytdlp"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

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

chaquopy {
    defaultConfig {
        version = "3.13"
        providers.gradleProperty("buildPython").orNull?.let { buildPython(it) }
        pip { install("certifi") }
        // compiled .pyc files differ between two builds of the same source (step 3); the app builds reproducibly
        pyc {
            src = false
            pip = false
        }
    }
}

// Chaquopy lists build.json's assets in the order the disk returns them, which differs between two Linux machines:
// sort them, or the release's two builds never match
tasks.matching { it.name.startsWith("generate") && it.name.endsWith("PythonBuildAssets") }.configureEach {
    val written = outputs.files
    doLast {
        written.asFileTree.filter { it.name == "build.json" }.forEach { file ->
            val json = (JsonSlurper().parse(file) as Map<*, *>).toMutableMap()
            json["assets"] = (json["assets"] as Map<*, *>).toSortedMap(compareBy { it.toString() })
            file.writeText(JsonOutput.toJson(json))
        }
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.serialization.json)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
