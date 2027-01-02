package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the firmware's own code answers for its three slots while no app wrote over them, in its simulator (MSG_THEME). */
internal val SLOTS_SENT = listOf(
    "000131000352004503016513012a7601517a02396e030d2802254403452f02264b03062603484a02540a013959017266024f2a03722b0206120074" +
        "4201704a012048016546016b0000",
    "010d23007033003355003576007958011d5c023f6f031a0a026b76037f66033779031c7f014a7c030f6f024d7a033f2b034f6703391e03071600" +
        "625801754a01706401695c01740000",
    "020000006431004873006873000c46013329025d5e03110802645203452f02757503785c00476c035f59014878036a5a005f6802112b0306120062" +
        "5e00770000000000000000000000",
).map { hex -> hex.chunked(2).map { it.toInt(16) } }

internal fun wordsIn(sent: List<Int>): List<Int> = sent.drop(1).chunked(3) { (lo, mid, hi) -> lo or (mid shl 7) or (hi shl 14) }

/** The same words with word [at] changed. */
internal fun List<Int>.with(at: Int, value: Int): List<Int> = toMutableList().also { it[at] = value }

class FmThemeTest {
    private val bw = Themes.BW.theme

    @Test
    fun theOriginalsAreTheFirmwaresOwn() {
        assertEquals(SLOTS_SENT.map(::wordsIn), Themes.originals.map { it.theme.words })
        assertEquals(listOf("tape deck", "blueprint", "b/w"), Themes.originals.map { it.theme.name })
        assertEquals(listOf(6 to 9, 7 to 11, 6 to 9), Themes.originals.map { it.theme.tint to it.theme.mid })
    }

    @Test
    fun wordsAreAllThereIsToATheme() {
        for (its in Themes.shipped) {
            val again = assertNotNull(FmTheme.of(its.theme.words))
            assertEquals(its.theme, again)
            assertEquals(its.theme.hashCode(), again.hashCode())
            assertEquals(its.theme.ink, again.ink)
            assertEquals(its.theme.name, again.name)
        }
        assertNotEquals(bw, FmTheme.of(bw.words.with(FmTheme.NAME, 'B'.code or ('/'.code shl 8))))
        assertNotEquals(bw, FmTheme.of(bw.words.with(FmTheme.LINE, 1)))
    }

    /** 5, 6 and 5 bits: what the screen has of a color, and no more when it goes around again. */
    @Test
    fun colorsAreRoundedAsTheScreenDoes() {
        assertEquals(0xFFFF, FmTheme.rgb565(Rgb8(255, 255, 255)))
        assertEquals(0xF800, FmTheme.rgb565(Rgb8(255, 3, 7)))
        assertEquals(0x07E0, FmTheme.rgb565(Rgb8(7, 255, 7)))
        assertEquals(0x001F, FmTheme.rgb565(Rgb8(7, 3, 255)))
        for (word in listOf(0, 1, 0x0820, 0x1234, 0x7BEF, 0xABCD, 0xFFFF)) {
            assertEquals(word, FmTheme.rgb565(assertNotNull(FmTheme.of(bw.words.with(FmTheme.REC, word))).rec))
        }
        assertEquals(Rgb8(255, 255, 255), assertNotNull(FmTheme.of(bw.words.with(FmTheme.BG, 0xFFFF))).bg)
    }

    @Test
    fun whatTheFm1WouldNotKeepIsNone() {
        val name = FmTheme.NAME
        assertNull(FmTheme.of(bw.words.drop(1)))
        assertNull(FmTheme.of(bw.words + 0))
        assertNull(FmTheme.of(bw.words.with(FmTheme.BG, 0x10000)))
        assertNull(FmTheme.of(bw.words.with(FmTheme.BG, -1)))
        assertNull(FmTheme.of(bw.words.with(FmTheme.SHARES, 17)))
        assertNull(FmTheme.of(bw.words.with(FmTheme.SHARES, 17 shl 8)))
        assertNotNull(FmTheme.of(bw.words.with(FmTheme.SHARES, 16 or (16 shl 8))))
        assertNull(FmTheme.of(bw.words.with(name, 0)), "no name")
        for (letter in listOf(1, 31, 127, 0xE9, 0xFF)) {
            assertNull(FmTheme.of(bw.words.with(name + 1, letter)), "$letter")
            assertNull(FmTheme.of(bw.words.with(name + 4, letter shl 8)), "$letter")
        }
    }

    @Test
    fun namesAreWhatTheFm1CanDraw() {
        assertEquals("deep sea", FmTheme.nameFrom("  deep sea "))
        assertEquals("0123456789", FmTheme.nameFrom("0123456789ABC"))
        assertEquals("012345678", FmTheme.nameFrom("012345678 ABC"))
        assertEquals("caf 2", FmTheme.nameFrom("caf\u00e9 2\n"))
        assertEquals("", FmTheme.nameFrom("\u6d77\ud83c\udf0a"))
        val colors = List(FmTheme.SHARES) { bw.color(it) }
        assertEquals(bw, FmTheme.make("b/w", colors, 6, 9))
        for (typed in listOf("", "\u6d77", "0123456789ABC", "a", "~ !")) {
            val theme = FmTheme.make(typed, colors, 16, 0)
            assertEquals(theme, FmTheme.of(theme.words), "'$typed'")
            assertTrue(theme.name.isNotEmpty())
        }
    }

    @Test
    fun anOriginalsPadsArePickedByHand() {
        assertEquals(listOf(13, 9, 16, 36, 40, 56, 8, 20), Themes.TAPE_DECK.theme.pads)
        assertEquals(listOf(56, 32, 12, 16, 9, 48, 4, 28), Themes.BLUEPRINT.theme.pads)
        assertEquals(listOf(56, 36, 13, 41, 9, 21, 48, 8), bw.pads)
        // (the background says nothing of the tracks)
        assertEquals(bw.pads, assertNotNull(FmTheme.of(bw.words.with(FmTheme.BG, 0x1234))).pads)
    }

    @Test
    fun anotherThemesPadsAreTheNearestTheApcHas() {
        val red = assertNotNull(FmTheme.of(bw.words.with(FmTheme.INK + 2, 0xF800)))
        assertEquals(5, red.pads[2])
        assertEquals(LcpConstants.nearestApcColor(255.0, 93.0, 173.0), red.pads[0])
        assertEquals(5, red.padFor(127, 0, 0, 2))
    }

    /** The FM-1 tells a track's color with 7 bits each. */
    @Test
    fun aTracksPadIsItsOwnWhileTheTrackHasItsInk() {
        for (its in Themes.shipped) {
            its.theme.ink.forEachIndexed { t, c ->
                assertEquals(its.theme.pads[t], its.theme.padFor(c.r * 127 / 255, c.g * 127 / 255, c.b * 127 / 255, t), "${its.id} T${t + 1}")
            }
        }
        assertEquals(LcpConstants.PAD_WHITE, bw.padFor(127, 127, 127, 0))
        assertEquals(LcpConstants.nearestApcColor(0.0, 0.0, 254.0), bw.padFor(0, 0, 127, 8))
    }

    @Test
    fun threeStayAsTheyAreAndPounamuOnlyComesAlong() {
        assertEquals(listOf("tape_deck", "blueprint", "bw"), Themes.originals.map { it.id })
        assertEquals(Themes.originals + Themes.POUNAMU, Themes.shipped)
        assertEquals("samfleury", Themes.POUNAMU.by)
        assertEquals(Themes.BLUEPRINT, Themes.original("blueprint"))
        assertNull(Themes.original("pounamu"))
        assertNull(Themes.original(null))
    }
}
