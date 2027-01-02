package com.gabrii.spool8.card

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.Mishap
import com.gabrii.spool8.Simulator
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.chance
import com.gabrii.spool8.link.Fm1Frame
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * The card's files against fm1-base's own device/files.c, in its simulator. In base/, as its tests/run_tests.sh has them:
 * tools/build.py examples/sd --host with FM1B_CARD_FILES=1, and a card that tests/sd_test.c makes. Then, as
 * SamplesOnFirmwareTest says, with CARD_SIM=.../sd_host and CARD_IMAGE=.../sd_card.img.
 */
class CardFilesOnFirmwareTest {
    private val files = Fm1CardFiles()

    private fun onCard(image: File? = Simulator.file("CARD_IMAGE"), work: (FlakyLine) -> Unit) {
        val own = File.createTempFile("card", ".img")
        try {
            image?.copyTo(own, overwrite = true)
            Simulator(Simulator.file("CARD_SIM"), "FM1B_SD_IMAGE" to if (image == null) "/nowhere" else own.path).use { fm1 ->
                fun answers(): List<ByteArray> =
                    generateSequence { fm1.line() }.takeWhile { !it.startsWith("ok ") }.filter { it.startsWith("sx ") }
                        .map { it.drop(3).trim().hexToByteArray() }.toList()
                fm1.say("run 600")
                answers()
                work(FlakyLine { m ->
                    fm1.say("sx " + m.toHexString(HexFormat.UpperCase))
                    fm1.say("run 1")
                    answers()
                })
            }
        } finally {
            own.delete()
        }
    }

    @Test
    fun filesThereAndBack() = onCard { line ->
        atOnce {
            val folder = "/samples/A folder of mine/and another in it"
            files.makeFolder(line, folder)
            files.makeFolder(line, folder)
            for (n in listOf(0, 1, 120, 511, 512, 513, 70_000, 300_001)) {
                val bytes = Random(n).nextBytes(n)
                files.write(line, "$folder/Ünï $n.wav", bytes) {}
                assertEquals(n.toLong(), files.stat(line, "$folder/Ünï $n.wav")?.size)
                assertArrayEquals(bytes, files.read(line, "$folder/Ünï $n.wav") {})
                files.write(line, "$folder/Ünï $n.wav", bytes.reversedArray()) {}
                assertArrayEquals(bytes.reversedArray(), files.read(line, "$folder/Ünï $n.wav") {})
            }
            assertEquals(8, files.list(line, folder).size)
            files.rename(line, "$folder/Ünï 0.wav", "$folder/Ünï 1.wav")
            assertEquals(7, files.list(line, folder).size)
            assertEquals(0L, files.stat(line, "$folder/ünï 1.WAV")?.size)
            assertEquals(CardProblem.IN_THE_WAY, assertFailsWith<CardException> { files.remove(line, folder) }.problem)
            for (e in files.list(line, folder)) files.remove(line, "$folder/${e.name}")
            files.remove(line, folder)
            assertNull(files.stat(line, folder))
            assertEquals(emptyList<CardEntry>(), files.list(line, "/samples/A folder of mine"))
            assertEquals(CardProblem.NOT_THERE, assertFailsWith<CardException> { files.list(line, folder) }.problem)
            assertEquals(CardProblem.NOT_THERE, assertFailsWith<CardException> { files.read(line, "$folder/a") {} }.problem)
            assertEquals(CardProblem.NOT_THERE, assertFailsWith<CardException> { files.write(line, "$folder/a", ByteArray(3)) {} }.problem)
        }
    }

    @Test
    fun longNamesAndLists() = onCard { line ->
        atOnce {
            val names = List(60) { "$it " + "long ".repeat(it % 30) + "é.wav" }
            files.makeFolder(line, "/samples/many")
            for (n in names) files.write(line, "/samples/many/$n", n.encodeToByteArray()) {}
            val listed = files.list(line, "/samples/many")
            assertEquals(names.size, listed.size)
            assertEquals(names.filter { it.encodeToByteArray().size <= 119 }.toSet(), listed.map { it.name }.filter { it in names }.toSet())
            for (n in names) assertArrayEquals(n.encodeToByteArray(), files.read(line, "/samples/many/$n") {})
        }
    }

    @Test
    fun lostLateAndDoubledMessages() = onCard { line ->
        val bytes = Random(1).nextBytes(20_000)
        var times = 0
        for (seed in 1..40) {
            val random = Random(seed)
            line.lost = random::nextInt
            val happens = chance(random, 12, Mishap.REQUEST_LOST, Mishap.ANSWER_LOST, Mishap.ANSWERED_TWICE, Mishap.LATE, Mishap.ECHO)
            line.mishap = { n, m -> happens(n, m).takeIf { Fm1Frame.of(m)?.cmd != 0x71 || it == Mishap.ECHO || it == Mishap.LATE } ?: Mishap.NONE }
            for (again in 1..40) {
                times++
                val isDone = try {
                    atOnce {
                        files.makeFolder(line, "/samples/new $seed")
                        files.write(line, "/samples/new $seed/a.wav", bytes) {}
                        files.rename(line, "/samples/new $seed/a.wav", "/samples/new $seed/b.wav")
                        assertEquals(listOf("b.wav"), files.list(line, "/samples/new $seed").map { it.name })
                        assertArrayEquals(bytes, files.read(line, "/samples/new $seed/b.wav") {})
                        files.remove(line, "/samples/new $seed/b.wav")
                        true
                    }
                } catch (e: CardException) {
                    assertEquals("seed $seed: $e", CardProblem.SILENT, e.problem)
                    false
                }
                if (isDone) break
                assertTrue("seed $seed", again < 40)
            }
        }
        println("40 files' messages, begun $times times")
    }

    @Test
    fun noCard() = onCard(image = null) { line ->
        assertEquals(CardProblem.NO_CARD, assertFailsWith<CardException> { atOnce { files.list(line, "/") } }.problem)
        assertEquals(CardProblem.NO_CARD, assertFailsWith<CardException> { atOnce { files.stat(line, "/a") } }.problem)
    }
}
