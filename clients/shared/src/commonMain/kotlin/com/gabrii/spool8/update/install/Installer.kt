package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.update.Fm1Firmware
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Where an install is. [progress] is from 0 to 1 over the whole firmware, and again over the resources. */
data class InstallProgress(val step: InstallStep, val progress: Float, val canCancel: Boolean)

enum class InstallStep(val text: String) {
    /** The firmware that runs reads the package's update loader. */
    CHECKING("Checking the firmware"),

    /** From here on the FM-1 is in its update mode, where only an install that is finished gets it out. */
    RESTARTING_TO_UPDATE("Restarting the FM-1 in update mode"),
    WRITING("Writing"),
    RESTARTING("Restarting the FM-1"),
    RESOURCES("Adding the wavetables"),
}

/**
 * @property identity what the FM-1 says it runs now.
 * @property missing what to tell the person when the firmware runs, but without its resources: another install adds them.
 */
class Installed(val identity: String, val missing: InstallException? = null)

/**
 * Installs [firmware] over whatever the FM-1 at the other end of a line runs, or finishes an install that was cut off, as the
 * site does (base/web/fm1ota.js). Two steps: the running firmware reads the package's update loader and restarts into it, and
 * the loader reads all of the package, writes it and restarts into that. The FM-1 asks nothing on its own screen: what may be
 * lost is for the app to say first ([InstallNotice]).
 *
 * It can be cancelled, as any coroutine, while the running firmware only reads ([InstallProgress.canCancel]): the FM-1 then
 * waits for the rest, 15 s or at its last question up to a minute, says FAILED and plays on. After that a cancel waits for the
 * end, because an FM-1 left in its update mode plays nothing. A cable pulled out doesn't harm it then either: the next [run] of
 * the same firmware, or another version of the same edition, carries on. Another one is refused ([InstallProblem.OTHER_CUT_OFF]).
 *
 * @param resources written once the new firmware runs, unless it says that it has them. Null for M-VAVE's own, which has none.
 * @param begun keeps what the FM-1 waits for, from just before it's told to go into its update mode until the new firmware runs.
 * @param isChosen the person said that it's this one that was cut off, after [InstallProblem.WHICH_CUT_OFF].
 * @param canSendLong a fast install's messages of 4.7 KB go out whole.
 */
class Installer(
    private val firmware: FirmwarePackage,
    private val resources: FirmwareResources? = null,
    private val begun: BegunInstalls? = null,
    private val isChosen: Boolean = false,
    private val canSendLong: Boolean = sendsLongSysEx,
    onProgress: (InstallProgress) -> Unit = {},
) {
    /** (What shows it may fail, and the install has to go on.) */
    private val tell: (InstallProgress) -> Unit = { runCatching { onProgress(it) } }

    private val device = firmware.identity.substringBefore('_')
    private val bytesInAll = (firmware.bytesToStage + firmware.bytesToWrite).toFloat()
    private var isInUpdateMode = false

    /** The loader agreed on a fast install: it reads a sector at a time, and gets it at once. */
    private var isFast = false

    /** What answered last while the FM-1 was waited for. */
    private var lastSeen: FirmwareIdentity? = null

    /**
     * [line] is for this work alone: [Fm1Access.install][com.gabrii.spool8.link.Fm1Access.install] gets one. Throws
     * [InstallException] when the firmware isn't installed.
     */
    suspend fun run(line: Fm1Line): Installed {
        // (the FM-1 answers no installer over Bluetooth, and would lose the link half way: it restarts)
        if (line.transport == ActiveFm1Transport.BLUETOOTH) fail(InstallProblem.NEEDS_CABLE)
        isInUpdateMode = false
        isFast = false
        requireOne(line)
        firmware.requireToMatch(resources)
        return try {
            install(line)
        } catch (e: LineLostException) {
            fail(InstallProblem.LOST, e.message.orEmpty())
        }
    }

    private suspend fun install(line: Fm1Line): Installed {
        val who = try {
            line.askIdentity(LOOKS)
        } catch (_: LineLostException) {
            null
        } ?: fail(InstallProblem.NOT_FOUND)

        if (who.device != device) fail(InstallProblem.NOT_AN_FM1, who.text)
        if (who.isLoader) {
            if (who.isMvavesLoader && !firmware.isMvaves) fail(InstallProblem.FOREIGN_LOADER, who.text)
            isInUpdateMode = true
            report(InstallStep.WRITING, firmware.bytesToStage)
            requireToFinish(waitingInstall(line, who, begun), who)
            return withContext(NonCancellable) {
                remember()
                finish(line)
            }
        }
        if (who.isOpen) {
            if (!firmware.isMvaves) fail(InstallProblem.OPEN_FIRMWARE, who.text)
            if (!line.armOpenFirmware(firmware)) fail(InstallProblem.REFUSED, who.text)
        }
        stage(line)
        // (the FM-1 has the loader now, and restarts into it whatever the app does)
        isInUpdateMode = true
        return withContext(NonCancellable) {
            report(InstallStep.RESTARTING_TO_UPDATE, firmware.bytesToStage)
            line.pause(RESTARTS_IN)
            waitFor(line, 30_000) { it.isLoader && it.device == device } ?: run {
                // (it may have thought better of it, and runs what it had)
                isInUpdateMode = lastSeen?.isLoader != false
                if (!isInUpdateMode) quietly { begun?.write(null) }
                fail(InstallProblem.NO_LOADER, lastSeen?.text.orEmpty())
            }
            finish(line)
        }
    }

    private fun requireOne(line: Fm1Line) {
        if (line.fm1s > 1) fail(InstallProblem.MORE_THAN_ONE)
    }

    private fun requireToFinish(waiting: WaitingInstall, who: FirmwareIdentity) {
        val end = waiting.appEnd
        if (end == null && !isChosen) fail(InstallProblem.WHICH_CUT_OFF, who.text)
        if (end != null && end != firmware.appEnd) throw otherCutOff(end)
    }

    private suspend fun remember() {
        val now = BegunInstall(firmware.identity, firmware.edition, firmware.version, firmware.appEnd, firmware.sha256)
        quietly { begun?.write(now) }
    }

    /** The running firmware reads the loader, and checks the package as far as it goes. */
    private suspend fun stage(line: Fm1Line) {
        report(InstallStep.CHECKING, 0)
        line.send(UPGRADE)
        line.pause(2_000)
        var read = 0
        serve(line, STAGED, idleMs = 8_000, beforeTheEnd = ::remember) { request ->
            read += request.size
            report(InstallStep.CHECKING, minOf(read, firmware.bytesToStage))
        }
    }

    /** The loader writes the firmware and restarts into it, which then gets its resources. */
    private suspend fun finish(line: Fm1Line): Installed {
        write(line)
        report(InstallStep.RESTARTING, bytesInAll.toInt())
        line.pause(RESTARTS_IN)
        val back = waitFor(line, COMES_BACK) { !it.isLoader }
        isInUpdateMode = lastSeen?.isLoader == true
        if (back == null) fail(InstallProblem.NO_RETURN)
        quietly { begun?.write(null) }
        val now = settle(line, back)
        val isIt = now.text == firmware.identity || (now.isShort && now.begins(firmware.identity))
        // (M-VAVE's may name itself its own way, but not as another of its versions)
        if (!isIt && (!firmware.isMvaves || IS_MVAVES.matches(now.text))) fail(InstallProblem.OTHER_IDENTITY, now.text)
        // (SPOOL-8 tells its build too, which says more than the version in its identity)
        val told = firmware.build?.let { askForVersion(line) }
        if (told != null && told.build != firmware.build) fail(InstallProblem.OTHER_IDENTITY, "${now.text}, build ${told.build}")
        return Installed(now.text, resources?.let { addResources(line, it) })
    }

    private suspend fun write(line: Fm1Line) {
        report(InstallStep.WRITING, firmware.bytesToStage)

        // How far it is: the bytes read of all that a classic install reads, or the share of the sectors that a fast one
        // compared or wrote, which goes over some and back to others. One that begins again goes over what is there already
        var furthest = firmware.bytesToStage
        var read = 0
        var sectorsAt: Long? = null
        var sectors = 0
        fun reach(bytes: Int) {
            if (bytes <= furthest) return
            furthest = bytes
            report(InstallStep.WRITING, bytes)
        }
        fun show(part: Int, of: Int) {
            if (of == 0) return
            reach(firmware.bytesToStage + (firmware.bytesToWrite.toLong() * minOf(99, part * 100 / of) / 100).toInt())
        }

        suspend fun begin() {
            isFast = canSendLong && firmware.hasOurLoader && line.agreeOnFast()
            read = 0
            sectorsAt = null
            line.send(UPGRADE)
            line.pause(if (isFast) 50 else 2_000)
        }

        // The loader asks three times, 5 s each, and then waits for an install to begin: it kept what it wrote. So an app that
        // slept longer than that, or a cable that failed for a while, has to begin again
        var before = -1
        var inVain = 0
        suspend fun beginAgain(): Boolean {
            if (!firmware.hasOurLoader || line.askIdentity(tries = 2)?.isLoader != true) return false
            inVain = if (furthest > before) 0 else inVain + 1
            before = furthest
            if (inVain == MOST_IN_VAIN) fail(InstallProblem.STOPPED)
            begin()
            return true
        }

        begin()
        // (what M-VAVE's own does isn't known: it may be busy for longer)
        val idleMs = if (firmware.hasOurLoader) 60_000L else 180_000L
        serve(line, WRITTEN, idleMs, isLoader = true, onSilence = ::beginAgain, onCompared = ::show) { request ->
            val from = sectorsAt
            read += request.size
            when {
                request.at in TABLE until TABLE_END -> {
                    sectorsAt = request.at - TABLE
                    sectors = request.size / TABLE_ENTRY
                }
                from == null -> reach(firmware.bytesToStage + read)
                request.at >= from -> show(((request.at - from) / SECTOR).toInt() + 1, sectors)
            }
        }
    }

    /**
     * Gives the FM-1 what it reads of the package, until it reads [finish], with [beforeTheEnd] before that is answered. The
     * update loader may also ask for whole sectors and their table, whether it agreed on a fast install now or is in one from
     * before, and it says how far it compared.
     *
     * @param onSilence after [SILENCE] without a word: true when it went on from there.
     */
    private suspend fun serve(
        line: Fm1Line,
        finish: Long,
        idleMs: Long,
        isLoader: Boolean = false,
        beforeTheEnd: suspend () -> Unit = {},
        onSilence: suspend () -> Boolean = { false },
        onCompared: (Int, Int) -> Unit = { _, _ -> },
        onRead: (ReadRequest) -> Unit,
    ) {
        val image = firmware.image
        var heardAt = line.nowMs()
        var silentSince = heardAt
        while (true) {
            val message = line.next(1_000)
            if (message == null) {
                if (line.nowMs() - heardAt > idleMs) fail(InstallProblem.STOPPED)
                if (line.nowMs() - silentSince > SILENCE) {
                    if (onSilence()) heardAt = line.nowMs()
                    silentSince = line.nowMs()
                }
                continue
            }
            val request = ReadRequest.of(message)
            if (request == null) {
                val said = if (isLoader) Fm1Frame.of(message) else null
                if (said != null && said.cmd == CMD_COMPARED && said.body.size == 4) {
                    heardAt = line.nowMs()
                    silentSince = heardAt
                    // (it's how many it will write: another loader's than this package's. What it wrote so far is no harm)
                    if (said.body.u16(2) != firmware.appSectors) throw otherCutOff(APP + said.body.u16(2) * SECTOR)
                    onCompared(said.body.u16(0), said.body.u16(2))
                }
                continue
            }
            heardAt = line.nowMs()
            silentSince = heardAt
            if (request.at == finish) {
                beforeTheEnd()
                line.send(request.answer(SUCCESS, flag = 0))
                return
            }
            if (answerTheEnd(line, request)) continue
            val bytes = if (isLoader && request.at in TABLE until TABLE_END) {
                val at = request.at - TABLE
                val n = request.size / TABLE_ENTRY
                val isWhole = n > 0 && request.size % TABLE_ENTRY == 0 && request.size <= SECTOR
                if (!isWhole || at + n * SECTOR > image.size) askedFor(request)
                sectorTable(image, at.toInt(), n)
            } else {
                val most = if (isLoader) SECTOR else CLASSIC_READ
                if (request.size > most || request.at + request.size > image.size) askedFor(request)
                image.copyOfRange(request.at.toInt(), request.at.toInt() + request.size)
            }
            if (!isFast) line.pause(10)
            line.send(request.answer(bytes))
            onRead(request)
        }
    }

    /** The FM-1 has all it needs, and asks once more before it goes on. */
    private fun answerTheEnd(line: Fm1Line, request: ReadRequest): Boolean {
        if (request.at != STAGED && request.at != WRITTEN) return false
        line.send(request.answer(SUCCESS, flag = 0))
        return true
    }

    /**
     * The FM-1 once it's back from a restart as [wanted]: asked again and again, since it may be slow to begin with. It restarts
     * once it has heard the answer to its last question, or after a minute without: that is answered here again, and as long as
     * it hasn't gone it's waited for.
     */
    private suspend fun waitFor(line: Fm1Line, ms: Long, wanted: (FirmwareIdentity) -> Boolean): FirmwareIdentity? {
        val begin = line.nowMs()
        var end = begin + ms
        var hasGone = false
        fun onOther(message: ByteArray) {
            ReadRequest.of(message)?.let { answerTheEnd(line, it) }
        }
        lastSeen = null
        while (line.nowMs() < end) {
            requireOne(line)
            try {
                lastSeen = line.askIdentity(tries = 2, ::onOther)
                lastSeen?.takeIf(wanted)?.let { return it }
                if (!hasGone && lastSeen != null) end = begin + maxOf(ms, ASKS_FOR)
                line.answer<Unit>(1_000) { message ->
                    onOther(message)
                    null
                }
            } catch (_: LineLostException) {
                hasGone = true
                end = minOf(line.nowMs(), begin + ASKS_FOR) + ms
                lastSeen = null
                if (!line.awaitRestart(end - line.nowMs())) return null
            }
        }
        return null
    }

    /**
     * An FM-1 back from an update that says only the start of its identity is asked for all of it again: its first start can
     * be slow to answer that, while it sets up its store after another firmware's (flash erased with the interrupts off).
     */
    private suspend fun settle(line: Fm1Line, back: FirmwareIdentity): FirmwareIdentity {
        var who = back
        val end = line.nowMs() + 10_000
        try {
            while (who.text != firmware.identity && who.begins(firmware.identity) && line.nowMs() < end) {
                line.pause(500)
                who = line.askWholeIdentity(who, 1_500) ?: who
            }
        } catch (_: LineLostException) {
            // (what it said already counts)
        }
        return who
    }

    /** Null when it doesn't tell: one that started just now may be busy for a while. */
    private suspend fun askForVersion(line: Fm1Line): Fm1Firmware? {
        val end = line.nowMs() + 5_000
        try {
            while (line.nowMs() < end) line.askVersion()?.let { return it }
        } catch (_: LineLostException) {
            // (its identity is the right one)
        }
        return null
    }

    /**
     * The resource region, which the loader writes too when the package has it: asked for here again, an FM-1 that has it says
     * so at once. Without it the firmware runs all the same, so this never fails an install: null, or what was wrong.
     */
    private suspend fun addResources(line: Fm1Line, resources: FirmwareResources): InstallException? {
        val why = try {
            giveResources(line, resources)
        } catch (_: LineLostException) {
            "disconnected"
        } catch (e: InstallException) {
            e.problem.name
        } ?: return null
        return InstallException(InstallProblem.STOPPED, why, message = NO_RESOURCES)
    }

    /** Null when they are there, or why they aren't. */
    private suspend fun giveResources(line: Fm1Line, resources: FirmwareResources): String? {
        val payload = resources.payload
        report(InstallStep.RESOURCES, 0)
        waitFor(line, COMES_BACK) { it.text == firmware.identity } ?: return "it didn't come back"
        line.forget()
        line.send(Fm1Frame(CMD_RESOURCES, le32(payload.size.toLong()) + le32(resources.crc)).toSysEx())
        while (true) {
            // (it erases the region before its first read)
            val request = line.answer(10_000, ReadRequest::of) ?: return "it stopped asking"
            when (request.at ushr 24) {
                0xC0L -> {
                    line.send(request.answer(SUCCESS))
                    return null
                }
                0xCFL -> {
                    line.send(request.answer(SUCCESS))
                    // (device/res.c: 2 the transfer, 7 the erase, 8 the write, 10 it plays, 20 another build's, 21 its store is
                    // being moved, 22 the check)
                    return "code ${request.at and 0xFFFF}"
                }
            }
            if (request.size > CLASSIC_READ || request.at + request.size > payload.size) {
                return "it asked for ${request.at}+${request.size}"
            }
            val at = request.at.toInt()
            line.send(request.answer(payload.copyOfRange(at, at + request.size)))
            tell(InstallProgress(InstallStep.RESOURCES, (at + request.size).toFloat() / payload.size, canCancel = false))
        }
    }

    private fun report(step: InstallStep, bytes: Int) {
        tell(InstallProgress(step, minOf(0.99f, bytes / bytesInAll), canCancel = step == InstallStep.CHECKING))
    }

    private fun askedFor(request: ReadRequest): Nothing =
        fail(InstallProblem.BAD_REQUEST, "${request.at.toString(16)}+${request.size}")

    private fun fail(problem: InstallProblem, detail: String = ""): Nothing = throw InstallException(problem, detail, isInUpdateMode)

    private companion object {
        /** As often as the site's page asks before it says there is none. */
        const val LOOKS = 4

        /** What the FM-1 needs at the least before it's there again. */
        const val RESTARTS_IN = 3_000L
        const val COMES_BACK = 40_000L

        /** How long it asks its last question, four times 15 s, and what it needs after that. */
        const val ASKS_FOR = 75_000L

        /** A read the FM-1 gets no answer to is over after 15 s. */
        const val SILENCE = 20_000L

        /** An install is begun again so often without getting further. */
        const val MOST_IN_VAIN = 3

        val IS_MVAVES = Regex("FM-1_0\\d\\d")

        const val NO_RESOURCES = "SPOOL-8 is installed, but without jacquard's wavetables. Tap Install to try again."
    }
}
