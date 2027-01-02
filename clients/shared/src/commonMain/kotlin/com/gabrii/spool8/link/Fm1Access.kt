package com.gabrii.spool8.link

import com.gabrii.spool8.engine.ActiveFm1Transport
import kotlinx.coroutines.flow.StateFlow

/**
 * The FM-1 for work that isn't playing on it: installing, backups, projects. One piece of work at a time; the session's own
 * conversation (the pads, the screens) goes on beside it or waits, as [LineUse] says.
 */
interface Fm1Access {
    /** What an FM-1 is on now, [ActiveFm1Transport.NONE] for none. */
    val transport: StateFlow<ActiveFm1Transport>

    /** Something has the FM-1 for itself: the screens that play on it can't. */
    val isTaken: StateFlow<Boolean>

    /**
     * Runs [work] on the engine's loop with a line to the FM-1, and gives back what it gives. Throws [LineBusyException] when
     * other work has it, and [LineLostException] when there is no FM-1, or it goes away while [work] talks to it.
     */
    suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T
}

enum class LineUse {
    /**
     * The session stays linked, and the FM-1 plays on. For what LOOM-8's own commands do (app/samples.c and the projects),
     * which the firmware takes between everything else.
     */
    BESIDE,

    /**
     * The session says goodbye to the FM-1 first, sends nothing meanwhile and doesn't look for it elsewhere; it links again
     * after. For what stops the FM-1 or restarts it: an install, a whole backup or restore.
     */
    ALONE,
}

/** Whole SysEx messages to the FM-1 and back. Used on the engine's loop only, where [Fm1Access.use] runs its work. */
interface Fm1Line {
    val transport: ActiveFm1Transport

    /** How many FM-1s are on a cable. With more than one, nothing tells which of them is back after a restart. */
    val fm1s: Int get() = 1

    /** A question may go before the last one's answer is there ([readAhead]). Once one got lost, this work asks one by one to its end. */
    var asksAhead: Boolean
        get() = false
        set(_) {}

    /** What was sent has gone out, and waits for nothing here. */
    val isSent: Boolean get() = true

    fun nowMs(): Long

    /** [message] from its F0 to its F7. */
    fun send(message: ByteArray)

    /** The next SysEx message that came since the line was opened or [forget] was called, or null after [timeoutMs]. */
    suspend fun next(timeoutMs: Long): ByteArray?

    /** Drops what came and wasn't asked for yet: what comes next answers what is sent next. */
    fun forget()

    suspend fun pause(ms: Long)

    /**
     * Waits for the FM-1 to go and come back, as it does when it restarts, and opens the line to it again. False when it isn't
     * back after [timeoutMs]. Only for work that has it [LineUse.ALONE].
     */
    suspend fun awaitRestart(timeoutMs: Long): Boolean
}

class LineLostException(message: String = "The FM-1 isn't connected") : Exception(message)

class LineBusyException : Exception("The FM-1 is busy with something else")
