package com.gabrii.spool8.backup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.Fm1Now
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.HubFiles
import com.gabrii.spool8.hub.LibraryPage
import com.gabrii.spool8.hub.inWords
import com.gabrii.spool8.hub.whyNot
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.library.Library
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.wallClock
import com.gabrii.spool8.link.LineUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [BackupsModel] on the [Library], with [backup] and [full] to talk with the FM-1. */
class BackupKeeper(
    scope: CoroutineScope,
    private val fm1: Fm1Work,
    library: Library,
    exchange: FileExchange,
    files: HubFiles,
    private val backup: Fm1Backup,
    private val full: Fm1FullRestore,
    /** For a note of its own: which full backup was begun and not finished. */
    private val store: FileStore,
    private val now: () -> Long,
) : LibraryPage(scope, library, exchange, files), BackupsModel {
    private val _state = MutableStateFlow(BackupsState())
    override val state: StateFlow<BackupsState> = _state.asStateFlow()

    /** What [BackupsState.question] is about. */
    private class Asked(val entry: LibraryEntry, val file: ByteArray)
    private var asked: Asked? = null

    /** The full backup that an FM-1 has only a part of. */
    private var unfinished: String? = null

    init {
        scope.launch {
            unfinished = runCatching { store.read(UNFINISHED)?.decodeToString() }.getOrNull()
            show()
        }
        scope.launch { library.entries.collect { show() } }
        scope.launch { fm1.now.collect { show() } }
    }

    /** What the library and the FM-1 say now. */
    private fun show() = _state.update { was ->
        val there = fm1.now.value
        val isSame = there.transport == was.fm1.transport && there.firmware == was.fm1.firmware
        was.copy(
            entries = library.entries.value.filter { it.what.kind != EntryKind.PROJECT },
            cannotSave = there.whyNot(BACKUPS, needsCable = true),
            fm1 = there,
            needsBootloader = was.needsBootloader && isSame,
            unfinished = library.entries.value.firstOrNull { it.id == unfinished }?.let { UnfinishedRestore(it, there.canGoOn, there.isWhole) },
        )
    }

    private val Fm1Now.canGoOn: Boolean get() = transport == ActiveFm1Transport.USB && !isBusyElsewhere && !isWhole
    private val Fm1Now.isWhole: Boolean get() = firmware != null && !firmware.isUpdating

    override fun fail(why: String) = _state.update { it.copy(error = why, note = null) }
    override fun tell(what: String) = _state.update { it.copy(note = what, error = null) }

    override fun dismiss() {
        // (what is said goes first)
        val isOver = _state.value.run { unfinished?.isOver == true && error == null && note == null }
        _state.update { it.copy(error = null, note = null) }
        if (isOver && _state.value.work == null) scope.launch { trying { finished() } }
    }

    /** Runs [job] as [work], unless there is some already. What goes wrong is said, and so is what it gives back. */
    private fun start(work: BackupWork, job: suspend () -> String?) {
        if (_state.value.work != null) return
        _state.update { it.copy(work = work, error = null, note = null) }
        scope.launch {
            trying { job()?.let(::tell) }
            _state.update { it.copy(work = null) }
            show()
        }
    }

    private fun progress(progress: Float) = _state.update { it.copy(work = it.work?.copy(progress = progress, isAsking = false)) }

    override fun save() {
        if (_state.value.cannotSave != null || asked != null) return
        start(BackupWork(isRestore = false, progress = 0f)) {
            val runs = fm1.now.value.firmware
            val file = fm1.use(LineUse.ALONE) { backup.save(this, ::progress) }
            val contents = files.contentsOf(file)
            val name = "Backup ${wallClock(now()).date}"
            library.add(contents.entry(name, runs?.name, runs?.version), file)
            (listOf("\"$name\" is saved here.") + files.notesOnSaved(file)).joinToString(" ")
        }
    }

    private fun BackupContents.entry(name: String, firmware: String? = null, version: String? = null) = NewEntry(
        kind = EntryKind.BACKUP,
        name = name,
        firmware = firmware ?: this.firmware,
        version = version ?: this.version,
        edition = edition,
        contents = inWords(),
    )

    override fun restore(id: String) {
        val entry = _state.value.entries.firstOrNull { it.id == id } ?: return
        if (asked != null) return
        val goesOn = id == unfinished && fm1.now.value.canGoOn
        if (!goesOn && _state.value.whyNotRestored(entry) != null) return
        val isFull = entry.what.kind == EntryKind.FULL_BACKUP
        start(BackupWork(isRestore = true, progress = 0f, isLooking = true, entry = entry)) {
            val file = library.read(id)
            val notes = if (isFull) {
                val look = fm1.use(LineUse.ALONE) { full.look(this, entry, file) }
                if (!look.hasBootloader) {
                    _state.update { it.copy(needsBootloader = true) }
                    return@start if (goesOn) throw FullRestoreException(NEEDS_BOOTLOADER, isCutOff = true) else null
                }
                // (only for the FM-1 that waits for it: one that works is asked about, as ever)
                if (goesOn && look.isWaiting) return@start putBackFully(entry, file)
                listOfNotNull(FROM_ANOTHER.takeIf { !look.isItsOwn })
            } else {
                files.contentsOf(file).notes // (and a damaged one is told of before anybody is asked)
            }
            asked = Asked(entry, file)
            _state.update { it.copy(question = entry, questionNotes = notes) }
            null
        }
    }

    override fun answer(yes: Boolean) {
        val it = asked ?: return
        asked = null
        _state.update { s -> s.copy(question = null, questionNotes = emptyList()) }
        if (!yes) return
        start(BackupWork(isRestore = true, progress = 0f, entry = it.entry)) {
            if (it.entry.what.kind == EntryKind.FULL_BACKUP) return@start putBackFully(it.entry, it.file)
            val more = fm1.use(LineUse.ALONE) {
                backup.restore(this, it.file, onAsked = { _state.update { s -> s.copy(work = s.work?.copy(isAsking = true)) } }, ::progress)
            }
            listOfNotNull("\"${it.entry.what.name}\" is back on the FM-1.", more).joinToString(" ")
        }
    }

    /**
     * The note of it is written before anything changes on the FM-1, and goes only when all of it is there: whenever the app is
     * ended or the cable comes out in between, it can go on.
     */
    private suspend fun putBackFully(entry: LibraryEntry, file: ByteArray): String {
        _state.update { it.copy(work = it.work?.copy(isLooking = false)) }
        var isBegun = unfinished == entry.id
        store.write(UNFINISHED, entry.id.encodeToByteArray())
        try {
            fm1.use(LineUse.ALONE) {
                val wasBegun = isBegun
                isBegun = true
                try {
                    full.restore(this, file, ::progress)
                } catch (e: FullRestoreException) {
                    isBegun = wasBegun || e.isCutOff
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isBegun) unfinished = entry.id else runCatching { finished() }
            throw e
        }
        finished()
        return "\"${entry.what.name}\" is back on the FM-1."
    }

    private suspend fun finished() {
        unfinished = null
        show()
        store.remove(UNFINISHED)
    }

    override fun remove(id: String) {
        if (id == unfinished) fail("The FM-1 still needs this backup. Finish putting it back first.") else super.remove(id)
    }

    override suspend fun onTaken(name: String, file: ByteArray, contents: BackupContents) {
        if (contents.isOneProject) {
            val kept = keepProject(file, name)
            tell("\"${kept.entry.what.name}\" is one project. It's on the Projects tab${if (kept.isNew) " now" else " already"}.")
        } else {
            val what = contents.entry(name.ifEmpty { "Backup" })
            library.add(what, file)
            tell("\"${what.name}\" is here now.")
        }
    }

    private companion object {
        /** Not like the names of the library's own files, so that it leaves this one alone. */
        const val UNFINISHED = "unfinished-restore"
    }
}

/** What a list says of it: "3 projects", "12 presets". */
internal fun BackupContents.inWords(): List<String> = listOfNotNull(
    counted(projects.size, "project"),
    counted(presets, "preset"),
    counted(kits, "kit"),
    samples?.let { counted(it.size, "sample") },
)

private fun counted(n: Int, what: String): String? = if (n == 0) null else if (n == 1) "1 $what" else "$n ${what}s"
