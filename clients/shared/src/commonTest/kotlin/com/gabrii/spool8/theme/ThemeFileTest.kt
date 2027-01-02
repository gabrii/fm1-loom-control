package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeFileTest {
    private val text = ThemeFile.write(Themes.POUNAMU.theme).decodeToString()
    private fun read(text: String, name: String = "pounamu.thm") = ThemeFile.read(name, text.encodeToByteArray())

    @Test
    fun everyThemeComesBackFromItsFile() {
        for (its in Themes.shipped) {
            val file = ThemeFile.write(its.theme)
            assertTrue(file.size <= 192, "${file.size} bytes")
            assertEquals(its.theme.named(its.theme.name.replace('/', ' ')), ThemeFile.read(ThemeFile.nameOf(its.theme), file))
        }
        assertEquals("tape_deck.thm", ThemeFile.nameOf(Themes.TAPE_DECK.theme))
        assertEquals("b_w.thm", ThemeFile.nameOf(Themes.BW.theme))
    }

    @Test
    fun spacesAndNewLinesAreTheSame() {
        assertEquals(Themes.POUNAMU.theme, read(text.replace('\n', ' ')))
        assertEquals(Themes.POUNAMU.theme, read(text.trim().replace(" ", "\r\n")))
        assertEquals(Themes.POUNAMU.theme, read(text.replace("#d8", "#D8")))
    }

    @Test
    fun anythingElseIsNone() {
        for (bad in listOf(
            "", "LOOMTHEME1", text.replace("LOOMTHEME1", "LOOMTHEME2"), "$text 3", text.replaceFirst("#", ""), text.replaceFirst("#", "#-"),
            text.replaceFirst("#2", "#g"), text.replace("8 4", "17 4"), text.replace("8 4", "8 -4"), text.replace("8 4", "+8 4"), text.replace("8 4", "8"),
            text + " ".repeat(200), text.replaceFirst("#", "##"),
        )) assertNull(read(bad), bad)
        assertNull(ThemeFile.read("x.thm", ByteArray(192) { -1 }))
    }

    /** It's whatever somebody called it. */
    @Test
    fun theFilesNameBecomesOneThatTheFm1CanDraw() {
        assertEquals("dusk 2", read(text, "dusk_2.thm")?.name)
        assertEquals("a very lon", read(text, "a very long name.thm")?.name)
        assertEquals("caf", read(text, "caf\u00e9.thm")?.name)
        assertEquals("theme", read(text, "\u65e5\u672c.thm")?.name)
        assertEquals("theme", read(text, ".thm")?.name)
    }
}

class HsvTest {
    @Test
    fun everyColorOfTheFm1ComesBack() {
        for (v in 0..0xFFFF step 7) {
            val color = Themes.BW.theme.words.toMutableList().also { it[0] = v }.let { FmTheme.of(it)!!.bg }
            assertEquals(v, FmTheme.rgb565(color.toHsv().toRgb()), "$v")
        }
    }

    @Test
    fun theSixHuesAreWhereTheySeem() {
        val all = listOf(Rgb8(255, 0, 0), Rgb8(255, 255, 0), Rgb8(0, 255, 0), Rgb8(0, 255, 255), Rgb8(0, 0, 255), Rgb8(255, 0, 255))
        all.forEachIndexed { i, color ->
            assertTrue(abs(color.toHsv().hue - 60 * i) < 0.01f)
            assertEquals(color, Hsv(60f * i, 1f, 1f).toRgb())
        }
        assertEquals(Hsv(0f, 0f, 0f), Rgb8(0, 0, 0).toHsv())
        assertEquals(Rgb8(255, 0, 0), Hsv(360f, 1f, 1f).toRgb())
    }
}
