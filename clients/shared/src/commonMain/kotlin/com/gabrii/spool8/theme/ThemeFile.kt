package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants.Rgb8

/**
 * A theme as a file of text, `.thm`: [MARK], the 18 colors as `#rrggbb` in the order of [FmTheme]'s words, and the two shares of a
 * track's ink. Its name is the file's.
 */
object ThemeFile {
    const val ENDING = ".thm"

    fun write(theme: FmTheme): ByteArray = buildString {
        append(MARK)
        for (word in 0 until FmTheme.SHARES) {
            append(if (word == 0 || word == FmTheme.INK) '\n' else ' ').append(theme.color(word).inHex())
        }
        append("\n${theme.tint} ${theme.mid}\n")
    }.encodeToByteArray()

    /** What the file of [theme] is called: letters, digits, "-" and "_" are what such a name may have. */
    fun nameOf(theme: FmTheme): String = theme.name.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("") + ENDING

    /** The theme in a file called [fileName], from whoever it is, or null when there is none in it. */
    fun read(fileName: String, bytes: ByteArray): FmTheme? {
        if (bytes.size > MOST_BYTES) return null
        val parts = bytes.decodeToString().trim(' ', '\n', '\r', '\t').split(GAP)
        if (parts.size != 1 + FmTheme.SHARES + 2 || parts[0] != MARK) return null
        val colors = parts.subList(1, 1 + FmTheme.SHARES).map { rgbIn(it) ?: return null }
        val (tint, mid) = parts.takeLast(2).map { part -> shareIn(part) ?: return null }
        return FmTheme.make(fileName.substringAfterLast('/').substringBeforeLast('.').replace('_', ' '), colors, tint, mid)
    }

    private fun shareIn(text: String): Int? = text.takeIf { SHARE.matches(it) }?.toInt()?.takeIf { it <= FmTheme.MOST_SHARE }

    private const val MARK = "LOOMTHEME1"
    private const val MOST_BYTES = 192
    private val GAP = Regex("[ \\n\\r\\t]+")
    private val SHARE = Regex("[0-9]{1,2}")
}

/** `#rrggbb`. */
fun Rgb8.inHex(): String = "#" + listOf(r, g, b).joinToString("") { it.toString(16).padStart(2, '0') }

/** The color of `#rrggbb`, or null for any other text. */
fun rgbIn(text: String): Rgb8? {
    if (!HEX.matches(text)) return null
    val all = text.drop(1).toInt(16)
    return Rgb8(all shr 16, (all shr 8) and 0xFF, all and 0xFF)
}

private val HEX = Regex("#[0-9a-fA-F]{6}")
