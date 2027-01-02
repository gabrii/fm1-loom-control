package com.gabrii.spool8.projects

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.REFUSED
import com.gabrii.spool8.link.readAhead
import kotlinx.coroutines.CancellationException

/** The FM-1 said no to [op]. [code] is null for a reason that this app doesn't know. */
internal class ProjRefusal(val op: ProjOp, val code: ProjCode?) : Exception("$op: $code")

/** No answer, or none to what it is now: whoever talks begins again, and goes on from where the FM-1 is. */
internal class ProjSilence(op: ProjOp) : Exception("$op: no answer")

/**
 * A conversation about projects with the FM-1: one request at a time, which goes out again until its answer is there. The answer
 * is all the pacing it needs, over Bluetooth too. Only reads go ahead of it there ([fetchAhead]).
 */
internal class ProjTalk private constructor(private val line: Fm1Line) {
    lateinit var fm1: ProjHello
        private set
    private var tag = 0
    private var furthest = -1
    private var isLastLook = false

    /** What [fetchAhead] has of a part that it couldn't finish. */
    private val begun = HashMap<PartSum, ByteArray>()

    /** Until then it is worth trying. Each step further puts it off. */
    private var giveUpAt = line.nowMs() + FIRST_MS

    val isHopeful: Boolean get() = line.nowMs() < giveUpAt
    private val isUsb: Boolean get() = line.transport == ActiveFm1Transport.USB

    private suspend fun greet() {
        val isFirst = !::fm1.isInitialized
        fm1 = ProjHello.of(ask(ProjOp.HELLO))
        if (isFirst) giveUpAt = line.nowMs() + PATIENCE_MS
    }

    /** [n] says how far it got, in whatever goes up. Having been there before is no progress. */
    fun reached(n: Int) {
        if (n <= furthest) return
        furthest = n
        giveUpAt = line.nowMs() + PATIENCE_MS
    }

    /** From its beginning, which whoever calls this doesn't do for ever. */
    fun startOver() {
        furthest = -1
        isLastLook = false
        reached(0)
    }

    /** All is said, and only its outcome isn't known: that is found out soon, or not at all. */
    fun lookOnceMore() {
        if (!isLastLook) giveUpAt = line.nowMs() + FIRST_MS
        isLastLook = true
    }

    suspend fun stat(slot: Int): ProjStat = ProjStat.of(ask(ProjOp.STAT, byteArrayOf(slot.toByte())))

    /**
     * The [wanted] parts of [slot] as they are saved, the others empty. Those in [have] aren't asked for again, and what comes is
     * put there, so that it goes on when it begins again. A project saved while it is read is read again.
     */
    suspend fun read(
        slot: Int,
        wanted: Iterable<Int>,
        have: MutableMap<PartSum, ByteArray>,
        onProgress: (Float) -> Unit = {},
    ): Pair<ProjStat, List<ByteArray>> {
        repeat(READS) {
            val stat = stat(slot)
            val all = wanted.sumOf { stat.sums[it].length }
            fetchAhead(wanted.map { PartAt(slot, it, stat.sums[it]) }, have) { onProgress(it.toFloat() / all) }
            var before = 0
            val isWhole = wanted.all { part ->
                fetch(slot, part, stat.sums[part], have) { onProgress((before + it).toFloat() / all) }
                    .also { before += stat.sums[part].length }
            }
            if (isWhole) return stat to List(Proj.PARTS) { if (it in wanted) have[stat.sums[it]] ?: EMPTY else EMPTY }
        }
        throw ProjRefusal(ProjOp.GET, ProjCode.BUSY)
    }

    /**
     * Puts there what it gets of [wanted] over Bluetooth, by asking for the next piece before it has the last one. The rest is for
     * [fetch], which knows what is wrong with it. [onBytes] says how much of it all is there.
     */
    suspend fun fetchAhead(wanted: List<PartAt>, have: MutableMap<PartSum, ByteArray>, onBytes: (Int) -> Unit) {
        val pieces = wanted.filter { it.sum.length > 0 && it.sum !in have }.distinctBy { it.sum }.flatMap { part ->
            (0 until part.sum.length step fm1.most).map { Piece(part, it, minOf(fm1.most, part.sum.length - it)) }
        }
        val before = wanted.filter { it.sum in have }.sumOf { it.sum.length }
        val kept = have.values.sumOf { it.size }
        val tags = IntArray(pieces.size)
        var part = EMPTY
        var got = 0
        line.readAhead(
            pieces.size,
            request = { i ->
                tag = tag + 1 and 0x7F
                tags[i] = tag
                pieces[i].run { ProjFrame(ProjOp.GET.ordinal, tag, Proj.get(of.slot, of.part, at, size)).toSysEx() }
            },
            // (it says which request it answers by that one's tag)
            answer = { message, i ->
                Proj.answer(message, ProjOp.GET, tags[i], pieces[i].size)?.let { if (it.code == ProjCode.OK) unpacked(it.body, 1) else REFUSED }
            },
        ) { i, bytes ->
            val sum = pieces[i].of.sum
            part = if (pieces[i].at == 0) bytes else part + bytes
            begun.clear()
            when {
                part.size < sum.length -> begun[sum] = part
                PartSum.of(part) == sum -> have[sum] = part
                else -> return@readAhead false
            }
            got += bytes.size
            onBytes(before + got)
            reached(kept + got)
            true
        }
    }

    private class Piece(val of: PartAt, val at: Int, val size: Int)

    /** False when the part isn't what [sum] says any more. */
    suspend fun fetch(
        slot: Int,
        part: Int,
        sum: PartSum,
        have: MutableMap<PartSum, ByteArray>,
        onBytes: (Int) -> Unit = {},
    ): Boolean {
        if (sum.length == 0 || sum in have) return true
        val bytes = ByteArray(sum.length)
        var at = begun.remove(sum)?.also { it.copyInto(bytes) }?.size ?: 0
        while (at < bytes.size) {
            val n = minOf(fm1.most, bytes.size - at)
            val answer = try {
                ask(ProjOp.GET, Proj.get(slot, part, at, n), data = n)
            } catch (e: ProjRefusal) {
                if (e.code == ProjCode.ARG || e.code == ProjCode.NONE) return false // (it has become shorter)
                throw e
            }
            unpacked(answer.body, 1).copyInto(bytes, at)
            at += n
            onBytes(at)
            reached(have.values.sumOf { it.size } + at)
        }
        if (PartSum.of(bytes) != sum) return false
        have[sum] = bytes
        return true
    }

    /**
     * The answer to a request: OK, or one of [ok]. Throws [ProjRefusal] for any other, and [ProjSilence] for none. An FM-1 that is
     * busy is asked again for a while.
     */
    suspend fun ask(op: ProjOp, args: ByteArray = EMPTY, data: Int = 0, vararg ok: ProjCode): ProjAnswer {
        val busyUntil = line.nowMs() + BUSY_MS
        while (true) {
            val answer = request(op, args, data)
            when {
                answer.code == ProjCode.OK || answer.code in ok -> return answer
                answer.code != ProjCode.BUSY || line.nowMs() >= busyUntil -> throw ProjRefusal(op, answer.code)
            }
            line.pause(BUSY_AGAIN_MS)
        }
    }

    private suspend fun request(op: ProjOp, args: ByteArray, data: Int): ProjAnswer {
        tag = tag + 1 and 0x7F
        val message = ProjFrame(op.ordinal, tag, args).toSysEx()
        line.forget()
        repeat(if (op == ProjOp.HELLO) HELLOS else TRIES) {
            line.send(message)
            val answer = answer(op, data)
            // (it arrived damaged: again, at once)
            if (answer != null && answer.code != ProjCode.FRAME) return answer
        }
        throw ProjSilence(op)
    }

    private suspend fun answer(op: ProjOp, data: Int): ProjAnswer? {
        val until = line.nowMs() + timeFor(op)
        while (true) {
            val left = until - line.nowMs()
            if (left <= 0) return null
            val message = line.next(left) ?: return null
            Proj.answer(message, op, tag, data)?.let { return it }
        }
    }

    private fun timeFor(op: ProjOp): Long = when (op) {
        ProjOp.HELLO -> 700
        ProjOp.DATA -> if (isUsb) 1_000 else 1_500
        ProjOp.END -> 10_000
        else -> if (isUsb) 500 else 1_000
    }

    /** What was sent so far is thrown away there, and the slot is as it was. Nobody waits for the answer. */
    fun drop(session: Int) {
        tag = tag + 1 and 0x7F
        try {
            line.send(ProjFrame(ProjOp.DROP.ordinal, tag, byteArrayOf(session.toByte())).toSysEx())
        } catch (_: LineLostException) {
            // (it forgets by itself)
        }
    }

    /**
     * The link went: is it back? Only work that has the FM-1 for itself sees that on the same line. Any other opens a new one, asks
     * for the same once more, and goes on from there.
     */
    private suspend fun isBack(): Boolean = try {
        isHopeful && line.awaitRestart(giveUpAt - line.nowMs())
    } catch (e: CancellationException) {
        throw e
    } catch (_: IllegalStateException) {
        false
    } catch (_: LineLostException) {
        false
    }

    companion object {
        private const val HELLOS = 2
        private const val TRIES = 6
        private const val READS = 3
        private const val BUSY_MS = 10_000L
        private const val BUSY_AGAIN_MS = 500L
        private const val FIRST_MS = 10_000L
        private const val PATIENCE_MS = 60_000L

        /** Whether the firmware knows these messages. */
        suspend fun isKnown(line: Fm1Line): Boolean = newestFormat(line) != null

        /** The newest format of a project that the firmware reads, or null when it doesn't know these messages. */
        suspend fun newestFormat(line: Fm1Line): Int? = try {
            ProjTalk(line).apply { greet() }.fm1.newestFormat
        } catch (_: ProjSilence) {
            null
        }

        /**
         * Runs [work] with the FM-1 greeted, again from its beginning when an answer doesn't come or the link went and is back: so
         * [work] looks first how far it is. What stops it for good is a [ProjectException]; [slot] is the one it is about.
         */
        suspend fun <T> about(line: Fm1Line, slot: Int = 0, work: suspend ProjTalk.() -> T): T {
            val talk = ProjTalk(line)
            while (true) {
                try {
                    talk.greet()
                    return talk.work()
                } catch (e: ProjSilence) {
                    if (talk.isHopeful) continue
                    val words = if (talk.isUsb) "The FM-1 stopped answering. Try again." else ProjCode.CRC.say(slot)
                    throw ProjectException(words, ProjectProblem.LINK, e)
                } catch (e: LineLostException) {
                    if (talk.isBack()) continue
                    throw ProjectException("The FM-1 was disconnected. Connect it and try again.", ProjectProblem.LINK, e)
                } catch (e: ProjRefusal) {
                    throw e.forPeople(talk, slot)
                }
            }
        }

        private fun ProjRefusal.forPeople(talk: ProjTalk, slot: Int): ProjectException {
            val isCardPlaying = code == ProjCode.BUSY && (op == ProjOp.STAT || op == ProjOp.GET) && talk.fm1.isSd && talk.fm1.isPlaying
            val words = if (isCardPlaying) {
                "The FM-1 is busy playing from its card. Stop the music and try again."
            } else {
                code?.say(slot) ?: ProjCode.NOT_ACCEPTED
            }
            return ProjectException(words, code?.problem ?: ProjectProblem.OTHER, this)
        }
    }
}
