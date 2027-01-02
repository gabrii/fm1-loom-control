package com.gabrii.spool8.projects

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32

/**
 * What tells two saved projects apart: the same for the same contents, and 0 for an empty slot only. The FM-1 works out the same
 * number. [parts] are its eight: the settings, the six of patterns, and the names of the card's files that it plays (always empty
 * on the standard edition).
 *
 * Another one is not always an edit: the FM-1 tidies a project that it opens, and saves that.
 */
fun projectMark(parts: List<ByteArray>): Long {
    require(parts.size == 8)
    if (parts[0].isEmpty()) return 0
    val settings = projectsOwn(parts[0])
    val sums = parts.drop(1).map { le32(crc32(it)) }
    return crc32(sums.fold(settings, ByteArray::plus)).coerceAtLeast(1)
}

/** A project's [settings] without what is the FM-1's in them. */
internal fun projectsOwn(settings: ByteArray): ByteArray = settings.copyOf().also {
    for ((at, kept) in NOT_THE_PROJECTS) {
        if (at < it.size) it[at] = (it[at].toInt() and kept).toByte()
    }
}

/** Where the settings hold what is the FM-1's (theme, lights, clock, how often it saved, the slot), and the bits there that aren't. */
private val NOT_THE_PROJECTS =
    listOf(25, 26, 27, 29, 33, 36, 37, 38, 39, 41).map { it to 0 } + listOf(32 to 0x0F, 34 to 0x03, 35 to 0x78)
