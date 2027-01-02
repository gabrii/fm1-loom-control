package com.gabrii.spool8.samples

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.Mishap
import com.gabrii.spool8.Simulator
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.chance
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import java.io.File
import kotlin.random.Random
import kotlin.test.Test

/**
 * The samples' code against LOOM-8's own, for this computer:
 *
 *   tests/host/app_samples.sh && node tests/host/app_samples.mjs
 *   APP_SAMPLES=$PWD/app/build/host clients/android/gradlew -p clients/android :shared:testAndroidHostTest --tests '*OnFirmware*'
 */
class SamplesOnFirmwareTest {
    private val builds get() = Simulator.file("APP_SAMPLES")
    private val banks get() = File(builds, "app_samples_banks").listFiles()!!.sorted().associate { it.name to it.readBytes() }

    private fun simulator(name: String = "app_samples") = Simulator(File(builds, name)).also { assertEquals("ready", it.line()) }

    private fun Simulator.toLine() = FlakyLine { m ->
        val answer = ask("sx " + m.toHexString())
        if (answer == "-") emptyList() else listOf(answer.hexToByteArray())
    }

    private fun Simulator.assertHolds(what: String, image: ByteArray) {
        val flash = ask("image").hexToByteArray()
        val used = 64 + 40 * image[6]
        assertArrayEquals(image.copyOf(used), flash.copyOf(used))
        assertArrayEquals(image.copyOfRange(2048, image.size), flash.copyOfRange(2048, image.size))
        assertEquals(what, image[6].toString(), ask("restart"))
    }

    @Test
    fun projectsOfEveryFormat() {
        val bank = Fm1SampleBank()
        val random = Random(8)
        simulator().use { standard ->
            simulator("app_samples_sd").use { sd ->
                atOnce { bank.write(standard.toLine(), banks.getValue("tables.bin")) {} }
                var played = 0
                var refused = 0
                for (format in 10..40) for (seed in 1..60) {
                    val stored = sd.ask("make ${format * 1000 + seed} $format ${if (seed % 2 == 0) 96 else 5}")
                    val parts = stored.split(',').map { it.hexToByteArray() }.toMutableList()
                    // (one in three not as it was stored)
                    if (seed % 3 == 0) {
                        val k = random.nextInt(parts.size)
                        val at = random.nextInt(parts[k].size)
                        if (random.nextBoolean()) parts[k] = parts[k].copyOf(at)
                        else parts[k] = parts[k].copyOf().also { it[at] = random.nextInt().toByte() }
                    }
                    val asked = "project " + parts.joinToString(",") { it.toHexString() }
                    val onSd = sd.ask(asked)
                    val onStandard = standard.ask(asked)
                    val ours = StoredProject.of(parts)?.sounds(withIdle = true)?.asBits()
                    val what = "format $format, seed $seed"
                    if (onSd == "no") {
                        refused++
                        assertEquals(what, null, ours)
                    } else {
                        played++
                        assertEquals(what, onSd.substringBeforeLast(' '), ours?.substringBeforeLast(' '))
                        assertEquals(what, onStandard.substringAfterLast(' '), ours?.substringAfterLast(' '))
                    }
                }
                println("$played projects play what the firmware says, $refused are none to it")
            }
        }
    }

    @Test
    fun projectsAsTheBackupPageHasThem() {
        var byLocks = 0
        File(builds, "app_samples_page.txt").readLines().forEachIndexed { i, line ->
            val (stored, page) = line.split(' ')
            val parts = stored.split(',').map { it.hexToByteArray() }
            // (the page reads the knobs, not the patterns)
            val knobs = ProjectSounds.of(parts.take(1))!!.samples
            assertEquals("project $i", page, knobs.sorted().joinToString(",") { "${it - 1}" })
            val all = ProjectSounds.of(parts)!!.samples
            assertTrue("project $i", all.containsAll(knobs))
            if (all != knobs) byLocks++
        }
        println("$byLocks projects play samples that only their steps pick: the page doesn't name those")
    }

    @Test
    fun banksThereAndBack() {
        val bank = Fm1SampleBank()
        simulator().use { fm1 ->
            for ((round, name) in (banks.keys.toList() + banks.keys).withIndex()) {
                val image = banks.getValue(name)
                val line = fm1.toLine()
                val random = Random(round)
                if (round >= banks.size) {
                    line.mishap = chance(random, 60, Mishap.REQUEST_LOST, Mishap.ANSWER_LOST, Mishap.ANSWERED_TWICE, Mishap.LATE, Mishap.ECHO)
                }
                atOnce { bank.write(line, image) {} }
                println("$name: ${line.sent.size} messages to write it")
                fm1.assertHolds(name, image)
                line.sent.clear()
                val back = atOnce { bank.read(line) {} }
                println("$name: ${line.sent.size} to read it")
                assertArrayEquals(image.copyOfRange(2048, image.size), back.copyOfRange(2048, back.size))
                assertEquals(bank.namesIn(image), bank.namesIn(back))
            }
        }
    }

    @Test
    fun aPacketLostInAPageIsFoundAtTheEnd() {
        val image = banks.getValue("mixed.bin")
        for (at in listOf(5, 40, 150)) simulator().use { fm1 ->
            val line = fm1.toLine()
            line.mishap = { n, _ -> if (n == at) Mishap.CUT_SHORT else Mishap.NONE }
            atOnce { Fm1SampleBank().write(line, image) {} }
            fm1.assertHolds("packet of $at", image)
        }
    }

    @Test
    fun cutOffAnywhere() {
        val old = banks.getValue("one.bin")
        val new = banks.getValue("tables.bin")
        val bank = Fm1SampleBank()
        simulator().use { fm1 ->
            atOnce { bank.write(fm1.toLine(), old) {} }
            val all = fm1.toLine().also { atOnce { bank.write(it, new) {} } }.sent.size
            val counts = mutableMapOf<String, Int>()
            for (step in 0 until all) {
                atOnce { bank.write(fm1.toLine(), old) {} }
                val line = fm1.toLine()
                line.mishap = { n, _ -> if (n == step) Mishap.UNPLUGGED else Mishap.NONE }
                val failure = runCatching { atOnce { bank.write(line, new) {} } }.exceptionOrNull()
                assertTrue("step $step", failure != null)
                val count = fm1.ask("restart")
                counts[count] = (counts[count] ?: 0) + 1
                when (count) {
                    "0" -> assertTrue("step $step", (failure as? SamplesException)?.isBankEmpty == true)
                    "1" -> fm1.assertHolds("step $step", old)
                    else -> fm1.assertHolds("step $step", new)
                }
            }
            println("cut off at each of $all messages, the entries after a restart: $counts")
        }
    }

    @Test
    fun theFirmwareTakesWhatIsTaken() {
        val random = Random(3)
        val image = banks.getValue("mixed.bin")
        var taken = 0
        var not = 0
        simulator().use { fm1 ->
            val line = fm1.toLine()
            atOnce { Fm1SampleBank().write(line, image) {} }
            val end = image.size
            val offsets = listOf(0, 2047, 2048, 2049, 0x1AFFC, 0x1B000, 0x31FFC, end - 4, end - 1, end, end + 1, -1)
            repeat(3000) {
                // (the same sound, another header: what END and the scan after it make of it)
                val other = image.copyOf()
                repeat(1 + random.nextInt(2)) {
                    val entry = 64 + 40 * random.nextInt(other[6].toInt())
                    when (random.nextInt(7)) {
                        0, 1 -> le32(offsets.random(random).toLong() and 0xFFFFFFFF).copyInto(other, entry + listOf(12, 16).random(random))
                        2 -> le32(listOf(0, 1, 128, 255, 256, 4096, 4224, 30000, 60000, 300000, -1).random(random).toLong() and 0xFFFFFFFF).copyInto(other, entry + 20)
                        3 -> le32(random.nextInt(40000).toLong()).copyInto(other, entry + listOf(24, 28).random(random))
                        4 -> other[entry + 32] = random.nextInt().toByte()
                        5 -> other[entry + 33] = random.nextInt(4).toByte()
                        6 -> le32(random.nextInt(60000).toLong()).copyInto(other, entry + 36, 0, 2)
                    }
                }
                val ours = BankHeader.of(other)!!.isPlayable()
                val theirs = sendRaw(fm1, other)
                if (theirs == 0) taken++ else not++
                assertEquals("$it: ${other.copyOfRange(64, 64 + 40 * other[6]).toHexString()}", theirs == 0, ours)
            }
        }
        println("$taken headers taken, $not not")
    }

    /** A header over the bank that is there, in the state BEGIN and the writes leave. The end's answer. */
    private fun sendRaw(fm1: Simulator, image: ByteArray): Int {
        fun ask(command: Int, args: ByteArray) =
            fm1.ask("sx " + (byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, command.toByte()) + args + 0xF7.toByte()).toHexString()).hexToByteArray()
        fun packed(b: ByteArray) = b.toList().chunked(7).flatMap { run ->
            listOf(run.foldIndexed(0) { i, t, v -> t or ((v.toInt() shr 7 and 1) shl i) }.toByte()) + run.map { (it.toInt() and 0x7F).toByte() }
        }.toByteArray()
        ask(11, byteArrayOf(0))
        // (the header's sector was erased, with the first sounds in it)
        for (at in 2048 until minOf(4096, image.size) step 256) {
            ask(12, byteArrayOf(0, (at and 127).toByte(), (at shr 7 and 127).toByte(), (at shr 14).toByte()) + packed(image.copyOfRange(at, at + 256)))
        }
        for (part in 0 until 6) ask(16, byteArrayOf(0, part.toByte()) + packed(image.copyOfRange(part * 320, minOf((part + 1) * 320, 2048))))
        return ask(13, byteArrayOf(0)).let { it[it.size - 2].toInt() }
    }

    /** A bank from a real FM-1, read where it is: OWN_BANK. Says how many samples it has, and nothing else of it. */
    @Test
    fun aRealBank() {
        val image = Simulator.file("OWN_BANK").readBytes()
        val bank = Fm1SampleBank()
        val names = bank.namesIn(image)
        println("${names.size} entries: ${names.count { it.place != null }} samples, ${names.count { it.wavetable != null }} wavetables")
        simulator().use { fm1 ->
            atOnce { bank.write(fm1.toLine(), image) {} }
            fm1.assertHolds("it", image)
            assertEquals(crc32(image, 2048), crc32(atOnce { bank.read(fm1.toLine()) {} }, 2048))
        }
    }
}
