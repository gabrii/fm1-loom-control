package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.link.unpack7

// The FM-1's USB update protocol, which is M-VAVE's own (M-UPGRADE) and felucca-bsp's additions to it: after
// base/web/fm1ota.js, whose reasons are in its comments.

private fun sysEx(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

internal val HS_QUERY = sysEx(0xF0, 0x00, 0x32, 0x45, 0x00, 0x00, 0x00, 0x40, 0x7F, 0xF7)

/**
 * The same question with the one-byte body 01: a firmware on felucca-bsp's chip/ota.c answers [HS_QUERY] with its name and
 * three digits only (M-UPGRADE 3.11 refuses more), and this one with its whole identity. M-VAVE's firmware, the update
 * loaders and older builds don't answer it.
 */
private val HS_FULL = sysEx(0xF0, 0x00, 0x32, 0x45, 0x08, 0x00, 0x00, 0x40, 0x00, 0x7E, 0x01, 0xF7)

/** Begins an update: the running firmware asks for the loader's part of the package, and the loader for all of it. */
internal val UPGRADE = sysEx(0xF0, 0x22, 0x24, 0x35, 0x7F, 0xF7)

internal const val CMD_READ = 0x30
private const val CMD_FAST = 0x31
internal const val CMD_COMPARED = 0x32
internal const val CMD_RESOURCES = 0x44
private const val CMD_OPEN_STATE = 49
private const val CMD_OPEN_ARM = 50

/** A classic read's most, and a fast one's: a sector of the flash. */
internal const val CLASSIC_READ = 512
internal const val SECTOR = 4096

/** Where the app's part of the flash begins: before it is the bootloader, which no install touches. */
internal const val APP = 0x4000

/** Where the loader reads the table of the firmware's sectors, by their place in the image. */
internal const val TABLE = 0xD0000000L
internal const val TABLE_END = 0xE0000000L

/** A read of one of these says that the running firmware has the loader, and that the loader has written everything. */
internal const val STAGED = 0xE0000000L
internal const val WRITTEN = 0xF0000000L

internal val SUCCESS = "success\u0000".encodeToByteArray()

/** What [wanted] makes of the first message it makes anything of, or null when none such comes within [ms]. */
internal suspend fun <T : Any> Fm1Line.answer(ms: Long, wanted: (ByteArray) -> T?): T? {
    val end = nowMs() + ms
    while (true) {
        val left = end - nowMs()
        if (left <= 0) return null
        wanted(next(left) ?: return null)?.let { return it }
    }
}

/**
 * What the FM-1 at the other end says it runs, whole where it tells: [HS_QUERY], and [HS_FULL] after an answer that may be the
 * start of a longer one. Null when it says nothing, [tries] times. Whatever else comes goes to [onOther].
 */
internal suspend fun Fm1Line.askIdentity(tries: Int, onOther: (ByteArray) -> Unit = {}): FirmwareIdentity? {
    forget()
    repeat(tries) {
        send(HS_QUERY)
        val who = answer(1_000) { message -> FirmwareIdentity.of(message).also { if (it == null) onOther(message) } } ?: return@repeat
        if (who.isLoader || !who.isShort) return who
        return askWholeIdentity(who, 600) ?: who
    }
    return null
}

internal suspend fun Fm1Line.askWholeIdentity(short: FirmwareIdentity, ms: Long): FirmwareIdentity? {
    send(HS_FULL)
    return answer(ms, FirmwareIdentity::of)?.takeIf { it.model == short.model && short.begins(it.text) }
}

/** A read the FM-1 asks for: [size] bytes from [at], and a byte of its own that goes back with them. */
internal class ReadRequest private constructor(private val flag: Int, val at: Long, val size: Int) {
    fun answer(bytes: ByteArray, flag: Int = this.flag): ByteArray =
        Fm1Frame(CMD_READ, byteArrayOf(flag.toByte()) + le32(at) + le16(bytes.size) + 0 + bytes).toSysEx()

    companion object {
        fun of(message: ByteArray): ReadRequest? {
            if (message.size < 2 || message.last() != 0xF7.toByte()) return null
            val u = unpack7(message, 1, message.size - 1)
            if (u.size != 15 || u.u8(0) != 0 || u.u8(1) != 0x59 || u.u8(2) != CMD_READ) return null
            if ((6 until 15).sumOf { u.u8(it) } and 0xFF != 0xFF) return null
            return ReadRequest(u.u8(6), u.u32(7), u.u16(11) or (u.u8(13) shl 16))
        }
    }
}

/**
 * Gives the FM-1 what it reads of [image], until it reads [finish], with [beforeTheEnd] before that is answered; [fail] ends it
 * otherwise. The update loader may also ask for whole sectors and their table, whether it agreed on a fast install now or is in
 * one from before, and it says how far it compared.
 *
 * @param isFast a loader that reads a sector at a time gets it at once.
 * @param onSilence after [SILENCE] without a word: true when it went on from there.
 */
internal suspend fun Fm1Line.serve(
    image: ByteArray,
    finish: Long,
    idleMs: Long,
    fail: (InstallProblem, String) -> Nothing,
    isLoader: Boolean = false,
    isFast: () -> Boolean = { false },
    beforeTheEnd: suspend () -> Unit = {},
    onSilence: suspend () -> Boolean = { false },
    onCompared: (Int, Int) -> Unit = { _, _ -> },
    onRead: (ReadRequest) -> Unit = {},
) {
    fun askedFor(request: ReadRequest): Nothing = fail(InstallProblem.BAD_REQUEST, "${request.at.toString(16)}+${request.size}")
    var heardAt = nowMs()
    var silentSince = heardAt
    while (true) {
        val message = next(1_000)
        if (message == null) {
            if (nowMs() - heardAt > idleMs) fail(InstallProblem.STOPPED, "")
            if (nowMs() - silentSince > SILENCE) {
                if (onSilence()) heardAt = nowMs()
                silentSince = nowMs()
            }
            continue
        }
        val request = ReadRequest.of(message)
        if (request == null) {
            val said = if (isLoader) Fm1Frame.of(message) else null
            if (said != null && said.cmd == CMD_COMPARED && said.body.size == 4) {
                heardAt = nowMs()
                silentSince = heardAt
                onCompared(said.body.u16(0), said.body.u16(2))
            }
            continue
        }
        heardAt = nowMs()
        silentSince = heardAt
        if (request.at == finish) {
            beforeTheEnd()
            send(request.answer(SUCCESS, flag = 0))
            return
        }
        if (answerTheEnd(request)) continue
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
        if (!isFast()) pause(10)
        send(request.answer(bytes))
        onRead(request)
    }
}

/** The FM-1 has all it needs, and asks once more before it goes on. */
internal fun Fm1Line.answerTheEnd(request: ReadRequest): Boolean {
    if (request.at != STAGED && request.at != WRITTEN) return false
    send(request.answer(SUCCESS, flag = 0))
    return true
}

/**
 * The FM-1 once it's back from a restart as [wanted]: asked again and again, since it may be slow to begin with. It restarts
 * once it has heard the answer to its last question, or after a minute without: that is answered here again, and as long as it
 * hasn't gone it's waited for. [onSeen] is told what answers meanwhile, and of nothing. [beforeEachLook] may throw.
 */
internal suspend fun Fm1Line.waitFor(
    ms: Long,
    beforeEachLook: () -> Unit = {},
    onSeen: (FirmwareIdentity?) -> Unit = {},
    wanted: (FirmwareIdentity) -> Boolean,
): FirmwareIdentity? {
    val begin = nowMs()
    var end = begin + ms
    var hasGone = false
    fun onOther(message: ByteArray) {
        ReadRequest.of(message)?.let { answerTheEnd(it) }
    }
    onSeen(null)
    while (nowMs() < end) {
        beforeEachLook()
        try {
            val seen = askIdentity(tries = 2, ::onOther)
            onSeen(seen)
            seen?.takeIf(wanted)?.let { return it }
            if (!hasGone && seen != null) end = begin + maxOf(ms, ASKS_FOR)
            answer<Unit>(1_000) { message ->
                onOther(message)
                null
            }
        } catch (_: LineLostException) {
            hasGone = true
            end = minOf(nowMs(), begin + ASKS_FOR) + ms
            onSeen(null)
            if (!awaitRestart(end - nowMs())) return null
        }
    }
    return null
}

/** A read the FM-1 gets no answer to is over after 15 s. */
private const val SILENCE = 20_000L

/** How long the FM-1 asks its last question, four times 15 s, and what it needs after that. */
private const val ASKS_FOR = 75_000L

/**
 * Asks the loader for the fast install: it compares a table of the firmware's sectors first and asks for those that differ, a
 * whole one at a time. It holds for its next session. An older loader says nothing within half a second, and neither does one
 * in a fast session it kept, which asks for whole sectors all the same. But it takes one message at a time, and doesn't hear this
 * one while it's still at the one before: so silence counts the second time.
 */
internal suspend fun Fm1Line.agreeOnFast(): Boolean {
    repeat(2) {
        forget()
        sendFastWord()
        if (answer(500) { message -> true.takeIf { isFastWord(message) } } == true) return true
    }
    return false
}

internal fun Fm1Line.sendFastWord() = send(Fm1Frame(CMD_FAST, byteArrayOf(1) + le16(SECTOR)).toSysEx())

/** The loader's answer to it. */
internal fun isFastWord(message: ByteArray): Boolean {
    val f = Fm1Frame.of(message)
    return f != null && f.cmd == CMD_FAST && f.body.size == 3 && f.body.u8(0) == 1 && f.body.u16(1) >= SECTOR
}

/** For each of [n] sectors of [image] from [at], its CRC-16 and its CRC-32. */
internal fun sectorTable(image: ByteArray, at: Int, n: Int): ByteArray {
    val table = ByteArray(n * TABLE_ENTRY)
    for (i in 0 until n) {
        val from = at + i * SECTOR
        le16(crc16(image, from, from + SECTOR)).copyInto(table, i * TABLE_ENTRY)
        le32(crc32(image, from, from + SECTOR)).copyInto(table, i * TABLE_ENTRY + 2)
    }
    return table
}

internal const val TABLE_ENTRY = 6

/**
 * M-VAVE's Open firmware takes only a package it was told of first: its state, then the package's length and sum. False when
 * it doesn't want it.
 */
internal suspend fun Fm1Line.armOpenFirmware(firmware: FirmwarePackage): Boolean {
    val state = command(CMD_OPEN_STATE) ?: return false
    if (state.size != 47 || state.decodeToString(0, 4) != "FMC1" || state.u8(6) != 0) return false
    val sum = firmware.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val said = command(CMD_OPEN_ARM, byteArrayOf(1, state[5]) + le32(firmware.image.size.toLong()) + sum)
    return said != null && said.size == 1 && said.u8(0) == 0
}

/** What the FM-1 replies to a command. */
private suspend fun Fm1Line.command(cmd: Int, body: ByteArray = ByteArray(0)): ByteArray? {
    forget()
    send(Fm1Frame(cmd, body).toSysEx())
    return answer(1_500) { message ->
        // (M-VAVE's frames: the sum is over what came, whatever length it says)
        val u = if (message.last() == 0xF7.toByte()) unpack7(message, 1, message.size - 1) else return@answer null
        if (u.size < 7 || u.u8(0) != 0 || u.u8(1) != 0x59 || u.u8(2) != cmd) return@answer null
        if ((6 until u.size).sumOf { u.u8(it) } and 0xFF != 0xFF) return@answer null
        u.copyOfRange(6, minOf(u.size, 6 + u.u16(3)))
    }
}
