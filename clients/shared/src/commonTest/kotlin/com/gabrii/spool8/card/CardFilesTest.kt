package com.gabrii.spool8.card

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.Mishap
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.chance
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.LineLostException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

class CardFilesTest {
    private val card = FakeCard()
    private val files = Fm1CardFiles()
    private val line = FlakyLine(card::answer)

    private fun read(path: String) = atOnce { files.read(line, path) {} }
    private fun write(path: String, bytes: ByteArray) = atOnce { files.write(line, path, bytes) {} }
    private fun list(folder: String) = atOnce { files.list(line, folder) }
    private fun problem(work: suspend () -> Unit) = assertFailsWith<CardException> { atOnce { work() } }.problem

    @Test
    fun foldersAndTheirFiles() {
        val names = List(40) { "a sample with a name of its own $it é.wav" }
        names.forEach { card.put("/samples/$it", ByteArray(it.length)) }
        card.folders("/samples/drums/909")
        assertEquals(names + "drums", list("/samples").map { it.name })
        assertEquals(CardEntry("drums", isFolder = true, size = 0, date = 0x5C21_6000), list("/samples/").last())
        assertEquals(listOf("samples"), list("/").map { it.name })
        assertEquals(emptyList<CardEntry>(), list("/samples/drums/909"))
        assertEquals(CardProblem.NOT_THERE, problem { files.list(line, "/nowhere") })
        assertEquals(names[0].length.toLong(), atOnce { files.stat(line, "/samples/${names[0]}") }?.size)
        assertNull(atOnce { files.stat(line, "/samples/none.wav") })
    }

    @Test
    fun filesOfEveryLength() {
        for (n in listOf(0, 1, 119, 120, 121, 511, 512, 513, 1024, 5000)) {
            val bytes = Random(n).nextBytes(n)
            val progress = mutableListOf<Float>()
            atOnce { files.write(line, "/a.bin", bytes) { progress += it } }
            assertArrayEquals(bytes, card.files["/a.bin"]!!)
            assertEquals(1f, progress.last())
            assertEquals(progress.sorted(), progress)
            progress.clear()
            assertArrayEquals(bytes, atOnce { files.read(line, "/a.bin") { progress += it } })
            assertEquals(1f, progress.last())
            assertEquals(progress.sorted(), progress)
        }
        assertEquals(setOf("/a.bin"), card.files.keys)
    }

    @Test
    fun anOlderFirmwareReadsInSmallPieces() {
        card.streams = false
        for (n in listOf(0, 1, 120, 121, 3000)) {
            card.put("/b", Random(n).nextBytes(n))
            assertArrayEquals(card.files["/b"]!!, read("/b"))
        }
        assertEquals(CardProblem.NOT_THERE, problem { files.read(line, "/c") {} })
    }

    @Test
    fun lostLateAndDoubledMessages() {
        val bytes = Random(1).nextBytes(9000)
        for (seed in 1..80) {
            val random = Random(seed)
            val card = FakeCard()
            val line = FlakyLine(card::answer)
            line.lost = random::nextInt
            // (a stat is never sent again: one that is lost is the end of it)
            val happens = chance(random, 7, Mishap.REQUEST_LOST, Mishap.ANSWER_LOST, Mishap.ANSWERED_TWICE, Mishap.LATE, Mishap.ECHO)
            line.mishap = { n, m ->
                happens(n, m).takeIf { Fm1Frame.of(m)?.cmd != 0x71 || it == Mishap.ECHO || it == Mishap.LATE } ?: Mishap.NONE
            }
            var isDone = false
            for (again in 1..40) {
                try {
                    atOnce {
                        files.makeFolder(line, "/samples/new")
                        files.write(line, "/samples/new/a.wav", bytes) {}
                        files.rename(line, "/samples/new/a.wav", "/samples/new/b.wav")
                        assertEquals(listOf("b.wav"), files.list(line, "/samples/new").map { it.name })
                        assertArrayEquals(bytes, files.read(line, "/samples/new/b.wav") {})
                        files.remove(line, "/samples/new/b.wav")
                        assertEquals(emptyList<CardEntry>(), files.list(line, "/samples/new"))
                    }
                    isDone = true
                    break
                } catch (e: CardException) {
                    // (lost twice over, or later than it waits: said so, and the next time is as good as the first)
                    assertEquals("seed $seed: $e", CardProblem.SILENT, e.problem)
                }
            }
            assertTrue("seed $seed", isDone)
        }
    }

    @Test
    fun whatIsThereStaysUntilTheNewFileIsWhole() {
        val old = ByteArray(3000) { 1 }
        val new = ByteArray(3000) { 2 }
        fun start() = FakeCard().also { it.put("/p/a.wav", old) }
        val steps = FlakyLine(start()::answer).also { atOnce { files.write(it, "/p/a.wav", new) {} } }.sent.size
        for (step in 0 until steps) {
            for (pulled in listOf(true, false)) {
                val card = start()
                var n = 0
                val line = FlakyLine { m ->
                    if (pulled && n++ == step) card.isIn = false
                    card.answer(m)
                }
                if (!pulled) line.mishap = { at, _ -> if (at == step) Mishap.UNPLUGGED else Mishap.NONE }
                val files = Fm1CardFiles()
                val failure = runCatching { atOnce { files.write(line, "/p/a.wav", new) {} } }.exceptionOrNull()
                if (pulled) assertEquals(CardProblem.NO_CARD, (failure as CardException).problem) else assertTrue(failure is LineLostException)
                val now = card.files["/p/a.wav"]!!
                assertTrue("step $step", now.contentEquals(old))
                card.isIn = true
                line.isGone = false
                n = Int.MIN_VALUE
                line.mishap = { _, _ -> Mishap.NONE }
                atOnce { files.write(line, "/p/a.wav", new) {} }
                assertArrayEquals(new, card.files["/p/a.wav"]!!)
                assertEquals(setOf("/p", "/p/a.wav"), card.files.keys)
            }
        }
    }

    @Test
    fun aReadGivenUpLeavesNothingBehind() {
        card.put("/long", Random(1).nextBytes(20_000))
        card.put("/other", Random(2).nextBytes(20_000))
        var isStopped = false
        runCatching { atOnce { files.read(line, "/long") { if (it > 0.3f) { isStopped = true; error("stop") } } } }
        assertTrue(isStopped)
        assertArrayEquals(card.files["/other"]!!, read("/other"))
    }

    @Test
    fun whatCannotBe() {
        card.put("/samples/a.wav")
        card.folders("/full/one")
        assertEquals(CardProblem.NOT_THERE, problem { files.write(line, "/nowhere/a.wav", ByteArray(3)) {} })
        assertEquals(CardProblem.IN_THE_WAY, problem { files.remove(line, "/full") })
        assertEquals(CardProblem.NOT_THERE, problem { files.remove(line, "/samples/b.wav") })
        assertEquals(CardProblem.NOT_THERE, problem { files.rename(line, "/samples/b.wav", "/samples/c.wav") })
        assertEquals(CardProblem.IN_THE_WAY, problem { files.write(line, "/full", ByteArray(3)) {} })
        assertFalse("/full.part" in card.files)
        val deep = "/" + "folder name/".repeat(19) + "a.wav"
        assertEquals(CardProblem.NOT_THERE, problem { files.write(line, deep, ByteArray(3)) {} })
        assertEquals(CardProblem.REFUSED, problem { files.write(line, "/" + "x".repeat(250), ByteArray(3)) {} })
        assertEquals(CardProblem.REFUSED, problem { files.list(line, "/" + "x".repeat(600)) })
        card.isIn = false
        assertEquals(CardProblem.NO_CARD, problem { files.list(line, "/") })
        assertEquals(CardProblem.NO_CARD, problem { files.read(line, "/samples/a.wav") {} })
    }

    @Test
    fun anFm1WithoutCardFilesIsNotWaitedForLong() {
        val silent = FlakyLine { emptyList() }
        for (work in listOf<suspend () -> Unit>({ files.stat(silent, "/a") }, { files.read(silent, "/a") {} }, { files.list(silent, "/") })) {
            val before = silent.nowMs()
            assertEquals(CardProblem.SILENT, problem { work() })
            assertTrue("${silent.nowMs() - before} ms", silent.nowMs() - before <= 9_000)
        }
    }

    @Test
    fun whoseSamplesTheCardHas() {
        assertFalse("an empty card", atOnce { files.hasSamplesInUse(line) })
        card.put("${CardPaths.LOOM}/TAB/CUR", ByteArray(32 * 256))
        assertFalse("empty tables", atOnce { files.hasSamplesInUse(line) })
        card.put("${CardPaths.LOOM}/TAB/PROJ2", ByteArray(32 * 256).also { "/samples/a.wav".encodeToByteArray().copyInto(it, 256) })
        assertTrue(atOnce { files.hasSamplesInUse(line) })
    }

    @Test
    fun tablesAsAFileHasThem() {
        val tables = CardTables(ByteArray(300) { it.toByte() }, "i".repeat(231).encodeToByteArray() + 0)
        val back = CardTables.ofSection(tables.toSection())!!
        assertArrayEquals(tables.samples, back.samples)
        assertArrayEquals(tables.instruments, back.instruments)
        assertEquals("i".repeat(231), back.instrument(1))
        assertNull(back.instrument(2))
        assertNull(CardTables.ofSection(tables.toSection().copyOf(200)))
    }
}
