package com.gabrii.spool8.backup

import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/**
 * A standard edition's samples on the SD edition's card: each one a WAV file, and the tables that say which file each of the
 * projects' numbers plays, so they play the same ones (app/web/card_migrate.js).
 */
internal class BankToCard(private val card: CardFiles) {
    /** False when the card had samples in its tables already: those are kept, and the files are there to choose from. */
    suspend fun write(line: Fm1Line, bank: ByteArray, onProgress: (Float) -> Unit): Boolean {
        val own = samplesIn(bank)
        if (own.isEmpty()) return true
        card.makeFolder(line, FOLDER)
        val table = ByteArray(NUMBERS * RECORD)
        own.forEachIndexed { i, sample ->
            val path = "$FOLDER/${(i + 1).toString().padStart(2, '0')} ${fileName(sample.name)}.wav"
            val wav = sample.toWav()
            card.write(line, path, wav) { onProgress((i + it) / own.size) }
            path.encodeToByteArray().copyInto(table, i * RECORD)
            le32(wav.size.toLong()).copyInto(table, i * RECORD + PATH + 4)
            line.pause(0) // (a second of sound takes a while to unpack: the loop's other work first)
        }
        if (TABLES.any { isUsed(line, it) }) return false
        card.makeFolder(line, TABLE_FOLDER)
        for (name in TABLES) card.write(line, "$TABLE_FOLDER/$name", table) {}
        return true
    }

    private suspend fun isUsed(line: Fm1Line, name: String): Boolean {
        card.stat(line, "$TABLE_FOLDER/$name") ?: return false
        val table = card.read(line, "$TABLE_FOLDER/$name") {}
        return table.indices.step(RECORD).any { table[it] != 0.toByte() }
    }

    private class Sample(val name: String, val adpcm: ByteArray, val frames: Int, val rate: Int, val root: Int, val loop: LongRange?) {
        /** 16 bits, one channel, with its root and its loop in a `smpl` chunk. */
        fun toWav(): ByteArray {
            val smpl = 36 + if (loop != null) 24 else 0
            val out = ByteArray(36 + 8 + smpl + 8 + frames * 2)
            var at = 0
            fun put(bytes: ByteArray) {
                bytes.copyInto(out, at)
                at += bytes.size
            }
            fun put(text: String) = put(text.encodeToByteArray())
            fun put32(v: Int) = put(le32(v.toLong()))
            put("RIFF")
            put32(out.size - 8)
            put("WAVEfmt ")
            put32(16)
            put(le16(1) + le16(1))
            put32(rate)
            put32(rate * 2)
            put(le16(2) + le16(16))
            put("smpl")
            put32(smpl)
            val from = at
            at = from + 12
            put32(root)
            at = from + 28
            if (loop != null) {
                put32(1)
                at = from + 36 + 8
                put(le32(loop.first) + le32(loop.last))
            }
            at = from + smpl
            put("data")
            put32(frames * 2)
            unpackInto(out, at)
            return out
        }

        /** IMA ADPCM, as the firmware reads it (app/dsp/sample.c). */
        private fun unpackInto(out: ByteArray, from: Int) {
            var level = 0
            var index = 0
            for (i in 0 until frames) {
                val code = adpcm.u8(i shr 1) shr (4 * (i and 1)) and 15
                val step = STEPS[index]
                var d = step shr 3
                if (code and 4 != 0) d += step
                if (code and 2 != 0) d += step shr 1
                if (code and 1 != 0) d += step shr 2
                level = (if (code and 8 != 0) level - d else level + d).coerceIn(-32768, 32767)
                index = (index + MOVES[code and 7]).coerceIn(0, STEPS.lastIndex)
                out[from + 2 * i] = level.toByte()
                out[from + 2 * i + 1] = (level shr 8).toByte()
            }
        }
    }

    internal companion object {
        private const val FOLDER = "/samples/LOOM-8 bank"

        /** Where the SD edition keeps its own files. */
        const val CARD_FOLDER = "/FM1/FM-1_16"
        private const val TABLE_FOLDER = "$CARD_FOLDER/TAB"
        private val TABLES = listOf("CUR", "PROJ1", "PROJ2", "PROJ3")

        private const val NUMBERS = 32
        private const val RECORD = 256
        private const val PATH = 240

        private const val BANK_ENTRIES = 64
        private const val BANK_ENTRY = 40
        private const val NAME_LENGTH = 12

        /** LOOM-8's own sounds, which the SD edition has too, and wavetables, which it can't take from a file. */
        private const val NOT_TO_MOVE = 0x01 or 0x02
        private const val NO_ROOT = 60

        private val MOVES = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
        private val STEPS = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060,
            1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484,
            7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )

        /** The user's samples in [bank], in the order of their places. */
        private fun samplesIn(bank: ByteArray): List<Sample> = (0 until bank.u8(6)).map { BANK_ENTRIES + it * BANK_ENTRY }
            .filter { bank.u8(it + 33) and NOT_TO_MOVE == 0 }
            .take(NUMBERS)
            .map { at ->
                val name = (at until at + NAME_LENGTH).map { bank.u8(it) }.takeWhile { it != 0 }
                val start = bank.u32(at + 12).toInt()
                val frames = bank.u32(at + 20).toInt()
                val loop = bank.u32(at + 24) until bank.u32(at + 28)
                Sample(
                    name = name.joinToString("") { it.toChar().toString() },
                    adpcm = bank.copyOfRange(start, start + (frames + 1) / 2),
                    frames = frames,
                    rate = bank.u16(at + 36),
                    root = bank.u8(at + 32).takeIf { it != 0 } ?: NO_ROOT,
                    loop = loop.takeIf { !it.isEmpty() },
                )
            }

        /** [name] without what a card's file names can't have. */
        private fun fileName(name: String): String =
            name.map { if (it in "\\/:*?\"<>|" || it < ' ') '_' else it }.joinToString("").trim('.', ' ').ifEmpty { "sample" }
    }
}
