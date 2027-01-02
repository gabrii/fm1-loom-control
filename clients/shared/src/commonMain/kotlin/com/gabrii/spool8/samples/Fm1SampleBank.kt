package com.gabrii.spool8.samples

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.REFUSED
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.readAhead
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The bank over LOOM-8's own messages, F0 7D 46 4C and a command (app/samples.c), as the site's backup and samples pages talk
 * them (app/web/backup/extras.js, app/web/samples/loom_samples.js). Every message is answered, one at a time; over Bluetooth reads go
 * ahead.
 */
class Fm1SampleBank : SampleBank {
    override fun namesIn(image: ByteArray): List<BankSample> = BankHeader.checked(image).samples(image)

    override suspend fun names(line: Fm1Line): List<BankSample> =
        if (line.countOfSamples() == 0) emptyList() else line.readHeader().second.samples()

    override suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
        val count = line.countOfSamples()
        if (count == 0) {
            onProgress(1f)
            return BankHeader.empty()
        }
        val (bytes, header) = line.readHeader()
        if (header.entries.size != count || header.isTooBig) throw SamplesException(ARRIVED_DAMAGED)
        val image = bytes + line.readBank(BankHeader.SIZE, header.dataLength.toInt(), onProgress)
        // (what can't be read must never look whole: it may be all there is of the samples the next time)
        if (crc32(image, BankHeader.SIZE) != header.checksum || !header.isPlayable()) throw SamplesException(ARRIVED_DAMAGED)
        return image
    }

    override suspend fun write(line: Fm1Line, image: ByteArray, onProgress: (Float) -> Unit) {
        // Everything the FM-1 would say at the end, when the old bank is gone, is looked at here first.
        val header = BankHeader.checked(image)
        if (header.isTooBig) {
            throw SamplesException(
                "These samples take ${kb(header.dataLength)} KB, more than the bank's ${kb(BankHeader.MOST_DATA.toLong())} KB.",
            )
        }
        if (BankHeader.hasUpdateMark(image)) throw SamplesException("The FM-1 wouldn't take these samples (a reserved mark).")
        val about = line.aboutBank()
        val count = about[5]
        if (header.entries.isEmpty()) {
            if (count > 0 || line.isBeingWritten()) withContext(NonCancellable) { line.erase() }
            onProgress(1f)
            return
        }
        // END refuses a bank that says another size than this FM-1's own: 216 KB before 0.19, 200 KB since. The samples are in
        // the same places in both.
        val head = image.copyOf(BankHeader.SIZE)
        le32((about[1] or (about[2] shl 7)) * 1024L).copyInto(head, 16)
        val used = BankHeader.FIRST_ENTRY + header.entries.size * BankHeader.ENTRY
        val sounds = image.copyOfRange(BankHeader.SIZE, image.size)
        if (count == header.entries.size && line.hasHeader(head, used) &&
            line.readBank(BankHeader.SIZE, sounds.size).contentEquals(sounds)
        ) {
            onProgress(1f) // (the same samples, to the byte: nothing to risk them for)
            return
        }
        withContext(NonCancellable) {
            try {
                line.replace(head, used, image, onProgress)
            } catch (e: LineLostException) {
                throw SamplesException("The FM-1 was disconnected. $WRITE_AGAIN", isBankEmpty = true, cause = e)
            } catch (e: SamplesException) {
                throw SamplesException("${e.message} $WRITE_AGAIN", isBankEmpty = true, cause = e)
            }
        }
    }

    private suspend fun Fm1Line.replace(head: ByteArray, used: Int, image: ByteArray, onProgress: (Float) -> Unit) {
        var refused = 0
        for (pass in 1..PASSES) {
            refused = writeOnce(head, used, image, onProgress)
            if (refused == 0) return
        }
        throw SamplesException("The FM-1 didn't take the samples (${REASONS[refused] ?: refused}).")
    }

    /** The bank begun, its data, its header and the end: 0, or why the FM-1 refused. The next one begins it all again. */
    private suspend fun Fm1Line.writeOnce(head: ByteArray, used: Int, image: ByteArray, onProgress: (Float) -> Unit): Int {
        // (asked again, each does again what it did)
        ask(BEGIN, byteArrayOf(0), 10_000, TRIES).last().takeIf { it != 0 }?.let { return it }
        for (at in BankHeader.SIZE until image.size step PAGE) {
            val to = min(at + PAGE, image.size)
            val answer = ask(WRITE, byteArrayOf(0) + number(at, 3) + packed(image, at, to), 5_000, TRIES) { isAt(it, at) }
            answer.last().takeIf { it != 0 }?.let { return it }
            onProgress((to - BankHeader.SIZE).toFloat() / (image.size - BankHeader.SIZE))
        }
        var refused = 0
        for (again in 1..ENDINGS) {
            refused = sendHeader(head)
            if (refused == 0) refused = end(head, used)
            // (the header waits in the memory that saving a project uses too: one saved on the FM-1 meanwhile spoils it, and
            // what was already written is still good)
            if (refused != BAD_HEADER && refused != BAD_DATA) return refused
        }
        return refused
    }

    private suspend fun Fm1Line.sendHeader(head: ByteArray): Int {
        for (part in 0 until PARTS) {
            val piece = packed(head, part * PART, min((part + 1) * PART, head.size))
            val answer = ask(HEADER, byteArrayOf(0, part.toByte()) + piece, 3_000, TRIES) { it.size == 3 && it[1] == part }
            answer.last().takeIf { it != 0 }?.let { return it }
        }
        return 0
    }

    /** The FM-1 sums what it wrote and takes the header, the last thing of all: the bank is there from here on. */
    private suspend fun Fm1Line.end(head: ByteArray, used: Int): Int {
        val answer = askOrNull(END, byteArrayOf(0), 20_000)
        val refused = answer?.lastOrNull()
        if (refused != null && refused != 0 && refused != NOT_BEGUN) return refused
        // No answer, or one to an END before: the bank itself says whether it was taken.
        val count = (head[6].toInt() and 0xFF)
        if (countOfSamples() == count && (refused == 0 || hasHeader(head, used))) return 0
        return refused?.takeIf { it != 0 } ?: BAD_HEADER
    }

    private suspend fun Fm1Line.erase() {
        for (again in 1..2) {
            val answer = askOrNull(ERASE, byteArrayOf(0), 60_000)
            val refused = answer?.lastOrNull() ?: 0
            if (refused != 0) throw SamplesException("The FM-1 couldn't erase its samples (${REASONS[refused] ?: refused}).")
            if (answer != null || countOfSamples() == 0) return
        }
        throw SamplesException(SILENT)
    }

    /** How many entries its bank has, LOOM-8's own sounds too. */
    private suspend fun Fm1Line.countOfSamples(): Int = aboutBank()[5]

    /** What it says of its bank: its size in KB at 1, its entries at 5. Throws for a LOOM-8 that has no bank to read. */
    private suspend fun Fm1Line.aboutBank(): IntArray {
        val name = ask(INFO, byteArrayOf(), 3_000, TRIES).takeWhile { it != 0 }.map { it.toChar() }.joinToString("")
        if (name.startsWith("LOOM-8 SD")) throw SamplesException("SPOOL-8 SD has its samples on the card, not in a bank.")
        val info = ask(BANK_INFO, byteArrayOf(0), 3_000, TRIES)
        if (info[0] != 2 || info.size < 6) {
            throw SamplesException("The firmware on this FM-1 is too old to back up its samples. Update it first.")
        }
        return info
    }

    private suspend fun Fm1Line.readHeader(): Pair<ByteArray, BankHeader> {
        val bytes = readBank(0, BankHeader.SIZE)
        return bytes to (BankHeader.of(bytes) ?: throw SamplesException("The FM-1 couldn't read its samples (the header)."))
    }

    private suspend fun Fm1Line.hasHeader(head: ByteArray, used: Int): Boolean {
        if (isBeingWritten()) return false
        return readBank(0, used).contentEquals(head.copyOf(used))
    }

    /** It was left in the middle of a write, and has no samples until one is finished. */
    private suspend fun Fm1Line.isBeingWritten(): Boolean = askFor(0, 1)[4] == NOT_BEGUN

    private suspend fun Fm1Line.readBank(from: Int, count: Int, onProgress: (Float) -> Unit = {}): ByteArray {
        val out = ByteArray(count)
        fun size(i: Int) = min(MOST_READ, count - i * MOST_READ)
        val came = readAhead(
            (count + MOST_READ - 1) / MOST_READ,
            request = { request(READ, place(from + it * MOST_READ, size(it))) },
            answer = { m, i ->
                valuesOf(m, READ)?.takeIf { it.size >= 5 && isAt(it, from + i * MOST_READ) }?.let { values ->
                    if (values[4] == 0) unpacked(values, 5).takeIf { it.size == size(i) } else REFUSED
                }
            },
        ) { i, bytes ->
            bytes.copyInto(out, i * MOST_READ)
            onProgress((i * MOST_READ + bytes.size).toFloat() / count)
            true
        }
        var at = min(came * MOST_READ, count)
        while (at < count) {
            val want = min(MOST_READ, count - at)
            val answer = askFor(from + at, want)
            if (answer[4] == NOT_BEGUN) {
                throw SamplesException("The FM-1 is in the middle of writing its samples. Try again when it's done.")
            }
            if (answer[4] != 0) {
                throw SamplesException("The FM-1 couldn't read its samples (${REASONS[answer[4]] ?: answer[4]}).")
            }
            val bytes = unpacked(answer, 5)
            if (bytes.size != want) throw SamplesException(ARRIVED_DAMAGED)
            bytes.copyInto(out, at)
            at += want
            onProgress(at.toFloat() / count)
        }
        return out
    }

    private suspend fun Fm1Line.askFor(at: Int, count: Int): IntArray =
        ask(READ, place(at, count), 3_000, TRIES) { it.size >= 5 && isAt(it, at) }

    private suspend fun Fm1Line.ask(
        command: Int,
        args: ByteArray,
        waitMs: Long,
        tries: Int = 1,
        isAnswer: (IntArray) -> Boolean = { true },
    ): IntArray {
        repeat(tries) { askOrNull(command, args, waitMs, isAnswer)?.let { return it } }
        throw SamplesException(SILENT)
    }

    /**
     * The values after the command in its answer. Only [isAnswer]'s: a late answer to an earlier read or write says another
     * place. Null when none comes.
     */
    private suspend fun Fm1Line.askOrNull(
        command: Int,
        args: ByteArray,
        waitMs: Long,
        isAnswer: (IntArray) -> Boolean = { true },
    ): IntArray? {
        forget()
        val request = request(command, args)
        send(request)
        val end = nowMs() + waitMs
        while (true) {
            val left = end - nowMs()
            if (left <= 0) return null
            val m = next(left) ?: return null
            if (m.contentEquals(request)) continue // (a port that gives back what is sent to it)
            val answer = valuesOf(m, command) ?: continue
            if (isAnswer(answer)) return answer
        }
    }

    private companion object {
        val HEAD = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C)

        const val INFO = 1
        const val BEGIN = 11
        const val WRITE = 12
        const val END = 13
        const val ERASE = 14
        const val BANK_INFO = 15
        const val HEADER = 16
        const val READ = 17

        /** The answers that are more than words: [REASONS] has them all. */
        const val NOT_BEGUN = 4
        const val BAD_HEADER = 5
        const val BAD_DATA = 6
        val REASONS = mapOf(
            1 to "a size or offset", 2 to "erasing", 3 to "writing", 4 to "the bank not begun", 5 to "the header",
            6 to "the data's check", 7 to "no samples", 8 to "a reserved mark",
        )

        const val PAGE = 256
        const val PART = 320
        const val PARTS = (BankHeader.USED + PART - 1) / PART
        const val MOST_READ = 224

        /** A lost answer is asked for again. Everything but the end may be done twice. */
        const val TRIES = 4

        const val ENDINGS = 3

        /** A page that lost some of its bytes on the way is only found out at the end, and not which one it was. */
        const val PASSES = 2

        const val SILENT = "The FM-1 stopped answering."
        const val ARRIVED_DAMAGED = "The samples from the FM-1 arrived damaged. Check the connection and try again."
        const val WRITE_AGAIN = "It has no samples until they are written again. Check the cable and try again."

        fun kb(bytes: Long): Int = (bytes / 1024f).roundToInt()

        /** [value] in groups of seven bits, the lowest first. */
        fun number(value: Int, groups: Int): ByteArray = ByteArray(groups) { ((value shr (7 * it)) and 0x7F).toByte() }

        fun request(command: Int, args: ByteArray): ByteArray = HEAD + command.toByte() + args + 0xF7.toByte()

        /** What [message] says after [command], or null if it's about something else. */
        fun valuesOf(message: ByteArray, command: Int): IntArray? = when {
            message.size < HEAD.size + 3 || HEAD.indices.any { message[it] != HEAD[it] } || message[HEAD.size].toInt() != command -> null
            else -> IntArray(message.size - HEAD.size - 2) { message[HEAD.size + 1 + it].toInt() and 0x7F }
        }

        /** What a read asks for. */
        fun place(at: Int, count: Int): ByteArray = byteArrayOf(0) + number(at, 3) + number(count, 2)

        fun isAt(answer: IntArray, at: Int): Boolean =
            answer.size >= 5 && (answer[1] or (answer[2] shl 7) or (answer[3] shl 14)) == at

        /** LOOM-8's own way with 8 bits in 7: each run of seven bytes after one with their top bits. */
        fun packed(bytes: ByteArray, from: Int, to: Int): ByteArray {
            val count = to - from
            val out = ByteArray(count + (count + 6) / 7)
            var n = 0
            for (run in from until to step 7) {
                val top = n++
                for (i in run until min(run + 7, to)) {
                    val b = bytes[i].toInt()
                    out[top] = (out[top].toInt() or ((b shr 7 and 1) shl (i - run))).toByte()
                    out[n++] = (b and 0x7F).toByte()
                }
            }
            return out
        }

        fun unpacked(values: IntArray, from: Int): ByteArray {
            val count = values.size - from
            val out = ByteArray(count - (count + 7) / 8)
            var n = 0
            for (run in from until values.size step 8) {
                for (i in run + 1 until min(run + 8, values.size)) {
                    out[n++] = (values[i] or ((values[run] shr (i - run - 1) and 1) shl 7)).toByte()
                }
            }
            return out
        }
    }
}
