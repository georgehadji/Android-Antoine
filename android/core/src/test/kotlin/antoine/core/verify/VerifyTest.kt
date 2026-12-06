package antoine.core.verify

import antoine.core.Fixtures
import antoine.core.num
import antoine.core.str
import antoine.core.strOrNull
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class VerifyTest {
    private val spec = Fixtures.json("signature.json")
    private val sums = Fixtures.bytes(spec.str("data"))
    private val sig = Fixtures.bytes(spec.str("signature"))

    /** A copy with one bit changed; a negative place counts from the end. */
    private fun flip(bytes: ByteArray, at: Int): ByteArray {
        val copy = bytes.copyOf()
        val index = if (at < 0) copy.size + at else at
        copy[index] = (copy[index].toInt() xor 1).toByte()
        return copy
    }

    private fun hexToBytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun `the trusted key constant is yt-dlp's signing key`() {
        assertEquals(spec.str("fingerprint"), fingerprintOf(YT_DLP_KEY))
        assertEquals(spec.str("fingerprint"), TRUSTED_KEYS[0].fingerprint)
    }

    @TestFactory
    fun `the real release signature, and every way to break it`() = (spec["cases"] as JsonArray).map { it as JsonObject }.map { c ->
        dynamicTest(c.str("name")) {
            val data = c.num("flipData")?.let { flip(sums, it.toInt()) } ?: sums
            var signature = c.strOrNull("signatureHex")?.let(::hexToBytes) ?: sig
            c.num("signatureLength")?.toInt()?.let { n -> signature = if (n < 0) signature.copyOf(signature.size + n) else signature.copyOf(n) }
            c.num("flipSignature")?.let { signature = flip(signature, it.toInt()) }
            val trusted = if ((c["trusted"] as? JsonPrimitive)?.boolean == false) emptyList() else TRUSTED_KEYS
            assertEquals((c["valid"] as JsonPrimitive).boolean, verifyDetachedSignature(data, signature, trusted))
        }
    }

    // a signature made by a generated key, shaped like the ones yt-dlp publishes
    private fun signDetached(data: ByteArray, key: PrivateKey, fingerprint: String, hash: Int = 10): ByteArray {
        fun u32(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        val hashed = byteArrayOf(5, 2) + u32(1_700_000_000) + byteArrayOf(22, 33, 4) + hexToBytes(fingerprint)
        val head = byteArrayOf(4, 0, 1, hash.toByte(), 0, hashed.size.toByte()) + hashed
        val trailer = byteArrayOf(4, 0xff.toByte()) + u32(head.size.toLong())
        val signer = Signature.getInstance(if (hash == 8) "SHA256withRSA" else "SHA512withRSA")
        signer.initSign(key)
        signer.update(data + head + trailer)
        var raw = signer.sign()
        while (raw[0].toInt() == 0) raw = raw.copyOfRange(1, raw.size) // an MPI has no leading zero bytes
        val bits = (raw.size - 1) * 8 + (32 - Integer.numberOfLeadingZeros(raw[0].toInt() and 0xff))
        val body = head + byteArrayOf(0, 0, 0, 0, (bits shr 8).toByte(), bits.toByte()) + raw // no unhashed area, left-16 unchecked
        return byteArrayOf(0x89.toByte(), (body.size shr 8).toByte(), body.size.toByte()) + body
    }

    @Test
    fun `a signature made by a generated key verifies with SHA-256 and SHA-512 and fails for another key`() {
        val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val pair = generator.generateKeyPair()
        val fingerprint = "ab".repeat(20)
        val trusted = listOf(TrustedKey(fingerprint, pair.public as RSAPublicKey))
        val data = "hello".toByteArray()
        for (hash in listOf(8, 10)) {
            assertEquals(true, verifyDetachedSignature(data, signDetached(data, pair.private, fingerprint, hash), trusted), "hash $hash")
        }
        val other = generator.generateKeyPair().private
        assertEquals(false, verifyDetachedSignature(data, signDetached(data, other, fingerprint), trusted))
        // names another signer
        assertEquals(false, verifyDetachedSignature(data, signDetached(data, pair.private, "cd".repeat(20)), trusted))
        // a hash the releases never use (SHA-1 is 2) is refused before any key is tried
        val sha1 = signDetached(data, pair.private, fingerprint).also { it[3 + 3] = 2 }
        assertEquals(false, verifyDetachedSignature(data, sha1, trusted))
    }

    @TestFactory
    fun `checksumFor`() = Fixtures.cases("checksums.json", "cases").map { c ->
        dynamicTest(c.str("name")) {
            assertEquals(c.strOrNull("hash"), checksumFor(c.str("sums"), c.str("asset")))
        }
    }
}
