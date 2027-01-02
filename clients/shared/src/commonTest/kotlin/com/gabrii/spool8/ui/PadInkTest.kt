package com.gabrii.spool8.ui

import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.gabrii.spool8.engine.ApcPadUi
import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Themes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PadInkTest {
    private val paper = FmTheme.make(
        "paper",
        listOf(
            0xF2ECE0, 0xFFFAF0, 0xE6DECE, 0xC4B8A2, 0xB0A590, 0x7A7060, 0x2A2620, 0x8A8070, 0xC02818, 0x2A6A9A,
            0xB03A20, 0x1F7A4A, 0x2A5CB0, 0x8A4AA0, 0xA86A00, 0x0A7A86, 0xB0306A, 0x5A6A20,
        ).map { Rgb8(it shr 16, it shr 8 and 255, it and 255) },
        tint = 5, mid = 9,
    )

    /** A lit pad has its name in the ground's or the text's color, whichever reads, also where the ground is the light one. */
    @Test
    fun aLitPadsNameCanBeRead() {
        for (theme in Themes.shipped.map { it.theme } + paper) {
            val palette = spoolPaletteFor(theme)
            assertTrue(palette.darker.luminance() < palette.lighter.luminance())
            for (color in theme.ink + theme.color(FmTheme.TEXT)) {
                val ground = color.toComposeColor()
                val ink = padInk(ApcPadUi("S1", color, 1f), isOn = true, ground, palette)
                val ratio = (maxOf(ink.luminance(), ground.luminance()) + 0.05f) / (minOf(ink.luminance(), ground.luminance()) + 0.05f)
                assertTrue(ratio >= 3f, "${theme.name}, $color: $ratio")
            }
        }
    }

    @Test
    fun whatIsNotThereIsFaint() {
        for (theme in listOf(Themes.BW.theme, paper)) {
            val palette = spoolPaletteFor(theme)
            val dark = lerp(palette.bg, palette.panel2, 0.6f)
            assertEquals(palette.faint, padInk(ApcPadUi(), isOn = true, dark, palette))
            assertEquals(palette.faint, padInk(ApcPadUi("S2", theme.ink[0], 0.15f), isOn = true, dark, palette))
        }
    }
}
