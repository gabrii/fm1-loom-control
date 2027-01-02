package com.gabrii.spool8.ui.themes

import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.ThemesState
import com.gabrii.spool8.ui.platformWords

/** What can be done with what is picked: one of the FM-1's places, a theme of this device's ([its]), or both. */
internal class ThemePicks(
    private val state: ThemesState,
    val slot: Int?,
    val its: AppTheme?,
    here: String = platformWords.here,
) {
    private val old = slot?.let { state.fm1.slots.getOrNull(it) }
    private val isOldHere = old != null && state.here.any { it.theme == old }
    private val canWrite = state.fm1.status == Fm1Themes.Status.READY && state.work == null

    /** Themes can go to this FM-1 and come from it, or could as soon as it's read. */
    val hasWays: Boolean = state.fm1.status == Fm1Themes.Status.READY || state.fm1.status == Fm1Themes.Status.READING

    /** The app can be shown in the one that is picked, or else follow the FM-1 again. */
    val forApp: AppTheme? = its?.takeIf { it.id != state.inApp }
    val canFollow: Boolean = state.inApp != null && forApp == null

    val canSave: Boolean = old != null && !isOldHere && state.work == null
    val canPut: Boolean = canWrite && old != null && its != null && old != its.theme

    val saveSays: String = if (canSave) "Copy \"${old!!.name}\" from the FM-1 to $here" else "Copy from the FM-1 to $here"
    val putSays: String =
        if (canPut) "Replace \"${old!!.name}\" on the FM-1 with \"${its!!.theme.name}\"" else "Replace a theme on the FM-1"

    /** Whose colors the app has. */
    private val inApp: String
        get() = state.here.firstOrNull { it.id == state.inApp }?.let { "This app is shown in \"${it.theme.name}\"." } ?: "This app follows the FM-1's theme."

    val hint: String = when {
        old != null && its != null && old == its.theme -> "\"${old.name}\" is in both places."
        canPut -> "\"${its!!.theme.name}\" takes the place of \"${old!!.name}\"." + if (isOldHere) "" else " That one is saved here first."
        its != null && canWrite -> "To put \"${its.theme.name}\" on the FM-1, pick the theme there that it replaces."
        old != null && isOldHere && canWrite -> "\"${old.name}\" is saved here. To replace it, pick a theme on $here."
        old != null && canSave -> "Copy \"${old.name}\" here, or pick a theme on $here to replace it."
        its != null && state.fm1.status == Fm1Themes.Status.NO_FM1 -> "To put \"${its.theme.name}\" on the FM-1, connect it first."
        its != null && state.fm1.status == Fm1Themes.Status.OLD_FIRMWARE -> "To put \"${its.theme.name}\" on the FM-1, update its firmware first."
        its != null -> "Edit \"${its.theme.name}\", or share it."
        else -> inApp + " Pick a theme to copy, edit or share it."
    }
}
