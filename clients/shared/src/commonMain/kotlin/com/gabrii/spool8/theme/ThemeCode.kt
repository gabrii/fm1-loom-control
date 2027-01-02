package com.gabrii.spool8.theme

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.u16
import kotlin.io.encoding.Base64

/**
 * A theme as a line of text, to copy, send and paste: [MARK], the version of what follows, "-", then 68 letters. Those are the
 * theme's 48 bytes ([FmTheme.toBytes]) and the lowest three of their CRC-32, in base64url.
 */
object ThemeCode {
    sealed interface Read {
        data class Theme(val theme: FmTheme) : Read

        /** Some other text. */
        data object NotATheme : Read

        /** From an app newer than this one. */
        data object Newer : Read

        /** Its end isn't there. */
        data object CutShort : Read

        /** Mistyped, or something of it was lost on the way. */
        data object Damaged : Read
    }

    fun write(theme: FmTheme): String {
        val bytes = theme.toBytes()
        return "$MARK$VERSION-" + Base64.UrlSafe.encode(bytes + checkOf(bytes))
    }

    /** [text] as it was pasted: a whole message with the code in it, or the code broken over lines by a mail. */
    fun read(text: String): Read {
        val line = text.filterNot(::isBetween)
        val mark = SHAPE.find(line) ?: return if (CUT.containsMatchIn(line)) Read.CutShort else Read.NotATheme
        if (mark.groupValues[1] != VERSION) return Read.Newer
        val from = mark.range.last + 1
        if (line.length < from + LETTERS) return Read.CutShort
        // (a letter right after it: one too many, unless a space was between them)
        if (isLetter(text.after(from + LETTERS))) return Read.Damaged
        val code = line.substring(from, from + LETTERS)
        val all = runCatching { Base64.UrlSafe.decode(code) }.getOrNull() ?: return Read.Damaged
        val bytes = all.copyOf(BYTES)
        if (!checkOf(bytes).contentEquals(all.copyOfRange(BYTES, all.size))) return Read.Damaged
        return FmTheme.of(List(FmTheme.WORDS) { bytes.u16(2 * it) })?.let { Read.Theme(it) } ?: Read.Damaged
    }

    private fun isLetter(c: Char?) = c != null && (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_')

    /** What a mail or a chat puts into a long line: spaces, new lines, the marks of a quote, and letters that nobody sees. */
    private fun isBetween(c: Char) = c.isWhitespace() || c == '>' || c == '\u200b' || c == '\u2060' || c == '\ufeff' || c == '\u00ad'

    /** What follows the first [n] of its letters. */
    private fun String.after(n: Int): Char? {
        var left = n
        return firstOrNull { c -> left == 0 || false.also { if (!isBetween(c)) left-- } }
    }

    private fun checkOf(bytes: ByteArray): ByteArray = crc32(bytes).let { c -> ByteArray(3) { (c shr (8 * it)).toByte() } }

    private const val MARK = "spool8-theme"
    private const val VERSION = "1"
    private const val BYTES = FmTheme.WORDS * 2
    private const val LETTERS = (BYTES + 3) / 3 * 4
    private val SHAPE = Regex("$MARK(\\d+)-")
    private val CUT = Regex("$MARK\\d*$")
}
