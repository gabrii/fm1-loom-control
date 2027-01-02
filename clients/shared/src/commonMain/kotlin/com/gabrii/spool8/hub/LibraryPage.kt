package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.FullRestoreException
import com.gabrii.spool8.backup.NoBackupException
import com.gabrii.spool8.card.CardException
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.Library
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.LibraryException
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.fileName
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.projects.ProjectException
import com.gabrii.spool8.projects.ProjectProblem
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.projects.inWords
import com.gabrii.spool8.samples.SamplesException
import com.gabrii.spool8.update.Fm1Firmware
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What the pages of the projects and of the backups do alike with the files on this device. [scope] outlives the screens, and runs
 * one thing at a time.
 */
abstract class LibraryPage(
    protected val scope: CoroutineScope,
    protected val library: Library,
    private val exchange: FileExchange,
    protected val files: HubFiles,
) {
    private var taking: Job? = null

    /** What went wrong, for the person. */
    protected abstract fun fail(why: String)

    /** What was done, or what else there is to know of it. */
    protected abstract fun tell(what: String)

    /** A `.loom8` file from outside, called [name]. */
    protected abstract suspend fun onTaken(name: String, file: ByteArray, contents: BackupContents)

    fun rename(id: String, name: String) {
        val new = name.trim().take(LONGEST_NAME)
        if (new.isNotEmpty()) scope.launch { trying { library.rename(id, new) } }
    }

    open fun remove(id: String) {
        scope.launch { trying { library.remove(id) } }
    }

    fun give(id: String) {
        scope.launch {
            trying {
                val entry = library.entries.value.firstOrNull { it.id == id } ?: return@trying
                exchange.give(entry.fileName(), library.read(id))
            }
        }
    }

    fun take() {
        if (taking?.isActive == true) return
        // (at once: a browser opens its chooser only as an answer to a click)
        taking = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            trying {
                val taken = exchange.take() ?: return@trying
                val name = taken.name.substringBeforeLast('.').trim().take(LONGEST_NAME)
                val full = files.fullBackup(name.ifEmpty { "Full backup" }, taken.bytes)
                if (full != null) {
                    library.add(full, taken.bytes)
                    tell("\"${full.name}\" is a full backup. It's on the Backups tab now.")
                } else {
                    onTaken(name, taken.bytes, contentsOf(taken.bytes))
                }
            }
        }
    }

    /** Either page takes both: a file that is neither isn't called after one of them. */
    private fun contentsOf(file: ByteArray): BackupContents = try {
        files.contentsOf(file)
    } catch (e: NoBackupException) {
        throw BackupException("This file isn't a project or a backup of SPOOL-8.", e)
    }

    protected class KeptProject(val entry: LibraryEntry, val project: ProjectSummary, val isNew: Boolean)

    /** Keeps [file]'s project here as [name], unless this very one is here already. [from]: the FM-1 it was just read from. */
    protected suspend fun keepProject(
        file: ByteArray,
        name: String,
        from: Fm1Firmware? = null,
        savedBefore: String? = null,
    ): KeptProject {
        val contents = files.contentsOf(file)
        val project = contents.projects.singleOrNull()
            ?: throw ProjectException("There is no project in this file.", ProjectProblem.NOT_A_PROJECT)
        library.entries.value.copyOf(project)?.let { return KeptProject(it, project, isNew = false) }
        return add(file, contents, project, name, from, savedBefore)
    }

    /**
     * As [keepProject], for a project that is to go [from] the FM-1 then, or to be replaced there: its copy is read from the library
     * again, and has the very same project as [file]. One that was here already counts only if it has.
     */
    protected suspend fun keepForSure(file: ByteArray, name: String, from: Fm1Firmware?, savedBefore: String? = null): KeptProject {
        var kept = keepProject(file, name, from, savedBefore)
        while (!hasProjectOf(file, kept.entry)) {
            if (kept.isNew) {
                runCatching { library.remove(kept.entry.id) }.onFailure { if (it is CancellationException) throw it }
                throw ProjectException("The copy here didn't come out right. Try again.")
            }
            kept = add(file, files.contentsOf(file), kept.project, name, from, savedBefore)
        }
        return kept
    }

    /** [project] is here, in a file that isn't damaged. */
    protected suspend fun hasCopyOf(project: ProjectSummary): Boolean = try {
        library.entries.value.copyOf(project)?.let { library.read(it.id) } != null
    } catch (_: LibraryException) {
        false
    }

    private suspend fun hasProjectOf(file: ByteArray, entry: LibraryEntry): Boolean = try {
        files.isSameProject(library.read(entry.id), file)
    } catch (_: LibraryException) { // (damaged, or gone)
        false
    }

    private suspend fun add(
        file: ByteArray,
        contents: BackupContents,
        project: ProjectSummary,
        name: String,
        from: Fm1Firmware?,
        savedBefore: String?,
    ): KeptProject {
        val what = NewEntry(
            kind = EntryKind.PROJECT,
            name = name.ifEmpty { "Project ${project.slot + 1}" },
            firmware = from?.name ?: contents.firmware,
            version = from?.version ?: contents.version,
            edition = contents.edition ?: from?.edition,
            contents = project.inWords(),
            savedBefore = savedBefore,
            checksum = project.checksum,
        )
        return KeptProject(library.add(what, file), project, isNew = true)
    }

    /** Runs [work], and says what goes wrong with it. */
    protected suspend fun trying(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
            fail(e.inWords())
        }
    }
}

/** The copy of [project] among them, as it is now. */
internal fun List<LibraryEntry>.copyOf(project: ProjectSummary): LibraryEntry? =
    if (project.checksum == 0L) null else firstOrNull { it.what.kind == EntryKind.PROJECT && it.what.checksum == project.checksum }

/** For the person: what happened and what to do. */
internal fun Throwable.inWords(): String = when (this) {
    is LineLostException -> "The FM-1 was disconnected. Connect it and try again."
    is LineBusyException -> BUSY_ELSEWHERE
    is LibraryException, is BackupException, is ProjectException, is FullRestoreException, is SamplesException, is CardException -> message
    else -> null
} ?: "That didn't work. Try again."

private const val LONGEST_NAME = 60
