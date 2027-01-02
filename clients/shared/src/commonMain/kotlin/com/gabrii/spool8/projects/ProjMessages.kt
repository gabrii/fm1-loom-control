package com.gabrii.spool8.projects

import com.gabrii.spool8.link.crc32

// The FM-1's messages for its projects one by one (LOOM-8's command 42, PROJ), the same over USB and Bluetooth. A project goes in
// 8 parts, as the FM-1 stores them: its settings, its patterns in up to 6, and the names of its samples' files (SD edition).

/** What the app asks for. Their numbers on the wire are their places here. */
internal enum class ProjOp { HELLO, STAT, GET, BEGIN, DATA, END, DROP }

/** What the FM-1 answers, in the same way. */
internal enum class ProjCode(val problem: ProjectProblem = ProjectProblem.OTHER) {
    OK,

    /** It arrived damaged, or not whole. */
    FRAME,
    ARG,

    /** No such session any more, or nothing there. */
    NONE,

    /** Not the next piece: the answer says which one is. */
    ORDER(ProjectProblem.LINK),

    /** A part arrived wrong, and starts again. */
    CRC(ProjectProblem.LINK),
    BUSY(ProjectProblem.BUSY),
    PLAYING(ProjectProblem.PLAYING),
    UNSAVED(ProjectProblem.UNSAVED),
    CHANGED(ProjectProblem.CHANGED),
    ROOM(ProjectProblem.ROOM),
    CARD(ProjectProblem.CARD),
    FORMAT(ProjectProblem.NEWER_FORMAT),
    BAD(ProjectProblem.NOT_A_PROJECT),
    FLASH,
    DENIED(ProjectProblem.NOT_ALLOWED),

    /** Stored, and finished when the FM-1 starts again. */
    HALF,
    ;

    /** For the person, of the project in [slot]. */
    fun say(slot: Int): String = when (this) {
        ORDER, CRC -> "The connection is too poor. Move closer and try again."
        BUSY -> "The FM-1 is busy. Try again in a moment."
        PLAYING -> "Stop the music on the FM-1 first."
        UNSAVED -> "Project ${slot + 1} is open and has changes that aren't saved. Replace it anyway?"
        CHANGED -> "Project ${slot + 1} was saved again on the FM-1 in the meantime."
        ROOM -> "The FM-1's memory is full. Delete a project you don't need first."
        CARD -> "Put the card back in the FM-1."
        FORMAT -> "This project needs a newer SPOOL-8. Update the FM-1 first."
        BAD -> "This file isn't a complete project."
        FLASH -> "The FM-1 couldn't save it. The old project is still there."
        DENIED -> "The FM-1 doesn't allow changes over Bluetooth. Use a cable."
        HALF -> "Turn the FM-1 off and on to finish."
        OK, FRAME, ARG, NONE -> NOT_ACCEPTED
    }

    companion object {
        /** Of a code that this app doesn't know, too. */
        const val NOT_ACCEPTED = "The FM-1 didn't accept this."
    }
}

/** F0 7D 46 4C 2A, the operation, a tag that its answer has too, what it says, what makes the sum of it all 0, F7. */
internal class ProjFrame(val op: Int, val tag: Int, val body: ByteArray) {
    fun toSysEx(): ByteArray {
        val said = byteArrayOf(op.toByte(), tag.toByte()) + body
        return HEAD + said + (-said.sum() and 0x7F).toByte() + 0xF7.toByte()
    }

    companion object {
        private val HEAD = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 42)

        fun isOne(message: ByteArray): Boolean = message.size > HEAD.size && HEAD.indices.all { message[it] == HEAD[it] }

        /** Null for any other message, and for one that is damaged. */
        fun of(message: ByteArray): ProjFrame? {
            if (!isOne(message) || message.size < HEAD.size + 4 || message.last() != 0xF7.toByte()) return null
            val said = message.copyOfRange(HEAD.size, message.size - 1)
            if (said.any { it < 0 } || said.sum() and 0x7F != 0) return null
            return ProjFrame(said[0].toInt(), said[1].toInt(), said.copyOfRange(2, said.size - 1))
        }
    }
}

internal object Proj {
    /** What this app knows. One that says a higher number may mean other things by the same messages: it is only read from. */
    const val VERSION = 1
    const val PARTS = 8

    /** The parts that are the FM-1's own, in its memory and in files. The last one is the samples' names. */
    val STORED = 0..6
    const val NAMES = 7

    /** The most bytes of a part in one message. */
    const val MOST = 192

    /** In the place of a slot: the presets and the kits, which are only read. */
    const val SHARED = 126

    private const val ANSWERED = 0x40

    /** The answer in [message] to [op] with [tag], or null for any other, and for one of a wrong length: some of it got lost. */
    fun answer(message: ByteArray, op: ProjOp, tag: Int, data: Int = 0): ProjAnswer? {
        val frame = ProjFrame.of(message) ?: return null
        val body = frame.body
        if (frame.op != (op.ordinal or ANSWERED) || frame.tag != tag || body.isEmpty()) return null
        val code = ProjCode.entries.getOrNull(body[0].toInt())
        val isWhole = when (code) {
            ProjCode.OK -> body.size == lengthOf(op, data) || (op == ProjOp.HELLO && body.size > HELLO_LENGTH && body[1] > VERSION)
            ProjCode.ORDER, ProjCode.CRC -> body.size == 4
            else -> body.size == 1
        }
        return if (isWhole) ProjAnswer(code, body) else null
    }

    private const val HELLO_LENGTH = 11

    private fun lengthOf(op: ProjOp, data: Int): Int = when (op) {
        ProjOp.HELLO -> HELLO_LENGTH
        ProjOp.STAT -> 12 + 7 * PARTS
        ProjOp.GET -> 1 + packedSize(data)
        ProjOp.BEGIN -> 5
        ProjOp.DATA -> 4
        ProjOp.END -> 7
        ProjOp.DROP -> 1
    }

    fun get(slot: Int, part: Int, at: Int, n: Int): ByteArray =
        byteArrayOf(slot.toByte(), part.toByte()) + septets(at.toLong(), 2) + septets(n.toLong(), 2)

    fun begin(slot: Int, old: Long, sums: List<PartSum>): ByteArray =
        byteArrayOf(slot.toByte()) + septets(old, 5) + sums.map { it.toWire() }.reduce(ByteArray::plus)

    fun data(session: Int, at: Int, bytes: ByteArray): ByteArray =
        byteArrayOf(session.toByte()) + septets(at.toLong(), 3) + packed(bytes)

    fun end(session: Int, loseChanges: Boolean): ByteArray = byteArrayOf(session.toByte(), if (loseChanges) 1 else 0)
}

/** [code] is null for one that this app doesn't know. [body] starts with it. */
internal class ProjAnswer(val code: ProjCode?, val body: ByteArray) {
    /** DATA's, ORDER's and CRC's: what to go on with. */
    val next: Int get() = body.septets(1, 3).toInt()
}

/** A part's length and CRC-32, both 0 for an empty one. */
internal data class PartSum(val length: Int, val crc: Long) {
    fun toWire(): ByteArray = septets(length.toLong(), 2) + septets(crc, 5)

    companion object {
        fun of(part: ByteArray) = PartSum(part.size, if (part.isEmpty()) 0 else crc32(part))
    }
}

/** A part of what is in [slot], as its [ProjStat] has it. */
internal class PartAt(val slot: Int, val part: Int, val sum: PartSum)

internal class ProjHello(
    val version: Int,
    val isSd: Boolean,
    val slots: Int,
    /** Null for none. */
    val open: Int?,
    val isPlaying: Boolean,
    val canWrite: Boolean,
    /** The most bytes of a part in one message, each way. */
    val most: Int,
    val newestFormat: Int,
) {
    companion object {
        fun of(answer: ProjAnswer): ProjHello = with(answer) {
            ProjHello(
                version = body[1].toInt(),
                isSd = body[2].toInt() == 1,
                slots = body[3].toInt(),
                open = body[4].toInt().takeIf { it != 127 },
                isPlaying = body[5].toInt() and 1 != 0,
                canWrite = body[5].toInt() and 4 != 0,
                most = body.septets(6, 2).toInt().coerceIn(1, Proj.MOST),
                newestFormat = body[10].toInt(),
            )
        }
    }
}

/** A slot as it is saved. What its open project hasn't saved yet isn't told, only that there is some. */
internal class ProjStat(
    val slot: Int,
    val isThere: Boolean,
    val isOpen: Boolean,
    val isUnsaved: Boolean,
    /** Its files are on a card that isn't in the FM-1: nothing is known of it. */
    val isAway: Boolean,
    val bpm: Float,
    val scenes: Int,
    val mark: Long,
    val sums: List<PartSum>,
) {
    companion object {
        fun of(answer: ProjAnswer): ProjStat = with(answer) {
            val flags = body[2].toInt()
            ProjStat(
                slot = body[1].toInt(),
                isThere = flags and 1 != 0,
                isOpen = flags and 2 != 0,
                isUnsaved = flags and 4 != 0,
                isAway = flags and 8 != 0,
                bpm = body.septets(4, 2) / 10f,
                scenes = body[6].toInt(),
                mark = body.septets(7, 5),
                sums = List(Proj.PARTS) { PartSum(body.septets(12 + 7 * it, 2).toInt(), body.septets(14 + 7 * it, 5)) },
            )
        }
    }
}

internal val EMPTY = ByteArray(0)

/** A number in [n] groups of 7 bits, the lowest first. */
internal fun septets(v: Long, n: Int): ByteArray = ByteArray(n) { (v shr (7 * it) and 0x7F).toByte() }

internal fun ByteArray.septets(at: Int, n: Int): Long = (0 until n).fold(0L) { v, i -> v or (this[at + i].toLong() shl (7 * i)) }

internal fun packedSize(n: Int): Int = n + (n + 6) / 7

/** Groups of up to 7 bytes, each after one with their highest bits (the first byte's the lowest). */
internal fun packed(bytes: ByteArray): ByteArray {
    val out = ByteArray(packedSize(bytes.size))
    for (i in bytes.indices) {
        val group = i / 7 * 8
        out[group] = (out[group].toInt() or ((bytes[i].toInt() and 0x80) shr (7 - i % 7))).toByte()
        out[group + 1 + i % 7] = (bytes[i].toInt() and 0x7F).toByte()
    }
    return out
}

internal fun unpacked(packed: ByteArray, from: Int = 0): ByteArray {
    val n = packed.size - from
    return ByteArray(n - (n + 7) / 8) {
        val group = from + it / 7 * 8
        (packed[group + 1 + it % 7].toInt() or ((packed[group].toInt() shr (it % 7) and 1) shl 7)).toByte()
    }
}
