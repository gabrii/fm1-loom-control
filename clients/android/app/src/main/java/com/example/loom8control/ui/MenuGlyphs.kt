package com.example.loom8control.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What a tap on a row does, as the FM-1's lists mark it at their right edge (pages.c glyph_menu, glyph_pick, glyph_enter). */
internal enum class MenuGlyph {
    /** An arrow: it opens a list. */
    OPENS,

    /** A triangle each way: a value to set. */
    SETS,

    /** The enter key's arrow: it does something. */
    DOES,

    /** Half of [SETS]: a step down, a step up. */
    LESS,
    MORE,
}

/** [glyph] on the FM-1's grid of 12 by 9 pixels, [pixel] wide each. */
@Composable
internal fun MenuGlyphIcon(glyph: MenuGlyph, color: Color, modifier: Modifier = Modifier, pixel: Dp = 1.5.dp) {
    val columns = if (glyph == MenuGlyph.LESS || glyph == MenuGlyph.MORE) 5 else 12
    Canvas(modifier.size(pixel * columns, pixel * 9)) {
        when (glyph) {
            MenuGlyph.OPENS -> {
                bar(0f, 4f, 9f, 5.4f, color)
                triangle(7.5f, 12f, color)
            }

            MenuGlyph.SETS -> {
                triangle(4.2f, 0f, color)
                triangle(7.8f, 12f, color)
            }

            MenuGlyph.DOES -> {
                bar(9f, 0f, 10.6f, 6.4f, color)
                bar(3f, 5f, 10.6f, 6.4f, color)
                triangle(4.6f, 0.6f, color, middle = 5.7f, half = 3.3f)
            }

            MenuGlyph.LESS -> triangle(5f, 0f, color)

            MenuGlyph.MORE -> triangle(0f, 5f, color)
        }
    }
}

private val DrawScope.unit: Float get() = size.height / 9f

private fun DrawScope.bar(left: Float, top: Float, right: Float, bottom: Float, color: Color) =
    drawRect(color, Offset(left * unit, top * unit), Size((right - left) * unit, (bottom - top) * unit))

/** Its upright side at [base], pointing to [tip]. */
private fun DrawScope.triangle(base: Float, tip: Float, color: Color, middle: Float = 4.7f, half: Float = 3.9f) {
    val path = Path().apply {
        moveTo(base * unit, (middle - half) * unit)
        lineTo(tip * unit, middle * unit)
        lineTo(base * unit, (middle + half) * unit)
        close()
    }
    drawPath(path, color)
}
