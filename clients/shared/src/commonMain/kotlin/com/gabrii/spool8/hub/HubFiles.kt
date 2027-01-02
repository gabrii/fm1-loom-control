package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.link.Fm1Line

/** What the pages ask of a file: one they have, or one from outside. */
interface HubFiles {
    /** As [com.gabrii.spool8.backup.Fm1Backup.contentsOf]. */
    fun contentsOf(file: ByteArray): BackupContents

    /** The project in [slot] of the whole backup [file], as a file with that one alone. */
    fun oneProject(file: ByteArray, slot: Int): ByteArray

    /** The names of what [file]'s project plays and the FM-1 at [line] doesn't have. */
    suspend fun missingSamples(line: Fm1Line, file: ByteArray): List<String>

    /** What the library says of a full backup called [name], or null when [file] isn't one. */
    fun fullBackup(name: String, file: ByteArray): NewEntry?
}
