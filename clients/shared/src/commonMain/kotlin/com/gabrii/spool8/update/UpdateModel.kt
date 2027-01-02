package com.gabrii.spool8.update

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.mirror.MirrorEdition
import kotlinx.coroutines.flow.StateFlow

/** Installing SPOOL-8 and keeping it up to date: what its screen shows, and what can be tapped there. */
interface UpdateModel {
    val state: StateFlow<UpdateState>

    /** Looks at the FM-1 and at the site again. */
    fun check()

    /** All of it: a backup into the library first, the download, the install, and what the restart lost put back. */
    fun install(edition: MirrorEdition)

    /** Not now: this release isn't offered again until the app is next opened. */
    fun later()

    /** Closes what a finished or failed install says. */
    fun dismiss()
}

data class UpdateState(
    /** Null with no FM-1 linked, or one that doesn't say what it runs yet. */
    val fm1: Fm1Firmware? = null,
    /** An install needs the cable. */
    val isOnCable: Boolean = false,
    /** What the FM-1 can be given: its first SPOOL-8, or a newer one that this app can play on. */
    val offer: Release? = null,
    /** There is a newer one that only a newer app can play on. */
    val needsNewerApp: Boolean = false,
    /** The site couldn't be asked, and why. */
    val error: String? = null,
    val work: UpdateWork? = null,
)

data class UpdateWork(
    val step: UpdateStep,
    /** From 0 to 1, or null when it can't be told. */
    val progress: Float? = null,
    /** It ended here. [step] says where, and this what to do. */
    val error: String? = null,
    /** What was saved first. */
    val backup: LibraryEntry? = null,
)

enum class UpdateStep { SAVING, DOWNLOADING, INSTALLING, RESTARTING, PUTTING_BACK, DONE }
