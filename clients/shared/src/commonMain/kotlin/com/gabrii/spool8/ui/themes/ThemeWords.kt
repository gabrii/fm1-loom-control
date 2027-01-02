package com.gabrii.spool8.ui.themes

import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.hardToRead

/** What the color of a theme's word is called here: by what the FM-1 draws in it. */
internal fun colorName(word: Int): String = when (word) {
    FmTheme.BG -> "Background"
    FmTheme.PANEL -> "Boxes"
    FmTheme.PANEL2 -> "Empty bars"
    FmTheme.LINE -> "Lines"
    FmTheme.FAINT -> "Faint marks"
    FmTheme.DIM -> "Labels"
    FmTheme.TEXT -> "Text"
    FmTheme.PAST -> "Played steps"
    FmTheme.REC -> "Recording"
    FmTheme.AUX -> "FX & project"
    else -> "Track ${word - FmTheme.INK + 1}"
}

/** What to warn of while a theme is made, and which color it's about. It keeps nobody from saving it. */
internal class ThemeHint(val word: Int, val text: String)

internal fun FmTheme.hints(): List<ThemeHint> {
    val hard = hardToRead().groupBy { it.color }.map { (word, its) ->
        val grounds = its.map { colorName(it.on).lowercase() }.distinct().joinToString(" and ")
        ThemeHint(word, "${colorName(word)}: hard to read on the $grounds.")
    }
    val alike = pads.withIndex().groupBy({ it.value }, { it.index }).values.filter { it.size > 1 }.map { tracks ->
        val numbers = tracks.map { "${it + 1}" }
        ThemeHint(FmTheme.INK + tracks.last(), "Tracks ${numbers.dropLast(1).joinToString()} and ${numbers.last()} get the same color on the APC's pads.")
    }
    return hard + alike
}

/** Why a text that was pasted is no theme, or null when it's one. */
internal fun ThemeCode.Read.whyNot(): String? = when (this) {
    is ThemeCode.Read.Theme -> null
    ThemeCode.Read.NotATheme -> "This isn't a theme's text. It starts with \"spool8-theme\"."
    ThemeCode.Read.Newer -> "This theme is from a newer version of the app. Get the newest version to add it."
    ThemeCode.Read.Damaged -> "Part of this theme's text is missing or changed. Copy all of it, and try again."
}
