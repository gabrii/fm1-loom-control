package com.gabrii.spool8.link

// Numbers as the FM-1 keeps them, the lowest byte first, and the sums that files and messages are checked with.

fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF
fun ByteArray.u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
fun ByteArray.u32(at: Int): Long = (u16(at).toLong() or (u16(at + 2).toLong() shl 16))

fun le16(v: Int): ByteArray = byteArrayOf(v.toByte(), (v shr 8).toByte())
fun le32(v: Long): ByteArray = ByteArray(4) { (v shr (8 * it)).toByte() }

/** zlib's CRC-32. */
fun crc32(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Long {
    var c = -1
    for (i in from until to) c = CRC_TABLE[(c xor bytes[i].toInt()) and 0xFF] xor (c ushr 8)
    return c.inv().toLong() and 0xFFFFFFFFL
}

private val CRC_TABLE = IntArray(256) { n ->
    (0 until 8).fold(n) { c, _ -> if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
}

/** In small letters, as the release list and the library have it. */
fun sha256Hex(bytes: ByteArray): String =
    sha256(bytes).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** FIPS 180-4, here because a browser's own needs the page to wait for it, and no platform shares one. */
fun sha256(bytes: ByteArray): ByteArray {
    val h = intArrayOf(
        0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(), 0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
    )
    val w = IntArray(64)
    val blocks = (bytes.size + 9 + 63) / 64
    val end = ByteArray(if (bytes.size % 64 < 56) 64 else 128)
    val whole = bytes.size / 64 * 64
    bytes.copyInto(end, 0, whole)
    end[bytes.size - whole] = 0x80.toByte()
    val bits = bytes.size.toLong() * 8
    for (i in 0 until 8) end[end.size - 1 - i] = (bits shr (8 * i)).toByte()
    for (block in 0 until blocks) {
        val from = if (block * 64 < whole) bytes else end
        val at = if (block * 64 < whole) block * 64 else block * 64 - whole
        for (i in 0 until 16) {
            val o = at + i * 4
            w[i] = (from.u8(o) shl 24) or (from.u8(o + 1) shl 16) or (from.u8(o + 2) shl 8) or from.u8(o + 3)
        }
        for (i in 16 until 64) {
            val a = w[i - 15]
            val b = w[i - 2]
            w[i] = w[i - 16] + (a.rotateRight(7) xor a.rotateRight(18) xor (a ushr 3)) +
                w[i - 7] + (b.rotateRight(17) xor b.rotateRight(19) xor (b ushr 10))
        }
        val s = h.copyOf()
        for (i in 0 until 64) {
            val e = s[4]
            val a = s[0]
            val t1 = s[7] + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) +
                ((e and s[5]) xor (e.inv() and s[6])) + SHA_K[i] + w[i]
            val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) +
                ((a and s[1]) xor (a and s[2]) xor (s[1] and s[2]))
            s.copyInto(s, 1, 0, 7)
            s[4] += t1
            s[0] = t1 + t2
        }
        for (i in 0 until 8) h[i] += s[i]
    }
    return ByteArray(32) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
}

private val SHA_K: IntArray = (
    "428a2f98 71374491 b5c0fbcf e9b5dba5 3956c25b 59f111f1 923f82a4 ab1c5ed5 d807aa98 12835b01 243185be 550c7dc3 72be5d74 " +
        "80deb1fe 9bdc06a7 c19bf174 e49b69c1 efbe4786 0fc19dc6 240ca1cc 2de92c6f 4a7484aa 5cb0a9dc 76f988da 983e5152 a831c66d " +
        "b00327c8 bf597fc7 c6e00bf3 d5a79147 06ca6351 14292967 27b70a85 2e1b2138 4d2c6dfc 53380d13 650a7354 766a0abb 81c2c92e " +
        "92722c85 a2bfe8a1 a81a664b c24b8b70 c76c51a3 d192e819 d6990624 f40e3585 106aa070 19a4c116 1e376c08 2748774c 34b0bcb5 " +
        "391c0cb3 4ed8aa4a 5b9cca4f 682e6ff3 748f82ee 78a5636f 84c87814 8cc70208 90befffa a4506ceb bef9a3f7 c67178f2"
    ).split(" ").map { it.toLong(16).toInt() }.toIntArray()
