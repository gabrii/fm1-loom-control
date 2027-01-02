package com.gabrii.spool8.backup

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectSummary

/** Saves what the firmware keeps (projects, presets, kits and samples) as a `.loom8` file, and puts one back. */
interface Fm1Backup {
    /** The whole file. [line] is for this work alone. */
    suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray

    /**
     * Puts [file] back. The FM-1 must be stopped. It asks on its own screen first ([onAsked] says that it does, once): SEL there
     * is yes, and nothing in the app can press it. It doesn't restart: it reloads everything, and what it hadn't saved is gone.
     * Gives back what else the person should know, such as what wasn't put back. Throws [BackupException] with what to tell them.
     */
    suspend fun restore(line: Fm1Line, file: ByteArray, onAsked: () -> Unit, onProgress: (Float) -> Unit): String?

    /** What [file] holds, read without an FM-1. Throws [BackupException] for a file that isn't one or is damaged. */
    fun contentsOf(file: ByteArray): BackupContents
}

/** A whole backup that was just made. [notes]: what the person should know of it. */
class SavedBackup(val file: ByteArray, val notes: List<String>)

data class BackupContents(
    val firmware: String,
    val version: String?,
    val edition: MirrorEdition?,
    val projects: List<ProjectSummary>,
    val presets: Int,
    val kits: Int,
    /** The names of the samples in it: null when it has none saved with it, as older files. */
    val samples: List<String>?,
    /** One project saved by itself: restoring it leaves everything else as it is. */
    val isOneProject: Boolean = false,
    /** What the person should know of it before they restore it. */
    val notes: List<String> = emptyList(),
    /** The newest [Loom8Project.format] in it: null when it has no project. */
    val format: Int? = null,
)

open class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Not a damaged one, or a newer: another kind of file. */
class NoBackupException(message: String) : BackupException(message)
