// The rules and the ports: no Android, no I/O. Tests read ../../fixtures/*.json,
// the same files the desktop's `npm test` reads.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // only for VideoInfo: yt-dlp's JSON
    implementation(libs.serialization.json)
    // only for Flow in the ports' signatures; the rules use no coroutines
    api(libs.coroutines.core)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // the fixtures folder, as an absolute path for the tests
    systemProperty("fixtures.dir", rootDir.resolve("../fixtures").canonicalPath)
    inputs.dir(rootDir.resolve("../fixtures"))
}
