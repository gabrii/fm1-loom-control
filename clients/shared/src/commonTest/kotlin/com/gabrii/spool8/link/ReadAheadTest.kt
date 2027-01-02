package com.gabrii.spool8.link

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.projects.LinkBackup
import com.gabrii.spool8.projects.ProjFm1
import com.gabrii.spool8.projects.ProjFrame
import com.gabrii.spool8.projects.ProjParts
import com.gabrii.spool8.projects.bodyOf
import com.gabrii.spool8.samples.FakeBank
import com.gabrii.spool8.samples.Fm1SampleBank
import com.gabrii.spool8.samples.SampleVectors
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** A line to [fm1] whose clock only waiting moves. [ways]: how long after the nth message went out its answer comes, each time it does. */
private class AheadLine(private val fm1: (ByteArray) -> ByteArray?, private val ways: (n: Int) -> List<Long> = { listOf(100) }) : Fm1Line {
    private var now = 0L
    private val coming = mutableListOf<Pair<Long, ByteArray>>()
    private val waiting = ArrayDeque<Pair<Long, ByteArray>>()

    /** How long the nth one waits here before it goes. */
    var held: (n: Int) -> Long = { 0 }
    val outAt = mutableListOf<Long>()

    /** Those that were on their way at once, at most. */
    var most = 0
        private set

    override val transport get() = ActiveFm1Transport.BLUETOOTH
    override var asksAhead = true
    override val isSent: Boolean get() = waiting.isEmpty()
    override fun nowMs() = now

    override fun send(message: ByteArray) {
        waiting += now + held(outAt.size + waiting.size) to message
        pass()
    }

    private fun pass() {
        while (waiting.isNotEmpty() && waiting.first().first <= now) {
            val (at, message) = waiting.removeFirst()
            val n = outAt.size
            outAt += at
            val answer = fm1(message) ?: continue
            ways(n).forEach { coming += at + it to answer }
            most = maxOf(most, coming.map { it.second }.distinct().size)
        }
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        val end = now + timeoutMs
        while (true) {
            val first = coming.minByOrNull { it.first }?.takeIf { it.first <= end }
            val out = waiting.firstOrNull()?.takeIf { it.first <= end }
            if (out != null && (first == null || out.first < first.first)) {
                now = maxOf(now, out.first)
                pass()
                continue
            }
            now = maxOf(now, first?.first ?: end)
            return first?.let { coming.remove(it).let { _ -> it.second } }
        }
    }

    override fun forget() {
        coming.removeAll { it.first <= now }
    }

    override suspend fun pause(ms: Long) {
        now += ms
    }

    override suspend fun awaitRestart(timeoutMs: Long) = false
}

/** Two questions on their way at once. */
class ReadAheadTest {
    /** [count] pieces of one byte, each answered with its number and ten times that. [no] is refused. */
    private fun AheadLine.read(count: Int): Pair<Int, List<Int>> {
        val kept = mutableListOf<Int>()
        val came = atOnce {
            readAhead(
                count,
                request = { byteArrayOf(it.toByte()) },
                answer = { m, i -> if (m[0].toInt() != i) null else if (m.size == 1) REFUSED else byteArrayOf(m[1]) },
            ) { i, bytes ->
                assertEquals(kept.size, i)
                kept.add(bytes.single().toInt())
            }
        }
        return came to kept
    }

    private fun times10(no: Int = -1): (ByteArray) -> ByteArray? = { if (it[0].toInt() == no) it else byteArrayOf(it[0], (it[0] * 10).toByte()) }

    @Test
    fun theyComeInHalfTheTimeAndInOrder() {
        val line = AheadLine(times10())
        assertEquals(12 to List(12) { it * 10 }, line.read(12))
        assertEquals(2, line.most)
        assertTrue("${line.nowMs()} ms", line.nowMs() < 12 * 100 * 2 / 3)
        assertEquals(0, AheadLine(times10()).apply { asksAhead = false }.also { assertEquals(0 to emptyList<Int>(), it.read(12)) }.outAt.size)
    }

    /** An answer says itself which question it's for. */
    @Test
    fun swappedOnesAndThoseThatComeTwiceAreKnown() {
        val swapped = AheadLine(times10()) { listOf(if (it % 2 == 1) 150L else 60L) }
        assertEquals(12 to List(12) { it * 10 }, swapped.read(12))
        val twice = AheadLine(times10()) { listOf(100L, 101L, 190L) }
        assertEquals(12 to List(12) { it * 10 }, twice.read(12))
        assertTrue("one by one, and nothing was lost", swapped.asksAhead && twice.asksAhead)
    }

    /** What was there before it is kept, and the same work never does it again. */
    @Test
    fun afterTheFirstOneLostItStops() {
        for (lost in 0 until 12) {
            val line = AheadLine(times10()) { if (it == lost) emptyList() else listOf(100) }
            assertEquals(lost to List(lost) { it * 10 }, line.read(12))
            assertEquals("lost $lost", false, line.asksAhead)
            val sent = line.outAt.size
            assertEquals(0 to emptyList<Int>(), line.read(12))
            assertEquals(sent, line.outAt.size)
        }
    }

    @Test
    fun aNoIsForWhoeverAsksOneByOne() {
        val line = AheadLine(times10(no = 5))
        assertEquals(5 to List(5) { it * 10 }, line.read(12))
        assertEquals(true, line.asksAhead)
    }

    /** What waits here for others to go isn't on its way yet: 40 ms from then, or more where the link is slow. */
    @Test
    fun noTwoGoInTheSameTurn() {
        val line = AheadLine(times10()).apply { held = { it * 7L % 50 } }
        line.read(20)
        assertTrue("${line.outAt}", line.outAt.zipWithNext { a, b -> b - a }.min() >= 40)
        val fast = AheadLine(times10()) { listOf(60) }
        fast.read(20)
        assertTrue("${fast.outAt}", fast.outAt.zipWithNext { a, b -> b - a }.min() >= 40)
        val slow = AheadLine(times10()) { listOf(200) }
        slow.read(20)
        assertTrue("${slow.outAt}", slow.outAt.zipWithNext { a, b -> b - a }.min() >= 80)
    }

    /** A whole backup: the projects say which request they answer, and the samples their place. */
    @Test
    fun aBackupIsTheSameWhateverBecomesOfItsAnswers() {
        val ways = listOf<(Int) -> List<Long>>(
            { listOf(100) },
            { listOf(if (it % 2 == 1) 150 else 60) },
            { listOf(100, 101, 190) },
            { if (it == 25) emptyList() else listOf(100) },
            { if (it == 90) emptyList() else listOf(100) },
            { if (it % 31 == 30) emptyList() else listOf(if (it % 3 == 1) 170 else 60, 180) },
        )
        for ((k, way) in ways.withIndex()) {
            val fm1 = ProjFm1(isSd = false).apply {
                save(0, ProjParts.simA)
                save(2, ProjParts.simB)
            }
            val bank = FakeBank(SampleVectors.bank)
            val line = AheadLine({ if (ProjFrame.isOne(it)) fm1.take(it) else bank.answer(it).singleOrNull() }, way)
            val steps = mutableListOf<Float>()
            val file = Loom8File.of(atOnce { LinkBackup.save(line, Fm1SampleBank(), steps::add) }.file)
            assertEquals("way $k", listOf(ProjParts.simA, ProjParts.simB).map { bodyOf(it).take(7) }, file.projects.map { bodyOf(it.parts) })
            assertContentEquals(SampleVectors.bank, file.section(Loom8File.BANK), "way $k")
            assertEquals("way $k", steps.sorted(), steps.toList())
            assertEquals("way $k", k < 3, line.asksAhead)
        }
    }

    /** Whichever gets lost: it is asked for again, with the one that was on its way behind it, and nothing that is there already. */
    @Test
    fun whatIsThereIsNotAskedForAgain() {
        fun asked(lost: Int): Int {
            val fm1 = ProjFm1(isSd = false).apply { save(0, ProjParts.simA) }
            val line = AheadLine(fm1::take) { if (it == lost) emptyList() else listOf(100) }
            val backup = atOnce { LinkBackup.read(line) {} }
            assertEquals("lost $lost", bodyOf(ProjParts.simA).take(7), bodyOf(Loom8File.of(backup.toFile()).projects.single().parts))
            return line.outAt.size
        }
        val all = asked(lost = -1)
        for (lost in 0 until all) assertTrue("lost $lost: ${asked(lost)} of $all", asked(lost) <= all + 2)
    }
}
