package com.gabrii.spool8.link

/**
 * A message of the FM-1's update protocol, which its backups and the card's files use too: F0, then 7 bits a byte of 00 59,
 * the command, the body's length in three bytes, the body and its checksum, then F7 (felucca-bsp's chip/ota.c).
 */
class Fm1Frame(val cmd: Int, val body: ByteArray) {
    fun toSysEx(): ByteArray {
        val n = body.size
        val head = byteArrayOf(0x00, MAKER, cmd.toByte(), n.toByte(), (n shr 8).toByte(), (n shr 16).toByte())
        val packed = pack7(head + body + checksum(body))
        return byteArrayOf(0xF0.toByte()) + packed + 0xF7.toByte()
    }

    companion object {
        private const val MAKER: Byte = 0x59
        private const val AROUND = 7

        /** The most an FM-1 takes as a body: a longer message is dropped without an answer (base/web/fm1files.js). */
        const val MOST_TO_FM1 = 540

        /** Null for any other message, and for one that is damaged. */
        fun of(message: ByteArray): Fm1Frame? {
            if (message.size < 2 || message.first() != 0xF0.toByte() || message.last() != 0xF7.toByte()) return null
            val u = unpack7(message, 1, message.size - 1)
            if (u.size < AROUND || u[0] != 0.toByte() || u[1] != MAKER) return null
            val n = u.u8(3) or (u.u8(4) shl 8) or (u.u8(5) shl 16)
            if (u.size != AROUND + n) return null
            val body = u.copyOfRange(6, 6 + n)
            return if (checksum(body) == u[6 + n]) Fm1Frame(u.u8(2), body) else null
        }

        private fun checksum(body: ByteArray): Byte = body.fold(0) { sum, b -> sum + b }.inv().toByte()
    }
}

/** [bytes] as one row of bits, seven to a byte, the lowest first. */
fun pack7(bytes: ByteArray): ByteArray {
    val out = ByteArray((bytes.size * 8 + 6) / 7)
    var held = 0
    var bits = 0
    var n = 0
    for (b in bytes) {
        held = held or ((b.toInt() and 0xFF) shl bits)
        bits += 8
        while (bits >= 7) {
            out[n++] = (held and 0x7F).toByte()
            held = held ushr 7
            bits -= 7
        }
    }
    if (bits > 0) out[n] = (held and 0x7F).toByte()
    return out
}

/** The bits that don't fill a byte at the end are left out. */
fun unpack7(packed: ByteArray, from: Int = 0, to: Int = packed.size): ByteArray {
    val out = ByteArray((to - from) * 7 / 8)
    var held = 0
    var bits = 0
    var n = 0
    for (i in from until to) {
        held = held or ((packed[i].toInt() and 0x7F) shl bits)
        bits += 7
        if (bits >= 8) {
            out[n++] = held.toByte()
            held = held ushr 8
            bits -= 8
        }
    }
    return out
}
