package com.gabrii.spool8.theme

import com.gabrii.spool8.mirror.MirrorPicture
import kotlinx.coroutines.flow.StateFlow

/** The FM-1's three themes and those on this device, the ways between them, and the editor. It goes on without its page. */
interface ThemesModel {
    val state: StateFlow<ThemesState>

    /** The page is open, or not any more: then the FM-1 has its own colors again, and a theme that is being edited waits. */
    fun setShown(shown: Boolean)

    /** Copies the FM-1's theme in [slot] to this device. */
    fun saveHere(slot: Int)

    /** Writes the theme [id] over the one in [slot], which is saved here first if it isn't here yet. */
    fun putOnFm1(id: String, slot: Int)

    /** Opens the editor on the theme [id], or on a copy of it when it's one that stays as it is. */
    fun edit(id: String)

    /** The same for what is in the FM-1's [slot]: on its copy here, or on a new one. */
    fun editSlot(slot: Int)

    /** What the theme in the editor looks like now. */
    fun draft(theme: FmTheme)

    /** Keeps what the editor has, and closes it. */
    fun saveEdit()

    /** Closes the editor without. */
    fun cancelEdit()

    fun remove(id: String)

    /** The app is shown in the theme [id] from now on, or with null in the FM-1's, whichever that is. */
    fun useInApp(id: String?)

    /** A theme from outside: from its line of text. */
    fun add(theme: FmTheme)

    /** The theme [id] as a file, out of the app. */
    fun give(id: String)

    /** A theme's file, into it. */
    fun take()

    /** What was said has been read. */
    fun dismiss()

    /** One of the FM-1's pages in [theme], for the editor. Null where this build of the app can't draw them. */
    suspend fun sample(page: Int, theme: FmTheme): MirrorPicture?
}

data class ThemesState(
    val fm1: Fm1Themes = Fm1Themes(),
    /** The person's own first, the originals last. */
    val here: List<AppTheme> = Themes.shipped,
    /** The one that the app is shown in whatever the FM-1 shows, by its id, or null while it follows the FM-1. */
    val inApp: String? = null,
    /** What is being written to the FM-1. */
    val work: ThemeWork? = null,
    /** What was done, until it's read. */
    val note: String? = null,
    /** What went wrong, until it's read. */
    val error: String? = null,
    /** The one that came here last, for the page to pick. */
    val latest: String? = null,
    /** The editor is open. */
    val edit: ThemeEdit? = null,
)

data class ThemeWork(val name: String, val slot: Int)

/** A theme that is being edited. */
data class ThemeEdit(
    /** The one that is replaced as it's saved, or null for a new one. */
    val id: String?,
    /** The one it's a copy of, by its name, or null. */
    val copyOf: String?,
    val start: FmTheme,
    val draft: FmTheme = start,
) {
    val isChanged: Boolean get() = draft != start
}
