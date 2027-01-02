package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import kotlin.math.abs
import kotlin.math.roundToInt

/** A color as it's picked: its [hue] of 360, and how strong and how light it is, 0 to 1. */
data class Hsv(val hue: Float, val strength: Float, val light: Float) {
    fun toRgb(): Rgb8 {
        val chroma = light * strength
        val sixth = (hue % 360f) / 60f
        val second = chroma * (1 - abs(sixth % 2 - 1))
        val (r, g, b) = when (sixth.toInt()) {
            0 -> Triple(chroma, second, 0f)
            1 -> Triple(second, chroma, 0f)
            2 -> Triple(0f, chroma, second)
            3 -> Triple(0f, second, chroma)
            4 -> Triple(second, 0f, chroma)
            else -> Triple(chroma, 0f, second)
        }
        val rest = light - chroma
        fun of(part: Float) = ((part + rest) * 255).roundToInt().coerceIn(0, 255)
        return Rgb8(of(r), of(g), of(b))
    }
}

/** A gray has no hue of its own, and black no strength: they are 0 then. */
fun Rgb8.toHsv(): Hsv {
    val most = maxOf(r, g, b)
    val chroma = (most - minOf(r, g, b)).toFloat()
    val hue = when {
        chroma == 0f -> 0f
        most == r -> ((g - b) / chroma + 6) % 6
        most == g -> (b - r) / chroma + 2
        else -> (r - g) / chroma + 4
    }
    return Hsv(hue * 60, if (most == 0) 0f else chroma / most, most / 255f)
}
