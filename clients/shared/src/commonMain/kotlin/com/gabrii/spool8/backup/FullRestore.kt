package com.gabrii.spool8.backup

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.UnitId
import com.gabrii.spool8.link.Fm1Line

/**
 * Puts a full backup back: everything in an FM-1, its firmware too. Cut off, the FM-1 doesn't start until it has all of it, and
 * its m-bootloader is what takes the rest then, as often as it takes. So it's done only where that is.
 */
interface Fm1FullRestore {
    /** What [entry]'s [file] would find on the FM-1 at [line], which may restart for it. Nothing changes there. */
    suspend fun look(line: Fm1Line, entry: LibraryEntry, file: ByteArray): FullRestoreLook

    /**
     * From the start, or what is missing of one that was cut off, and only on the FM-1 that was looked at last. What is on it now
     * goes into the library first, as a full backup of its own. Gives back what else the person should know, or null. Throws
     * [FullRestoreException].
     */
    suspend fun restore(line: Fm1Line, entry: LibraryEntry, file: ByteArray, onProgress: (Float) -> Unit): String?
}

data class FullRestoreLook(
    /** False also when it can't be told. */
    val hasBootloader: Boolean,
    /** The backup was made from this very FM-1. False also when it can't be told. */
    val isItsOwn: Boolean,
    /** It has only a part of its firmware, and m-bootloader waits for the rest: nothing on it is lost by going on. */
    val isWaiting: Boolean = false,
    /** What else the person should know before they say yes. */
    val notes: List<String> = emptyList(),
    /** Which FM-1 it is, or null when it can't be told. */
    val unitId: UnitId? = null,
)

/** [message] is for the person. [isCutOff]: the FM-1 has only a part of it now. Else nothing has changed. */
class FullRestoreException(message: String, val isCutOff: Boolean, cause: Throwable? = null) : Exception(message, cause)
