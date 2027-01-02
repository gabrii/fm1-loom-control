package com.gabrii.spool8.theme

import com.gabrii.spool8.mirror.MirrorPicture
import kotlinx.coroutines.flow.StateFlow

/** What the app knows of the FM-1's three theme slots. */
data class Fm1Themes(
    val status: Status = Status.NO_FM1,
    /** The slots' themes, or none as long as they aren't known. */
    val slots: List<FmTheme> = emptyList(),
    /** The slot that is on the FM-1's screen. */
    val shown: Int = 0,
) {
    enum class Status {
        NO_FM1,

        /** Its firmware has the three originals, and no way to change them. */
        OLD_FIRMWARE,
        READING,
        READY,
    }
}

/** The FM-1's themes by way of a session, for the themes' page and its editor. From any thread. */
interface Fm1ThemeAccess {
    val slots: StateFlow<Fm1Themes>

    /** Reads the slots again. */
    fun look()

    /** Shows [draft] on the FM-1's screen and keeps it nowhere, until another one, or null: then it's the FM-1's own again. */
    fun show(draft: FmTheme?)

    /** Writes [theme] into [slot]. True once the FM-1 was read, and has it. */
    suspend fun keep(theme: FmTheme, slot: Int): Boolean

    /** One of the FM-1's pages in [theme], with a made-up song on it. Null where this build of the app can't draw them. */
    suspend fun sample(page: Int, theme: FmTheme): MirrorPicture?

    /** The theme that the app is colored by whatever the FM-1 shows, or null while it follows the FM-1. */
    val display: StateFlow<AppTheme?>

    fun setDisplay(theme: AppTheme?)
}
