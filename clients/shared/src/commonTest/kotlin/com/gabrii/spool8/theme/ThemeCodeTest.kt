package com.gabrii.spool8.theme

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.theme.ThemeCode.Read
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThemeCodeTest {
    private val theme = Themes.POUNAMU.theme
    private val code = ThemeCode.write(theme)

    /** With a right check, whatever [words] are. */
    private fun codeOf(words: List<Int>): String {
        val bytes = words.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()
        val check = crc32(bytes)
        return "spool8-theme1-" + Base64.UrlSafe.encode(bytes + ByteArray(3) { (check shr (8 * it)).toByte() })
    }

    /** People keep these: what one version of the app writes, every later one reads. */
    @Test
    fun theFormatStays() {
        assertEquals(POUNAMU_CODE, code)
        assertEquals(Read.Theme(theme), ThemeCode.read(POUNAMU_CODE))
    }

    @Test
    fun whatIsWrittenIsRead() {
        for (its in Themes.shipped) {
            val line = ThemeCode.write(its.theme)
            assertEquals(Read.Theme(its.theme), ThemeCode.read(line), its.id)
            assertTrue(line.matches(Regex("spool8-theme1-[A-Za-z0-9_-]{68}")), line)
            assertEquals(codeOf(its.theme.words), line)
        }
    }

    @Test
    fun spacesAndNewLinesDoNotMatter() {
        val broken = code.chunked(40).joinToString("\r\n")
        for (text in listOf(" $code", "$code\n", "\n\t $code \r\n\n", broken, "\u00a0$code")) {
            assertEquals(Read.Theme(theme), ThemeCode.read(text), text)
        }
    }

    @Test
    fun itIsFoundInAWholeMessage() {
        for (text in listOf("here's mine: $code", "$code enjoy!", "Try this\n\n$code\n\nfrom my phone", "\"$code\".", "($code)", "mine:$code, and ${ThemeCode.write(Themes.BW.theme)}")) {
            assertEquals(Read.Theme(theme), ThemeCode.read(text), text)
        }
        assertEquals<Read>(Read.Damaged, ThemeCode.read("here's mine: ${code.dropLast(4)} enjoy!"))
    }

    /** What mail programs and chats do to a long line. */
    @Test
    fun whatAMessagePutsBetweenDoesNotMatter() {
        val lines = code.chunked(30)
        for (between in listOf("\n> ", "\r\n>> ", "\u200b", "\u00ad", "\u2060\n", "\ufeff", " ")) {
            assertEquals(Read.Theme(theme), ThemeCode.read("Hi!$between" + lines.joinToString(between) + "${between}Bye"), between)
        }
    }

    @Test
    fun otherTextIsNone() {
        for (text in listOf("", " ", "hello", "spool8-theme-AAAA", code.drop(1), "https://example.com/", "LOOMTHEME1 #000000")) {
            assertEquals<Read>(Read.NotATheme, ThemeCode.read(text), text)
        }
    }

    @Test
    fun aLaterVersionIsSaidToBeOne() {
        for (version in listOf("2", "10", "0")) {
            assertEquals<Read>(Read.Newer, ThemeCode.read(code.replace("theme1-", "theme$version-")), version)
        }
        assertEquals<Read>(Read.Newer, ThemeCode.read("spool8-theme2-something else"))
    }

    @Test
    fun aCutOneIsRefused() {
        val from = "spool8-theme1-".length
        for (n in "spool8-theme".length until code.length) assertEquals<Read>(Read.CutShort, ThemeCode.read(code.take(n)), "$n")
        assertEquals<Read>(Read.Damaged, ThemeCode.read(code + "A"))
        assertEquals<Read>(Read.Damaged, ThemeCode.read(code + code.drop(from)))
    }

    /** Any one letter for any other, and two that changed places. */
    @Test
    fun aMistypedOneIsRefused() {
        val letters = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_' + '+' + '=' + '.'
        for (at in "spool8-theme1-".length until code.length) {
            for (letter in letters) {
                if (letter == code[at]) continue
                assertEquals<Read>(Read.Damaged, ThemeCode.read(code.replaceRange(at, at + 1, letter.toString())), "$letter at $at")
            }
            if (at + 1 < code.length && code[at] != code[at + 1]) {
                val turned = code.replaceRange(at, at + 2, "${code[at + 1]}${code[at]}")
                assertEquals<Read>(Read.Damaged, ThemeCode.read(turned), "$at and ${at + 1}")
            }
        }
    }

    /** From a stranger: the check is right, and the FM-1 would still not take it. */
    @Test
    fun whatTheFm1WouldNotKeepIsRefused() {
        val words = theme.words
        assertEquals<Read>(Read.Theme(theme), ThemeCode.read(codeOf(words)))
        for (bad in listOf(
            words.with(FmTheme.NAME, 0xE9 or ('a'.code shl 8)), // a letter that it can't draw
            words.with(FmTheme.NAME + 4, 7 shl 8),
            words.with(FmTheme.NAME, 0), // no name
            words.with(FmTheme.SHARES, 17),
        )) {
            assertEquals<Read>(Read.Damaged, ThemeCode.read(codeOf(bad)))
        }
    }

    private companion object {
        const val POUNAMU_CODE = "spool8-theme1-gyHkMeIY6WI13jXeuOY13sryI-vu28uuO21KxMa0GS02vNmtCARwb3VuYW11AAAAY0gC"
    }
}
