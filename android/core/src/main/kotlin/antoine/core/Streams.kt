package antoine.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Up to [limit] bytes, or fewer at the end of the stream. InputStream.readNBytes does this on the JVM, but Android
 * only has it from API 33, and the app runs on 29.
 */
fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/** The SHA-256 of what is left in the stream, in lowercase hex. */
fun sha256(input: InputStream): String = MessageDigest.getInstance("SHA-256").run {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        update(buffer, 0, n)
    }
    digest().joinToString("") { "%02x".format(it) }
}
