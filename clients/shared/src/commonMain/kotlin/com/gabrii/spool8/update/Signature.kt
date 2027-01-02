package com.gabrii.spool8.update

import kotlin.io.encoding.Base64

/**
 * The public halves of the keys that sign the list of releases (P-256). A list counts when one of them fits one of its
 * signatures, so a key is replaced by having both here until every app in use knows the new one. `tools/release_key.py public`
 * gives each one's line, and reads them here; tools/release_key.py says how a key is made, kept and replaced.
 *
 * With none the app takes a list that isn't signed: nothing but the site's https says then that it's ours. Once the site's list
 * is signed, tools/release_key.py lets no app be published without its key.
 */
val RELEASE_KEYS: List<String> = listOf(
)

/** Whether one of [keys] made one of [signatures] over exactly these [bytes]. Both are as in the files: base64. */
internal suspend fun isSigned(bytes: ByteArray, signatures: List<String>, keys: List<String>): Boolean {
    for (key in keys) {
        val publicKey = decoded(key)?.takeIf(::isP256) ?: continue
        for (signature in signatures.take(MOST_SIGNATURES)) {
            val raw = decoded(signature)?.let(::rawSignature) ?: continue
            if (fits(publicKey, raw, bytes)) return true
        }
    }
    return false
}

/**
 * The platform's own check of one signature: ECDSA on P-256 with SHA-256. [key] is an X.509 public key whose last
 * [POINT_BYTES] are its point, [signature] its two numbers.
 */
internal expect suspend fun fits(key: ByteArray, signature: RawSignature, bytes: ByteArray): Boolean

/** A signature's two numbers, [NUMBER_BYTES] each, the highest byte first. */
internal class RawSignature(val numbers: ByteArray) {
    /** As an ASN.1 sequence of two integers, which is how the files, Android and iOS have it. */
    fun der(): ByteArray {
        val both = integer(0) + integer(NUMBER_BYTES)
        return byteArrayOf(0x30, both.size.toByte()) + both
    }

    private fun integer(at: Int): ByteArray {
        val digits = numbers.copyOfRange(at, at + NUMBER_BYTES).dropWhile { it == 0.toByte() }.toByteArray()
        val positive = if (digits.isEmpty() || digits[0] < 0) byteArrayOf(0) + digits else digits
        return byteArrayOf(0x02, positive.size.toByte()) + positive
    }
}

/** Null when [der] is anything but the one way to write a signature. */
internal fun rawSignature(der: ByteArray): RawSignature? {
    val numbers = ByteArray(2 * NUMBER_BYTES)
    var at = 2
    for (end in listOf(NUMBER_BYTES, 2 * NUMBER_BYTES)) {
        val size = der.getOrNull(at + 1)?.toInt() ?: return null
        if (size !in 1..NUMBER_BYTES + 1 || at + 2 + size > der.size) return null
        val digits = der.copyOfRange(at + 2, at + 2 + size).let { if (size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, size) else it }
        if (digits.size > NUMBER_BYTES) return null
        digits.copyInto(numbers, end - digits.size)
        at += 2 + size
    }
    return RawSignature(numbers).takeIf { it.der().contentEquals(der) }
}

private fun isP256(key: ByteArray): Boolean =
    key.size == P256_HEAD.size + POINT_BYTES && key.copyOf(P256_HEAD.size).contentEquals(P256_HEAD)

private fun decoded(text: String): ByteArray? = runCatching { Base64.decode(text) }.getOrNull()

/** What an X.509 public key on P-256 begins with, before its point. */
private val P256_HEAD = Base64.decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgA=").copyOf(26)

internal const val POINT_BYTES = 65
internal const val NUMBER_BYTES = 32

/** (one of each key in use, over this list and the one before) */
private const val MOST_SIGNATURES = 8
