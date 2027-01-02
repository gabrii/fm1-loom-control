package com.gabrii.spool8.backup

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectSummary

/** Saves what the firmware keeps (projects, presets, kits and samples) as a `.loom8` file, and puts one back. */
interface Fm1Backup {
    /** The whole file. [line] is for this work alone. */
    suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray

    /**
     * Puts [file] back. The FM-1 asks on its own screen first ([onAsked] says that it does), and restarts after. Throws
     * [BackupException] with what to tell the person.
     */
    suspend fun restore(line: Fm1Line, file: ByteArray, onAsked: () -> Unit, onProgress: (Float) -> Unit)

    /** What [file] holds, read without an FM-1. Throws [BackupException] for a file that isn't one or is damaged. */
    fun contentsOf(file: ByteArray): BackupContents
}

data class BackupContents(
    val firmware: String,
    val version: String?,
    val edition: MirrorEdition?,
    val projects: List<ProjectSummary>,
    val presets: Int,
    val kits: Int,
    /** The names of the samples in it: null when it has none saved with it, as older files. */
    val samples: List<String>?,
)

class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)
