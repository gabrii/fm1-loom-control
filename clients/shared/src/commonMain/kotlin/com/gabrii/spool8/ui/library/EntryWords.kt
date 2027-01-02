package com.gabrii.spool8.ui.library

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.wallClock
import com.gabrii.spool8.mirror.MirrorEdition

/** "84 KB", "1.5 MB". */
internal fun sizeInWords(bytes: Long): String {
    val kb = (bytes + 1023) / 1024
    if (kb < 1000) return "$kb KB"
    val tenths = (bytes * 10 + 512 * 1024) / (1024 * 1024)
    return if (tenths % 10 == 0L) "${tenths / 10} MB" else "${tenths / 10}.${tenths % 10} MB"
}

internal val LibraryEntry.savedOn: String get() = wallClock(savedAt).let { "${it.date}, ${it.time}" }

/** "SPOOL-8 SD 0.48", or null when nobody knows. */
internal val NewEntry.madeWith: String?
    get() = listOfNotNull(firmware.ifEmpty { null }, "SD".takeIf { edition == MirrorEdition.SD_CARD && firmware.isNotEmpty() }, version)
        .joinToString(" ").ifEmpty { null }

internal const val DOT = "  ·  "

/** "vox, kick 2 and 3 more". */
internal fun listed(names: List<String>, most: Int = 6): String = when {
    names.size > most -> names.take(most - 1).joinToString() + " and ${names.size - most + 1} more"
    names.size < 2 -> names.joinToString()
    else -> names.dropLast(1).joinToString() + " and " + names.last()
}
