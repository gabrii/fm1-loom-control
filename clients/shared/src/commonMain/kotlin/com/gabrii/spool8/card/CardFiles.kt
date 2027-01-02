package com.gabrii.spool8.card

import com.gabrii.spool8.link.Fm1Line

/** The SD card's files over the line (commands 0x70 to 0x78). Paths are whole, from "/". All of it throws [CardException]. */
interface CardFiles {
    suspend fun list(line: Fm1Line, folder: String): List<CardEntry>

    /** Null for nothing there. The FM-1 reads the whole file for it, about 1.5 s a megabyte: [list] tells sizes at once. */
    suspend fun stat(line: Fm1Line, path: String): CardEntry?

    suspend fun read(line: Fm1Line, path: String, onProgress: (Float) -> Unit): ByteArray

    /** All of it or nothing: what was there stays until the new file is whole on the card and looked at. */
    suspend fun write(line: Fm1Line, path: String, bytes: ByteArray, onProgress: (Float) -> Unit)

    /** A file, or an empty folder. */
    suspend fun remove(line: Fm1Line, path: String)

    /** With the folders it is in. One that is there already is fine. */
    suspend fun makeFolder(line: Fm1Line, path: String)

    /** In the place of a file that is at [to]. */
    suspend fun rename(line: Fm1Line, from: String, to: String)
}

/** [date] as the card has it (FAT): the day in the high 16 bits, the time in the low ones. */
data class CardEntry(val name: String, val isFolder: Boolean, val size: Long, val date: Long)

/** What went wrong with the card, for the person to read. */
class CardException(val problem: CardProblem, message: String) : Exception(message)

enum class CardProblem {
    NO_CARD,
    NOT_THERE,

    /** The card couldn't be read or written. */
    CARD_FAILED,

    /** A file or a folder is where another should go. */
    IN_THE_WAY,

    /** A file that arrived other than it was sent. */
    DAMAGED,

    /** The request can't be made: a name too long, say. */
    REFUSED,

    /** No answer: a firmware without card files, as the standard edition, or an FM-1 that is too busy. */
    SILENT,
}
