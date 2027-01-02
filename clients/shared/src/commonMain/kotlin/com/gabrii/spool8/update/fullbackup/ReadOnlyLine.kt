package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.update.install.APP
import com.gabrii.spool8.update.install.CLASSIC_READ
import com.gabrii.spool8.update.install.CMD_READ
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.SECTOR
import com.gabrii.spool8.update.install.STAGED
import com.gabrii.spool8.update.install.SUCCESS
import com.gabrii.spool8.update.install.UPGRADE
import com.gabrii.spool8.update.install.answer
import com.gabrii.spool8.update.install.crc16
import com.gabrii.spool8.update.install.deciphered

// M-Flasher's helper and what it's asked: after M-Flasher's web/lib/protocol.js and m-bootloader's docs/SPEC.md (11.6, 11.7),
// MIT, Copyright (c) 2026 Julius Vitkauskas: files/M-Flasher-MIT.txt.

/** The helper says so to an installer. The update loader of fm1-base's firmwares does too: only [askHelper] tells them apart. */
internal const val HELPER_IDENTITY = "ota-FM-1_900"

/** The whole of an FM-1's flash, and as much as a read may ask for at a time. */
internal const val FLASH_SIZE = 0x100000
internal const val MOST_READ = CLASSIC_READ

private const val CMD_IDENTITY = 0x11
private const val CMD_INFO = 0x12
private const val CMD_READ_FLASH = 0x23
private const val CMD_SUM_FLASH = 0x24
private const val CMD_REFUSED = 0

/** The helper restarts the FM-1 into its firmware. */
internal val LEAVE: ByteArray = UPGRADE.copyOf().also { it[4] = 0x7E }

/** What the helper says of the FM-1. [unitId] is the number of this very FM-1 (its flash chip's own): not for a log. */
internal class Helper private constructor(val capacity: Long, val chipKey: Int, val unitId: String, val version: String) {
    companion object {
        /** Null for any other message, and for m-bootloader's MIDI mode, which answers the same way but isn't the helper. */
        fun of(message: ByteArray): Helper? {
            val b = Fm1Frame.of(message)?.takeIf { it.cmd == CMD_INFO }?.body ?: return null
            if (b.size < 29 || b.decodeToString(0, 5) != "MBOOT" || b.u8(6) != IS_HELPER) return null
            val unitId = (18 until 26).joinToString("") { b.u8(it).toString(16).padStart(2, '0') }
            return Helper(b.u32(10), b.u16(8), unitId, b.drop(28).takeWhile { it.toInt() != 0 }.toByteArray().decodeToString())
        }

        private const val IS_HELPER = 2
    }
}

/** The helper, when that is what said [HELPER_IDENTITY]: to be asked of nothing else. Null for no answer, or another's. */
internal suspend fun Fm1Line.askHelper(): Helper? {
    repeat(2) {
        forget()
        send(Fm1Frame(CMD_INFO, ByteArray(0)).toSysEx())
        answer(600, Helper::of)?.let { return it }
    }
    return null
}

/** [size] bytes of the flash from [at]. */
internal suspend fun Fm1Line.readFlash(at: Int, size: Int): ByteArray =
    askFlash(CMD_READ_FLASH, at, size, answers = size, 1_500, tries = 4)

/** The flash's own CRC-32 of the same. It may take a second over the whole. */
internal suspend fun Fm1Line.sumFlash(at: Int, size: Int): Long =
    askFlash(CMD_SUM_FLASH, at, size, answers = 4, 30_000, tries = 2).u32(0)

private suspend fun Fm1Line.askFlash(cmd: Int, at: Int, size: Int, answers: Int, ms: Long, tries: Int): ByteArray {
    val where = byteArrayOf(0) + le32(at.toLong()) + le32(size.toLong()).copyOf(3)
    repeat(tries) {
        // (one at a time, and nothing else meanwhile: the helper has room for one message)
        forget()
        send(Fm1Frame(cmd, where).toSysEx())
        val body = answer(ms) { message ->
            val frame = Fm1Frame.of(message) ?: return@answer null
            if (frame.cmd == CMD_REFUSED) throw FullBackupException(FullBackupProblem.STOPPED, "refused ${at.toString(16)}+$size")
            // (the answer to another question came late, or twice)
            val b = frame.body
            b.takeIf { frame.cmd == cmd && b.size == where.size + answers && where.indices.all { b[it] == where[it] } }
        }
        if (body != null) return body.copyOfRange(where.size, body.size)
    }
    throw FullBackupException(FullBackupProblem.STOPPED, "no answer to $cmd at ${at.toString(16)}")
}

/**
 * The [line] of a full backup. Commands of the same protocol erase the flash and write it, and a firmware may take one for
 * another: so this lets through what a backup needs and throws at anything else, going by what the FM-1 itself said last.
 *
 * - to anyone: what are you? ([CMD_IDENTITY])
 * - to a firmware that may take it, the helper that was [offer]ed: the start, and the bytes it asks for
 * - to who says it's [HELPER_IDENTITY]: are you the helper? ([CMD_INFO])
 * - to the helper once it said so: reads and sums inside the flash, and to [LEAVE] once there is a firmware for that
 *   ([hasFirmware]): with M-VAVE's bootloader an FM-1 without one doesn't start again
 */
internal class ReadOnlyLine(private val line: Fm1Line) : Fm1Line by line {
    private var who: FirmwareIdentity? = null
    private var offered: HelperPackage? = null

    /** The firmware was told that it has the helper. It asks again when that is lost. */
    private var isStored = false

    /** What answered [askHelper], for as long as it's there. */
    var helper: Helper? = null
        private set

    /** As of when this very FM-1 was last asked: it may be another one that answers after a restart. */
    private var isFirmwareThere = false

    /** Whether the FM-1 has a firmware to go back to. */
    suspend fun hasFirmware(): Boolean {
        val asked = helper
        if (!isFirmwareThere && asked != null) isFirmwareThere = readsFirmware(asked) && helper === asked
        return isFirmwareThere
    }

    fun offer(helper: HelperPackage) {
        offered = helper
    }

    override fun send(message: ByteArray) {
        if (!mayPass(message)) throw FullBackupException(FullBackupProblem.REFUSED, "not sent: ${Fm1Frame.of(message)?.cmd}")
        line.send(message)
        // (it restarts: who answers next has to say who it is)
        val isLast = isStaged(message)
        if (isLast) isStored = true
        if (isLast || message.contentEquals(LEAVE)) forgetWho()
    }

    override suspend fun next(timeoutMs: Long): ByteArray? = line.next(timeoutMs)?.also { message ->
        if (message.size > MOST_SAID) return@also // (what was read, two thousand times)
        FirmwareIdentity.of(message)?.let {
            who = it
            if (it.text != HELPER_IDENTITY) helper = null
        }
        if (who?.text == HELPER_IDENTITY) Helper.of(message)?.let { helper = it }
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean {
        forgetWho()
        isStored = false
        return line.awaitRestart(timeoutMs)
    }

    private fun forgetWho() {
        who = null
        helper = null
        isFirmwareThere = false
        offered = null
    }

    private fun mayPass(message: ByteArray): Boolean {
        val who = who
        val given = offered?.takeIf { who != null && whyNot(who) == null && it in HelperPackage.forFirmware(who) }
        if (message.contentEquals(UPGRADE)) return given != null
        if (message.contentEquals(LEAVE)) return helper != null && isFirmwareThere
        val frame = Fm1Frame.of(message) ?: return false
        val body = frame.body
        return when (frame.cmd) {
            CMD_IDENTITY -> body.isEmpty() || (body.size == 1 && body.u8(0) == 1)
            CMD_INFO -> body.isEmpty() && who?.text == HELPER_IDENTITY
            CMD_READ_FLASH, CMD_SUM_FLASH -> {
                if (helper == null || body.size != 8 || body.u8(0) != 0) return false
                val size = sizeIn(body)
                size in 1..(if (frame.cmd == CMD_READ_FLASH) MOST_READ else FLASH_SIZE) && body.u32(1) + size <= FLASH_SIZE
            }
            CMD_READ -> if (isStaged(message)) given != null || isStored else given != null && given.image.holds(body)
            else -> false
        }
    }

    private fun isStaged(message: ByteArray): Boolean {
        val body = Fm1Frame.of(message)?.takeIf { it.cmd == CMD_READ }?.body ?: return false
        return body.size == 8 + SUCCESS.size && body.u32(1) == STAGED && body.copyOfRange(8, body.size).contentEquals(SUCCESS)
    }

    private fun sizeIn(body: ByteArray) = body.u16(5) or (body.u8(7) shl 16)

    /** An answer to a read of these very bytes. */
    private fun ByteArray.holds(body: ByteArray): Boolean {
        if (body.size < 9 || sizeIn(body) != body.size - 8) return false
        val at = body.u32(1)
        return at + body.size - 8 <= size && (8 until body.size).all { this[at.toInt() + it - 8] == body[it] }
    }

    private companion object {
        /** More than who it is, or the helper's answer, can take. */
        const val MOST_SAID = 128
    }
}

/** [ReadOnlyLine.hasFirmware] on any line, of the [helper] that answers there. Null when it stopped answering. */
internal suspend fun Fm1Line.hasFirmware(helper: Helper): Boolean? = try {
    readsFirmware(helper)
} catch (_: FullBackupException) {
    null
}

/**
 * Whether the FM-1 has a firmware, by its first sector: what writes one (the helper, too) erases that before the others and writes
 * it after them, from its start on. So there is none without that start, nor while the end is blank.
 */
private suspend fun Fm1Line.readsFirmware(helper: Helper): Boolean {
    val first = readFlash(APP, MOST_READ)
    if (!startsFirmware(first, 0, helper.chipKey)) return false
    val sector = (MOST_READ until SECTOR step MOST_READ).fold(first) { all, at -> all + readFlash(APP + at, MOST_READ) }
    return sector.indices.step(PAGE).none { page -> (page until page + PAGE).all { sector[it] == (-1).toByte() } }
}

/** Whether a firmware begins at [at] in [bytes]: its list does, with a line that has its own sum, enciphered with the chip's [key]. */
internal fun startsFirmware(bytes: ByteArray, at: Int, key: Int): Boolean =
    deciphered(bytes, at, LINE, key).let { crc16(it, 2) == it.u16(0) }

private const val LINE = 32
private const val PAGE = 256
