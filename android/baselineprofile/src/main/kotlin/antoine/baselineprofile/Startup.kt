package antoine.baselineprofile

import android.os.ParcelFileDescriptor
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val PACKAGE = "io.github.georgehadji.antoine"
private const val WAIT_MS = 10_000L

/**
 * Xiaomi's HyperOS drops broadcasts to a stopped app unless Autostart (app op 10008) is on, and Macrobenchmark
 * talks to profileinstaller by broadcast. Other phones don't know the op and ignore it.
 */
private fun allowAutostart() {
    // the command runs asynchronously: read to its end so it is done before the benchmark starts
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd appops set $PACKAGE 10008 allow")
        .let { ParcelFileDescriptor.AutoCloseInputStream(it) }.use { it.readBytes() }
}

/** A cold start to the Input screen, then Settings and back: the paths every user takes (§6). */
private fun MacrobenchmarkScope.startAndLook() {
    pressHome()
    // a fresh install asks for notifications at start; the prompt would cover the screen
    device.executeShellCommand("pm grant $PACKAGE android.permission.POST_NOTIFICATIONS")
    startActivityAndWait()
    // the fair-use note shows on a fresh install only
    device.wait(Until.findObject(By.text("OK")), 2_000)?.click()
    check(device.wait(Until.hasObject(By.text("Paste")), WAIT_MS)) { "the Input screen did not show" }
    device.findObject(By.text("Settings")).click()
    check(device.wait(Until.hasObject(By.text("Downloads on mobile data")), WAIT_MS)) { "Settings did not show" }
    device.pressBack()
    device.wait(Until.hasObject(By.text("Paste")), WAIT_MS)
}

/** Writes app/src/release/generated/baselineProfiles: run ./gradlew :app:generateBaselineProfile. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Before
    fun autostart() = allowAutostart()

    @Test
    fun generate() = rule.collect(PACKAGE, includeInStartupProfile = true) { startAndLook() }
}

/** Cold start time without and with the profile; §6 wants 800 ms or less on a mid-range phone. */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Before
    fun autostart() = allowAutostart()

    @Test
    fun withoutProfile() = start(CompilationMode.None())

    @Test
    fun withProfile() = start(CompilationMode.Partial())

    private fun start(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 10,
    ) { startAndLook() }
}
