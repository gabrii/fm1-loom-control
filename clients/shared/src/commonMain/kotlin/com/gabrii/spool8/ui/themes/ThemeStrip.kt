package com.gabrii.spool8.ui.themes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.toComposeColor

/** What a theme looks like, in a row of a list: its tracks' colors on its background, and the others in a line under them. */
@Composable
internal fun ThemeStrip(theme: FmTheme, palette: SpoolUiPalette, modifier: Modifier = Modifier, height: Dp = 34.dp) {
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics {}) {
        val round = CornerRadius(5.dp.toPx())
        drawRoundRect(theme.bg.toComposeColor(), cornerRadius = round)
        val gap = 3.dp.toPx()
        val side = 6.dp.toPx()
        val width = (size.width - 2 * side - 7 * gap) / 8
        val top = size.height * 0.18f
        theme.ink.forEachIndexed { t, color ->
            drawRoundRect(color.toComposeColor(), Offset(side + t * (width + gap), top), Size(width, size.height * 0.42f), CornerRadius(2.dp.toPx()))
        }
        val others = listOf(theme.text, theme.dim, theme.faint, theme.line, theme.panel2, theme.panel, theme.rec, theme.aux)
        others.forEachIndexed { i, color ->
            drawRect(color.toComposeColor(), Offset(side + i * (width + gap), size.height * 0.7f), Size(width, size.height * 0.14f))
        }
        // (one with the page's own background would have no edge)
        drawRoundRect(palette.line, cornerRadius = round, style = Stroke(1.dp.toPx()))
    }
}
