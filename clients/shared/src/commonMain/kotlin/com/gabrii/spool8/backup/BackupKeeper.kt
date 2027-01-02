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
import com.gabrii.spool8.library.UnitId
import com.gabrii.spool8.library.wallClock
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.UpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [BackupsModel] on the [Library], with [backup] and [full] to talk with the FM-1, and [farBackup] to save it over Bluetooth. */
class BackupKeeper(
    scope: CoroutineScope,
    private val fm1: Fm1Work,
    library: Library,
    exchange: FileExchange,
    files: HubFiles,
    private val backup: Fm1Backup,
    private val farBackup: suspend (line: Fm1Line, onProgress: (Float) -> Unit) -> SavedBackup,
    private val full: Fm1FullRestore,
    /** For a note of its own: which full backups were begun and not finished. */
    private val store: FileStore,
    private val now: () -> Long,
    /** The updater's: it knows which backups an install still needs. */
    private val update: StateFlow<UpdateState> = MutableStateFlow(UpdateState()),
    /** Up to which [Loom8Project.format] the FM-1 reads, or null when it doesn't say. */
    private val newestFormat: suspend (line: Fm1Line) -> Int? = { null },
) : LibraryPage(scope, library, exchange, files), BackupsModel {
    private val _state = MutableStateFlow(BackupsState())
    override val state: StateFlow<BackupsState> = _state.asStateFlow()

    /** What [BackupsState.question] is about. */
    private class Asked(val entry: LibraryEntry, val file: ByteArray, val look: FullRestoreLook?)
    private var asked: Asked? = null

    /** The full backup [entry] that the FM-1 [on] has only a part of. Null: nothing told which one it is. */
    private data class Begun(val entry: String, val on: UnitId?)

    /** One for each FM-1. */
    private var begun: List<Begun> = emptyList()

    private val isRead = scope.launch {
        begun = runCatching { store.read(UNFINISHED)?.decodeToString()?.lines()?.map(::begunOf) }.getOrNull().orEmpty()
        show()
    }

    init {
        scope.launch { library.entries.collect { show() } }
        scope.launch { fm1.now.collect { show() } }
        scope.launch { update.map { it.needs }.distinctUntilChanged().collect { show() } }
    }

    /** What the library and the FM-1 say now. */
    private fun show() = _state.update { was ->
        val there = fm1.now.value
        val isSame = there.transport == was.fm1.transport && there.firmware == was.fm1.firmware
        was.copy(
            entries = library.entries.value.filter { it.what.kind != EntryKind.PROJECT },
            cannotSave = there.whyNot(BACKUPS),
            fm1 = there,
            needsBootloader = was.needsBootloader && isSame,
            unfinished = begun.mapNotNull { b -> library.entries.value.firstOrNull { it.id == b.entry } }
                .map { UnfinishedRestore(it, there.canGoOn, there.isWhole) },
            installNeeds = update.value.needs,
        )
    }

    private val Fm1Now.canGoOn: Boolean get() = transport == ActiveFm1Transport.USB && !isBusyElsewhere && !isWhole
    private val Fm1Now.isWhole: Boolean get() = firmware != null && !firmware.isUpdating

    override fun fail(why: String) = _state.update { it.copy(error = why, note = null) }
    override fun tell(what: String) = _state.update { it.copy(note = what, error = null) }

    override fun dismiss() = _state.update { it.copy(error = null, note = null) }

    override fun forget(id: String) {
        if (_state.value.work != null || asked != null || !fm1.now.value.isWhole) return
        val over = begun.firstOrNull { it.entry == id } ?: return
        scope.launch { trying { keep(begun - over) } }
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
        start(BackupWork(isRestore = false, progress = 0f, isFar = fm1.now.value.transport == ActiveFm1Transport.BLUETOOTH)) {
            val runs = fm1.now.value.firmware
            val saved = fm1.use(LineUse.ALONE) {
                if (transport == ActiveFm1Transport.BLUETOOTH) {
                    farBackup(this, ::progress)
                } else {
                    backup.save(this, ::progress).let { SavedBackup(it, files.notesOnSaved(it)) }
                }
            }
            val contents = files.contentsOf(saved.file)
            val name = "Backup ${wallClock(now()).date}"
            library.add(contents.entry(name, runs?.name, runs?.version), saved.file)
            (listOf("\"$name\" is saved here.") + saved.notes).joinToString(" ")
        }
    }

    private fun BackupContents.entry(name: String, firmware: String? = null, version: String? = null) = NewEntry(
        kind = EntryKind.BACKUP,
        name = name,
        firmware = firmware ?: this.firmware,
        version = version ?: this.version,
        edition = edition,
        contents = inWords(),
        format = format,
    )

    override fun restore(id: String) {
        val entry = _state.value.entries.firstOrNull { it.id == id } ?: return
        if (asked != null) return
        val goesOn = begun.any { it.entry == id } && fm1.now.value.canGoOn
        if (!goesOn && _state.value.whyNotRestored(entry) != null) return
        val isFull = entry.what.kind == EntryKind.FULL_BACKUP
        start(BackupWork(isRestore = true, progress = 0f, isLooking = true, entry = entry)) {
            val file = library.read(id)
            val look = if (isFull) fm1.use(LineUse.ALONE) { full.look(this, entry, file) } else null
            val notes = if (look != null) {
                if (!look.hasBootloader) {
                    _state.update { it.copy(needsBootloader = true) }
                    return@start if (goesOn) throw FullRestoreException(NEEDS_BOOTLOADER, isCutOff = true) else null
                }
                val waitsFor = if (look.isWaiting) begunOn(look, id)?.entry else null
                // (only for the FM-1 that waits for it: one that works, or that waits for another backup, is asked about, as ever)
                if (waitsFor == id) return@start putBackFully(entry, file, look)
                val other = library.entries.value.firstOrNull { it.id == waitsFor }
                listOfNotNull(other?.let { waitsForAnother(it.what.name) }, FROM_ANOTHER.takeIf { !look.isItsOwn }) + look.notes
            } else {
                val holds = files.contentsOf(file) // (and a damaged one is told of before anybody is asked)
                holds.format?.let { refuseNewer(it, entry) }
                holds.notes
            }
            asked = Asked(entry, file, look)
            _state.update { it.copy(question = entry, questionNotes = notes) }
            null
        }
    }

    /** The FM-1 takes any project and opens none that is newer than it knows: the person would lose theirs for an empty one. */
    private suspend fun refuseNewer(format: Int, entry: LibraryEntry) {
        val runs = fm1.now.value.firmware?.takeIf { it.maker == FirmwareMaker.SPOOL8 } ?: return // (LOOM-8 doesn't say what it reads)
        val reads = fm1.use(LineUse.BESIDE) { newestFormat(this) } ?: Loom8Project.NEWEST_FORMAT
        if (format > reads) throw BackupException(tooNew(entry.what, runs))
    }

    override fun answer(yes: Boolean) {
        val it = asked ?: return
        asked = null
        _state.update { s -> s.copy(question = null, questionNotes = emptyList()) }
        if (!yes) return
        start(BackupWork(isRestore = true, progress = 0f, entry = it.entry)) {
            if (it.look != null) return@start putBackFully(it.entry, it.file, it.look)
            val more = fm1.use(LineUse.ALONE) {
                backup.restore(this, it.file, onAsked = { _state.update { s -> s.copy(work = s.work?.copy(isAsking = true)) } }, ::progress)
            }
            listOfNotNull("\"${it.entry.what.name}\" is back on the FM-1.", more).joinToString(" ")
        }
    }

    /**
     * The note of it is written before anything changes on the FM-1, and goes only when that one has all of it: whenever the app is
     * ended or the cable comes out in between, it can go on. What other FM-1s wait for stays noted.
     */
    private suspend fun putBackFully(entry: LibraryEntry, file: ByteArray, look: FullRestoreLook): String {
        _state.update { it.copy(work = it.work?.copy(isLooking = false)) }
        isRead.join()
        val before = begun
        val was = begunOn(look, entry.id)
        val note = Begun(entry.id, look.unitId ?: was?.on)
        val others = before.filter { it != was && it != note }
        write(before.filter { it != note } + note)
        var isBegun = false
        val more = try {
            fm1.use(LineUse.ALONE) {
                isBegun = true
                try {
                    full.restore(this, entry, file, ::progress)
                } catch (e: FullRestoreException) {
                    isBegun = e.isCutOff
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // (nothing changed on it: then it waits for what it waited for)
            runCatching { keep(if (isBegun) others + note else before) }.onFailure { if (it is CancellationException) throw it }
            throw e
        }
        keep(others)
        return listOfNotNull("\"${entry.what.name}\" is back on the FM-1.", more).joinToString(" ")
    }

    /** What the FM-1 of [look] has only a part of. Where its number isn't known, one that waits is taken for the one with [entry]. */
    private fun begunOn(look: FullRestoreLook, entry: String): Begun? =
        begun.firstOrNull { look.unitId != null && it.on == look.unitId }
            ?: begun.singleOrNull { it.entry == entry }?.takeIf { look.isWaiting && (look.unitId == null || it.on == null) }

    private suspend fun keep(now: List<Begun>) {
        begun = now
        show()
        write(now)
    }

    private suspend fun write(notes: List<Begun>) {
        if (notes.isEmpty()) store.remove(UNFINISHED) else store.write(UNFINISHED, notes.joinToString("\n") { it.asLine() }.encodeToByteArray())
    }

    private fun Begun.asLine(): String = listOfNotNull(entry, on?.hex).joinToString(" ")
    private fun begunOf(line: String) = Begun(line.substringBefore(' '), line.substringAfter(' ', "").takeIf { it.isNotEmpty() }?.let(::UnitId))

    override fun remove(id: String) {
        show() // (an install may have begun this moment)
        val why = _state.value.whyNotRemoved(id)
        if (why != null) fail(why) else super.remove(id)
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

        fun waitsForAnother(name: String) = "This FM-1 still waits for the rest of \"$name\"."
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
