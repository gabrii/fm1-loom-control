package com.gabrii.spool8.samples

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.Mishap
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.chance
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.sha256Hex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

class SampleBankTest {
    private val bank = Fm1SampleBank()
    private val image = SampleVectors.bank

    private fun BankSample.said() =
        listOf(name, place ?: 0, rate, frames, wavetable ?: 0, root ?: -1, checksum).joinToString("|")

    private fun lineTo(fm1: FakeBank) = FlakyLine(fm1::answer)
    private fun write(line: FlakyLine, image: ByteArray = this.image) = atOnce { bank.write(line, image) {} }
    private fun read(line: FlakyLine) = atOnce { bank.read(line) {} }

    /** What an FM-1 gives back of a bank: its header's rest was never written. */
    private fun assertHolds(image: ByteArray, fm1: FakeBank) {
        val used = 64 + 40 * image[6]
        assertArrayEquals(image.copyOf(used), fm1.image.copyOf(used))
        assertArrayEquals(image.copyOfRange(2048, image.size), fm1.image.copyOfRange(2048, image.size))
    }

    @Test
    fun theNamesInABackup() {
        assertEquals(SampleVectors.entries, bank.namesIn(image).map { it.said() })
        assertEquals(emptyList<BankSample>(), bank.namesIn(BankHeader.empty()))
    }

    @Test
    fun theNamesOnAnFm1() {
        val names = atOnce { bank.names(lineTo(FakeBank(image))) }
        assertEquals(SampleVectors.entries.map { it.substringBeforeLast('|') }, names.map { it.said().substringBeforeLast('|') })
        assertEquals(emptyList<BankSample>(), atOnce { bank.names(lineTo(FakeBank())) })
    }

    @Test
    fun aBankIsSentAsTheSamplesPageSendsIt() {
        val fm1 = FakeBank()
        val line = lineTo(fm1)
        val progress = mutableListOf<Float>()
        atOnce { bank.write(line, image) { progress += it } }
        assertHolds(image, fm1)
        val upload = line.sent.filter { it[4].toInt() in listOf(11, 12, 16, 13) }
        assertEquals(SampleVectors.UPLOAD, sha256Hex(upload.reduce { all, m -> all + m }))
        assertEquals(progress.sorted(), progress)
        assertEquals(1f, progress.last())
        val back = read(line)
        assertArrayEquals(fm1.image, back)
        assertEquals(SampleVectors.entries, bank.namesIn(back).map { it.said() })
    }

    @Test
    fun whatTheFm1AlreadyHasIsNotSent() {
        val fm1 = FakeBank()
        write(lineTo(fm1))
        val line = lineTo(fm1)
        write(line)
        write(line, read(line))
        assertTrue(line.sent.none { it[4].toInt() in listOf(11, 12, 13, 14, 16) })
    }

    @Test
    fun lostLateAndDoubledMessages() {
        for (seed in 1..60) {
            val random = Random(seed)
            val fm1 = FakeBank(if (random.nextBoolean()) image.copyOf(64 + 40 * image[6]) else null)
            val line = lineTo(fm1)
            line.mishap = chance(
                random, 12, Mishap.REQUEST_LOST, Mishap.ANSWER_LOST, Mishap.ANSWERED_TWICE, Mishap.LATE, Mishap.ECHO,
            )
            write(line)
            assertHolds(image, fm1)
            assertArrayEquals(fm1.image, read(line))
        }
    }

    @Test
    fun aPageThatLostAPacketIsWrittenAgain() {
        val fm1 = FakeBank()
        val line = lineTo(fm1)
        line.mishap = { n, m -> if (n == 9 && m[4].toInt() == 12) Mishap.CUT_SHORT else Mishap.NONE }
        write(line)
        assertHolds(image, fm1)
        assertEquals(2, line.sent.count { it[4].toInt() == 11 })
    }

    @Test
    fun aProjectSavedMeanwhileSpoilsTheHeader() {
        val fm1 = FakeBank()
        var ends = 0
        val line = FlakyLine { m ->
            // (the header's waiting place is the one a save uses)
            if (m[4].toInt() == 13 && ends++ == 0) {
                fm1.answer(byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 16, 0, 0, 0xF7.toByte()))
            }
            fm1.answer(m)
        }
        write(line)
        assertHolds(image, fm1)
        assertEquals(1, line.sent.count { it[4].toInt() == 11 })
        assertEquals(2, ends)
    }

    @Test
    fun cutOffAnywhereItIsTheOldBankOrNoneOrTheNewOne() {
        val old = FakeBank().also { write(lineTo(it)) }.image
        val new = image.copyOf().also { it[64] = 'D'.code.toByte() }
        val steps = FakeBank(old).let { fm1 -> lineTo(fm1).also { write(it, new) }.sent.size }
        var none = 0
        for (step in 0 until steps) {
            val fm1 = FakeBank(old)
            val line = lineTo(fm1)
            line.mishap = { n, _ -> if (n == step) Mishap.UNPLUGGED else Mishap.NONE }
            val failure = runCatching { write(line, new) }.exceptionOrNull()
            assertTrue("step $step", failure != null)
            fm1.restart()
            if (fm1.count == 0) {
                none++
                assertTrue("step $step: says so", failure is SamplesException && failure.isBankEmpty)
            } else {
                val name = fm1.image[64].toInt().toChar()
                assertTrue("step $step: $name", name == 'd' || name == 'D' && failure is SamplesException)
            }
            val again = lineTo(fm1)
            write(again, new)
            assertHolds(new, fm1)
        }
        assertTrue("$none of $steps", none > steps / 2)
    }

    @Test
    fun anFm1LeftInTheMiddleIsSaidSoAndWrittenOver() {
        val fm1 = FakeBank(image)
        val line = lineTo(fm1)
        line.mishap = { _, m -> if (m[4].toInt() == 12) Mishap.UNPLUGGED else Mishap.NONE }
        assertFailsWith<SamplesException> { write(line, image.copyOf().also { it[64] = 'x'.code.toByte() }) }
        val after = lineTo(fm1)
        assertEquals(emptyList<BankSample>(), atOnce { bank.names(after) })
        assertArrayEquals(BankHeader.empty(), read(after))
        write(after)
        assertHolds(image, fm1)
    }

    @Test
    fun nothingIsTouchedForABankItWouldNotTake() {
        val fm1 = FakeBank(image)
        val line = lineTo(fm1)
        val damaged = image.copyOf().also { it[3000] = (it[3000] + 1).toByte() }
        val tooLong = BankHeader.empty() + ByteArray(0x32000)
        le32(0x32000).copyInto(tooLong, 8)
        le32(com.gabrii.spool8.link.crc32(tooLong, 2048)).copyInto(tooLong, 12)
        for ((what, bad) in listOf(
            "a byte changed" to damaged,
            "cut short" to image.copyOf(image.size - 1),
            "not a bank" to ByteArray(5000),
            "nothing" to ByteArray(0),
            "a root past the keys" to image.copyOf().also { it[64 + 32] = -1 },
            "sound past the end" to image.copyOf().also { le32(1_000_000).copyInto(it, 64 + 20) },
            "too long" to tooLong,
        )) {
            val failure = assertFailsWith<SamplesException>(what) { write(line, bad) }
            assertFalse(what, failure.isBankEmpty)
        }
        assertEquals("The samples in this backup are damaged (a byte changed).", assertFailsWith<SamplesException> { bank.namesIn(damaged) }.message)
        assertEquals("These samples take 200 KB, more than the bank's 198 KB.", assertFailsWith<SamplesException> { write(line, tooLong) }.message)
        assertTrue(line.sent.none { it[4].toInt() == 11 })
        assertArrayEquals(image, fm1.image)
    }

    @Test
    fun aBankIsSentWithTheSizeOfTheFm1sOwn() {
        val old = image.copyOf().also { le32(0x36000).copyInto(it, 16) }
        for (sent in listOf(image, old)) {
            FakeBank().also { write(lineTo(it), sent) }.let { assertHolds(image, it) }
            FakeBank(kb = 216).also { write(lineTo(it), sent) }.let { assertHolds(old, it) }
        }
    }

    @Test
    fun anEmptyBankErases() {
        val fm1 = FakeBank(image)
        val line = lineTo(fm1)
        line.mishap = { _, m -> if (m[4].toInt() == 14) Mishap.ANSWER_LOST else Mishap.NONE }
        write(line, BankHeader.empty())
        assertEquals(0, fm1.count)
        write(line, BankHeader.empty())
        assertEquals(1, line.sent.count { it[4].toInt() == 14 })
    }

    @Test
    fun refusedForGoodItSaysThatTheSamplesAreGone() {
        val fm1 = FakeBank(image).apply { refuses[12] = 3 }
        val failure = assertFailsWith<SamplesException> { write(lineTo(fm1), image.copyOf().also { it[64] = 'x'.code.toByte() }) }
        assertEquals(
            "The FM-1 didn't take the samples (writing). It has no samples until they are written again. Check the cable and try again.",
            failure.message,
        )
        assertTrue(failure.isBankEmpty)
    }

    @Test
    fun aSilentFm1AndOtherEditions() {
        val silent = FlakyLine { emptyList() }
        assertEquals("The FM-1 stopped answering.", assertFailsWith<SamplesException> { read(silent) }.message)
        val sd = lineTo(FakeBank(name = "LOOM-8 SD DEV"))
        assertEquals("SPOOL-8 SD has its samples on the card, not in a bank.", assertFailsWith<SamplesException> { write(sd) }.message)
        assertEquals(1, sd.sent.size)
    }

    @Test
    fun aBankThatArrivesDamagedIsNotGivenBack() {
        val fm1 = FakeBank(image).apply { flash[4000] = (flash[4000] + 1).toByte() }
        assertEquals(
            "The samples from the FM-1 arrived damaged. Check the connection and try again.",
            assertFailsWith<SamplesException> { read(lineTo(fm1)) }.message,
        )
    }
}
