package com.gabrii.spool8.backup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.link.unpack7
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectProblem

/** A [BackupException] that says what [problem] it was. */
internal class ExchangeException(message: String, val problem: ProjectProblem, cause: Throwable? = null) : BackupException(message, cause)

/**
 * What the FM-1 and the website's backup page say to each other (base/device/backup.c, base/web/backup/index.html), over one
 * line: the FM-1 sends its backup by itself, and asks for the one to restore piece by piece.
 */
internal class BackupExchange(private val line: Fm1Line, private val words: Words) {
    /** How the person does it again, at the end of what went wrong. */
    class Words(val saveAgain: String, val restoreAgain: String)

    private val saveAgain = words.saveAgain.asSentence() + "."

    /** Which edition the FM-1 runs. Throws for one that runs anything else, or doesn't answer. */
    suspend fun edition(): MirrorEdition = orGone("The FM-1 was disconnected. Plug it in and ${words.saveAgain}.") {
        // (the firmware takes the update's messages from its USB port only)
        if (line.transport == ActiveFm1Transport.BLUETOOTH) {
            throw gone("This works over USB only. Connect the FM-1 with a USB data cable.")
        }
        val id = identity() ?: throw gone(
            "$NAME not found. Plug the FM-1 in with a USB data cable, close other apps that use its MIDI, and try again.",
        )
        when {
            id.startsWith("FM-1_10") -> MirrorEdition.STANDARD
            id.startsWith("FM-1_16") -> MirrorEdition.SD_CARD
            else -> throw BackupException("The FM-1 runs other firmware ($id), not $NAME. Install $NAME first.")
        }
    }

    /**
     * What the firmware keeps, as it sends it: an image, checked. [onProgress] gets how much of it came, from 0 to 1: a guess,
     * as its size is known at its end only.
     */
    suspend fun save(onProgress: (Float) -> Unit): Loom8File = orGone("The FM-1 was disconnected. Plug it in and ${words.saveAgain}.") {
        line.forget()
        line.send(Fm1Frame(SAVE, Loom8File.MAGIC.encodeToByteArray()).toSysEx())
        val image = receive(onProgress)
        try {
            Loom8File.of(image)
        } catch (e: BackupException) {
            throw gone("The backup arrived damaged (${e.message}). $saveAgain", e)
        }
    }

    private suspend fun receive(onProgress: (Float) -> Unit): ByteArray {
        val got = Arriving()
        var hasBegun = false
        while (true) {
            val frame = nextFrame(if (hasBegun) IDLE_MS else FIRST_MS) ?: throw gone(
                if (hasBegun) {
                    "$NAME stopped sending. $saveAgain"
                } else {
                    "$NAME didn't answer. If it's an older $NAME without backup, press FIRMWARE at the top to update it."
                },
            )
            val body = frame.body
            if (frame.cmd == SAVE && body.size >= 4) {
                hasBegun = true
                val at = body.u32(0)
                when {
                    at == got.size.toLong() -> {
                        got.add(body, 4)
                        onProgress(got.share())
                    }
                    // (one that came twice, or what was still on its way of a backup that was given up: if it was neither, the
                    // whole image's sum at the end is wrong)
                    at + body.size - 4 <= got.size || got.size == 0 -> Unit
                    else -> throw gone("A piece of the backup went missing on the way. $saveAgain")
                }
            } else if (frame.cmd == SAVED && body.size >= 10) {
                val status = body.u8(8)
                if (status != 0) {
                    throw BackupException(
                        "$NAME could not read everything it saves, in its memory or on its card (status $status). Try again.",
                    )
                }
                val image = got.bytes()
                if (body.u32(0) != image.size.toLong() || body.u32(4) != crc32(image)) {
                    throw gone("The backup arrived damaged. $saveAgain")
                }
                return image
            }
        }
    }

    /**
     * Gives the FM-1 [image] as it asks for it. Returns when it has restored it and reloaded everything. Throws with why not:
     * nothing changed then, but for what the words say. [onAsked]: it asks the person now, on its screen, for a minute.
     */
    suspend fun restore(image: Loom8File, onAsked: () -> Unit, onProgress: (Float) -> Unit) {
        val bytes = image.image
        val how = Restoring()
        val code = try {
            line.forget()
            line.send(Fm1Frame(RESTORE, le32(bytes.size.toLong()) + le32(crc32(bytes))).toSysEx())
            answerUntilDone(bytes, how, onAsked, onProgress)
        } catch (e: LineLostException) {
            throw gone(
                if (how.isWriting) "The FM-1 was disconnected. $ONLY_A_PART" else "The FM-1 was disconnected. Nothing changed, unless $NAME said RESTORED.",
                e,
            )
        }
        if (code != 0) {
            val problem = when (code) {
                PLAYING -> ProjectProblem.PLAYING
                NO_ROOM -> ProjectProblem.ROOM
                else -> ProjectProblem.OTHER
            }
            throw ExchangeException(whyNot(code, image.isMissingParts, how.isWriting), problem)
        }
    }

    /** How far the FM-1 is. */
    private class Restoring {
        var hasAsked = false

        /**
         * It asks for the image again after the person said yes: it had no room to keep what it has until all of this was there
         * (base/device/backup.c: rs_rewrite), so what it had is gone already.
         */
        var isWriting = false
    }

    private suspend fun answerUntilDone(
        image: ByteArray,
        how: Restoring,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): Int {
        var patience = FIRST_MS
        while (true) {
            val request = nextRequest(patience) ?: throw gone(
                when {
                    patience == FIRST_MS -> "$NAME didn't answer. If it's an older $NAME without restore, press FIRMWARE at the top to update it."
                    how.isWriting -> "$NAME stopped asking for the file. $ONLY_A_PART"
                    else -> "$NAME stopped asking for the file. Nothing changed."
                },
            )
            patience = IDLE_MS
            val from = request.u32(1)
            val n = request.u16(5) or (request.u8(7) shl 16)
            when (from and 0xFF000000L) {
                DONE, FAILED, ASKS -> {
                    if (from == DONE) how.isWriting = false
                    line.send(answer(request, SUCCESS))
                    if (from == DONE) return 0
                    if (from != ASKS) return (from and 0xFFFF).toInt().takeIf { it != 0 } ?: UNKNOWN
                    patience = PERSON_MS
                    if (!how.hasAsked) onAsked() // (it says so again when our answer is lost)
                    how.hasAsked = true
                }
                else -> {
                    if (n > MOST_ASKED || from >= image.size) {
                        throw BackupException(
                            "$NAME asked for a part outside the file (${from.toString(16)}+$n). Nothing changed.",
                        )
                    }
                    val end = minOf(from.toInt() + n, image.size)
                    how.isWriting = how.hasAsked
                    line.send(answer(request, image.copyOfRange(from.toInt(), end).copyOf(n)))
                    if (!how.hasAsked) onProgress(end.toFloat() / image.size)
                }
            }
        }
    }

    private fun answer(request: ByteArray, data: ByteArray): ByteArray =
        Fm1Frame(READ, request.copyOf(5) + le32(data.size.toLong()).copyOf(3) + data).toSysEx()

    private fun whyNot(code: Int, leavesOut: Boolean, isWriting: Boolean): String = when {
        code == PLAYING ->
            "STOP FIRST. $NAME is playing. Press PLAY on the FM-1 to stop it, then ${words.restoreAgain}. Nothing changed."
        code == NOBODY_ANSWERED ->
            "Not restored. Nobody answered on the FM-1 within a minute. Nothing changed. ${words.restoreAgain.asSentence()}, " +
                "then press SEL on the FM-1."
        code == DECLINED -> "Not restored. HOME was pressed on the FM-1. Nothing changed."
        code == BAD_PART && leavesOut ->
            "Not restored. This $NAME can't take a backup that leaves parts out. Press FIRMWARE at the top to update " +
                "it, then restore again. Nothing changed."
        isWriting -> "There was a problem with ${PROBLEMS[code] ?: "code $code"}. $ONLY_A_PART"
        else -> "Not restored. There was a problem with ${PROBLEMS[code] ?: "code $code"}." +
            if (code == LAST_STEP) "" else " Nothing changed. Try again."
    }

    /** The package identity, "FM-1_10" and the version, or null for no answer (base/web/fm1ota.js: handshake). */
    private suspend fun identity(): String? {
        line.forget()
        repeat(2) {
            val short = askIdentity(WHO, WHO_MS) ?: return@repeat
            if (short.startsWith("ota-", ignoreCase = true) || !SHORT_IDENTITY.matches(short)) return short
            // (the first question gets three digits of the version, all that M-UPGRADE can read)
            val whole = askIdentity(WHO_WHOLE, WHO_WHOLE_MS)
            return whole?.takeIf { it.startsWith(short) } ?: short
        }
        return null
    }

    private suspend fun askIdentity(question: ByteArray, ms: Long): String? {
        line.send(question)
        return nextThat(ms, ::identityIn)
    }

    private suspend fun nextFrame(ms: Long): Fm1Frame? = nextThat(ms, Fm1Frame::of)

    private suspend fun nextRequest(ms: Long): ByteArray? =
        nextThat(ms) { m -> Fm1Frame.of(m)?.takeIf { it.cmd == READ && it.body.size == 8 }?.body }

    /** What [read] makes of the first message it takes, or null when none came in [ms]. */
    private suspend fun <T : Any> nextThat(ms: Long, read: (ByteArray) -> T?): T? {
        val end = line.nowMs() + ms
        while (true) {
            val message = line.next((end - line.nowMs()).coerceAtLeast(0)) ?: return null
            read(message)?.let { return it }
        }
    }

    private suspend fun <T> orGone(said: String, work: suspend () -> T): T = try {
        work()
    } catch (e: LineLostException) {
        throw gone(said, e)
    }

    private fun gone(said: String, cause: Throwable? = null) = ExchangeException(said, ProjectProblem.LINK, cause)

    /** What came of an image, and how much of it that is, by the parts its head says it has. */
    private class Arriving {
        private var held = ByteArray(8192)
        private var count = 0
        private var next = HEAD

        var size = 0
            private set

        fun add(body: ByteArray, from: Int) {
            val end = size + body.size - from
            if (end > held.size) held = held.copyOf(maxOf(end, held.size * 2))
            body.copyInto(held, size, from)
            size = end
            while (size >= next + RECORD) {
                val n = held.u16(next + 2)
                next += RECORD + if (n == 0xFFFF) 0 else n
                count++
            }
        }

        fun share(): Float = if (size < HEAD) 0f else (count.toFloat() / held.u16(6).coerceAtLeast(1)).coerceAtMost(1f)

        fun bytes(): ByteArray = held.copyOf(size)
    }

    private companion object {
        const val READ = 0x30
        const val RESTORE = 0x41
        const val SAVE = 0x42
        const val SAVED = 0x43

        const val DONE = 0xC0000000L
        const val ASKS = 0xC1000000L
        const val FAILED = 0xCF000000L
        val SUCCESS = "success".encodeToByteArray() + 0

        const val MOST_ASKED = 512
        const val HEAD = 16
        const val RECORD = 8

        const val WHO_MS = 1_000L
        const val WHO_WHOLE_MS = 600L
        const val FIRST_MS = 3_000L
        const val IDLE_MS = 10_000L

        /** The FM-1 gives the person a minute. */
        const val PERSON_MS = 75_000L

        const val BAD_PART = 4
        const val PLAYING = 10
        const val DECLINED = 11
        const val LAST_STEP = 12
        const val NOBODY_ANSWERED = 13
        const val NO_ROOM = 14
        const val UNKNOWN = 99

        const val ONLY_A_PART = "$NAME has only a part of it now. Restore it again to finish it."

        val PROBLEMS = mapOf(
            1 to "the file's size",
            2 to "the transfer (a piece of the file did not arrive)",
            3 to "the file's head",
            BAD_PART to "a part's header",
            5 to "a part's check (a byte changed on the way)",
            6 to "the whole file's check",
            7 to "erasing $NAME's memory",
            8 to "writing $NAME's memory",
            9 to "reading back what was written",
            LAST_STEP to "writing the last step ($NAME finishes it when it's switched on again)",
            NO_ROOM to "the room in the FM-1's memory. If your FM-1 has a card, put it in and turn the FM-1 off and on",
        )

        val WHO = sysEx(0x00, 0x32, 0x45, 0x00, 0x00, 0x00, 0x40, 0x7F)
        val WHO_WHOLE = sysEx(0x00, 0x32, 0x45, 0x08, 0x00, 0x00, 0x40, 0x00, 0x7E, 0x01)
        val IDENTITY = Regex("[^_]+_[0-9]+")
        val SHORT_IDENTITY = Regex("[^_]+_[0-9]{3}")

        fun sysEx(vararg bytes: Int): ByteArray =
            byteArrayOf(0xF0.toByte()) + ByteArray(bytes.size) { bytes[it].toByte() } + 0xF7.toByte()

        fun identityIn(message: ByteArray): String? {
            if (message.size < 2 || message.last() != 0xF7.toByte()) return null
            val d = unpack7(message, 1, message.size - 1)
            if (d.size != 34 || d.u8(0) != 0 || d.u8(1) != 0x59 || d.u8(2) != 0x11) return null
            // (the text ends at its first zero; the flash's own number follows it)
            return (6 until 33).map { d.u8(it) }.takeWhile { it != 0 }.joinToString("") { it.toChar().toString() }
                .takeIf { IDENTITY.matches(it) }
        }

        fun String.asSentence(): String = replaceFirstChar { it.uppercase() }
    }
}
