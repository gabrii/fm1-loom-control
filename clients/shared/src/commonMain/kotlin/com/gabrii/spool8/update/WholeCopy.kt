package com.gabrii.spool8.update

import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.link.Fm1Line

/** A backup of everything on an FM-1, whatever firmware it runs. */
interface WholeCopy {
    fun canCopy(fm1: Fm1Firmware): Boolean

    /** [line] is for this work alone: the FM-1 may restart. Throws [NoCopyException]. */
    suspend fun copy(line: Fm1Line, onProgress: (detail: String, progress: Float, canCancel: Boolean) -> Unit): Copied
}

/** [entry] gives it a name in the library. */
class Copied(val bytes: ByteArray, val entry: (name: String) -> NewEntry)

/** [message] is for the person. With [isAway] the FM-1 isn't back in its firmware: nothing else can be done with it yet. */
class NoCopyException(override val message: String, val isAway: Boolean = false) : Exception(message)
