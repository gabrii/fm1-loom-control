package com.gabrii.spool8.projects

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.samples.BankSample
import kotlin.io.encoding.Base64

/** What an FM-1 that knows PROJ does with its messages, both editions: the states of its sessions, without the flash's own. */
internal class ProjFm1(val isSd: Boolean, private val nowMs: () -> Long = { 0 }) {
    val slots = MutableList(if (isSd) 16 else 3) { NOTHING }
    var shared = List(3) { EMPTY }
    var open = 0
    var isPlaying = false
    var isUnsaved = false
    var isHeld = false
    var isDenied = false
    var isCardIn = isSd
    var version = 1

    /** LOOM-8 saves a project again as it opens it, in its own format. */
    var tidies = false

    /** What is answered instead, by operation. */
    val refuses = HashMap<ProjOp, Int>()

    /** The slots that were replaced while open. */
    val loaded = mutableListOf<Int>()

    /** Every request it got whole, in order. */
    val asked = mutableListOf<ProjOp>()

    /** What happens on it between a BEGIN and its END. */
    var beforeEnd: () -> Unit = {}

    private class Session(val id: Int, val slot: Int, val old: Long, val sums: List<PartSum>) {
        val image = ByteArray(sums.sumOf { it.length })
        var at = 0
        var seen = 0L
    }

    private class Ended(val id: Int, val answer: ByteArray)

    private var ids = 0
    private var session: Session? = null
    private var last: Ended? = null

    /** SAVE on the FM-1 itself. */
    fun save(slot: Int, parts: List<ByteArray>) {
        slots[slot] = if (isSd) parts.take(7).let { listOf(stored(it[0], slot, isSaved = true)) + it.drop(1) } + parts[7] else parts
    }

    fun restart() {
        ids = 0
        session = null
        last = null
    }

    fun take(message: ByteArray): ByteArray? {
        if (!ProjFrame.isOne(message)) return null
        val frame = ProjFrame.of(message)
            ?: return answer(message[5].toInt() and 63, message.getOrElse(6) { 0 }.toInt() and 127, no(ProjCode.FRAME))
        val a = frame.body
        val op = ProjOp.entries.getOrNull(frame.op) ?: return answer(frame.op, frame.tag, no(ProjCode.ARG))
        val lengths = mapOf(ProjOp.HELLO to 0, ProjOp.STAT to 1, ProjOp.GET to 6, ProjOp.BEGIN to 62, ProjOp.END to 2, ProjOp.DROP to 1)
        if (a.size != (lengths[op] ?: a.size)) return answer(frame.op, frame.tag, no(ProjCode.FRAME))
        asked += op
        refuses[op]?.let { return answer(frame.op, frame.tag, byteArrayOf(it.toByte()) + if (it in 4..5) septets(0, 3) else EMPTY) }
        return answer(
            frame.op,
            frame.tag,
            when (op) {
                ProjOp.HELLO -> hello()
                ProjOp.STAT -> stat(a[0].toInt())
                ProjOp.GET -> get(a[0].toInt(), a[1].toInt(), a.septets(2, 2).toInt(), a.septets(4, 2).toInt())
                ProjOp.BEGIN -> begin(a)
                ProjOp.DATA -> data(a)
                ProjOp.END -> end(a[0].toInt(), a[1].toInt() and 1 != 0)
                ProjOp.DROP -> ok().also { if (session?.id == a[0].toInt()) session = null }
            },
        )
    }

    private fun answer(op: Int, tag: Int, body: ByteArray) = ProjFrame(op or 0x40, tag, body).toSysEx()
    private fun ok() = byteArrayOf(0)
    private fun no(code: ProjCode) = byteArrayOf(code.ordinal.toByte())

    private fun hello(): ByteArray {
        val flags = (if (isPlaying) 1 else 0) or (if (isSd && isCardIn) 2 else 0) or (if (isDenied) 0 else 4) or (if (isHeld) 8 else 0)
        val said = byteArrayOf(0, version.toByte(), if (isSd) 1 else 0, slots.size.toByte(), open.toByte(), flags.toByte()) +
            septets(192, 2) + byteArrayOf(8, 10, NEWEST)
        return if (version > 1) said + byteArrayOf(1, 2, 3) else said
    }

    /** Null: on a card that is out. */
    private fun partsOf(slot: Int): List<ByteArray>? = when {
        slot == Proj.SHARED -> shared + List(5) { EMPTY }
        !isSd || isCardIn -> slots[slot]
        slot == open -> slots[slot].take(7) + EMPTY
        else -> null
    }

    private fun stat(slot: Int): ByteArray {
        if (slot !in slots.indices && slot != Proj.SHARED) return no(ProjCode.ARG)
        val parts = partsOf(slot)
        val isProject = slot != Proj.SHARED && parts?.get(0)?.isNotEmpty() == true
        val flags = (if (isProject) 1 else 0) or (if (slot == open) 2 else 0) or (if (slot == open && isUnsaved) 4 else 0) or
            (if (parts == null) 8 else 0)
        val head = if (isProject) {
            byteArrayOf(parts[0][4]) + septets(parts[0].u8(20) + 256L * parts[0].u8(21), 2) + parts[0][40] + septets(projectMark(parts), 5)
        } else {
            ByteArray(9)
        }
        return byteArrayOf(0, slot.toByte(), flags.toByte()) + head +
            (parts ?: NOTHING).map { PartSum.of(it).toWire() }.reduce(ByteArray::plus)
    }

    private fun get(slot: Int, part: Int, at: Int, n: Int): ByteArray {
        if ((slot !in slots.indices && slot != Proj.SHARED) || part > 7) return no(ProjCode.ARG)
        val bytes = (partsOf(slot) ?: return no(ProjCode.CARD))[part]
        if (n !in 1..192 || at + n > bytes.size) return no(if (bytes.isEmpty()) ProjCode.NONE else ProjCode.ARG)
        return ok() + packed(bytes.copyOfRange(at, at + n))
    }

    private fun begin(a: ByteArray): ByteArray {
        val slot = a[0].toInt()
        val old = a.septets(1, 5)
        val sums = List(8) { PartSum(a.septets(6 + 7 * it, 2).toInt(), a.septets(8 + 7 * it, 5)) }
        val n = sums.map { it.length }
        if (slot !in slots.indices || sums.any { it.length == 0 && it.crc != 0L } || n.take(7).any { it > MOST } || (!isSd && n[7] > 0)) {
            return no(ProjCode.ARG)
        }
        session?.let {
            if (it.slot == slot && it.old == old && it.sums == sums) {
                it.seen = nowMs()
                return byteArrayOf(0, it.id.toByte()) + septets(it.at.toLong(), 3)
            }
        }
        val isNone = n.all { it == 0 }
        when {
            isDenied -> return no(ProjCode.DENIED)
            !isNone && (n[0] < 71 || n[1] < 16 || (2..6).any { n[it] > 0 && n[it - 1] == 0 }) -> return no(ProjCode.BAD)
            session?.let { nowMs() - it.seen < 3_000 } == true || isHeld -> return no(ProjCode.BUSY)
            isPlaying -> return no(ProjCode.PLAYING)
            isSd && !isCardIn -> return no(ProjCode.CARD)
            isNone && slot == open -> return no(ProjCode.ARG)
            projectMark(slots[slot]) != old -> return no(ProjCode.CHANGED)
        }
        session = null
        if (!isSd && n.count { it > 0 } > SECTORS - slots.sumOf { it.count(ByteArray::isNotEmpty) }) return no(ProjCode.ROOM)
        ids = ids % 127 + 1
        session = Session(ids, slot, old, sums).also { it.seen = nowMs() }
        return byteArrayOf(0, ids.toByte()) + septets(0, 3)
    }

    private fun data(a: ByteArray): ByteArray {
        if (a.size < 6) return no(ProjCode.FRAME)
        val s = session?.takeIf { it.id == a[0].toInt() } ?: return no(ProjCode.NONE)
        s.seen = nowMs()
        val at = a.septets(1, 3).toInt()
        val bytes = unpacked(a, 4)
        if (at < s.at) return ok() + septets(s.at.toLong(), 3)
        if (at != s.at || at == s.image.size) return no(ProjCode.ORDER) + septets(s.at.toLong(), 3)
        val starts = s.sums.runningFold(0) { sum, it -> sum + it.length }
        val part = (0..7).first { at < starts[it + 1] }
        val n = minOf(192, starts[part + 1] - at)
        if (bytes.size != n || a.size - 4 != packedSize(n)) return no(ProjCode.FRAME)
        if (isPlaying) return no(ProjCode.PLAYING)
        if (isSd && !isCardIn) return no(ProjCode.CARD).also { session = null }
        if (at == 0) {
            val bad = when {
                bytes.u32(0) != 0x384D4F4CL || bytes.u32(4) < 10 -> ProjCode.BAD
                bytes.u32(4) > NEWEST -> ProjCode.FORMAT
                else -> null
            }
            if (bad != null) return no(bad).also { session = null }
        }
        if (part == 1 && at == starts[1]) {
            val packed = (1..6).sumOf { maxOf(s.sums[it].length - 4, 0) } - 12L
            if (bytes.u32(0) != 2L || bytes.u32(12) != packed) return no(ProjCode.BAD).also { session = null }
        }
        bytes.copyInto(s.image, at)
        s.at += n
        if (s.at == starts[part + 1] && crc32(s.image, starts[part], s.at) != s.sums[part].crc) {
            s.at = starts[part]
            return no(ProjCode.CRC) + septets(s.at.toLong(), 3)
        }
        return ok() + septets(s.at.toLong(), 3)
    }

    private fun end(id: Int, mayLose: Boolean): ByteArray {
        beforeEnd()
        val s = session?.takeIf { it.id == id } ?: return last?.takeIf { it.id == id }?.answer ?: no(ProjCode.NONE)
        s.seen = nowMs()
        when {
            s.at != s.image.size -> return no(ProjCode.ORDER) + septets(s.at.toLong(), 3)
            isPlaying -> return no(ProjCode.PLAYING)
            isHeld -> return no(ProjCode.BUSY)
            s.slot == open && isUnsaved && !mayLose -> return no(ProjCode.UNSAVED)
        }
        session = null
        // (one that was opened meanwhile doesn't go either)
        val answer = if (projectMark(slots[s.slot]) != s.old || (s.image.isEmpty() && s.slot == open)) {
            no(ProjCode.CHANGED)
        } else {
            commit(s)
            byteArrayOf(0, s.slot.toByte()) + septets(projectMark(slots[s.slot]), 5)
        }
        last = Ended(s.id, answer)
        return answer
    }

    private fun commit(s: Session) {
        var at = 0
        val parts = s.sums.map { sum -> s.image.copyOfRange(at, at + sum.length).also { at += sum.length } }
        slots[s.slot] = if (parts[0].isEmpty()) NOTHING else listOf(stored(parts[0], s.slot, isSaved = false)) + parts.drop(1)
        if (s.slot != open) return
        loaded += s.slot
        isUnsaved = false
        if (tidies) slots[s.slot] = listOf(slots[s.slot][0].copyOf().also { it[50] = (it[50] + 1).toByte() }) + parts.drop(1)
    }

    /** With what is this FM-1's own in the settings. */
    private fun stored(settings: ByteArray, slot: Int, isSaved: Boolean): ByteArray = settings.copyOf().also {
        if (it.isEmpty()) return it
        if (!isSaved || isSd) le32(1).copyInto(it, 36)
        if (isSd) it[32] = (it.u8(32) and 15 or (slot shl 4)).toByte()
    }

    companion object {
        val NOTHING = List(8) { EMPTY }
        const val NEWEST: Byte = 40
        private const val MOST = 3840
        private const val SECTORS = 20
    }
}

/** A line to [fm1] on a clock that only waiting moves. [wire] is what becomes of each message, either way: none, or some, later. */
internal class ProjLine(
    private val fm1: ProjFm1?,
    private val clock: ProjClock = ProjClock(),
    override val transport: ActiveFm1Transport = ActiveFm1Transport.BLUETOOTH,
    private val use: LineUse = LineUse.ALONE,
    private val wire: (ByteArray) -> List<Late> = { listOf(Late(it)) },
) : Fm1Line {
    /** A message, and how much later than any other it comes. */
    class Late(val message: ByteArray, val ms: Long = 0)

    /** Before the [cutAt]th request gets there, or with [isHeard] only its answer, the link goes. */
    var cutAt = Int.MAX_VALUE
    var isHeard = false
    var onCut: () -> Unit = {}
    var sent = 0
        private set
    private var isGone = false
    private val coming = mutableListOf<Pair<Long, ByteArray>>()

    override var asksAhead = transport == ActiveFm1Transport.BLUETOOTH
    override fun nowMs() = clock.now

    override fun send(message: ByteArray) {
        if (isGone) throw LineLostException()
        val isCut = ++sent == cutAt
        check(sent < 20_000) { "It never ends" }
        if (!isCut || isHeard) {
            for (it in wire(message)) {
                val answer = fm1?.take(it.message) ?: continue
                for (back in wire(answer)) coming += clock.now + 30 + it.ms + back.ms to back.message
            }
        }
        if (!isCut) return
        isGone = true
        coming.clear()
        onCut()
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        if (isGone) throw LineLostException()
        val first = coming.minByOrNull { it.first }
        if (first == null || first.first > clock.now + timeoutMs) {
            clock.now += timeoutMs
            return null
        }
        coming.remove(first)
        clock.now = maxOf(clock.now, first.first)
        return first.second
    }

    override fun forget() {
        coming.removeAll { it.first <= clock.now }
    }

    override suspend fun pause(ms: Long) {
        clock.now += ms
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean {
        check(use == LineUse.ALONE)
        clock.now += minOf(timeoutMs, 4_000)
        isGone = false
        return true
    }
}

internal class ProjClock(var now: Long = 1_000)

/** The projects of the vectors (0F-spec's "tiny", "sim A", "sim B"), as they were sent in them. */
internal object ProjParts {
    val tinyFrames = framesOf(ProjVectors.TINY)
    val simFrames = framesOf(ProjVectors.SIM)
    val sdFrames = framesOf(ProjVectors.SD)

    val tiny = sentIn(tinyFrames, 2)
    val simA = sentIn(simFrames, 1)
    val simB = sentIn(simFrames, 0)
    val names = sentIn(sdFrames, 4)[Proj.NAMES]

    fun framesOf(base64: String): List<ByteArray> = buildList {
        val all = Base64.decode(base64)
        var from = 0
        for (i in all.indices) {
            if (all[i] != 0xF7.toByte()) continue
            add(all.copyOfRange(from, i + 1))
            from = i + 1
        }
    }

    /** What was written to [slot], from a BEGIN that got a session to its last DATA. */
    private fun sentIn(frames: List<ByteArray>, slot: Int): List<ByteArray> {
        val said = frames.map { ProjFrame.of(it) }
        val begin = said.indices.first {
            val f = said[it]
            it % 2 == 0 && f?.op == ProjOp.BEGIN.ordinal && f.body[0].toInt() == slot && f.body.septets(6, 2) > 0 &&
                said[it + 1]!!.body[0].toInt() == 0
        }
        val image = generateSequence(begin + 2) { it + 2 }.map { said[it]!! }.takeWhile { it.op == ProjOp.DATA.ordinal }
            .map { unpacked(it.body, 4) }.reduce(ByteArray::plus)
        var at = 0
        return List(8) {
            val n = said[begin]!!.body.septets(6 + 7 * it, 2).toInt()
            image.copyOfRange(at, at + n).also { at += n }
        }
    }
}

/** The app's own way to them, to an FM-1 that has [samples]. */
internal fun newLink(samples: List<BankSample> = emptyList()) = LinkProjects { samples }

/** What a file with one project has of it, as it goes over the link. */
internal fun partsIn(file: ByteArray, isSd: Boolean = false): List<ByteArray> = oneProjectIn(file).partsFor(isSd)

/** Each part's length and sum, without what an FM-1 writes into a project that it stores. */
internal fun bodyOf(parts: List<ByteArray>): List<PartSum> = parts.mapIndexed { i, part ->
    val own = if (i > 0 || part.size < 42) part else part.copyOf().also {
        it.fill(0, 36, 40)
        it[32] = (it[32].toInt() and 15).toByte()
    }
    PartSum.of(own)
}
