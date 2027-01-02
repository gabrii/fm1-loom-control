package com.gabrii.spool8.theme

import com.gabrii.spool8.link.le16
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.protocol.LcpConstants.Rgb8

/**
 * A color theme as the FM-1 keeps it and as it goes over the link: 24 [words] of 16 bits (theme_t in `app/pages.c`). First the
 * 18 colors, as its screen shows them (RGB565), then the shares of a track's ink, then the name, two letters a word.
 */
class FmTheme private constructor(val words: List<Int>) {
    val bg = color(BG)
    val panel = color(PANEL)
    val panel2 = color(PANEL2)
    val line = color(LINE)
    val faint = color(FAINT)
    val dim = color(DIM)
    val text = color(TEXT)

    /** The steps that were played, in a few places. */
    val past = color(PAST)
    val rec = color(REC)

    /** What belongs to the project and to no track. */
    val aux = color(AUX)

    /** The tracks' colors, T1 to T8. */
    val ink: List<Rgb8> = List(TRACKS) { color(INK + it) }

    /** How much of a track's ink is mixed over the background, of 16: in its tint, and in its half tint. */
    val tint: Int = words[SHARES] and 0xFF
    val mid: Int = words[SHARES] shr 8

    val name: String = nameIn(words)

    /** The APC's colors for the tracks, T1 to T8. Two tracks of a theme can come to the same one: it has few. */
    val pads: List<Int> by lazy { Themes.pickedPads(this) ?: ink.map(::nearestPad) }

    /** The color of the theme's word [word], 0 to 17. */
    fun color(word: Int): Rgb8 {
        val v = words[word]
        val r = v shr 11
        val g = (v shr 5) and 63
        val b = v and 31
        return Rgb8((r shl 3) or (r shr 2), (g shl 2) or (g shr 4), (b shl 3) or (b shr 2))
    }

    /** The APC's color for track [trk0]'s color as the FM-1 tells it, 7 bits each: the track's own while that is its ink here. */
    fun padFor(r7: Int, g7: Int, b7: Int, trk0: Int): Int {
        val own = ink.getOrNull(trk0)
        if (own != null) {
            val dr = r7 * 2 - own.r
            val dg = g7 * 2 - own.g
            val db = b7 * 2 - own.b
            if (dr * dr + dg * dg + db * db < 1200) return pads[trk0]
        }
        return LcpConstants.nearestApcColor(r7 * 2.0, g7 * 2.0, b7 * 2.0)
    }

    /** This one with another color for [word], 0 to 17, as the FM-1 can show it. */
    fun with(word: Int, color: Rgb8): FmTheme {
        require(word in 0 until SHARES)
        return FmTheme(words.toMutableList().also { it[word] = rgb565(color) })
    }

    /** This one with other shares of the tracks' inks. */
    fun with(tint: Int = this.tint, mid: Int = this.mid): FmTheme = make(name, (0 until SHARES).map(::color), tint, mid)

    /** This one called [name], as far as the FM-1 can draw that ([nameFrom]). */
    fun named(name: String): FmTheme = make(name, (0 until SHARES).map(::color), tint, mid)

    /** Its 48 bytes, as in the FM-1's memory. */
    fun toBytes(): ByteArray = words.fold(ByteArray(0)) { all, word -> all + le16(word) }

    override fun equals(other: Any?): Boolean = other is FmTheme && other.words == words
    override fun hashCode(): Int = words.hashCode()
    override fun toString(): String = "FmTheme($name)"

    companion object {
        const val WORDS = 24
        const val TRACKS = 8

        // The words, by place
        const val BG = 0
        const val PANEL = 1
        const val PANEL2 = 2
        const val LINE = 3
        const val FAINT = 4
        const val DIM = 5
        const val TEXT = 6
        const val PAST = 7
        const val REC = 8
        const val AUX = 9
        const val INK = 10
        const val SHARES = 18
        const val NAME = 19

        const val MOST_LETTERS = 10
        const val MOST_SHARE = 16

        /** The theme of 24 words from the FM-1 or from a stranger, or null when the FM-1 wouldn't keep them as one. */
        fun of(words: List<Int>): FmTheme? {
            if (words.size != WORDS || words.any { it !in 0..0xFFFF }) return null
            if (words[SHARES] and 0xFF > MOST_SHARE || words[SHARES] shr 8 > MOST_SHARE) return null
            val letters = lettersIn(words)
            if (letters[0] == 0 || letters.any { it != 0 && it !in DRAWN }) return null
            return FmTheme(words.toList())
        }

        /** [colors]: the 18 of them, in the words' order. [name] becomes one that the FM-1 can draw ([nameFrom]). */
        fun make(name: String, colors: List<Rgb8>, tint: Int, mid: Int): FmTheme {
            require(colors.size == SHARES && tint in 0..MOST_SHARE && mid in 0..MOST_SHARE)
            val letters = nameFrom(name).ifEmpty { NO_NAME }.padEnd(MOST_LETTERS, '\u0000')
            return FmTheme(
                colors.map(::rgb565) + (tint or (mid shl 8)) + letters.chunked(2) { it[0].code or (it[1].code shl 8) },
            )
        }

        /** What the FM-1 can draw of a name that was typed: ten letters at most, none with an accent. It can be empty. */
        fun nameFrom(typed: String): String = typed.filter { it.code in DRAWN }.trim().take(MOST_LETTERS).trimEnd()

        /** As the FM-1's screen has it: 5, 6 and 5 bits for red, green and blue. */
        fun rgb565(c: Rgb8): Int = (c.r shr 3 shl 11) or (c.g shr 2 shl 5) or (c.b shr 3)

        private val DRAWN = 32..126

        /** (the FM-1 takes a theme without a name for none) */
        private const val NO_NAME = "theme"

        private fun lettersIn(words: List<Int>): List<Int> = words.drop(NAME).flatMap { listOf(it and 0xFF, it shr 8) }

        private fun nameIn(words: List<Int>): String =
            lettersIn(words).takeWhile { it != 0 }.joinToString("") { it.toChar().toString() }

        private fun nearestPad(c: Rgb8): Int = LcpConstants.nearestApcColor(c.r.toDouble(), c.g.toDouble(), c.b.toDouble())
    }
}
