package antoine.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class StreamsTest {
    private val data = ByteArray(20_000) { it.toByte() }

    @Test
    fun `it stops at the limit, across several reads`() {
        assertArrayEquals(data.copyOf(10_000), ByteArrayInputStream(data).readAtMost(10_000))
    }

    @Test
    fun `a shorter stream comes back whole`() {
        assertArrayEquals(data, ByteArrayInputStream(data).readAtMost(50_000))
    }

    @Test
    fun `short reads, like a network's, still fill up to the limit`() {
        val trickle = object : InputStream() {
            val inner = ByteArrayInputStream(data)
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, minOf(len, 7))
        }
        assertArrayEquals(data.copyOf(15_001), trickle.readAtMost(15_001))
    }
}
