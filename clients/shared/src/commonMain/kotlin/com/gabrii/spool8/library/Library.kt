package com.gabrii.spool8.library

import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.jvm.JvmInline
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** What the app keeps on this device: backups and projects, each a file with what the lists say of it. */
interface Library {
    /** The newest first. */
    val entries: StateFlow<List<LibraryEntry>>

    /** Writes [file] and its entry: one that is listed is whole. */
    suspend fun add(what: NewEntry, file: ByteArray): LibraryEntry

    /** Throws [LibraryException] when the file is gone or isn't what was written. */
    suspend fun read(id: String): ByteArray

    suspend fun rename(id: String, name: String)

    suspend fun remove(id: String)
}

@Serializable
data class LibraryEntry(
    val id: String,
    val what: NewEntry,
    /** Milliseconds since 1970. */
    val savedAt: Long,
    val size: Long,
    val sha256: String,
)

@Serializable
data class NewEntry(
    val kind: EntryKind,
    val name: String,
    /** The firmware it was saved from, "SPOOL-8", and its version. */
    val firmware: String,
    val version: String? = null,
    val edition: MirrorEdition? = null,
    /** What is in it, as the lists show it: "3 projects", "12 presets", "124 BPM". */
    val contents: List<String> = emptyList(),
    /** Saved by the app itself before it did something, and what that was: "installing SPOOL-8 0.48". */
    val savedBefore: String? = null,
    /** Of a project: its [com.gabrii.spool8.projects.ProjectSummary.checksum]. Null for anything else, and for what an older app saved. */
    val checksum: Long? = null,
    /** Of a full backup: what started that FM-1. */
    val bootloader: String? = null,
    /** Of a full backup: the FM-1 it was copied from, which isn't in the file. */
    val unitId: UnitId? = null,
    /** Of a backup: [com.gabrii.spool8.backup.BackupContents.format]. Null for anything else, and for what an older app saved. */
    val format: Int? = null,
)

/** The number of one FM-1, its flash chip's own, in hex. It's private: as a text it doesn't say it. */
@JvmInline
@Serializable
value class UnitId(val hex: String) {
    override fun toString(): String = "one FM-1"
}

enum class EntryKind {
    /** What the firmware keeps: a `.loom8` file. */
    BACKUP,

    /** The FM-1's whole flash, whatever it runs. */
    FULL_BACKUP,

    /** One project: a `.loom8` file. */
    PROJECT,
}

class LibraryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Files of the app's own, by the platform. Names are plain: no folders. What goes wrong is a [LibraryException] with what to tell
 * the person.
 */
interface FileStore {
    suspend fun names(): List<String>
    suspend fun read(name: String): ByteArray?

    /** All of it or nothing: a file that was there stays whole until the new one is. */
    suspend fun write(name: String, bytes: ByteArray)
    suspend fun remove(name: String)
}

/** Files that leave the app and come into it: a share sheet, a file chooser, a browser's download. */
interface FileExchange {
    /** False when the person closed it. */
    suspend fun give(name: String, bytes: ByteArray): Boolean

    /** Null when the person closed it. */
    suspend fun take(): TakenFile?
}

class TakenFile(val name: String, val bytes: ByteArray)
