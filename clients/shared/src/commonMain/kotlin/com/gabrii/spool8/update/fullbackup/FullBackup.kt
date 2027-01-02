package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.InstallException
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.STAGED
import com.gabrii.spool8.update.install.UPGRADE
import com.gabrii.spool8.update.install.askIdentity
import com.gabrii.spool8.update.install.serve
import com.gabrii.spool8.update.install.waitFor
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Where a full backup is. [progress] is how much was read, from 0 to 1. */
data class FullBackupProgress(val step: FullBackupStep, val progress: Float, val canCancel: Boolean)

enum class FullBackupStep(val text: String) {
    /** The firmware takes the helper ([HelperPackage]). */
    STARTING("Getting the FM-1 ready"),
    RESTARTING_TO_READ("Restarting the FM-1"),
    READING("Copying the FM-1's memory"),
    CHECKING("Checking the copy"),

    /** Also after a cancel, or when it went wrong. */
    RETURNING("Restarting the FM-1"),
}

/**
 * Copies all of an FM-1's flash, whatever firmware it runs, with M-Flasher's helper (its web/app.js, startTools and readFlash:
 * MIT, Copyright (c) 2026 Julius Vitkauskas, files/M-Flasher-MIT.txt). The firmware stores the helper where an update's loader
 * would go and restarts into it; the helper reads the flash, says what its CRC-32 is, and restarts into the firmware. Nothing
 * else is written, and no message that could goes out ([ReadOnlyLine]). To put a backup back isn't in the app.
 *
 * It can be cancelled, as any coroutine, and the FM-1 is brought back to its firmware first. If the app dies or the cable is
 * pulled out, the helper does that by itself after 5 minutes, and so does switching the FM-1 off and on.
 */
class FullBackup(private val onProgress: (FullBackupProgress) -> Unit = {}) {
    private var read = 0f

    /**
     * How [run] left the FM-1, whether it gave a file, threw or was cancelled: true when it isn't back in its firmware, as far as
     * can be told. [AWAY] is what to say then; a [FullBackupException] says it already.
     */
    var isAway = false
        private set

    /** [line] is for this work alone ([LineUse.ALONE]). Throws [FullBackupException] when there is no backup. */
    suspend fun run(line: Fm1Line): FullBackupFile {
        isAway = false
        read = 0f
        if (line.transport == ActiveFm1Transport.BLUETOOTH) fail(FullBackupProblem.NEEDS_CABLE)
        requireOne(line)
        val fm1 = ReadOnlyLine(line)
        try {
            start(fm1)
        } catch (e: LineLostException) {
            fail(FullBackupProblem.LOST, e.message.orEmpty())
        }
        // The helper is there, or will be in a moment: however the rest ends, it's sent away
        val file = runCatching {
            val helper = fm1.helper ?: withContext(NonCancellable) { awaitHelper(fm1) }
            currentCoroutineContext().ensureActive()
            if (!fm1.hasFirmware()) fail(FullBackupProblem.HALF_WRITTEN)
            copy(fm1, helper)
        }
        isAway = !withContext(NonCancellable) { bringBack(fm1, isLost = file.exceptionOrNull() is LineLostException) }
        return file.getOrElse { e ->
            throw when (e) {
                is LineLostException -> FullBackupException(FullBackupProblem.LOST, e.message.orEmpty(), isAway)
                is FullBackupException -> FullBackupException(e.problem, e.detail, isAway)
                else -> e
            }
        }
    }

    /** Has the firmware take the helper, unless it's there from a backup that was cut off. */
    private suspend fun start(fm1: ReadOnlyLine) {
        val who = try {
            fm1.askIdentity(LOOKS)
        } catch (_: LineLostException) {
            null
        } ?: fail(FullBackupProblem.NOT_FOUND)
        if (who.text == HELPER_IDENTITY && withContext(NonCancellable) { fm1.askHelper() } != null) return
        whyNot(who)?.let { fail(it, who.text) }

        report(FullBackupStep.STARTING)
        HelperPackage.forFirmware(who).firstOrNull { give(fm1, it) } ?: fail(FullBackupProblem.REFUSED, who.text)
    }

    /** False when the firmware doesn't want [helper]: it goes on as it was. */
    private suspend fun give(fm1: ReadOnlyLine, helper: HelperPackage): Boolean {
        fm1.offer(helper)
        fm1.forget()
        fm1.send(UPGRADE)
        return try {
            fm1.serve(helper.image, STAGED, idleMs = 15_000, fail = { why, detail -> throw InstallException(why, detail) })
            true
        } catch (e: InstallException) {
            if (e.problem != InstallProblem.STOPPED) fail(FullBackupProblem.REFUSED, e.detail)
            false
        }
    }

    private suspend fun awaitHelper(fm1: ReadOnlyLine): Helper {
        report(FullBackupStep.RESTARTING_TO_READ)
        val end = fm1.nowMs() + HELPER_COMES
        fm1.pause(1_000)
        while (fm1.waitFor(end - fm1.nowMs(), { requireOne(fm1) }) { it.text == HELPER_IDENTITY } != null) {
            try {
                fm1.askHelper()?.let { return it }
            } catch (_: LineLostException) {
                // (waited for again)
            }
        }
        fail(FullBackupProblem.NO_HELPER)
    }

    private suspend fun copy(fm1: ReadOnlyLine, helper: Helper): FullBackupFile {
        if (helper.capacity != FLASH_SIZE.toLong()) fail(FullBackupProblem.OTHER_MEMORY, helper.capacity.toString(16))
        val bytes = ByteArray(FLASH_SIZE)
        for (at in bytes.indices step MOST_READ) {
            if (at % SHOWN_EVERY == 0) {
                // (another FM-1's helper may have answered while this one restarted)
                requireOne(fm1)
                report(FullBackupStep.READING, at)
            }
            fm1.readFlash(at, MOST_READ).copyInto(bytes, at)
        }
        report(FullBackupStep.CHECKING, FLASH_SIZE)
        if (fm1.sumFlash(0, FLASH_SIZE) != crc32(bytes)) fail(FullBackupProblem.DIFFERENT)
        return FullBackupFile(bytes, helper.unitId, helper.chipKey)
    }

    /**
     * Sends the helper away, again if it has to be, until the firmware answers. False when it doesn't, or when there is none to
     * go back to: then the helper has to stay. After a cable was pulled out it's given a moment to be back in, and no more:
     * somebody waits to be told.
     */
    private suspend fun bringBack(fm1: ReadOnlyLine, isLost: Boolean): Boolean {
        report(FullBackupStep.RETURNING)
        if (isLost && !fm1.awaitRestart(CABLE_COMES)) return false
        val end = fm1.nowMs() + FIRMWARE_COMES
        while (fm1.nowMs() < end) {
            try {
                if (fm1.helper != null) {
                    if (!fm1.hasFirmware()) return false
                    fm1.send(LEAVE)
                }
                fm1.pause(1_000)
                val who = fm1.askIdentity(tries = 1) ?: continue
                if (!who.isLoader) return true
                if (who.text == HELPER_IDENTITY) fm1.askHelper()
            } catch (_: LineLostException) {
                if (!fm1.awaitRestart(end - fm1.nowMs())) return false
            } catch (_: FullBackupException) {
                // (it doesn't say: asked again)
                fm1.pause(1_000)
            }
        }
        return false
    }

    private fun report(step: FullBackupStep, bytes: Int? = null) {
        if (bytes != null) read = bytes.toFloat() / FLASH_SIZE
        val isOnTheWay = step == FullBackupStep.RESTARTING_TO_READ || step == FullBackupStep.RETURNING
        onProgress(FullBackupProgress(step, read, canCancel = !isOnTheWay))
    }

    private fun requireOne(line: Fm1Line) {
        if (line.fm1s > 1) fail(FullBackupProblem.MORE_THAN_ONE)
    }

    private fun fail(problem: FullBackupProblem, detail: String = ""): Nothing = throw FullBackupException(problem, detail)

    companion object {
        /** To tell the person when [isAway]. */
        const val AWAY =
            "The FM-1 isn't back in its firmware yet. Switch it off and on, or wait: it comes back by itself within 5 minutes."

        /** Why an FM-1 can't be backed up, for a screen to say before anything is sent, or null when it can be tried. */
        fun whyNot(firmware: Fm1Firmware?, transport: ActiveFm1Transport): FullBackupProblem? {
            if (transport == ActiveFm1Transport.BLUETOOTH) return FullBackupProblem.NEEDS_CABLE
            if (transport == ActiveFm1Transport.NONE || firmware == null) return FullBackupProblem.NOT_FOUND
            val who = firmware.identity?.let(FirmwareIdentity::named) ?: return null
            // (a helper that is still there carries on)
            return if (who.text == HELPER_IDENTITY && !firmware.isUpdating) null else whyNot(who)
        }

        private const val LOOKS = 4
        private const val HELPER_COMES = 45_000L
        private const val FIRMWARE_COMES = 20_000L
        private const val CABLE_COMES = 5_000L
        private const val SHOWN_EVERY = 8 * 1024
    }
}

/** [backup] of this FM-1, with a [FullBackupException] for all that can go wrong, also before there is a line to it. */
suspend fun Fm1Access.copyAll(backup: FullBackup): FullBackupFile = try {
    use(LineUse.ALONE) { backup.run(this) }
} catch (_: LineBusyException) {
    throw FullBackupException(FullBackupProblem.BUSY)
} catch (e: LineLostException) {
    throw FullBackupException(FullBackupProblem.NOT_FOUND, e.message.orEmpty())
}

/** Null for one that may be given the helper. Another maker's synthesizer may start its own updater at the first message. */
internal fun whyNot(who: FirmwareIdentity): FullBackupProblem? = when {
    who.isLoader && who.model != "ota-FM-1" && !who.isOpen -> FullBackupProblem.NOT_AN_FM1
    who.isLoader -> FullBackupProblem.UPDATE_MODE
    who.model != "FM-1" -> FullBackupProblem.NOT_AN_FM1
    who.isOpen -> FullBackupProblem.OPEN_FIRMWARE
    else -> null
}
