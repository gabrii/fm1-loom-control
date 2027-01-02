package com.gabrii.spool8.update

import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.link.Fm1Line

/** A backup of everything on an FM-1, whatever firmware it runs. */
interface WholeCopy {
    fun canCopy(fm1: Fm1Firmware): Boolean

    /** What the person should know before [copy] begins. */
    fun noticesFor(fm1: Fm1Firmware): List<String>

    /**
     * After a [copy] that left the FM-1 outside of its firmware, done, failed or cancelled: what to tell the person. Nothing else can
     * be done with the FM-1 then. Else null.
     */
    val away: String?

    /** [line] is for this work alone: the FM-1 may restart. Throws [NoCopyException]. */
    suspend fun copy(line: Fm1Line, onProgress: (detail: String, progress: Float, canCancel: Boolean) -> Unit): Copied
}

/** [entry] gives it a name in the library. */
class Copied(val bytes: ByteArray, val entry: (name: String) -> NewEntry)

/** [message] is for the person. */
class NoCopyException(override val message: String) : Exception(message)
