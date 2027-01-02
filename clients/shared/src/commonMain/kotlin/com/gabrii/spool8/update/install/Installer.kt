package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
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
 * waits 15 s for the rest, says FAILED and plays on. After that a cancel waits for the end, because an FM-1 left in its update
 * mode plays nothing. A cable pulled out doesn't harm it then either: the next [run] carries on.
 *
 * @param resources written once the new firmware runs, unless it says that it has them. Null for M-VAVE's own, which has none.
 * @param canSendLong a fast install's messages of 4.7 KB go out whole.
 */
class Installer(
    private val firmware: FirmwarePackage,
    private val resources: FirmwareResources? = null,
    private val canSendLong: Boolean = sendsLongSysEx,
    private val onProgress: (InstallProgress) -> Unit = {},
) {
    private val model = firmware.identity.substringBefore('_')
    private val bytesInAll = (firmware.bytesToStage + firmware.bytesToWrite).toFloat()
    private var isInUpdateMode = false

    /** What answered last while the FM-1 was waited for. */
    private var lastSeen: FirmwareIdentity? = null

    /** [line] is for this work alone ([LineUse.ALONE]). Throws [InstallException] when the firmware isn't installed. */
    suspend fun run(line: Fm1Line): Installed {
        // (the FM-1 answers no installer over Bluetooth, and would lose the link half way: it restarts)
        if (line.transport == ActiveFm1Transport.BLUETOOTH) fail(InstallProblem.NEEDS_CABLE)
        isInUpdateMode = false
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

        if (who.isLoader) {
            if (who.isMvavesLoader && !firmware.isMvaves) fail(InstallProblem.FOREIGN_LOADER, who.text)
            isInUpdateMode = true
            return withContext(NonCancellable) { finish(line) }
        }
        if (who.model != model) fail(InstallProblem.NOT_AN_FM1, who.text)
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
            waitFor(line, 30_000) { it.isLoader } ?: run {
                // (it may have thought better of it, and runs what it had)
                isInUpdateMode = lastSeen?.isLoader != false
                fail(InstallProblem.NO_LOADER, lastSeen?.text.orEmpty())
            }
            finish(line)
        }
    }

    /** The running firmware reads the loader, and checks the package as far as it goes. */
    private suspend fun stage(line: Fm1Line) {
        report(InstallStep.CHECKING, 0)
        line.send(UPGRADE)
        line.pause(2_000)
        var read = 0
        serve(line, STAGED, idleMs = 8_000) { request ->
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
        val now = settle(line, back)
        val isIt = now.text == firmware.identity || (now.isShort && now.begins(firmware.identity))
        // (M-VAVE's names itself its own way)
        if (!isIt && !firmware.isMvaves) fail(InstallProblem.OTHER_IDENTITY, now.text)
        return Installed(now.text, resources?.let { addResources(line, it) })
    }

    private suspend fun write(line: Fm1Line) {
        report(InstallStep.WRITING, firmware.bytesToStage)
        val isFast = canSendLong && firmware.hasOurLoader && line.agreeOnFast()
        line.send(UPGRADE)
        line.pause(if (isFast) 50 else 2_000)

        // How far it is: the bytes read of all that a classic install reads, or the share of the sectors that a fast one
        // compared or wrote, which goes over some and back to others
        var read = 0
        var share = 0
        var sectorsAt: Long? = null
        var sectors = 0
        fun show(part: Int, of: Int) {
            if (of == 0) return
            share = maxOf(share, minOf(99, part * 100 / of))
            report(InstallStep.WRITING, firmware.bytesToStage + (firmware.bytesToWrite.toLong() * share / 100).toInt())
        }
        serve(line, WRITTEN, idleMs = 180_000, isLoader = true, isFast = isFast, onCompared = ::show) { request ->
            val from = sectorsAt
            read += request.size
            when {
                request.at in TABLE until TABLE_END -> {
                    sectorsAt = request.at - TABLE
                    sectors = request.size / TABLE_ENTRY
                }
                from == null -> report(InstallStep.WRITING, firmware.bytesToStage + read)
                request.at >= from -> show(((request.at - from) / SECTOR).toInt() + 1, sectors)
            }
        }
    }

    /**
     * Gives the FM-1 what it reads of the package, until it reads [finish]. The update loader may also ask for whole sectors
     * and their table, whether it agreed on a fast install now or is in one from before, and it says how far it compared.
     */
    private suspend fun serve(
        line: Fm1Line,
        finish: Long,
        idleMs: Long,
        isLoader: Boolean = false,
        isFast: Boolean = false,
        onCompared: (Int, Int) -> Unit = { _, _ -> },
        onRead: (ReadRequest) -> Unit,
    ) {
        val image = firmware.image
        var heardAt = line.nowMs()
        while (true) {
            val message = line.next(1_000)
            if (message == null) {
                if (line.nowMs() - heardAt > idleMs) fail(InstallProblem.STOPPED)
                continue
            }
            val request = ReadRequest.of(message)
            if (request == null) {
                val said = if (isLoader) Fm1Frame.of(message) else null
                if (said != null && said.cmd == CMD_COMPARED && said.body.size == 4) {
                    heardAt = line.nowMs()
                    onCompared(said.body.u16(0), said.body.u16(2))
                }
                continue
            }
            heardAt = line.nowMs()
            if (request.at == STAGED || request.at == WRITTEN) {
                line.send(request.answer(SUCCESS, flag = 0))
                if (request.at == finish) return
                continue
            }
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

    /** The FM-1 once it's back from a restart as [wanted]: asked again and again, since it may be slow to begin with. */
    private suspend fun waitFor(line: Fm1Line, ms: Long, wanted: (FirmwareIdentity) -> Boolean): FirmwareIdentity? {
        val end = line.nowMs() + ms
        lastSeen = null
        while (line.nowMs() < end) {
            try {
                lastSeen = line.askIdentity(tries = 2)
                lastSeen?.takeIf(wanted)?.let { return it }
                line.pause(1_000)
            } catch (_: LineLostException) {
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

    /**
     * The resource region, which the loader writes too when the package has it: asked for here again, an FM-1 that has it says
     * so at once. Without it the firmware runs all the same, so this never fails an install: null, or what was wrong.
     */
    private suspend fun addResources(line: Fm1Line, resources: FirmwareResources): InstallException? {
        val why = try {
            giveResources(line, resources)
        } catch (_: LineLostException) {
            "disconnected"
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
            onProgress(InstallProgress(InstallStep.RESOURCES, (at + request.size).toFloat() / payload.size, canCancel = false))
        }
    }

    private fun report(step: InstallStep, bytes: Int) {
        onProgress(InstallProgress(step, minOf(0.99f, bytes / bytesInAll), canCancel = step == InstallStep.CHECKING))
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

        const val NO_RESOURCES = "SPOOL-8 is installed, but without jacquard's wavetables. Tap Install to try again."
    }
}
