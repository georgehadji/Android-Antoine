package antoine.ytdlp

import antoine.core.verify.TrustedKey
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.days

class YtDlpUpdaterTest {
    @TempDir
    lateinit var tmp: File

    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val fingerprint = "ab".repeat(20)
    private val keys = listOf(TrustedKey(fingerprint, pair.public as RSAPublicKey))
    private val files = mutableMapOf<String, ByteArray>()
    private val requests = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val name = exchange.requestURI.path.removePrefix("/")
            synchronized(requests) { requests += name }
            val body = files[name]
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            exchange.responseBody.use { if (body != null) it.write(body) }
        }
        start()
    }
    private var clock = 1_000_000_000_000L
    private val dir get() = File(tmp, "updates")

    private fun updater() = YtDlpUpdater(dir, "http://127.0.0.1:${server.address.port}", keys) { clock }

    @AfterEach
    fun stop() = server.stop(0)

    /** A release file like yt-dlp's: a `#!` line, then a zip with yt_dlp/version.py. */
    private fun release(version: String): ByteArray {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use {
            it.putNextEntry(ZipEntry("yt_dlp/version.py"))
            it.write("__version__ = '$version'\n".toByteArray())
        }
        return "#!/usr/bin/env python3\n".toByteArray() + zip.toByteArray()
    }

    private fun publish(file: ByteArray, signedBy: PrivateKey = pair.private) {
        val hash = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        val sums = "$hash  yt-dlp\n${"0".repeat(64)}  yt-dlp.exe\n".toByteArray()
        files["yt-dlp"] = file
        files["SHA2-256SUMS"] = sums
        files["SHA2-256SUMS.sig"] = signDetached(sums, signedBy)
    }

    private fun current(version: String) = File(tmp, "bundled").apply { writeBytes(release(version)) }

    @Test
    fun `a newer release is downloaded, verified, and kept under its version`() {
        publish(release("2026.12.20"))
        val file = updater().updateIfDue(current("2026.12.06"))
        assertEquals("yt-dlp-2026.12.20.zip", file?.name)
        assertEquals("2026.12.20", YtDlpUpdater.versionOf(file!!))
        assertFalse(File(dir, "download.tmp").exists())
    }

    @Test
    fun `it checks at most once a day`() {
        publish(release("2026.12.20"))
        val bundled = current("2026.12.20")
        assertNull(updater().updateIfDue(bundled))
        val asked = requests.size
        clock += 1.days.inWholeMilliseconds - 1
        assertNull(updater().updateIfDue(bundled))
        assertEquals(asked, requests.size)
        clock += 1
        assertNull(updater().updateIfDue(bundled))
        assertTrue(requests.size > asked)
    }

    @Test
    fun `a clock set back does not stop the checks`() {
        publish(release("2026.12.20"))
        val bundled = current("2026.12.20")
        updater().updateIfDue(bundled)
        val asked = requests.size
        clock -= 365.days.inWholeMilliseconds
        updater().updateIfDue(bundled)
        assertTrue(requests.size > asked)
    }

    @Test
    fun `the copy in use costs only the sums and the signature`() {
        val same = release("2026.12.06")
        publish(same)
        assertNull(updater().updateIfDue(File(tmp, "in-use").apply { writeBytes(same) }))
        assertFalse("yt-dlp" in requests)
    }

    @Test
    fun `a signature from another key is refused before any download`() {
        publish(release("2026.12.20"), signedBy = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private)
        assertThrows(IllegalStateException::class.java) { updater().updateIfDue(current("2026.12.06")) }
        assertFalse("yt-dlp" in requests)
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".zip") })
    }

    @Test
    fun `a file that doesn't match the signed hash is discarded`() {
        publish(release("2026.12.20"))
        files["yt-dlp"] = release("2026.12.21")
        assertThrows(IllegalStateException::class.java) { updater().updateIfDue(current("2026.12.06")) }
        assertEquals(listOf("checked"), dir.list()?.toList())
    }

    @Test
    fun `at start the newest download wins, and older ones go`() {
        dir.mkdirs()
        for (v in listOf("2026.12.10", "2026.12.20", "2026.12.20.1234")) File(dir, "yt-dlp-$v.zip").writeBytes(release(v))
        File(dir, "yt-dlp-broken.zip").writeText("not a zip")
        assertEquals("yt-dlp-2026.12.20.1234.zip", updater().newest(current("2026.12.06"))?.name)
        assertEquals(setOf("yt-dlp-2026.12.20.1234.zip"), dir.list()!!.toSet())
    }

    @Test
    fun `after an app update, a download older than the bundled copy is deleted`() {
        dir.mkdirs()
        File(dir, "yt-dlp-2026.12.20.zip").writeBytes(release("2026.12.20"))
        assertNull(updater().newest(current("2027.01.05")))
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun `versions compare as dates with an optional build number`() {
        assertTrue(YtDlpUpdater.isNewer("2026.12.20", "2026.12.6"))
        assertTrue(YtDlpUpdater.isNewer("2026.12.06.123456", "2026.12.06"))
        assertFalse(YtDlpUpdater.isNewer("2026.12.06", "2026.12.06"))
        assertFalse(YtDlpUpdater.isNewer("2026.09.30", "2026.10.01"))
    }

    @Test
    fun `the real release file's version can be read`() {
        // fetch.sh puts it here; the zip comes after a #! line
        val asset = File("src/main/assets/yt-dlp")
        assumeTrue(asset.exists(), "run fetch.sh first")
        assertEquals("2026.12.06", YtDlpUpdater.versionOf(asset))
    }

    // a signature shaped like the ones yt-dlp publishes, as in core's VerifyTest
    private fun signDetached(data: ByteArray, key: PrivateKey): ByteArray {
        fun u32(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        val fingerprintBytes = ByteArray(20) { fingerprint.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val hashed = byteArrayOf(5, 2) + u32(1_700_000_000) + byteArrayOf(22, 33, 4) + fingerprintBytes
        val head = byteArrayOf(4, 0, 1, 10, 0, hashed.size.toByte()) + hashed
        val trailer = byteArrayOf(4, 0xff.toByte()) + u32(head.size.toLong())
        val signer = Signature.getInstance("SHA512withRSA")
        signer.initSign(key)
        signer.update(data + head + trailer)
        var raw = signer.sign()
        while (raw[0].toInt() == 0) raw = raw.copyOfRange(1, raw.size)
        val bits = (raw.size - 1) * 8 + (32 - Integer.numberOfLeadingZeros(raw[0].toInt() and 0xff))
        val body = head + byteArrayOf(0, 0, 0, 0, (bits shr 8).toByte(), bits.toByte()) + raw
        return byteArrayOf(0x89.toByte(), (body.size shr 8).toByte(), body.size.toByte()) + body
    }
}
