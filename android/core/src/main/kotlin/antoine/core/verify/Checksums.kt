package antoine.core.verify

private val SPACES = Regex("""\s+""")
private val SHA256_HEX = Regex("""^[0-9a-fA-F]{64}$""")

/** SHA-256 (lowercase) for `asset` from a release `SHA2-256SUMS` file (`<hex>  <name>` per line); null when it isn't listed. */
fun checksumFor(sums: String, asset: String): String? {
    for (line in sums.split('\n')) {
        val parts = line.trim().split(SPACES)
        val hash = parts[0]
        val name = parts.getOrNull(1)?.removePrefix("*")
        if (name == asset && SHA256_HEX.matches(hash)) return hash.lowercase()
    }
    return null
}
