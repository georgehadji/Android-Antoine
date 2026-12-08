package antoine.ytdlp

import antoine.core.verify.TRUSTED_KEYS
import antoine.core.verify.TrustedKey
import antoine.core.verify.checksumFor
import antoine.core.verify.verifyDetachedSignature
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps a newer yt-dlp next to the bundled one (docs/ANDROID-PLAN.md §3.3, a port of the desktop's provision.ts).
 * At most once a day it fetches the latest release's SHA2-256SUMS and its signature, checks the signature against
 * yt-dlp's key, and downloads the release only when its hash differs from the copy in use.
 *
 * Each version gets its own file in [dir], and a file is never replaced: Python's zipimport reads the zip again by
 * its path whenever a module loads, so a file swapped under a running process would break its next import. The
 * newest download loads at the next process start ([newest]).
 */
class YtDlpUpdater(
    private val dir: File,
    private val base: String = RELEASE_BASE,
    private val keys: List<TrustedKey> = TRUSTED_KEYS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * Checks for a new release when the last check is a day old, and downloads it. Returns the new file, or null
     * when there was nothing to do. Blocking: call it off the main thread. Throws IOException or
     * IllegalStateException when the network, the signature or the hash fails; the next try is a day later.
     */
    fun updateIfDue(current: File): File? {
        val stamp = File(dir, "checked")
        if (stamp.exists() && now() - stamp.lastModified() < DAY) return null
        dir.mkdirs()
        // before the fetch: offline or refused, the next try is tomorrow, not every start
        stamp.writeText("")
        stamp.setLastModified(now())

        val sums = fetch(SUMS)
        val signature = fetch("$SUMS.sig")
        check(verifyDetachedSignature(sums, signature, keys)) { "yt-dlp's release signature didn't check out" }
        val expected = checkNotNull(checksumFor(sums.decodeToString(), ASSET)) { "yt-dlp's release does not list $ASSET" }
        // an up-to-date copy costs two small files, not 3 MB
        if (sha256(current) == expected) return null

        val temp = File(dir, "download.tmp")
        try {
            download(temp, expected)
            val version = checkNotNull(versionOf(temp)) { "the downloaded yt-dlp has no version" }
            val file = File(dir, "$PREFIX$version.zip")
            // already here from an earlier day, waiting for the next start: never replace it
            if (!file.exists()) Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return file
        } finally {
            temp.delete()
        }
    }

    /**
     * At process start, before Python imports yt-dlp: the newest download if it is newer than [bundled], else null.
     * Every other download is deleted: older ones, ones an app update made older than the bundled copy, and ones
     * with no readable version.
     */
    fun newest(bundled: File): File? {
        val bundledVersion = versionOf(bundled)
        val downloads = dir.listFiles { file -> file.name.startsWith(PREFIX) && file.name.endsWith(".zip") }.orEmpty()
            .map { it to versionOf(it) }
        val best = downloads
            .filter { (_, version) -> version != null && (bundledVersion == null || isNewer(version, bundledVersion)) }
            .maxWithOrNull { a, b -> if (isNewer(a.second!!, b.second!!)) 1 else if (isNewer(b.second!!, a.second!!)) -1 else 0 }
            ?.first
        downloads.forEach { (file, _) -> if (file != best) file.delete() }
        return best
    }

    /** A download that failed the smoke check: gone, so the bundled copy loads from now on. */
    fun discard(file: File) {
        file.delete()
    }

    private fun open(name: String): HttpURLConnection {
        // HttpURLConnection follows a redirect only to the same scheme: an https link stays https
        val connection = URL("$base/$name").openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT
        connection.readTimeout = TIMEOUT
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            throw IOException("yt-dlp's $name: HTTP ${connection.responseCode}")
        }
        return connection
    }

    private fun fetch(name: String): ByteArray {
        val connection = open(name)
        try {
            return connection.inputStream.use { it.readAtMost(SMALL, name) }
        } finally {
            connection.disconnect()
        }
    }

    private fun download(to: File, expected: String) {
        val connection = open(ASSET)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            connection.inputStream.use { input ->
                to.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        if (size > LARGE) throw IOException("yt-dlp's $ASSET is over $LARGE bytes")
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    // the file is moved into place next: a power cut must not leave it empty
                    output.fd.sync()
                }
            }
            check(digest.digest().toHex() == expected) { "the downloaded yt-dlp failed its checksum check" }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val RELEASE_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download"
        private const val ASSET = "yt-dlp"
        private const val SUMS = "SHA2-256SUMS"
        private const val PREFIX = "yt-dlp-"
        private val DAY = 1.days.inWholeMilliseconds
        private val TIMEOUT = 60.seconds.inWholeMilliseconds.toInt()
        private const val SMALL = 1 shl 20
        private const val LARGE = 64L shl 20
        private val VERSION = Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")

        /** The version inside a yt-dlp release file (a zip after a `#!` line), or null when it can't be read. */
        fun versionOf(file: File): String? = try {
            ZipFile(file).use { zip ->
                zip.getEntry("yt_dlp/version.py")?.let { entry -> zip.getInputStream(entry).use { it.readBytes().decodeToString() } }
            }?.let { VERSION.find(it)?.groupValues?.get(1) }
        } catch (e: IOException) {
            null
        }

        /** yt-dlp versions are dates, with a build number on nightlies: 2026.12.06, 2026.12.06.123456. */
        fun isNewer(a: String, b: String): Boolean {
            val x = a.split('.').map { it.toLongOrNull() ?: 0 }
            val y = b.split('.').map { it.toLongOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val diff = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
                if (diff != 0) return diff > 0
            }
            return false
        }

        private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").run {
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    update(buffer, 0, read)
                }
            }
            digest().toHex()
        }

        private fun InputStream.readAtMost(limit: Int, name: String): ByteArray {
            val bytes = readNBytes(limit + 1)
            if (bytes.size > limit) throw IOException("yt-dlp's $name is over $limit bytes")
            return bytes
        }

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
