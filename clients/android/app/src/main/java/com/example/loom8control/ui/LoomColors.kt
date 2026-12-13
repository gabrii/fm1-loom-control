package com.example.loom8control.ui

import androidx.compose.ui.graphics.Color
import com.example.loom8control.protocol.LcpConstants

fun LcpConstants.Rgb8.toComposeColor(alpha: Float = 1f): Color =
    Color(red = r / 255f, green = g / 255f, blue = b / 255f, alpha = alpha)

data class LoomUiPalette(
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
)

fun loomPaletteFor(themeIx: Int): LoomUiPalette {
    val th = LcpConstants.themeAt(themeIx)
    return LoomUiPalette(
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
    )
}
