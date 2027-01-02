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
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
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
 * [ProjectsModel] on the [Library] and whatever way to its projects the FM-1 has: [linkOn] asks it, and is null for one that has
 * none over Bluetooth. It's asked once for each link, when the page needs it.
 */
class ProjectMover(
    scope: CoroutineScope,
    private val fm1: Fm1Work,
    library: Library,
    exchange: FileExchange,
    files: HubFiles,
    private val linkOn: suspend (Fm1Line) -> ProjectsLink?,
    private val now: () -> Long,
) : LibraryPage(scope, library, exchange, files), ProjectsModel {
    private val _state = MutableStateFlow(ProjectsState())
    override val state: StateFlow<ProjectsState> = _state.asStateFlow()

    private var isShown = false
    private var seen = ActiveFm1Transport.NONE

    /** Counts the links, so that what one of them still had to say isn't taken for the next one's. */
    private var links = 0

    /** What the FM-1 that is there now has answered to [linkOn]. */
    private class Way(val link: ProjectsLink?)
    private var way: Way? = null

    /** When the FM-1 was last asked for its projects, and whether that went wrong: it isn't asked again by itself then. */
    private var lookedAt: Long? = null
    private var lookFailed = false

    /** One after the other: a list, a copy, a write. */
    private val jobs = Mutex()

    /** A project that is to come here. [file]: as it was read already, when only the rest of a move is left. */
    private class Coming(val slot: Int, val isMove: Boolean, val file: ByteArray? = null)

    /** Asked for together, and not begun yet; and those of them that are done. */
    private val coming = ArrayDeque<Coming>()
    private val done = ArrayList<Int>()

    /** What [ProjectsState.question] is about. */
    private class Asked(val question: ProjectQuestion, val file: ByteArray, val expected: Long)
    private var asked: Asked? = null

    /** What [tryAgain] does. */
    private var again: (() -> Unit)? = null

    /** The file behind [ProjectsState.offer]. */
    private var offered: ByteArray? = null

    init {
        scope.launch {
            library.entries.collect { all -> _state.update { it.copy(here = all.filter { e -> e.what.kind == EntryKind.PROJECT }) } }
        }
        scope.launch { fm1.now.collect { onFm1(it) } }
    }

    override fun fail(why: String) = say(error = why)
    override fun tell(what: String) = say(note = what)
    override fun dismiss() = say()

    private fun say(error: String? = null, note: String? = null, again: (() -> Unit)? = null) {
        this.again = again
        _state.update { it.copy(error = error, note = note, canTryAgain = again != null) }
    }

    override fun tryAgain() {
        val it = again ?: return
        if (_state.value.work != null || asked != null) return
        dismiss()
        it()
    }

    /** As [trying], for what may go well with [again]. */
    private suspend fun trying(again: () -> Unit, work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            say(error = e.inWords(), again = again.takeIf { e.mayPass })
        }
    }

    override fun setShown(shown: Boolean) {
        isShown = shown
        if (!shown) return
        lookFailed = false
        val isFresh = lookedAt?.let { way?.link?.isSlow == true && now() - it < FRESH } == true
        if (!isFresh) lookedAt = null
        onFm1(fm1.now.value)
    }

    override fun look() {
        if (way?.link == null) way = null // (a poor link may have lost its answer)
        lookedAt = null
        lookFailed = false
        onFm1(fm1.now.value)
    }

    private fun onFm1(there: Fm1Now) {
        // (another one, or the same after an install. Not by its firmware: work of ours makes the session meet it anew, and it
        // may be told in other words then)
        if (there.transport != seen) {
            links++
            lookedAt = null
            lookFailed = false
        }
        if (there.transport != seen || there.isBusyElsewhere) way = null // (an install may be what it's busy with)
        seen = there.transport
        val why = there.whyNot(WHAT)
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

    private suspend fun link(): ProjectsLink {
        val there = fm1.now.value
        there.whyNot(WHAT)?.let { why ->
            val problem = when {
                there.transport == ActiveFm1Transport.NONE -> ProjectProblem.LINK
                there.isBusyElsewhere || there.firmware == null -> ProjectProblem.BUSY
                else -> ProjectProblem.NOT_ALLOWED
            }
            throw ProjectException(why, problem)
        }
        val link = links
        val known = way ?: Way(fm1.use(LineUse.BESIDE) { linkOn(this) }).also { if (link == links) way = it }
        return known.link ?: throw ProjectException(OLDER, ProjectProblem.NOT_ALLOWED)
    }

    private suspend fun list() {
        val at = links
        try {
            val link = link()
            val slots = fm1.use(link.reads) { link.projects.list(this) }
            if (at == links) lookedAt = now()
            _state.update { it.copy(onFm1 = slots, fm1Says = null, fm1Lacks = lacks(link, slots), cannotMove = link.cannotMove) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lookFailed = at == links
            // (what was known may have been long ago: better none than wrong ones)
            _state.update { it.copy(onFm1 = null, fm1Says = e.inWords(), fm1Lacks = null) }
        } finally {
            _state.update { it.copy(isLooking = false) }
        }
        onFm1(fm1.now.value) // (what changed meanwhile)
    }

    private fun lacks(link: ProjectsLink, slots: List<ProjectSlot>): String? = when {
        fm1.now.value.firmware?.edition != MirrorEdition.SD_CARD -> null
        slots.size < link.placesOnSd -> "The card isn't in the FM-1, so its other projects are out of reach."
        link.placesOnSd < ProjectsLink.ON_SD -> "With this SPOOL-8 the app reaches projects 1 to ${link.placesOnSd} only."
        else -> null
    }

    override fun saveHere(slot: Int) = come(Coming(slot, isMove = false))
    override fun moveHere(slot: Int) = come(Coming(slot, isMove = true))

    private fun come(it: Coming) {
        if (coming.any { c -> c.slot == it.slot } || _state.value.work?.let { w -> !w.isToFm1 && w.slot == it.slot } == true) return
        coming += it
        dismiss()
        scope.launch { jobs.withLock { comeNext() } }
    }

    private suspend fun comeNext() {
        val it = coming.removeFirstOrNull() ?: return // (one before it went wrong)
        val slot = it.slot
        val number = done.size + 1
        var read = it.file
        var isRemoving = false
        fun show(progress: Float) = _state.update { s ->
            val work = CopyWork(isToFm1 = false, slot, progress, isMove = it.isMove, isRemoving = isRemoving, number = number, of = number + coming.size)
            s.copy(work = work)
        }
        show(0f)
        try {
            val link = link()
            val (name, runs) = "Project ${slot + 1}" to fm1.now.value.firmware
            val kept = if (it.isMove) {
                _state.value.whyNotMoved(setOf(slot))?.let { why -> throw ProjectException(why, ProjectProblem.NOT_ALLOWED) }
                fm1.use(link.writes) {
                    val file = read ?: link.projects.read(this, slot) { progress -> show(progress * READ) }.also { file -> read = file }
                    val kept = keepForSure(file, name, runs)
                    isRemoving = true
                    show(READ)
                    link.projects.clear(this, slot, kept.project.checksum)
                    kept
                }
            } else {
                keepProject(fm1.use(link.reads) { link.projects.read(this, slot, ::show) }, name, runs)
            }
            learn(slot, kept.project.takeUnless { _ -> it.isMove })
            done += slot
            if (coming.isEmpty()) {
                tell(if (it.isMove) moved(kept) else saved(kept))
                if (it.isMove && !link.isSlow && isShown) look()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val after = coming.toList()
            coming.clear()
            val hasChanged = (e as? ProjectException)?.problem == ProjectProblem.CHANGED
            val rest = listOf(Coming(slot, it.isMove, read.takeUnless { hasChanged })) + after
            val slots = after.map { a -> a.slot }
            // (the FM-1 says the same of one that was opened)
            val what = if (isRemoving && hasChanged) "Project ${slot + 1} was opened or saved again on the FM-1 in the meantime." else e.inWords()
            say(
                error = what + if (it.isMove) unmoved(slot, slots, e, isRemoving) else unsaved(slot, slots),
                again = { rest.forEach(::come) }.takeIf { e.mayPass || hasChanged },
            )
            if ((hasChanged || (isRemoving && e.isLinkGone)) && isShown) look()
        }
        if (coming.isEmpty()) {
            done.clear()
            _state.update { s -> s.copy(work = null) }
        }
    }

    private fun saved(last: KeptProject): String = when {
        done.size > 1 -> "${done.size} projects are saved here."
        last.isNew -> "Project ${done.single() + 1} is saved here."
        else -> "Project ${done.single() + 1} is here already: \"${last.entry.what.name}\"."
    }

    private fun moved(last: KeptProject): String = when {
        done.size > 1 -> "${done.size} projects are here now. Their places on the FM-1 are empty."
        last.isNew -> "Project ${done.single() + 1} is here now. Its place on the FM-1 is empty."
        else -> "Project ${done.single() + 1} is here: it's \"${last.entry.what.name}\". Its place on the FM-1 is empty now."
    }

    /** Of several: which ones are here, and which aren't. */
    private fun unsaved(slot: Int, after: List<Int>): String {
        if (done.isEmpty() && after.isEmpty()) return ""
        val which = if (after.isEmpty()) " isn't" else " and what comes after it aren't"
        val others = if (done.isEmpty()) "" else if (done.size == 1) " The one before it is." else " The ${done.size} before it are."
        return " Project ${slot + 1}$which saved here.$others"
    }

    /** Where each project is now that one of them couldn't be moved. */
    private fun unmoved(slot: Int, after: List<Int>, why: Throwable, isHere: Boolean): String = listOfNotNull(
        when {
            (why as? ProjectException)?.problem == ProjectProblem.CHANGED -> "It stays there, and the copy here was made before that."
            // (the FM-1 may have done it, and its answer got lost)
            isHere && why.isLinkGone -> "Project ${slot + 1} is saved here, and may still be on the FM-1 too."
            isHere -> "Project ${slot + 1} is saved here, and still on the FM-1 too."
            else -> "Project ${slot + 1} stays on the FM-1."
        },
        after.inWords()?.let { (who, isOne) -> "$who ${if (isOne) "wasn't" else "weren't"} touched." },
        done.inWords()?.let { (who, isOne) -> "$who ${if (isOne) "was" else "were"} moved." },
    ).joinToString("") { " $it" }

    private fun List<Int>.inWords(): Pair<String, Boolean>? = when (size) {
        0 -> null
        1 -> "Project ${single() + 1}" to true
        else -> "Projects ${listed(map { "${it + 1}" }, most = ProjectsLink.ON_SD)}" to false
    }

    /** What [slot] has turned out to hold, for a list that is older. */
    private fun learn(slot: Int, project: ProjectSummary?) = _state.update { s ->
        s.copy(onFm1 = s.onFm1?.map { if (it.slot == slot) it.copy(project = project?.copy(slot = slot)) else it })
    }

    override fun putOnFm1(id: String, slot: Int) {
        if (_state.value.work != null || asked != null) return
        val entry = library.entries.value.firstOrNull { it.id == id } ?: return
        dismiss()
        _state.update { it.copy(work = CopyWork(isToFm1 = true, slot, 0f, isPreparing = true)) }
        scope.launch {
            jobs.withLock { trying(again = { putOnFm1(id, slot) }) { prepare(entry, slot) } }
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
        val isHere = place.project?.let { hasCopyOf(it) } == true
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
            keepForSure(it, "Project ${slot + 1}", runs, savedBefore = "\"${entry.what.name}\" went in its place")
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
        _state.update { s -> s.copy(question = null) }
        if (yes) startWriting(it)
    }

    /** Again after something went wrong, it is the very same write: that goes on from where it was, if the way there can. */
    private fun startWriting(it: Asked) {
        _state.update { s -> s.copy(work = CopyWork(isToFm1 = true, it.question.slot, 0f)) }
        scope.launch {
            jobs.withLock {
                trying(again = { startWriting(it) }) {
                    try {
                        write(it)
                    } catch (e: Throwable) {
                        // (the FM-1 may have done it, and its answer got lost: the list says which one is there)
                        if (e.isLinkGone && isShown) look()
                        throw e
                    }
                }
            }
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
                // (the app empties no place by itself: whoever plays it knows which one can go)
                e.problem == ProjectProblem.ROOM -> throw ProjectException(if (link.cannotMove == null) NO_ROOM else NO_ROOM_OLDER, e.problem, e)
                else -> throw e
            }
            return
        }
        // (it says what is there now: a list would take seconds to say the same)
        learn(slot, files.contentsOf(it.file).projects.single().copy(checksum = written.checksum))
        val what = if (it.question.replaces != null) "replaced project ${slot + 1} on the FM-1." else "is on the FM-1 as project ${slot + 1} now."
        tell("\"$name\" $what" + written.note?.let { " $it" }.orEmpty())
        if (!link.isSlow && isShown) look()
    }

    /**
     * Not while the FM-1 is written or asked about: the project that goes there is needed until then, and so is the copy of one that
     * is about to go from there.
     */
    override fun remove(id: String) {
        if (_state.value.work != null || asked != null) fail(NOT_NOW) else super.remove(id)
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

        const val OLDER = "${LinkProjects.OLDER_OVER_BLUETOOTH} Or connect it with the USB cable."

        const val NO_ROOM = "The FM-1 has no room for this project. Move one here first: pick it on the left and press Move."
        const val NO_ROOM_OLDER = "The FM-1 has no room for this project. Delete one on the FM-1 first."

        const val NOT_NOW = "The FM-1 is being written now. Delete it when that is done."

        /** How much of a move is the reading. */
        const val READ = 0.9f

        /** It is over after a while, or once the person has done what it says. */
        val PASSING = setOf(ProjectProblem.PLAYING, ProjectProblem.BUSY, ProjectProblem.CARD, ProjectProblem.LINK)

        val Throwable.isLinkGone: Boolean
            get() = this is LineLostException || (this is ProjectException && problem == ProjectProblem.LINK)

        val Throwable.mayPass: Boolean
            get() = this is LineLostException || this is LineBusyException || (this is ProjectException && problem in PASSING)
    }
}
