package antoine.app

import android.content.pm.PackageInstaller.SessionParams
import antoine.app.Updater.Companion.compareVersions
import antoine.app.Updater.Companion.pick
import antoine.app.Updater.Companion.userAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdaterTest {
    private fun release(tag: String, prerelease: Boolean = false, draft: Boolean = false) = """
        {"tag_name": "$tag", "prerelease": $prerelease, "draft": $draft, "html_url": "ignored", "assets": [
          {"name": "antoine-${tag.removePrefix("android-v")}-arm64-v8a.apk", "browser_download_url": "https://x/$tag/arm64.apk", "size": 1},
          {"name": "antoine-${tag.removePrefix("android-v")}-x86_64.apk", "browser_download_url": "https://x/$tag/x86.apk"},
          {"name": "SHA256SUMS", "browser_download_url": "https://x/$tag/SHA256SUMS"}
        ]}
    """

    private fun list(vararg releases: String) = releases.joinToString(",", "[", "]")

    @Test
    fun `versions order by number, and a beta comes before its release`() {
        val order = listOf("0.0.9", "0.1.0-beta.1", "0.1.0-beta.2", "0.1.0-beta.10", "0.1.0", "0.1.1", "0.2.0", "1.0.0")
        for (i in order.indices) for (j in order.indices) {
            assertEquals(i.compareTo(j), compareVersions(order[i], order[j]).coerceIn(-1, 1), "${order[i]} vs ${order[j]}")
        }
    }

    @Test
    fun `the newest stable release newer than the app is offered, with this phone's APK and the sums`() {
        val body = list(release("android-v0.2.0-beta.1", prerelease = true), release("android-v0.1.1"), release("android-v0.1.0"))
        val update = pick(body, installed = "0.1.0", betas = false, abi = "arm64-v8a")!!
        assertEquals("0.1.1", update.version)
        assertEquals("https://x/android-v0.1.1/arm64.apk", update.apk)
        assertEquals("https://x/android-v0.1.1/SHA256SUMS", update.sums)
    }

    @Test
    fun `an update skips Android's dialog, except on Xiaomi's phones, which refuse that`() {
        assertEquals(SessionParams.USER_ACTION_NOT_REQUIRED, userAction("Google"))
        assertEquals(SessionParams.USER_ACTION_REQUIRED, userAction("Xiaomi"))
    }

    @Test
    fun `betas only for users who asked`() {
        val body = list(release("android-v0.2.0-beta.1", prerelease = true), release("android-v0.1.1"))
        assertEquals("0.2.0-beta.1", pick(body, "0.1.0", betas = true, abi = "x86_64")!!.version)
        assertEquals("https://x/android-v0.2.0-beta.1/x86.apk", pick(body, "0.1.0", betas = true, abi = "x86_64")!!.apk)
    }

    @Test
    fun `nothing newer, a draft, or the natives' releases make no offer`() {
        val body = list(release("android-v0.3.0", draft = true), release("android-natives-v9"), release("v0.9.0"), release("android-v0.1.0"))
        assertNull(pick(body, "0.1.0", betas = true, abi = "arm64-v8a"))
    }

    @Test
    fun `a beta user moves on to the stable release`() {
        val body = list(release("android-v0.1.0"), release("android-v0.1.0-beta.2", prerelease = true))
        assertEquals("0.1.0", pick(body, "0.1.0-beta.2", betas = false, abi = "arm64-v8a")!!.version)
    }

    @Test
    fun `a release without this phone's APK is still offered, with nothing to install`() {
        val update = pick(list(release("android-v0.1.1")), "0.1.0", betas = false, abi = "riscv64")!!
        assertNull(update.apk)
        assertTrue(update.sums!!.endsWith("SHA256SUMS"))
    }
}
