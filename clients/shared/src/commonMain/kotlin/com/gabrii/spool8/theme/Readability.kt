package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants.Rgb8

/** A color of a theme that is hard to read on another that the FM-1 draws it on. Both are words of the theme ([FmTheme.color]). */
data class HardToRead(val color: Int, val on: Int, val contrast: Double, val least: Double)

/** WCAG 2's contrast ratio, 1 to 21. */
fun contrast(a: Rgb8, b: Rgb8): Double {
    val lighter = maxOf(a.luminance(), b.luminance())
    val darker = minOf(a.luminance(), b.luminance())
    return (lighter + 0.05) / (darker + 0.05)
}

/** This color for words on any of [grounds]: as it is where it can be read there, and else darker or lighter until it can. */
fun Rgb8.readableOn(grounds: List<Rgb8>, least: Double = 4.5): Rgb8 {
    val end = if (grounds.first().isLight()) 0 else 255
    return (0..10).map { part -> Rgb8(r + (end - r) * part / 10, g + (end - g) * part / 10, b + (end - b) * part / 10) }
        .let { all -> all.firstOrNull { color -> grounds.all { contrast(color, it) >= least } } ?: all.last() }
}

/** What to warn of: a hint, which keeps nobody from using the theme. The FM-1's own three pass. */
fun FmTheme.hardToRead(): List<HardToRead> = READ_ON.mapNotNull { (color, on, least) ->
    HardToRead(color, on, contrast(color(color), color(on)), least).takeIf { it.contrast < least }
}

// (The line and the panels are meant to be quiet on the background.)
private val READ_ON: List<Triple<Int, Int, Double>> =
    listOf(FmTheme.TEXT, FmTheme.DIM).flatMap { listOf(Triple(it, FmTheme.BG, 4.5), Triple(it, FmTheme.PANEL, 4.5)) } +
        Triple(FmTheme.TEXT, FmTheme.LINE, 4.5) + // (the numbers of the bars that a pattern doesn't have)
        Triple(FmTheme.FAINT, FmTheme.BG, 3.0) +
        Triple(FmTheme.REC, FmTheme.BG, 4.0) +
        Triple(FmTheme.AUX, FmTheme.BG, 4.0) +
        List(FmTheme.TRACKS) { Triple(FmTheme.INK + it, FmTheme.BG, 4.5) }
