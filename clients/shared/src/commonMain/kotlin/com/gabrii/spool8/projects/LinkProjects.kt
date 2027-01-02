package com.gabrii.spool8.projects

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import kotlinx.coroutines.CancellationException

/**
 * Projects one by one by the FM-1's own messages for them, over USB and Bluetooth, in every slot of both editions. Nothing is asked
 * on the FM-1's screen, and it doesn't restart.
 *
 * - [list] and [read] work while it plays, and beside the session ([LineUse.BESIDE]).
 * - [write] and [clear] need it stopped. Cut off at any moment, the slot has the old project or the new one, whole. The same call
 *   made again goes on from where it was, for as long as this object and the FM-1 both remember it. On a line for this alone
 *   ([LineUse.ALONE]) that happens by itself when the link comes back; and the screen mirror and the meters are out of the way.
 *
 * So one of these is kept for as long as the FM-1 is linked, and not made anew for each call.
 */
class LinkProjects(
    /** The names of the samples that a standard edition's project plays, of its settings alone. Null: nobody asks. */
    private val samplesOf: ((parts: List<ByteArray>) -> List<String>)? = null,
    private val files: ProjectFiles = OneProjectFiles(),
) : Fm1Projects {
    /** What [list] needed of the projects, so that the next list only asks what has changed. */
    private val listed = HashMap<PartSum, ByteArray>()

    /** The last one that the FM-1 was told to keep, when it isn't known whether it did. */
    private var unanswered: Unanswered? = null

    /** What goes into [slot] in the place of what has the mark [expected]. */
    private data class Order(val slot: Int, val expected: Long, val mark: Long, val sums: List<PartSum>)

    private class Unanswered(val order: Order, val before: List<PartSum>)

    /** Without the slots that the FM-1 can't reach, its card being out. On the SD edition, samples are their files' paths. */
    override suspend fun list(line: Fm1Line): List<ProjectSlot> = ProjTalk.about(line) {
        val needed = if (fm1.isSd) listOf(Proj.NAMES) else if (samplesOf != null) listOf(0) else emptyList()
        (0 until fm1.slots).mapNotNull { slot ->
            val (stat, parts) = read(slot, needed, listed)
            reached(listed.values.sumOf { it.size } + slot)
            if (stat.isAway) return@mapNotNull null
            val project = if (!stat.isThere) null else ProjectSummary(
                slot = slot,
                bpm = stat.bpm,
                scenes = stat.scenes.takeIf { it > 0 },
                bytes = Proj.STORED.sumOf { stat.sums[it].length },
                checksum = stat.mark,
                samples = if (fm1.isSd) SampleNames.ofPart(parts[Proj.NAMES]).paths else samplesOf?.invoke(parts).orEmpty(),
            )
            ProjectSlot(slot, project, stat.isOpen, stat.isUnsaved)
        }
    }

    override suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit): ByteArray {
        val have = HashMap<PartSum, ByteArray>()
        return ProjTalk.about(line, slot) {
            val (stat, parts) = read(slot, 0 until Proj.PARTS, have, onProgress)
            if (stat.isAway) throw ProjRefusal(ProjOp.GET, ProjCode.CARD)
            if (!stat.isThere) throw ProjectException("Project ${slot + 1} is empty, so there is nothing to save.")
            files.fileOf(FiledProject(slot, parts, fm1.isSd, fm1.isPlaying))
        }
    }

    override suspend fun write(
        line: Fm1Line,
        slot: Int,
        file: ByteArray,
        expected: Long,
        loseChanges: Boolean,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): WrittenProject {
        val project = files.projectIn(file)
        var note: String? = null
        val written = put(line, slot, expected, loseChanges, onProgress) { fm1 ->
            if (project.format > fm1.newestFormat) throw ProjRefusal(ProjOp.HELLO, ProjCode.FORMAT)
            if (project.isFromSd == fm1.isSd) return@put project.parts
            note = noteOf(project)
            // (its samples' files are on no card there, and its note of the slot would be taken for one by an SD edition later)
            if (fm1.isSd) project.parts else listOf(FiledProject.withoutSlot(project.parts[0])) + project.parts.slice(1..6) + EMPTY
        }
        return written.copy(note = listOfNotNull(note, written.note).joinToString(" ").ifEmpty { null })
    }

    /**
     * Empties [slot], which holds the project [expected] and isn't the open one. Where there is no room for a project beside the one
     * it replaces ([ProjectProblem.ROOM]), this makes some: until the next [write] is done, only the app has either of them.
     */
    suspend fun clear(line: Fm1Line, slot: Int, expected: Long) {
        put(line, slot, expected, loseChanges = false, {}) { List(Proj.PARTS) { EMPTY } }
    }

    /** Between editions. Both keep what a project plays elsewhere. */
    private fun noteOf(project: FiledProject): String? = when {
        project.samples?.isEmpty() == true -> null
        project.isFromSd -> "It comes from SPOOL-8 SD, whose samples are files on its card. Choose samples for its tracks again."
        else -> "Its samples aren't in the file. If its tracks play the wrong ones, choose them again."
    }

    private suspend fun put(
        line: Fm1Line,
        slot: Int,
        expected: Long,
        loseChanges: Boolean,
        onProgress: (Float) -> Unit,
        partsFor: (ProjHello) -> List<ByteArray>,
    ): WrittenProject {
        var session = 0
        var beginnings = 0
        var talk: ProjTalk? = null
        var isSecondTry = false
        val onSession = { id: Int, at: Int ->
            session = id
            // (an FM-1 that forgets each time isn't asked for ever)
            if (at == 0 && ++beginnings > BEGINNINGS) throw ProjRefusal(ProjOp.BEGIN, ProjCode.CRC)
            if (at == 0) talk?.startOver()
        }
        try {
            return ProjTalk.about(line, slot) {
                talk = this
                if (fm1.version > Proj.VERSION) throw ProjectException("This SPOOL-8 is newer than the app. Update the app first.")
                if (!fm1.canWrite) throw ProjRefusal(ProjOp.HELLO, ProjCode.DENIED)
                val parts = partsFor(fm1)
                val order = Order(slot, expected, projectMark(parts), parts.map(PartSum::of))
                try {
                    send(order, parts.reduce(ByteArray::plus), loseChanges, onSession, onProgress)
                } catch (e: ProjRefusal) {
                    if (e.code != ProjCode.FLASH || isSecondTry) throw e
                    isSecondTry = true
                    throw ProjSilence(e.op) // (once more, from the beginning)
                }
            }
        } catch (e: CancellationException) {
            if (session != 0) talk?.drop(session)
            throw e
        }
    }

    private suspend fun ProjTalk.send(
        order: Order,
        image: ByteArray,
        loseChanges: Boolean,
        onSession: (id: Int, at: Int) -> Unit,
        onProgress: (Float) -> Unit,
    ): WrittenProject {
        val stat = stat(order.slot)
        when {
            stat.isAway -> throw ProjRefusal(ProjOp.STAT, ProjCode.CARD)
            isDone(order, stat) -> return WrittenProject(stat.mark).also { unanswered = null }
            stat.mark != order.expected -> throw ProjRefusal(ProjOp.STAT, ProjCode.CHANGED)
            stat.isOpen && stat.isUnsaved && !loseChanges -> throw ProjRefusal(ProjOp.STAT, ProjCode.UNSAVED)
        }
        val begun = ask(ProjOp.BEGIN, Proj.begin(order.slot, order.expected, order.sums))
        val session = begun.body[1].toInt()
        val ends = order.sums.runningFold(0) { at, sum -> at + sum.length }.drop(1)
        val damaged = IntArray(Proj.PARTS)
        var at = begun.body.septets(2, 3).toInt().coerceAtMost(image.size)
        onSession(session, at)
        while (true) {
            while (at < image.size) {
                val part = ends.indexOfFirst { it > at }
                val bytes = image.copyOfRange(at, minOf(at + fm1.most, ends[part]))
                val answer = goingOn(ProjOp.DATA, Proj.data(session, at, bytes), ProjCode.ORDER, ProjCode.CRC)
                if (answer.code == ProjCode.CRC && ++damaged[part] > PARTS_AGAIN) {
                    drop(session)
                    throw ProjRefusal(ProjOp.DATA, ProjCode.CRC)
                }
                if (answer.next in 0..image.size) at = answer.next
                reached(at)
                onProgress(at.toFloat() / image.size)
            }
            unanswered = Unanswered(order, stat.sums)
            val answer = try {
                goingOn(ProjOp.END, Proj.end(session, loseChanges), ProjCode.ORDER, ProjCode.HALF)
            } catch (e: ProjSilence) {
                lookOnceMore()
                throw e
            } catch (e: ProjRefusal) {
                unanswered = null
                throw e
            }
            unanswered = null
            if (answer.code != ProjCode.ORDER) {
                onProgress(1f)
                // (not finished, it is the new one all the same: nothing keeps the old one any more)
                if (answer.code == ProjCode.HALF) return WrittenProject(order.mark, ProjCode.HALF.say(order.slot))
                return WrittenProject(answer.body.septets(2, 5))
            }
            at = answer.next.coerceAtMost(image.size)
        }
    }

    /** What a session is asked. One that the FM-1 doesn't know any more begins again, if it isn't done. */
    private suspend fun ProjTalk.goingOn(op: ProjOp, args: ByteArray, vararg ok: ProjCode): ProjAnswer = try {
        if (!isHopeful) throw ProjSilence(op) // (it answers, and gets nowhere)
        ask(op, args, ok = ok)
    } catch (e: ProjRefusal) {
        throw if (e.code == ProjCode.NONE) ProjSilence(op) else e
    }

    /** The slot has the new project already: the answer that said so got lost. */
    private fun isDone(order: Order, stat: ProjStat): Boolean {
        // (the same one over itself takes back what wasn't saved of it)
        if (stat.mark == order.mark) return order.mark != order.expected || !stat.isUnsaved
        val last = unanswered?.takeIf { it.order == order } ?: return false
        // The open one is tidied as it is loaded, which changes its settings: its patterns tell, if the old one's were others
        val patterns = order.sums.drop(1)
        return stat.mark != order.expected && stat.sums.drop(1) == patterns && last.before.drop(1) != patterns
    }

    companion object {
        private const val PARTS_AGAIN = 3
        private const val BEGINNINGS = 5

        /** Why there are no projects when [projectsOn] has no way to them. */
        const val OLDER_OVER_BLUETOOTH = "Update SPOOL-8 on the FM-1 to copy single projects over Bluetooth."
    }
}

/**
 * The way to the projects of the FM-1 on [line]: by its own messages for them, [link], or [older], the one for firmware that
 * doesn't know those, which works over USB only. Null when there is none ([LinkProjects.OLDER_OVER_BLUETOOTH]).
 */
suspend fun projectsOn(line: Fm1Line, link: LinkProjects, older: Fm1Projects?): Fm1Projects? = try {
    when {
        ProjTalk.isKnown(line) -> link
        line.transport == ActiveFm1Transport.USB -> older
        else -> null
    }
} catch (e: LineLostException) {
    throw ProjectException("The FM-1 was disconnected. Connect it and try again.", ProjectProblem.LINK, e)
}

/**
 * Puts [file]'s project in the place of what [now] says is there, once [keep] has the copy of that. When the copy can't be made or
 * kept, nothing is written; nor when the slot holds something else than [now] says by then.
 */
suspend fun Fm1Projects.replace(
    line: Fm1Line,
    now: ProjectSlot,
    file: ByteArray,
    loseChanges: Boolean,
    keep: suspend (copy: ByteArray) -> Unit,
    onAsked: () -> Unit,
    onProgress: (Float) -> Unit,
): WrittenProject {
    val old = now.project
    if (old != null) keep(read(line, now.slot) { onProgress(it / 2) })
    val copied = if (old != null) 0.5f else 0f
    return write(line, now.slot, file, old?.checksum ?: 0, loseChanges, onAsked) { onProgress(copied + it * (1 - copied)) }
}
