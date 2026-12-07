plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

// step 3 builds once with 37 to see the read-only native-library rule; pass -PtargetSdk=37
val target = (providers.gradleProperty("targetSdk").orNull ?: "36").toInt()

android {
    namespace = "antoine.spike"
    compileSdk = maxOf(36, target)

    defaultConfig {
        applicationId = "antoine.spike"
        minSdk = 29
        targetSdk = target
        versionCode = 1
        versionName = "spike"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    packaging {
        // libffmpeg.so and libqjs.so are executables: they must be files on disk (plan §3.2)
        jniLibs { useLegacyPackaging = true }
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        providers.gradleProperty("buildPython").orNull?.let { buildPython(it) }
        pip { install("certifi") }
        // step 3 check: compiled .pyc files differed between two builds of the same source
        if (providers.gradleProperty("noPyc").isPresent) pyc { src = false; pip = false }
    }
}
