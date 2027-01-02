package com.gabrii.spool8.ui

import androidx.compose.ui.graphics.Color
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.FmTheme

/** The color as the FM-1's screen shows it: that has 5, 6 and 5 bits for red, green and blue (its grays lean to blue). */
fun LcpConstants.Rgb8.toComposeColor(alpha: Float = 1f): Color =
    Color(red = (r shr 3) / 31f, green = (g shr 2) / 63f, blue = (b shr 3) / 31f, alpha = alpha)

data class SpoolUiPalette(
    val bg: Color,
    val panel: Color,
    val panel2: Color,
    val line: Color,
    val faint: Color,
    val dim: Color,
    val text: Color,
    val rec: Color,
    val aux: Color,
    val ok: Color,
    val warn: Color,
    /** The ground is light: what stands out on it is dark. */
    val isLight: Boolean,
) {
    /** What is held or touched just now. */
    val bright: Color get() = if (isLight) Color.Black else Color.White

    /** For words on a color of its own: the ground or the text, whichever is the darker, and the other one. */
    val darker: Color get() = if (isLight) text else bg
    val lighter: Color get() = if (isLight) bg else text
}

fun spoolPaletteFor(th: FmTheme): SpoolUiPalette {
    return SpoolUiPalette(
        bg = th.bg.toComposeColor(),
        panel = th.panel.toComposeColor(),
        panel2 = th.panel2.toComposeColor(),
        line = th.line.toComposeColor(),
        faint = th.faint.toComposeColor(),
        dim = th.dim.toComposeColor(),
        text = th.text.toComposeColor(),
        rec = th.rec.toComposeColor(),
        aux = th.aux.toComposeColor(),
        ok = LcpConstants.STATUS_OK.toComposeColor(),
        warn = LcpConstants.STATUS_WARN.toComposeColor(),
        isLight = th.bg.isLight(),
    )
}
