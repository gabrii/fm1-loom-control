package com.gabrii.spool8.ui.projects

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What becomes of a project that goes to the other side, drawn like [com.gabrii.spool8.ui.MenuGlyph]. */
internal enum class WayGlyph {
    /** Two sheets, and an arrow away from them: it stays where it is too. */
    COPY,

    /** An open box that an arrow leaves: nothing stays in it. */
    MOVE,

    /** An arrow into a full sheet over another: it goes over what is there. */
    REPLACE,
}

/** [glyph] on a grid of 22 by 11 pixels, [pixel] wide each. Its arrow points to the right, or [toLeft]. */
@Composable
internal fun WayGlyphIcon(glyph: WayGlyph, toLeft: Boolean, color: Color, modifier: Modifier = Modifier, pixel: Dp = 1.5.dp) {
    Canvas(modifier.size(pixel * COLUMNS, pixel * ROWS)) {
        scale(if (toLeft) -1f else 1f, 1f) {
            when (glyph) {
                WayGlyph.COPY -> {
                    sheetBehind(0f, color)
                    frame(2.8f, 2.8f, 9.4f, 11f, color)
                    arrow(11.6f, 21.6f, color)
                }

                WayGlyph.MOVE -> {
                    bar(0f, 0f, 1.4f, 11f, color)
                    bar(0f, 0f, 8f, 1.4f, color)
                    bar(0f, 9.6f, 8f, 11f, color)
                    arrow(4.2f, 21.6f, color)
                }

                WayGlyph.REPLACE -> {
                    arrow(0f, 10f, color)
                    sheetBehind(12f, color)
                    bar(14.8f, 2.8f, 21.6f, 11f, color)
                }
            }
        }
    }
}

private const val COLUMNS = 22
private const val ROWS = 11

private val DrawScope.unit: Float get() = size.height / ROWS

private fun DrawScope.bar(left: Float, top: Float, right: Float, bottom: Float, color: Color) =
    drawRect(color, Offset(left * unit, top * unit), Size((right - left) * unit, (bottom - top) * unit))

private fun DrawScope.frame(left: Float, top: Float, right: Float, bottom: Float, color: Color) {
    bar(left, top, right, top + LINE, color)
    bar(left, bottom - LINE, right, bottom, color)
    bar(left, top + LINE, left + LINE, bottom - LINE, color)
    bar(right - LINE, top + LINE, right, bottom - LINE, color)
}

/** What is seen of a sheet that lies under another one. */
private fun DrawScope.sheetBehind(left: Float, color: Color) {
    bar(left, 0f, left + 6.6f, LINE, color)
    bar(left, LINE, left + LINE, 8.2f, color)
}

private fun DrawScope.arrow(from: Float, tip: Float, color: Color) {
    bar(from, 4.8f, tip - 3.6f, 6.2f, color)
    val path = Path().apply {
        moveTo((tip - 4.4f) * unit, 1.7f * unit)
        lineTo(tip * unit, 5.5f * unit)
        lineTo((tip - 4.4f) * unit, 9.3f * unit)
        close()
    }
    drawPath(path, color)
}

private const val LINE = 1.4f
