package antoine.core.verify

import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** A key we trust: its OpenPGP v4 fingerprint (40 lowercase hex digits) and its RSA public key. */
class TrustedKey(val fingerprint: String, val key: RSAPublicKey)

/** An RSA key as published. The creation time is part of its fingerprint, so it is kept next to the numbers. */
class KeyMaterial(val created: Long, val n: String, val e: String) {
    /** n and e are base64url, as in a JWK. */
    fun publicKey(): RSAPublicKey {
        val decoder = Base64.getUrlDecoder()
        val spec = RSAPublicKeySpec(BigInteger(1, decoder.decode(n)), BigInteger(1, decoder.decode(e)))
        return KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
    }
}

/** v4 fingerprint: SHA-1 over the RSA public-key packet. Lets a test catch a mangled constant. */
fun fingerprintOf(material: KeyMaterial): String {
    fun mpi(base64url: String): ByteArray {
        val bytes = Base64.getUrlDecoder().decode(base64url)
        val bits = (bytes.size - 1) * 8 + (32 - Integer.numberOfLeadingZeros(bytes[0].toInt() and 0xff))
        return byteArrayOf((bits shr 8).toByte(), bits.toByte()) + bytes
    }
    val created = material.created
    val time = byteArrayOf((created shr 24).toByte(), (created shr 16).toByte(), (created shr 8).toByte(), created.toByte())
    val body = byteArrayOf(4) + time + byteArrayOf(1) + mpi(material.n) + mpi(material.e)
    val sha1 = MessageDigest.getInstance("SHA-1")
    sha1.update(byteArrayOf(0x99.toByte(), (body.size shr 8).toByte(), body.size.toByte()))
    return sha1.digest(body).toHex()
}

// yt-dlp's release signing key (https://github.com/yt-dlp/yt-dlp/blob/master/public.key)
@Suppress("MaxLineLength") // the key is one unbroken base64url string
val YT_DLP_KEY = KeyMaterial(
    created = 1677455406,
    n = "9Kxfc4xjwLdLYZbeQtXm83HAFV-zW9b_nqkI5PlhGXUxE1QoN1gDOZ4AK5R3Zv32as1IDvqQGKwetBinoO331A3_ktFxShGXXkS2HgGqqioUom1WpQ47zgTs7bt1utOxyxE0AKgO8Ez7iLdlqpqS-tDSHMq9uy8apoHTd5jb2doizvmz9Jykfwvj4BPR-MrcsA2tdszMej5mQp1Tjjrul2RBZnVMcXUPXxQ6nfS3ASmNiwznEmKNbGmNGFomVh7c1aGbtZDs450uRY6v8gRySyJgx-6TcR5u7Pz52rq6ZkBbQxa7pLftpYQ56SlJhq_yP9yB6h_1_vZz6EuLoqkOR6W5QfASvuFn6WohIO-S577jj32SDymMl2v9AO0KIzMIDqw_PKM0_lQpCpJCfoo12e4BzY5nAWlHSiu3wyBDmCOty8nOkFpBkE4oBX30lF1hwwjvWlzYT93o6hVoBjLQlLK25HCZFrlmO6uQEcv9OR20jNyuA1PXqrZ8ZoldVkPJ17iPSYCUEb4eT05J8uS7cas3Jqr1jvU4xwW67NeATxDvX3F8Si_whQW81w0r7wIAK3aqpTKJ3EP8onE5Xy-qsyfBChYqlteEDE3QJ-krrmU6HVwk4iJ8KE-1o47hTyinb3x9Rj-G56nc058y8QkgyBLX8nz7CF_vRiOyZJP82Y0",
    e = "AQAB",
)

/** The keys a release signature may come from. A list so a new Antoine release can trust the next key before yt-dlp switches to it. */
val TRUSTED_KEYS: List<TrustedKey> = listOf(TrustedKey(fingerprintOf(YT_DLP_KEY), YT_DLP_KEY.publicKey()))

private const val HASH_SHA256 = 8
private const val HASH_SHA512 = 10
private const val FINGERPRINT_SUBPACKET = 33

/**
 * Check an OpenPGP v4 detached signature (RFC 4880 §5.2) made by one of `keys` over `data`.
 * Only what yt-dlp's releases use is accepted: RSA, SHA-256 or SHA-512, a binary-document signature,
 * and the signer named in the *hashed* issuer-fingerprint subpacket. Never throws on bad input.
 */
fun verifyDetachedSignature(data: ByteArray, sig: ByteArray, keys: List<TrustedKey>): Boolean =
    try {
        check(data, sig, keys)
    } catch (_: Exception) {
        false // a read past the end, or a key that rejects the signature
    }

private fun check(data: ByteArray, sig: ByteArray, keys: List<TrustedKey>): Boolean {
    val packet = readPacket(sig) ?: return false
    val version = packet.u8(0)
    val type = packet.u8(1)
    val algorithm = packet.u8(2)
    val hashName = when (packet.u8(3)) {
        HASH_SHA256 -> "SHA256withRSA"
        HASH_SHA512 -> "SHA512withRSA"
        else -> return false
    }
    if (version != 4 || type != 0x00 || algorithm != 1) return false

    val hashedEnd = 6 + packet.u16(4)
    val issuer = findIssuer(packet.copyOfRange(6, hashedEnd))
    val trusted = keys.firstOrNull { it.fingerprint == issuer } ?: return false

    val unhashedEnd = hashedEnd + 2 + packet.u16(hashedEnd)
    val bits = packet.u16(unhashedEnd + 2)
    val mpi = packet.copyOfRange(unhashedEnd + 4, packet.size)
    if (mpi.size != (bits + 7) shr 3) return false

    val trailer = byteArrayOf(4, 0xff.toByte()) + hashedEnd.toBigEndianInt()
    val message = data + packet.copyOfRange(0, hashedEnd) + trailer

    // an MPI drops leading zero bytes; the signature check wants exactly the modulus length
    val size = (trusted.key.modulus.bitLength() + 7) / 8
    if (mpi.size > size) return false
    val signature = ByteArray(size - mpi.size) + mpi
    return Signature.getInstance(hashName).run {
        initVerify(trusted.key)
        update(message)
        verify(signature)
    }
}

/** The body of the one signature packet in `sig`, or null for anything else. */
private fun readPacket(sig: ByteArray): ByteArray? {
    val tag = sig.u8(0)
    if (tag and 0x80 == 0) return null
    var at = 1
    val length: Long
    if (tag and 0x40 != 0) {
        if ((tag and 0x3f) != 2) return null
        val first = sig.u8(at++)
        length = when {
            first < 192 -> first.toLong()
            first < 224 -> (((first - 192) shl 8) + sig.u8(at++) + 192).toLong()
            first == 255 -> sig.u32(at).also { at += 4 }
            else -> return null // partial lengths
        }
    } else {
        if (((tag shr 2) and 0x0f) != 2) return null
        val lengthType = tag and 3
        if (lengthType == 3) return null // indefinite length
        val width = 1 shl lengthType
        var value = 0L
        repeat(width) { value = (value shl 8) or sig.u8(at + it).toLong() }
        length = value
        at += width
    }
    return if (at + length == sig.size.toLong()) sig.copyOfRange(at, sig.size) else null
}

/** The signer's fingerprint from a subpacket area, as lowercase hex. */
private fun findIssuer(area: ByteArray): String? {
    var at = 0
    while (at < area.size) {
        var length: Long = area.u8(at++).toLong()
        if (length >= 255) {
            length = area.u32(at)
            at += 4
        } else if (length >= 192) {
            length = ((length - 192) shl 8) + area.u8(at++) + 192
        }
        val end = at + length
        if (end > area.size || length == 0L) return null
        if ((area.u8(at) and 0x7f) == FINGERPRINT_SUBPACKET && area.u8(at + 1) == 4 && length == 22L) {
            return area.copyOfRange(at + 2, end.toInt()).toHex()
        }
        at = end.toInt()
    }
    return null
}

// reads past the end throw; verifyDetachedSignature turns that into false
private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xff

private fun ByteArray.u16(at: Int) = (u8(at) shl 8) or u8(at + 1)

private fun ByteArray.u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

private fun Int.toBigEndianInt() = byteArrayOf((this shr 24).toByte(), (this shr 16).toByte(), (this shr 8).toByte(), toByte())

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
