package com.gabrii.spool8.theme

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadabilityTest {
    private val black = Rgb8(0, 0, 0)
    private val white = Rgb8(255, 255, 255)

    @Test
    fun theRatioIsWcags() {
        assertEquals(21.0, contrast(black, white), 1e-9)
        assertEquals(21.0, contrast(white, black), 1e-9)
        assertEquals(1.0, contrast(white, white), 1e-9)
        assertEquals(4.54, contrast(Rgb8(0x76, 0x76, 0x76), white), 0.005) // (the lightest gray that passes on white)
        assertEquals(4.48, contrast(Rgb8(0x77, 0x77, 0x77), white), 0.005)
    }

    @Test
    fun noneOfTheAppsThemesWarns() {
        for (its in Themes.shipped) assertEquals(emptyList(), its.theme.hardToRead(), its.id)
    }

    /** As its maker made it, five things are hard to read. The seventh track's ink just passes in the FM-1's 16 bits, not in 24: the app's is a bit lighter. */
    @Test
    fun pounamuWasChangedWhereItWarned() {
        val colors = List(FmTheme.SHARES) { Themes.POUNAMU.theme.color(it) }.toMutableList()
        colors[FmTheme.LINE] = Rgb8(213, 193, 166)
        colors[FmTheme.REC] = Rgb8(211, 58, 58)
        colors[FmTheme.AUX] = Rgb8(225, 90, 0)
        colors[FmTheme.INK] = Rgb8(145, 36, 36)
        colors[FmTheme.INK + 5] = Rgb8(43, 132, 170)
        colors[FmTheme.INK + 6] = Rgb8(181, 130, 170)
        val warned = FmTheme.make("pounamu", colors, 8, 4).hardToRead()
        assertEquals(
            listOf(
                FmTheme.TEXT to FmTheme.LINE, FmTheme.REC to FmTheme.BG, FmTheme.AUX to FmTheme.BG,
                FmTheme.INK to FmTheme.BG, FmTheme.INK + 5 to FmTheme.BG,
            ),
            warned.map { it.color to it.on },
        )
        assertEquals(listOf(1.2, 3.0, 3.9, 1.7, 3.4), warned.map { (it.contrast * 10 + 0.5).toInt() / 10.0 })
        assertTrue(warned.all { it.contrast < it.least })
    }

    @Test
    fun everyTextIsLookedAtWhereItIsDrawn() {
        val gray = FmTheme.make("gray", List(FmTheme.SHARES) { Rgb8(128, 128, 128) }, 8, 8)
        val all = gray.hardToRead().map { it.color to it.on }
        assertEquals(
            listOf(FmTheme.TEXT, FmTheme.DIM).flatMap { listOf(it to FmTheme.BG, it to FmTheme.PANEL) } +
                listOf(FmTheme.TEXT to FmTheme.LINE, FmTheme.FAINT to FmTheme.BG, FmTheme.REC to FmTheme.BG, FmTheme.AUX to FmTheme.BG) +
                List(8) { FmTheme.INK + it to FmTheme.BG },
            all,
        )
    }
}
