package com.gabrii.spool8.card

import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The card's files as base/web/fm1files.js has them: one request at a time, each answered with its own command (fm1-base's
 * device/files.c).
 */
class Fm1CardFiles : CardFiles {
    /** The line that has answered: there are card files at its end. */
    private var known: Fm1Line? = null

    /** Requests whose answer wasn't heard: it may still be on its way, and the rest of a file before it. */
    private var unheard = 0

    override suspend fun list(line: Fm1Line, folder: String): List<CardEntry> {
        val out = mutableListOf<CardEntry>()
        var skip = 0
        var again = 0
        while (true) {
            val page = line.ask(LIST, le16(skip) + path(folder)).orThrow()
            val next = page.u16(1)
            // (the page before this one, answered again)
            if (skip > 0 && next == skip && again++ < 20) continue
            var at = 3
            while (at + 9 < page.size) {
                val end = (at + 9 until page.size).firstOrNull { page[it] == 0.toByte() } ?: page.size
                out += CardEntry(page.decodeToString(at + 9, end), page.u8(at) and 1 != 0, page.u32(at + 1), page.u32(at + 5))
                at = end + 1
            }
            if (next == NO_MORE) return out
            skip = next
        }
    }

    override suspend fun stat(line: Fm1Line, path: String): CardEntry? = line.look(path)?.entry

    override suspend fun read(line: Fm1Line, path: String, onProgress: (Float) -> Unit): ByteArray {
        line.settle()
        line.forget()
        // The first sector alone: with its answer comes the file's size.
        var size: Long? = null
        var first: ByteArray? = null
        for (again in 0..TRIES) {
            size = line.stream(path, 0, SECTOR) { at, piece -> if (at == 0L) first = piece }
            if (size != null) break
            if (first == null) {
                unheard = 0
                return line.readSlowly(path, onProgress) // (an older firmware never answers this one)
            }
        }
        if (size == null) throw silent()
        if (size > MOST_BYTES) throw CardException(CardProblem.REFUSED, "The file is too big for the app.")
        val file = Sectors(size.toInt())
        first?.let { file.take(0, it) }
        var tries = 0
        while (true) {
            val from = file.firstMissing() ?: break
            val answered = line.stream(path, from, 0) { at, piece ->
                if (file.take(at, piece)) onProgress(file.share)
            }
            // (a piece lost on the way is asked for again from where it starts)
            if (file.firstMissing() == from && ++tries > TRIES) throw if (answered == null) silent() else lostPiece()
        }
        // (the sum takes the FM-1 about a tenth of the time the file took)
        val there = line.look(path)
        if (there == null || there.entry.size != size || there.checksum != sumOf(file.bytes)) throw arrivedDamaged()
        onProgress(1f)
        return file.bytes
    }

    /** As every firmware with card files has it: 120 bytes at a time. */
    private suspend fun Fm1Line.readSlowly(path: String, onProgress: (Float) -> Unit): ByteArray {
        val there = look(path)
        if (there == null || there.entry.isFolder) throw problem(NOT_THERE)
        if (there.entry.size > MOST_BYTES) throw CardException(CardProblem.REFUSED, "The file is too big for the app.")
        val out = ByteArray(there.entry.size.toInt())
        var at = 0
        while (true) {
            val answer = ask(READ, le32(at.toLong()) + path(path)) { it.u8(0) != 0 || it.size >= 5 && it.u32(1) == at.toLong() }
            answer.orThrow()
            val length = answer.size - 5
            if (at + length > out.size) throw lostPiece()
            answer.copyInto(out, at, 5)
            at += length
            if (out.isNotEmpty()) onProgress(at.toFloat() / out.size)
            if (length < MOST_READ) break
        }
        if (at != out.size || sumOf(out) != there.checksum) throw arrivedDamaged()
        return out
    }

    override suspend fun write(line: Fm1Line, path: String, bytes: ByteArray, onProgress: (Float) -> Unit) {
        val part = "$path.part"
        val name = part.encodeToByteArray()
        val room = min(MOST_WRITTEN, Fm1Frame.MOST_TO_FM1 - 5 - name.size) // (a long path: shorter pieces)
        if (name.size > 250 || room < 64) {
            throw CardException(CardProblem.REFUSED, "The file's name and folders are too long.")
        }
        try {
            var at = 0
            do {
                val to = min(at + room, bytes.size)
                val request = le32(at.toLong()) + name.size.toByte() + name + bytes.copyOfRange(at, to)
                // (one that says what the file had before this piece is the piece before's, asked twice)
                val answer = line.ask(WRITE, request) {
                    it.size < 5 || it.u32(1) == to.toLong() || it.u8(0) != 0 && it.u32(1) != at.toLong()
                }
                // (its answer was lost and it was asked twice: it is written)
                val isWritten = answer.u8(0) == WRONG_PLACE && answer.size >= 5 && answer.u32(1) == to.toLong()
                if (!isWritten) answer.orThrow()
                at = to
                if (bytes.isNotEmpty()) onProgress(at.toFloat() / bytes.size)
            } while (at < bytes.size)
            val there = line.look(part)
            if (there == null || there.entry.size != bytes.size.toLong() || there.checksum != sumOf(bytes)) {
                throw CardException(CardProblem.DAMAGED, "The file on the card isn't what was sent. Try again.")
            }
            rename(line, part, path)
        } catch (e: CardException) {
            if (e.problem != CardProblem.NO_CARD && e.problem != CardProblem.SILENT) {
                try {
                    remove(line, part)
                } catch (_: CardException) {
                    // (the next write of this file begins it anew)
                }
            }
            throw e
        }
        onProgress(1f)
    }

    override suspend fun remove(line: Fm1Line, path: String) {
        var isAgain = false
        val answer = line.ask(DELETE, path(path), onAgain = { isAgain = true })
        if (isAgain && answer.u8(0) == NOT_THERE) return // (it went the first time)
        answer.orThrow()
    }

    override suspend fun makeFolder(line: Fm1Line, path: String) {
        line.ask(MAKE_FOLDER, path(path)).orThrow()
    }

    override suspend fun rename(line: Fm1Line, from: String, to: String) {
        line.ask(RENAME, path(from) + path(to)).orThrow()
    }

    private class Look(val entry: CardEntry, val checksum: Long)

    private suspend fun Fm1Line.look(path: String): Look? {
        val a = ask(STAT, path(path))
        if (a.u8(0) == NOT_THERE) return null
        a.orThrow()
        val name = path.trimEnd('/').substringAfterLast('/')
        return Look(CardEntry(name, a.u8(1) and 1 != 0, a.u32(2), a.u32(6)), a.u32(10))
    }

    /**
     * Asks for [path] from [from] on at the FM-1's full pace: a sector a message, back to back, then the answer. Gives the
     * file's size, or null when the answer didn't come.
     */
    private suspend fun Fm1Line.stream(path: String, from: Int, count: Int, onPiece: (Long, ByteArray) -> Unit): Long? {
        val request = Fm1Frame(STREAM, le32(from.toLong()) + le32(count.toLong()) + path(path)).toSysEx()
        unheard++
        send(request)
        var wait = WAIT_MS
        while (true) {
            val m = next(wait) ?: return null
            val frame = Fm1Frame.of(m)?.takeIf { !m.contentEquals(request) } ?: continue
            if (frame.cmd == PIECE && frame.body.size > 4) {
                wait = 2_000
                onPiece(frame.body.u32(0), frame.body.copyOfRange(4, frame.body.size))
            } else if (frame.cmd == STREAM && frame.body.isNotEmpty()) {
                unheard = max(0, unheard - 1)
                frame.body.orThrow()
                if (frame.body.size >= 9) return frame.body.u32(5)
            }
        }
    }

    /**
     * Waits for what is left of a request that was given up: a piece of a file says its place, not its file. The FM-1 does one
     * thing after another, so what it answers to this comes after all of that.
     */
    private suspend fun Fm1Line.settle() {
        if (unheard == 0) return
        val request = Fm1Frame(STAT, path("/")).toSysEx()
        send(request)
        do {
            val m = next(WAIT_MS) ?: throw silent()
        } while (m.contentEquals(request) || Fm1Frame.of(m)?.cmd != STAT)
        quiet()
        unheard = 0
    }

    /**
     * One request and its answer, the status first. Sent once more when none comes. A stat reads the whole file for its sum:
     * it waits long and is never sent again, so that no second one holds up the requests after it (a rename sent twice behind
     * one deleted the file it had just made).
     */
    private suspend fun Fm1Line.ask(
        command: Int,
        body: ByteArray,
        onAgain: () -> Unit = {},
        isAnswer: (ByteArray) -> Boolean = { true },
    ): ByteArray {
        if (body.size > Fm1Frame.MOST_TO_FM1) throw CardException(CardProblem.REFUSED, "The request is too long for the FM-1.")
        settle()
        val isStat = command == STAT
        // (an FM-1 without card files would be waited for as long as one that sums a large file)
        if (isStat && known !== this) ask(LIST, le16(0) + path("/"))
        val request = Fm1Frame(command, body).toSysEx()
        forget() // (an earlier request's late answer: never taken for this one's)
        unheard++
        for (again in 0..if (isStat) 0 else 1) {
            if (again > 0) onAgain()
            send(request)
            val end = nowMs() + if (isStat) STAT_WAIT_MS else WAIT_MS
            while (true) {
                val left = end - nowMs()
                val m = (if (left > 0) next(left) else null) ?: break
                // (a port that gives back what is sent to it: the request itself, not an answer)
                val frame = Fm1Frame.of(m)?.takeIf { !m.contentEquals(request) } ?: continue
                if (frame.cmd != command || frame.body.isEmpty() || !isAnswer(frame.body)) continue
                known = this
                unheard = 0
                // (asked twice, as the FM-1 was busy: both are answered, and the second answer isn't the next request's)
                if (again > 0) quiet()
                return frame.body
            }
        }
        throw silent()
    }

    private suspend fun Fm1Line.quiet() {
        val end = nowMs() + WAIT_MS
        while (nowMs() < end && next(300) != null) { }
    }

    /** A file by the sectors it came in, in any order. */
    private class Sectors(size: Int) {
        val bytes = ByteArray(size)
        private val isHere = BooleanArray((size + SECTOR - 1) / SECTOR)
        private var count = 0
        private var next = 0
        val share: Float get() = count.toFloat() / isHere.size

        /** False for one that is here already, and for one that is no whole piece of this file. */
        fun take(at: Long, piece: ByteArray): Boolean {
            if (at % SECTOR != 0L || at >= bytes.size || isHere[(at / SECTOR).toInt()]) return false
            val length = min(SECTOR, bytes.size - at.toInt())
            if (piece.size < length) return false
            piece.copyInto(bytes, at.toInt(), 0, length)
            isHere[(at / SECTOR).toInt()] = true
            count++
            return true
        }

        fun firstMissing(): Int? {
            while (next < isHere.size && isHere[next]) next++
            return if (next < isHere.size) next * SECTOR else null
        }
    }

    private companion object {
        const val LIST = 0x70
        const val STAT = 0x71
        const val READ = 0x72
        const val WRITE = 0x73
        const val DELETE = 0x74
        const val RENAME = 0x75
        const val MAKE_FOLDER = 0x76
        const val STREAM = 0x77
        const val PIECE = 0x78

        const val NOT_THERE = 2
        const val WRONG_PLACE = 5
        const val NO_MORE = 0xFFFF

        const val WAIT_MS = 3_000L
        const val STAT_WAIT_MS = 300_000L
        const val TRIES = 3

        const val SECTOR = 512
        const val MOST_READ = 120
        const val MOST_WRITTEN = 500

        /** About an hour on the way (80 KB/s). */
        const val MOST_BYTES = 1L shl 28

        fun path(path: String): ByteArray = path.encodeToByteArray() + 0

        /** On the engine's loop a large file's sum would hold up the pads. */
        suspend fun sumOf(bytes: ByteArray): Long =
            if (bytes.size <= 1 shl 20) crc32(bytes) else withContext(Dispatchers.Default) { crc32(bytes) }

        fun ByteArray.orThrow(): ByteArray = if (u8(0) == 0) this else throw problem(u8(0))

        fun problem(status: Int): CardException = when (status) {
            1 -> CardException(CardProblem.NO_CARD, "There's no card in the FM-1.")
            NOT_THERE -> CardException(CardProblem.NOT_THERE, "No such file or folder on the card.")
            3 -> CardException(CardProblem.CARD_FAILED, "The FM-1 couldn't read or write its card.")
            4 -> CardException(CardProblem.REFUSED, "The FM-1 didn't understand the request.")
            WRONG_PLACE -> lostPiece()
            6 -> CardException(CardProblem.IN_THE_WAY, "A file or folder is in the way on the card.")
            else -> CardException(CardProblem.CARD_FAILED, "The card answered $status.")
        }

        fun silent() = CardException(CardProblem.SILENT, "The FM-1 doesn't answer. Its firmware may not have card files.")
        fun lostPiece() = CardException(CardProblem.DAMAGED, "A piece went missing.")
        fun arrivedDamaged() = CardException(CardProblem.DAMAGED, "The file arrived damaged. Try again.")
    }
}
