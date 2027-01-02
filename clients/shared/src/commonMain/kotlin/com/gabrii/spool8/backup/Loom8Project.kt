package com.gabrii.spool8.backup

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/**
 * One project as a backup holds it: [parts] are its settings and its six parts of patterns, as the firmware saves them. What is
 * read from them is what the website reads (app/web/backup/parts.js; app/app.h's settings_t).
 */
class Loom8Project(val slot: Int, val parts: List<ByteArray>) {
    private val settings get() = parts[0]

    val bpm: Float get() = settings.u16(TEMPO) / 10f

    /** Null for one saved before the firmware counted them (0.15). */
    val scenes: Int? get() = settings.u8(SCENES).takeIf { it > 0 }

    val bytes: Int get() = parts.sumOf { it.size }

    /**
     * The same for the same project, wherever it is and however often it was saved: the CRC-32 of every part's length (two
     * bytes) and CRC-32, the settings' without the slot they are in and how many times they were saved.
     */
    val checksum: Long
        get() {
            val own = settings.copyOf()
            own[SLOT] = (own.u8(SLOT) and NOT_THE_SLOT).toByte()
            own.fill(0, SAVES, SAVES + 4)
            val sums = (listOf(own) + parts.drop(1)).map { le16(it.size) + le32(crc32(it)) }
            return crc32(sums.reduce(ByteArray::plus))
        }

    /**
     * The user samples that its tracks and kits play (their places, from 0), or null when another version saved it, which
     * isn't read here. Not the ones that only a step's lock picks.
     */
    val samples: List<Int>?
        get() {
            if (settings.u32(FORMAT) != READ_FORMAT) return null
            val raw = unpack(settings, LEAST_SETTINGS + 4, TRACKS_SIZE) ?: return null
            val used = mutableSetOf<Int>()
            for (track in 0 until TRACKS) {
                val at = track * TRACK_SIZE
                when (raw.u8(at)) {
                    SAMPLE, SLICE, TULLE -> used += raw.u8(at + 1)
                    DRUMS -> for (key in 0 until DRUM_KEYS) {
                        val k = at + DRUM_AT + key * DRUM_SIZE
                        if (raw.u8(k) % DRUM_MODELS == DRUM_SAMPLE) used += raw.u8(k + 1)
                    }
                }
            }
            return used.filter { it >= OWN_SAMPLES }.map { it - OWN_SAMPLES }.sorted()
        }

    companion object {
        /** The settings' first bytes, as they are. The tracks follow, packed. */
        internal const val LEAST_SETTINGS = 67

        private const val FORMAT = 4
        private const val TEMPO = 20
        private const val SLOT = 32
        private const val NOT_THE_SLOT = 0x0F
        private const val SAVES = 36
        private const val SCENES = 40

        private const val READ_FORMAT = 40L
        private const val TRACKS = 8
        private const val TRACK_SIZE = 396
        private const val TRACKS_SIZE = 5172
        private const val SAMPLE = 6
        private const val SLICE = 7
        private const val DRUMS = 8
        private const val TULLE = 11
        private const val DRUM_AT = 52
        private const val DRUM_SIZE = 20
        private const val DRUM_KEYS = 11
        private const val DRUM_MODELS = 30
        private const val DRUM_SAMPLE = 10
        private const val OWN_SAMPLES = 17

        /**
         * A project's settings for another slot. The SD edition notes the slot in them (app/app.h PROJ_TAG), and doesn't take a
         * project with another's in slot 1: it would open as an empty one. None (0) is taken in every slot.
         */
        internal fun settingsFor(settings: ByteArray, from: Int, to: Int): ByteArray {
            if (settings.size <= SLOT || (from == to && to != 0)) return settings
            return settings.copyOf().also { it[SLOT] = (it.u8(SLOT) and NOT_THE_SLOT).toByte() }
        }

        /** app/lz.c's unpacking: [size] bytes, or null when they aren't there. */
        private fun unpack(from: ByteArray, start: Int, size: Int): ByteArray? {
            val out = ByteArray(size)
            var i = start
            var at = 0
            while (at < size) {
                if (i >= from.size) return null
                val c = from.u8(i++)
                if (c < 0x80) {
                    val n = c + 1
                    if (i + n > from.size || at + n > size) return null
                    from.copyInto(out, at, i, i + n)
                    i += n
                    at += n
                } else {
                    if (i + 2 > from.size) return null
                    val n = (c and 0x7F) + 3
                    val back = from.u16(i) + 1
                    i += 2
                    if (back > at || at + n > size) return null
                    repeat(n) {
                        out[at] = out[at - back]
                        at++
                    }
                }
            }
            return out
        }
    }
}
