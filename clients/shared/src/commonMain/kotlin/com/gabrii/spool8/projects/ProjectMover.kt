package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.Fm1Now
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.HubFiles
import com.gabrii.spool8.hub.LibraryPage
import com.gabrii.spool8.hub.copyOf
import com.gabrii.spool8.hub.inWords
import com.gabrii.spool8.hub.whyNot
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.Library
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.identify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [ProjectsModel] on the [Library] and whatever way to the FM-1's projects [linkTo] has for what is there now: null for a
 * firmware that is too old for any.
 */
class ProjectMover(
    scope: CoroutineScope,
    private val fm1: Fm1Work,
    library: Library,
    exchange: FileExchange,
    files: HubFiles,
    private val linkTo: (Fm1Now) -> ProjectsLink?,
    private val now: () -> Long,
) : LibraryPage(scope, library, exchange, files), ProjectsModel {
    private val _state = MutableStateFlow(ProjectsState())
    override val state: StateFlow<ProjectsState> = _state.asStateFlow()

    private var isShown = false
    private var seen = ActiveFm1Transport.NONE

    /** When the FM-1 was last asked for its projects, and whether that went wrong: it isn't asked again by itself then. */
    private var lookedAt: Long? = null
    private var lookFailed = false

    /** One after the other: a list, a copy, a write. */
    private val jobs = Mutex()

    /** Asked for together, and not begun yet. */
    private val toSave = ArrayDeque<Int>()
    private var saved = 0

    /** What [ProjectsState.question] is about. */
    private class Asked(val question: ProjectQuestion, val file: ByteArray, val expected: Long)
    private var asked: Asked? = null

    /** The file behind [ProjectsState.offer]. */
    private var offered: ByteArray? = null

    init {
        scope.launch {
            library.entries.collect { all -> _state.update { it.copy(here = all.filter { e -> e.what.kind == EntryKind.PROJECT }) } }
        }
        scope.launch { fm1.now.collect { onFm1(it) } }
    }

    override fun fail(why: String) = _state.update { it.copy(error = why, note = null) }
    override fun tell(what: String) = _state.update { it.copy(note = what, error = null) }
    override fun dismiss() = _state.update { it.copy(error = null, note = null) }

    override fun setShown(shown: Boolean) {
        isShown = shown
        if (!shown) return
        lookFailed = false
        val link = linkTo(fm1.now.value)
        val isFresh = lookedAt?.let { link?.isSlow == true && now() - it < FRESH } == true
        if (!isFresh) lookedAt = null
        onFm1(fm1.now.value)
    }

    override fun look() {
        lookedAt = null
        lookFailed = false
        onFm1(fm1.now.value)
    }

    private fun onFm1(there: Fm1Now) {
        // (another one, or the same after an install. Not by its firmware: work of ours makes the session meet it anew, and it
        // may be told in other words then)
        if (there.transport != seen) {
            lookedAt = null
            lookFailed = false
        }
        seen = there.transport
        val why = whyNot(there)
        when {
            // (an install has the FM-1 now: its projects stay on the page)
            why != null && there.isBusyElsewhere && _state.value.onFm1 != null -> Unit
            why != null -> _state.update { it.copy(onFm1 = null, fm1Says = why, fm1Lacks = null, canLook = false) }
            lookFailed -> Unit
            else -> {
                _state.update { it.copy(fm1Says = null, canLook = true) }
                if (isShown && (lookedAt == null || _state.value.onFm1 == null) && !_state.value.isLooking) {
                    _state.update { it.copy(isLooking = true) }
                    scope.launch { jobs.withLock { list() } }
                }
            }
        }
    }

    private fun whyNot(there: Fm1Now): String? {
        val why = there.whyNot(WHAT, needsCable = false)
        if (why != null) return why
        val link = linkTo(there) ?: return "This SPOOL-8 is too old for this. Update it: press FIRMWARE at the top."
        return there.whyNot(WHAT, link.needsCable)
    }

    private fun link(): ProjectsLink {
        whyNot(fm1.now.value)?.let { throw ProjectException(it, ProjectProblem.NOT_ALLOWED) }
        return linkTo(fm1.now.value)!!
    }

    private suspend fun list() {
        try {
            val link = link()
            val slots = fm1.use(link.reads) { link.projects.list(this) }
            lookedAt = now()
            _state.update { it.copy(onFm1 = slots, fm1Says = null, fm1Lacks = lacks(link, slots)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lookFailed = true
            // (what was known may have been long ago: better none than wrong ones)
            _state.update { it.copy(onFm1 = null, fm1Says = e.inWords(), fm1Lacks = null) }
        } finally {
            _state.update { it.copy(isLooking = false) }
        }
        onFm1(fm1.now.value) // (what changed meanwhile)
    }

    private fun lacks(link: ProjectsLink, slots: List<ProjectSlot>): String? = when {
        fm1.now.value.firmware?.edition != MirrorEdition.SD_CARD -> null
        slots.size < link.places -> "The card isn't in the FM-1, so its other projects are out of reach."
        link.places < ON_CARD -> "With this SPOOL-8 the app reaches projects 1 to ${link.places} only."
        else -> null
    }

    override fun saveHere(slot: Int) {
        if (slot in toSave || _state.value.work?.let { !it.isToFm1 && it.slot == slot } == true) return
        toSave += slot
        _state.update { it.copy(error = null, note = null) }
        scope.launch { jobs.withLock { saveNext() } }
    }

    private suspend fun saveNext() {
        val slot = toSave.removeFirstOrNull() ?: return // (one before it went wrong)
        val number = saved + 1
        fun show(progress: Float) = _state.update {
            it.copy(work = CopyWork(isToFm1 = false, slot, progress, number = number, of = number + toSave.size))
        }
        show(0f)
        try {
            val link = link()
            val runs = fm1.now.value.firmware
            val file = fm1.use(link.reads) { link.projects.read(this, slot, ::show) }
            val kept = keepProject(file, "Project ${slot + 1}", runs)
            learn(slot, kept.project)
            saved = number
            if (toSave.isEmpty()) {
                tell(
                    when {
                        number > 1 -> "$number projects are saved here."
                        kept.isNew -> "Project ${slot + 1} is saved here."
                        else -> "Project ${slot + 1} is here already: \"${kept.entry.what.name}\"."
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val after = toSave.size
            toSave.clear()
            fail(e.inWords() + if (saved + after > 0) unsaved(slot, saved, after) else "")
        }
        if (toSave.isEmpty()) {
            saved = 0
            _state.update { it.copy(work = null) }
        }
    }

    /** Of several: which ones are here, and which aren't. */
    private fun unsaved(slot: Int, before: Int, after: Int): String {
        val which = if (after == 0) " isn't" else " and what comes after it aren't"
        val others = if (before == 0) "" else if (before == 1) " The one before it is." else " The $before before it are."
        return " Project ${slot + 1}$which saved here.$others"
    }

    /** What [slot] has turned out to hold, for a list that is older. */
    private fun learn(slot: Int, project: ProjectSummary) = _state.update { s ->
        s.copy(onFm1 = s.onFm1?.map { if (it.slot == slot) it.copy(project = project.copy(slot = slot)) else it })
    }

    override fun putOnFm1(id: String, slot: Int) {
        if (_state.value.work != null || asked != null) return
        val entry = library.entries.value.firstOrNull { it.id == id } ?: return
        _state.update { it.copy(error = null, note = null, work = CopyWork(isToFm1 = true, slot, 0f, isPreparing = true)) }
        scope.launch {
            jobs.withLock { trying { prepare(entry, slot) } }
            _state.update { it.copy(work = null) }
        }
    }

    /** Saves what is in [slot] here, unless it is already, and then asks. */
    private suspend fun prepare(entry: LibraryEntry, slot: Int, hasChanged: Boolean = false, mayLose: Boolean = false) {
        val link = link()
        val runs = fm1.now.value.firmware
        val file = library.read(entry.id)
        val place = _state.value.onFm1?.firstOrNull { it.slot == slot }
            ?: throw ProjectException("The FM-1's projects aren't known now. Look at them again first.")
        if (place.project != null && place.project.checksum == entry.what.checksum && !place.isChanged) {
            tell("\"${entry.what.name}\" is on the FM-1 as project ${slot + 1} already.")
            return
        }
        val isHere = place.project?.let { library.entries.value.copyOf(it) } != null
        var copy: ByteArray? = null
        val missing = fm1.use(link.reads) {
            if (place.project != null && !isHere) {
                copy = link.projects.read(this, slot) { progress ->
                    _state.update { it.copy(work = it.work?.copy(progress = progress)) }
                }
            }
            // (SPOOL-8 before 0.48 doesn't tell its edition over its link)
            val edition = runs?.edition ?: identify(this, speaksLcp = true)?.edition
                ?: throw ProjectException("The FM-1 didn't say which edition of SPOOL-8 it has. Nothing was replaced. Try again.")
            files.missingSamples(this, edition, file)
        }
        val kept = copy?.let {
            keepProject(it, "Project ${slot + 1}", runs, savedBefore = "\"${entry.what.name}\" went in its place")
        }
        if (kept != null) learn(slot, kept.project)
        val replaces = kept?.project ?: place.project
        val question = ProjectQuestion(
            entry = entry,
            slot = slot,
            replaces = replaces,
            losesChanges = mayLose || !link.tellsChanges || (place.isOpen && place.isChanged),
            missingSamples = missing,
            asksOnFm1 = link.asksOnFm1,
            hasChanged = hasChanged,
        )
        asked = Asked(question, file, replaces?.checksum ?: 0)
        _state.update { it.copy(question = question) }
    }

    override fun answer(yes: Boolean) {
        val it = asked ?: return
        asked = null
        _state.update { s -> s.copy(question = null, work = if (yes) CopyWork(isToFm1 = true, it.question.slot, 0f) else null) }
        if (!yes) return
        scope.launch {
            jobs.withLock { trying { write(it) } }
            _state.update { s -> s.copy(work = null) }
        }
    }

    private suspend fun write(it: Asked) {
        val (slot, name) = it.question.slot to it.question.entry.what.name
        val link = link()
        fun show(progress: Float?, isAsking: Boolean) = _state.update { s ->
            s.copy(work = s.work?.copy(progress = progress ?: s.work.progress, isAsking = isAsking))
        }
        val written = try {
            fm1.use(link.writes) {
                link.projects.write(
                    this, slot, it.file, it.expected, it.question.losesChanges,
                    onAsked = { show(null, isAsking = true) },
                    onProgress = { show(it, isAsking = false) },
                )
            }
        } catch (e: ProjectException) {
            when {
                // (both may come up while the question is open: nothing is written, and the person is asked again)
                e.problem == ProjectProblem.UNSAVED && !it.question.losesChanges -> {
                    asked = Asked(it.question.copy(losesChanges = true), it.file, it.expected)
                    _state.update { s -> s.copy(question = asked?.question) }
                }
                e.problem == ProjectProblem.CHANGED -> {
                    _state.update { s -> s.copy(work = CopyWork(isToFm1 = true, slot, 0f, isPreparing = true)) }
                    val slots = fm1.use(link.reads) { link.projects.list(this) }
                    _state.update { s -> s.copy(onFm1 = slots) }
                    prepare(it.question.entry, slot, hasChanged = true, mayLose = it.question.losesChanges)
                }
                else -> throw e
            }
            return
        }
        // (it says what is there now: a list would take seconds to say the same)
        learn(slot, files.contentsOf(it.file).projects.single().copy(checksum = written.checksum))
        tell("\"$name\" is on the FM-1 as project ${slot + 1} now." + written.note?.let { " $it" }.orEmpty())
        if (!link.isSlow && isShown) look()
    }

    override suspend fun onTaken(name: String, file: ByteArray, contents: BackupContents) {
        when {
            contents.projects.isEmpty() -> throw ProjectException("There is no project in this file.", ProjectProblem.NOT_A_PROJECT)
            contents.isOneProject -> {
                val kept = keepProject(file, name)
                tell(if (kept.isNew) "\"${kept.entry.what.name}\" is here now." else "It's here already: \"${kept.entry.what.name}\".")
            }
            else -> {
                offered = file
                _state.update { it.copy(offer = ProjectOffer(name.ifEmpty { "This file" }, contents.projects), error = null, note = null) }
            }
        }
    }

    override fun bring(slots: Set<Int>) {
        val file = offered ?: return
        val from = _state.value.offer ?: return
        offered = null
        _state.update { it.copy(offer = null) }
        if (slots.isEmpty()) return
        scope.launch {
            trying {
                for (slot in slots.sorted()) keepProject(files.oneProject(file, slot), "Project ${slot + 1} of ${from.name}")
                tell(if (slots.size == 1) "Project ${slots.single() + 1} is here now." else "${slots.size} projects are here now.")
            }
        }
    }

    private companion object {
        const val WHAT = "Projects"

        /** A whole backup for each list: not again within a minute, when nobody asks for it. */
        const val FRESH = 60_000L

        /** The places that SPOOL-8 SD has. */
        const val ON_CARD = 16
    }
}
