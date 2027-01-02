package com.gabrii.spool8.ui.themes

import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.theme.ThemesState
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

/** Where a theme is from and where it's shown, under its name: null for nothing to say. */
internal fun ThemesState.aboutHere(its: AppTheme): String? =
    listOfNotNull(its.by?.let { "By $it" } ?: "Original".takeIf { Themes.original(its.id) != null }, IN_APP.takeIf { its.id == inApp })
        .joinToString(" · ").ifEmpty { null }

/** The same for the FM-1's [slot]. */
internal fun ThemesState.aboutSlot(slot: Int): String? = when {
    slot != fm1.shown -> null
    inApp == null -> "On its screen and in this app"
    else -> "On its screen"
}

/** The FM-1's [slot] for a screen reader, which has no column to tell it by. */
internal fun ThemesState.spokenSlot(slot: Int): String {
    val theme = fm1.slots[slot]
    return listOfNotNull(
        theme.name, "original".takeIf { Themes.originals.any { it.theme == theme } },
        "on the FM-1's screen".takeIf { slot == fm1.shown }, "in this app".takeIf { slot == fm1.shown && inApp == null },
    ).joinToString()
}

/** A theme of this device's for a screen reader. */
internal fun ThemesState.spokenHere(its: AppTheme): String = listOfNotNull(
    its.theme.name, its.by?.let { "by $it" }, "original".takeIf { Themes.original(its.id) != null },
    "on the FM-1's screen".takeIf { fm1.slots.getOrNull(fm1.shown) == its.theme }, "in this app".takeIf { its.id == inApp },
).joinToString()

private const val IN_APP = "In this app"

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
    ThemeCode.Read.NotATheme -> "There is no theme in this text: a theme's starts with \"spool8-theme\"."
    ThemeCode.Read.Newer -> "This theme is from a newer version of the app: get that one to add it."
    ThemeCode.Read.CutShort -> "The end of this theme's text is missing: copy all of it again."
    ThemeCode.Read.Damaged -> "Something in this theme's text was changed or left out: copy all of it again."
}
