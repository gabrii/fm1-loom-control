package com.gabrii.spool8.link

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.EngineLoop
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.protocol.LcpConstants
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/** The line one piece of work has, over the session's own links. The session tells it what comes and how the link is. */
internal class SessionLine(
    private val loop: EngineLoop,
    val use: LineUse,
    private val now: () -> ActiveFm1Transport,
    private val write: (ByteArray) -> Unit,
    /** Looks for the FM-1 again: one that couldn't be opened as it came back isn't told of twice. */
    private val look: () -> Unit = {},
    private val count: () -> Int = { 1 },
    private val isOut: () -> Boolean = { true },
) : Fm1Line {
    private val heard = ArrayDeque<ByteArray>()
    private var waiting: CancellableContinuation<Unit>? = null

    /** A restart comes back on the link the work began on, or not at all. */
    val openedOn = now()

    /** That link went since the line was opened: what was asked on it gets no answer. */
    private var isLost = false
    private var isClosed = false

    override val transport: ActiveFm1Transport get() = now()
    override val fm1s: Int get() = count()
    override var asksAhead = openedOn == ActiveFm1Transport.BLUETOOTH
    override val isSent: Boolean get() = isOut()
    override fun nowMs(): Long = loop.nowMs()

    override fun send(message: ByteArray) {
        check()
        write(message)
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        val end = loop.nowMs() + timeoutMs
        while (true) {
            check()
            heard.removeFirstOrNull()?.let { return it }
            if (!sleepUntil(end)) return null
        }
    }

    override fun forget() = heard.clear()

    override suspend fun pause(ms: Long) {
        val end = loop.nowMs() + ms
        while (sleepUntil(end)) { }
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean {
        check(use == LineUse.ALONE) { "The session has the FM-1 too" }
        val end = loop.nowMs() + timeoutMs
        while (!isLost || transport != openedOn) {
            if (isClosed) throw LineLostException()
            // (a cable has taken the place of the Bluetooth that went: whoever asked begins again there)
            if (isLost && openedOn == ActiveFm1Transport.BLUETOOTH && transport == ActiveFm1Transport.USB) return false
            if (!sleepUntil(minOf(end, loop.nowMs() + LOOKS_EVERY))) return false
            if (isLost && transport != openedOn && !isClosed) look()
        }
        isLost = false
        heard.clear()
        return true
    }

    fun hear(message: ByteArray) {
        // (with the FM-1 to itself, this work may ask what it runs: LinkedFirmware's question)
        if (message.firstOrNull() != SYSEX || (use == LineUse.BESIDE && isSessions(message))) return
        if (heard.size == MOST_HEARD) heard.removeFirst() // (nobody is listening)
        heard.addLast(message)
        wake()
    }

    fun onLinkChanged() {
        if (transport != openedOn) isLost = true
        wake()
    }

    /** The bridge stops: nothing more goes over it. */
    fun close() {
        isClosed = true
        wake()
    }

    private fun check() {
        if (isClosed || isLost) throw LineLostException()
    }

    private fun wake() {
        val w = waiting ?: return
        waiting = null
        w.resume(Unit)
    }

    /** False when it's [end] already. Something that came or changed ends it before. */
    private suspend fun sleepUntil(end: Long): Boolean {
        val left = end - loop.nowMs()
        if (left <= 0) return false
        val alarm = LoopTask { wake() }
        loop.postDelayed(alarm, left)
        try {
            suspendCancellableCoroutine { waiting = it }
        } finally {
            waiting = null
            loop.cancel(alarm)
        }
        return true
    }

    private companion object {
        const val SYSEX = 0xF0.toByte()
        const val MOST_HEARD = 512
        const val LOOKS_EVERY = 1_000L

        /** An LCP message: what the session talks with the FM-1 about, and none of this work's. */
        fun isSessions(m: ByteArray): Boolean = m.size > 3 &&
            m[1].toInt() == LcpConstants.H0 && m[2].toInt() == LcpConstants.H1 && m[3].toInt() == LcpConstants.H2
    }
}
