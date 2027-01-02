package com.gabrii.spool8.samples

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/**
 * As much of a stored project as says what it plays from outside itself: the tracks' settings and the steps' own (app/project.c),
 * read as the firmware reads every format it still loads, 10 (0.5-beta) to 40.
 */
internal class StoredProject private constructor(private val tracks: List<ByteArray>, private val lanes: List<Lane>) {
    /** A setting's own values for up to 64 steps of one of a track's patterns. */
    private class Lane(val track: Int, val setting: Int, val values: List<Int>)

    /**
     * What plays. With [withIdle] what the firmware keeps loaded besides: the samples on the keys of a kit that a track had
     * before it was given another engine (lcard.c app_card_used).
     */
    fun sounds(withIdle: Boolean = false): ProjectSounds {
        val samples = mutableSetOf<Int>()
        val wavetables = mutableSetOf<Int>()
        val instruments = mutableSetOf<Int>()
        val cymbals = mutableSetOf<Int>()
        tracks.forEachIndexed { t, track ->
            val own = lanes.filter { it.track == t }
            // (a step's value past the knob's range plays the last one)
            fun picked(setting: Int, most: Int) =
                listOf(track.u8(setting)) + own.filter { it.setting == setting }.flatMap { it.values }.map { minOf(it, most) }
            when (track.u8(ENGINE)) {
                in SAMPLE_ENGINES -> samples += picked(FIRST_KNOB, LAST_SAMPLE)
                JACQUARD -> wavetables += picked(FIRST_KNOB, LAST_TABLE).map { it - BUILT_IN_TABLES + 1 }.filter { it > 0 }
                MULTI -> instruments += picked(FIRST_KNOB, INSTRUMENTS).filter { it > 0 }
            }
            val isKit = track.u8(ENGINE) == DRUMLINE
            if (isKit || withIdle) {
                for (key in 0 until KEYS) {
                    val model = track.u8(KIT + key * KEY)
                    if (model == SAMPLE_MODEL) samples += picked(KIT + key * KEY + 1, LAST_SAMPLE)
                    if (isKit) CYMBAL_OF[model]?.let { cymbals += it }
                }
            }
        }
        return ProjectSounds(
            samples = samples.filter { it >= OWN }.map { it - OWN + 1 }.toSet(),
            own = samples.filter { it < OWN }.toSet(),
            wavetables = wavetables,
            instruments = instruments,
            cymbals = cymbals,
        )
    }

    companion object {
        private const val MAGIC = 0x384D4F4CL // "LOM8"
        private const val OLDEST = 10L
        private const val NEWEST = 40L

        private const val TRACKS = 8
        private const val ALL_TRACKS = 13

        /** What a track has after its settings: its name, and four bytes. */
        private const val TRACK_END = 16

        // A track's settings by their number (app/dsp/synth.h TP_*). New ones went to the end, so these never moved.
        private const val ENGINE = 0
        private const val FIRST_KNOB = 1
        private const val KIT = 52
        private const val KEY = 20
        private const val KEYS = 11
        private const val SETTINGS = 380

        /** A project's settings before format 15, as they were: its tracks weren't packed yet. */
        private const val UNPACKED = 3804

        private const val JACQUARD = 2
        private const val SAMPLE = 6
        private const val SLICE = 7
        private const val DRUMLINE = 8
        private const val TULLE = 11
        private const val MULTI = 14
        private const val ENGINES = 15
        private val SAMPLE_ENGINES = listOf(SAMPLE, SLICE, TULLE)

        /** What the first knob goes to when it is out of its range (synth.c EG_DEF). */
        private val FIRST_KNOB_DEFAULT = mapOf(SAMPLE to 5, SLICE to 12, TULLE to 16)

        private const val SAMPLE_MODEL = 10
        private const val MODELS = 30
        private val CYMBAL_OF = mapOf(26 to 0, 27 to 0, 28 to 1, 29 to 2)

        /** LOOM-8's own samples come first on a sample knob, then the user's 32. */
        private const val OWN = 17
        private const val LAST_SAMPLE = OWN + BankHeader.PLACES - 1
        private const val BUILT_IN_TABLES = 9
        private const val LAST_TABLE = BUILT_IN_TABLES + 16 - 1
        private const val INSTRUMENTS = 8

        private const val PATTERNS = 2L
        private const val PATTERN_PARTS = 6
        private const val LANES = 96
        private const val LANE = 70
        private const val NONE = 0xFF

        /** The patterns' length as each format had it, and where the lanes are in them: 40, 32 to 39, then the older ones. */
        private val LANES_AT = mapOf(
            71948 to 63968, 71940 to 63968,
            71620 to 63648, 71572 to 63648, 71332 to 63648, 71140 to 63648, 70788 to 63648,
        )

        fun of(parts: List<ByteArray>): StoredProject? {
            val tracks = tracksOf(parts.firstOrNull() ?: return null) ?: return null
            return StoredProject(tracks, lanesOf(parts.drop(1).take(PATTERN_PARTS)))
        }

        private fun tracksOf(p: ByteArray): List<ByteArray>? {
            if (p.size < 71 || p.u32(0) != MAGIC || p.u32(4) !in OLDEST..NEWEST) return null
            val format = p.u32(4).toInt()
            val head = if (format >= 31) 67 else if (format >= 30) 63 else 58
            val settings = when {
                format >= 39 -> SETTINGS
                format >= 36 -> 358
                format >= 28 -> 344
                format >= 26 -> 334
                format >= 25 -> 329
                format >= 24 -> 328
                format >= 23 -> 324
                format >= 22 -> 320
                format >= 19 -> 318
                format >= 16 -> 317
                format >= 15 -> 316
                else -> 272
            }
            val track = settings + TRACK_END
            val all = if (format >= 15) {
                val length = p.u32(head)
                if (length > p.size - head - 4) return null
                val mutes = if (format >= 34) 24 else 0
                unpacked(p, head + 4, length.toInt(), ALL_TRACKS * track + mutes) ?: return null
            } else {
                if (p.size != UNPACKED) return null
                p.copyOfRange(head, p.size)
            }
            if (p.u16(20) !in 400..3000 || p.u8(30) >= 32) return null
            return List(TRACKS) { t ->
                all.copyOfRange(t * track, t * track + settings).also {
                    if (it.u8(ENGINE) >= ENGINES) return null
                    cleaned(it, format)
                }
            }
        }

        /** What the firmware changes as it loads (project.c keys_fix, settings_valid), as far as it changes what plays. */
        private fun cleaned(track: ByteArray, format: Int) {
            for (key in 0 until KEYS) {
                val at = KIT + key * KEY
                // (before 17 the numbers after the sample model were development builds' own: each becomes a built-in model)
                if (track.u8(at) > SAMPLE_MODEL && format < 17 || track.u8(at) >= MODELS) track[at] = 0
                if (track.u8(at) == SAMPLE_MODEL && track.u8(at + 1) > LAST_SAMPLE) track[at + 1] = 0
            }
            val most = when (track.u8(ENGINE)) {
                in SAMPLE_ENGINES -> LAST_SAMPLE
                JACQUARD -> LAST_TABLE
                MULTI -> INSTRUMENTS
                else -> return
            }
            if (track.u8(FIRST_KNOB) > most) track[FIRST_KNOB] = (FIRST_KNOB_DEFAULT[track.u8(ENGINE)] ?: 0).toByte()
        }

        /** None when the patterns aren't whole: the firmware starts such a project with empty ones. */
        private fun lanesOf(parts: List<ByteArray>): List<Lane> {
            val first = parts.firstOrNull() ?: return emptyList()
            if (first.size < 16 || first.u32(0) != PATTERNS) return emptyList()
            val length = first.u32(4).toInt()
            val at = LANES_AT[length] ?: return emptyList()
            // (each part after the first says that it is one, then goes on)
            val packed = parts.drop(1).takeWhile { it.size >= 4 && it.u32(0) == PATTERNS }
                .fold(first.copyOfRange(16, first.size)) { all, part -> all + part.copyOfRange(4, part.size) }
            if (first.u32(12) > packed.size) return emptyList()
            val raw = unpacked(packed, 0, first.u32(12).toInt(), length) ?: return emptyList()
            if (crc32(raw) != first.u32(8)) return emptyList()
            return (0 until LANES).map { at + it * LANE }
                .filter { raw.u8(it) != 0 && raw.u8(it + 2) < TRACKS && raw.u8(it + 3) < 8 && raw.u16(it + 4) < SETTINGS }
                .map { l -> Lane(raw.u8(l + 2), raw.u16(l + 4), (l + 6 until l + LANE).map(raw::u8).filter { it != NONE }) }
        }

        /** app/lz.c: [count] bytes, or null when it doesn't come to that. */
        private fun unpacked(from: ByteArray, start: Int, length: Int, count: Int): ByteArray? {
            val out = ByteArray(count)
            val end = start + length
            var i = start
            var n = 0
            while (n < count) {
                if (i >= end) return null
                val c = from.u8(i++)
                if (c < 0x80) {
                    if (i + c + 1 > end || n + c + 1 > count) return null
                    from.copyInto(out, n, i, i + c + 1)
                    i += c + 1
                    n += c + 1
                } else {
                    if (i + 2 > end) return null
                    val back = from.u16(i) + 1
                    val run = (c and 0x7F) + 3
                    i += 2
                    if (back > n || n + run > count) return null
                    repeat(run) { out[n] = out[n - back]; n++ }
                }
            }
            return out
        }
    }
}
