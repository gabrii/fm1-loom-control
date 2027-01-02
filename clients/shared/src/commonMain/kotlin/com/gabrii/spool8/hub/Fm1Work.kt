package com.gabrii.spool8.hub

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The FM-1 as the pages see it that save from it and put back on it. */
data class Fm1Now(
    val transport: ActiveFm1Transport = ActiveFm1Transport.NONE,
    /** Null while it hasn't said what it runs. */
    val firmware: Fm1Firmware? = null,
    /** Something else has it for itself: an install, say. */
    val isBusyElsewhere: Boolean = false,
)

/**
 * Their turns with the FM-1, one piece of work after the other, and what is there meanwhile. The hub has one. [firmware]: whatever
 * it runs, as the update page finds out, and not only what SPOOL-8 says of itself over its link.
 */
class Fm1Work(private val fm1: Fm1Access, firmware: StateFlow<Fm1Firmware?>, scope: CoroutineScope) {
    private val turns = Mutex()
    private val isOurs = MutableStateFlow(false)

    val now: StateFlow<Fm1Now> = combine(fm1.transport, firmware, fm1.isTaken, isOurs) { transport, runs, _, _ ->
        // (both as they are now: told one after the other, our own work would look like another's for a moment)
        Fm1Now(transport, runs.takeIf { transport != ActiveFm1Transport.NONE }, fm1.isTaken.value && !isOurs.value)
    }.runningFold(Fm1Now()) { was, now ->
        // (nobody asks it again while work has the line alone)
        if (now.firmware == null && now.transport == was.transport) now.copy(firmware = was.firmware) else now
    }.stateIn(scope, SharingStarted.Eagerly, Fm1Now())

    suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T = turns.withLock {
        isOurs.value = true
        try {
            fm1.use(use, work)
        } finally {
            isOurs.value = false
        }
    }
}

/** LOOM-8 keeps what SPOOL-8 does, and gives and takes it in the same way. */
private val Fm1Firmware.isLooms: Boolean
    get() = maker == FirmwareMaker.SPOOL8 || (maker == FirmwareMaker.FM1_BASE && edition != null)

/** Why the FM-1 can't be asked for its [what] ("Backups") now, and what to do about it: null when it can. */
internal fun Fm1Now.whyNot(what: String, needsCable: Boolean): String? {
    val runs = firmware
    return when {
        // (an install restarts it: it isn't there for a moment then)
        isBusyElsewhere -> BUSY_ELSEWHERE
        transport == ActiveFm1Transport.NONE -> NO_FM1
        runs == null -> "Waiting for the FM-1 to answer. If nothing comes, switch it off and on."
        runs.isUpdating -> "An install on this FM-1 was cut off. Finish it first: press FIRMWARE at the top."
        !runs.isLooms -> "This FM-1 runs ${runs.name}. $what need SPOOL-8: to install it, press FIRMWARE at the top."
        needsCable && transport == ActiveFm1Transport.BLUETOOTH -> needsCable(what)
        else -> null
    }
}

internal const val NO_FM1 = "No FM-1 is connected. Connect it on the Devices tab."
internal const val BUSY_ELSEWHERE = "The FM-1 is busy with something else. Wait until that's done."
internal fun needsCable(what: String) = "$what need the USB cable. Connect the FM-1 with it."
