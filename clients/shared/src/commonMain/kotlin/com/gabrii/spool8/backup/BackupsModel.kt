package com.gabrii.spool8.backup

import com.gabrii.spool8.library.LibraryEntry
import kotlinx.coroutines.flow.StateFlow

/** The backups on this device: made, put back, renamed, shared and deleted. */
interface BackupsModel {
    val state: StateFlow<BackupsState>

    fun save()

    /** Asks first ([BackupsState.question]), and then the FM-1 asks on its own screen. */
    fun restore(id: String)
    fun answer(yes: Boolean)

    fun rename(id: String, name: String)
    fun remove(id: String)

    /** Out of the app as a file, and a file into it. */
    fun give(id: String)
    fun take()

    /** Closes what [BackupsState.error] says. */
    fun dismiss()
}

data class BackupsState(
    val entries: List<LibraryEntry> = emptyList(),
    /** Null when a backup can be made now, or why it can't. */
    val cannotSave: String? = null,
    val question: LibraryEntry? = null,
    val work: BackupWork? = null,
    val error: String? = null,
)

data class BackupWork(
    val isRestore: Boolean,
    val progress: Float,
    /** The FM-1 waits for its SEL button. */
    val isAsking: Boolean = false,
)
