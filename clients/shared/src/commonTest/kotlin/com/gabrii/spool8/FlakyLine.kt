package com.gabrii.spool8

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** What becomes of a message on its way to the FM-1 and of what it answers. */
internal enum class Mishap {
    NONE,

    /** The FM-1 never hears it. */
    REQUEST_LOST,

    /** One of its answers never comes. */
    ANSWER_LOST,
    ANSWERED_TWICE,

    /** The FM-1 is busy: it does this, and everything after it, later than anybody waits. */
    LATE,

    /** The port gives the message back before its answer. */
    ECHO,

    /** A USB packet of it is lost: the FM-1 hears the rest. */
    CUT_SHORT,

    /** The cable comes out as it is sent. */
    UNPLUGGED,
}

/**
 * A line to a simulated FM-1, on a clock that only moves when somebody waits: [device] gives its answers to a message, and
 * does one after another as an FM-1 does.
 */
internal class FlakyLine(private val device: (ByteArray) -> List<ByteArray>) : Fm1Line {
    /** By the message's number, from 0. */
    var mishap: (Int, ByteArray) -> Mishap = { _, _ -> Mishap.NONE }

    /** Which of its answers [Mishap.ANSWER_LOST] loses. */
    var lost: (Int) -> Int = { 0 }
    val sent = mutableListOf<ByteArray>()
    var isGone = false
    private val heard = ArrayDeque<Pair<Long, ByteArray>>()
    private var now = 0L
    private var freeAt = 0L

    override val transport: ActiveFm1Transport get() = ActiveFm1Transport.USB
    override fun nowMs(): Long = now

    override fun send(message: ByteArray) {
        if (isGone) throw LineLostException()
        val what = mishap(sent.size, message)
        sent += message
        if (what == Mishap.UNPLUGGED) {
            isGone = true
            return
        }
        if (what == Mishap.REQUEST_LOST) return
        if (what == Mishap.ECHO) heard += now to message
        val middle = message.size / 2
        val answers = device(
            if (what == Mishap.CUT_SHORT) message.copyOf(middle) + message.copyOfRange(middle + 3, message.size) else message,
        ).toMutableList()
        freeAt = maxOf(freeAt, now) + if (what == Mishap.LATE) 11_000 else 2
        if (what == Mishap.ANSWER_LOST && answers.isNotEmpty()) answers.removeAt(lost(answers.size).coerceIn(answers.indices))
        for (a in answers) {
            heard += freeAt to a
            if (what == Mishap.ANSWERED_TWICE) heard += freeAt to a
        }
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        if (isGone) throw LineLostException()
        val first = heard.firstOrNull()
        if (first == null || first.first > now + timeoutMs) {
            now += timeoutMs
            return null
        }
        now = maxOf(now, first.first)
        return heard.removeFirst().second
    }

    override fun forget() {
        while (heard.isNotEmpty() && heard.first().first <= now) heard.removeFirst()
    }

    override suspend fun pause(ms: Long) {
        now += ms
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean = error("nothing here restarts it")
}

/** Runs [work] to its end at once: nothing in it waits but on a [FlakyLine]. */
internal fun <T> atOnce(work: suspend () -> T): T {
    var result: Result<T>? = null
    work.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "it waits for something else" }.getOrThrow()
}

/** Each message by chance one of [mishaps], about one in [oneIn]. */
internal fun chance(random: kotlin.random.Random, oneIn: Int, vararg mishaps: Mishap): (Int, ByteArray) -> Mishap =
    { _, _ -> if (random.nextInt(oneIn) == 0) mishaps.random(random) else Mishap.NONE }
