// Our two executables, libffmpeg.so and libqjs.so, as an Android library (docs/ANDROID-PLAN.md §3.2). yt-dlp runs
// them from nativeLibraryDir; the app sets useLegacyPackaging, so Android extracts them there. Run ./fetch.sh first.
import java.security.MessageDigest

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

// without the files the build would pass and every merge would fail on the phone: check them before each build
val checkNatives by tasks.registering {
    val sums = layout.projectDirectory.file("SHA256SUMS")
    val libs = layout.projectDirectory.dir("src/main/jniLibs")
    doLast {
        sums.asFile.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (want, name) = line.trim().split(Regex("""\s+\*?"""), limit = 2)
            val file = libs.file(name).asFile
            check(file.isFile) { "$name is missing: run android/tools/fetch.sh" }
            val got = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            check(got == want) { "$name has SHA-256 $got, not the pinned $want: run android/tools/fetch.sh" }
        }
    }
}
tasks.named("preBuild") { dependsOn(checkNatives) }
