package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.backup.BackupVectors
import com.gabrii.spool8.backup.FakeBank
import com.gabrii.spool8.backup.FakeCard
import com.gabrii.spool8.backup.FakeFm1
import com.gabrii.spool8.backup.FakeLine
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.now
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.u8
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Projects one by one over the backup protocol. The files are the website's own (tests/host/app_backup.sh). */
class UsbProjectsTest {
    private val standard = Loom8File.of(vector("standard"))
    private val sd = Loom8File.of(vector("sd"))
    private val bank = FakeBank(standard.section(Loom8File.BANK)!!)

    private fun table(record: Int, vararg paths: String): ByteArray =
        paths.map { it.encodeToByteArray().copyOf(record) }.reduce(ByteArray::plus)

    /** What slot 2 plays, as the vectors were made with. */
    private val card = FakeCard(
        "/FM1/FM-1_16/TAB/PROJ2" to table(256, "", "/samples/a.wav", "/samples/gone.wav"),
        "/FM1/FM-1_16/INST/PROJ2" to table(232, "/samples/keys/keys.sfz"),
        "/samples/a.wav" to ByteArray(1),
        "/samples/keys/keys.sfz" to ByteArray(1),
    )
    private val projects = UsbProjects(bank, card)
    private var asked = 0

    private fun list(fm1: FakeFm1) = now { projects.list(FakeLine(fm1)) }
    private fun read(fm1: FakeFm1, slot: Int) = now { projects.read(FakeLine(fm1), slot) {} }
    private fun write(fm1: FakeFm1, slot: Int, file: ByteArray, line: FakeLine = FakeLine(fm1)) =
        now { projects.write(line, slot, file, { asked++ }) {} }

    private fun failure(work: () -> Unit): String = assertFailsWith<ProjectException> { work() }.message!!

    @Test
    fun theProjectsOfAStandardEdition() {
        val all = list(FakeFm1(standard.image))
        assertEquals(listOf(0, 1, 2), all.map { it.slot })
        assertNull(all[1].project)
        val first = all[0].project!!
        assertEquals(91f, first.bpm)
        assertEquals(1, first.scenes)
        assertEquals(listOf("piano", "a.b-c d"), first.samples)
        assertEquals(standard.project(0)!!.checksum, first.checksum)
        assertEquals(122.5f, all[2].project!!.bpm)
        assertEquals(1, bank.namesAsked)
    }

    @Test
    fun theSamplesAreNotAskedForWhenNothingPlaysThem() {
        val fm1 = FakeFm1(Loom8File.of(sd.imageOf(0)).let { alone -> Loom8File.imageOf(alone.parts.map { it.data }) })
        assertEquals(listOf(101f, null, null), list(fm1).map { it.project?.bpm })
        assertEquals(0, bank.namesAsked)
    }

    @Test
    fun theProjectsOfAnSdEdition() {
        val all = list(FakeFm1(sd.image, FakeFm1.SD_CARD))
        assertEquals(listOf(101f, 102f, null), all.map { it.project?.bpm })
        assertEquals(emptyList<String>(), all[0].project!!.samples)
        assertEquals(listOf("/samples/a.wav", "/samples/gone.wav", "/samples/keys/keys.sfz"), all[1].project!!.samples)
    }

    @Test
    fun aProjectOutOfReachIsNotListedAsEmpty() {
        val all = list(FakeFm1(Loom8File.of(vector("noCard")).image, FakeFm1.SD_CARD))
        assertEquals(listOf(1), all.filter { it.project != null }.map { it.slot })
        assertTrue("slot 1 is on the card", all.none { it.slot == 0 })
    }

    @Test
    fun oneIsReadAsThePageSavesIt() {
        assertArrayEquals(vector("one"), read(FakeFm1(standard.image), 0))
        assertArrayEquals(vector("oneSd"), read(FakeFm1(sd.image, FakeFm1.SD_CARD), 1))
    }

    @Test
    fun whatCannotBeReadIsSaid() {
        assertEquals("Project 2 is empty, so there is nothing to save.", failure { read(FakeFm1(standard.image), 1) })
        assertEquals(
            "Project 1 is empty or out of reach, so there is nothing to save.",
            failure { read(FakeFm1(Loom8File.of(vector("noCard")).image, FakeFm1.SD_CARD), 0) },
        )
        assertEquals("This SPOOL-8 can only save and load projects 1 to 3 from here.", failure { read(FakeFm1(sd.image), 3) })
        card.breaksWith = IllegalStateException("There's no card in the FM-1.")
        assertEquals("There's no card in the FM-1.", failure { read(FakeFm1(sd.image, FakeFm1.SD_CARD), 1) })
        assertEquals("SPOOL-8 stopped sending. Try again.", failure { read(FakeFm1(standard.image).apply { lost = (5..200).toSet() }, 0) })
    }

    @Test
    fun oneIsWrittenInAnySlotAndTheRestStays() {
        for (slot in 0..2) {
            val fm1 = FakeFm1(standard.image)
            assertNull(write(fm1, slot, vector("one")))
            val now = Loom8File.of(fm1.image)
            assertEquals(standard.project(0)!!.checksum, now.project(slot)!!.checksum)
            val own = 1 + 7 * slot until 8 + 7 * slot
            for (i in (0 until 24) - own) assertArrayEquals(standard.parts[i].data, now.parts[i].data)
        }
        assertEquals(3, asked)
    }

    @Test
    fun samplesThatAreNotThereAreNamed() {
        bank.image = FakeBank.imageOf(2048)
        val said = write(FakeFm1(standard.image), 1, vector("one"))
        assertEquals(
            "It plays samples that aren't in the same place on this FM-1: piano and a.b-c d. " +
                "Choose them again on its tracks, or add them on the samples page first.",
            said,
        )
        assertNull("one that plays none", write(FakeFm1(standard.image), 1, sd.imageOf(0)))
    }

    @Test
    fun anSdEditionsTablesGoWithIt() {
        val fm1 = FakeFm1(sd.image, FakeFm1.SD_CARD)
        val said = write(fm1, 0, vector("oneSd"))
        assertEquals("Turn the FM-1 off and on to load its samples. These aren't on the card: gone.wav.", said)
        assertArrayEquals(card.files.getValue("/FM1/FM-1_16/TAB/PROJ2"), card.files.getValue("/FM1/FM-1_16/TAB/PROJ1"))
        assertArrayEquals(card.files.getValue("/FM1/FM-1_16/INST/PROJ2"), card.files.getValue("/FM1/FM-1_16/INST/PROJ1"))
        // (slot 1 takes no project that says it's another slot's)
        assertEquals(0, Loom8File.of(fm1.image).project(0)!!.parts[0].u8(32))
        assertEquals(102f, Loom8File.of(fm1.image).project(0)!!.bpm)
    }

    @Test
    fun aProjectOfTheOtherEditionSaysWhatItLacks() {
        val toSd = write(FakeFm1(sd.image, FakeFm1.SD_CARD), 2, vector("one"))
        assertEquals("Its samples aren't in the file. If its tracks play the wrong ones, choose them again.", toSd)
        val toStandard = write(FakeFm1(standard.image), 1, vector("oneSd"))
        assertEquals("It comes from SPOOL-8 SD, whose samples are files on its card. Choose samples for its tracks again.", toStandard)
    }

    @Test
    fun whatIsNotWrittenLeavesWhatWasThere() {
        val one = vector("one")
        for ((setUp, said) in listOf<Pair<FakeFm1.() -> Unit, String>>(
            { f: FakeFm1 -> f.answer = 11 } to "Not restored. HOME was pressed on the FM-1. Nothing changed.",
            { f: FakeFm1 -> f.answer = 13 } to "Not restored. Nobody answered on the FM-1 within a minute. Nothing changed. Try again, then press SEL on the FM-1.",
            { f: FakeFm1 -> f.isPlaying = true } to "STOP FIRST. SPOOL-8 is playing. Press PLAY on the FM-1 to stop it, then try again. Nothing changed.",
            { f: FakeFm1 -> f.isOld = true } to "Not restored. This SPOOL-8 can't take a backup that leaves parts out. Update it on the Install page, then restore again. Nothing changed.",
        )) {
            val fm1 = FakeFm1(standard.image).apply(setUp)
            assertEquals(said, failure { write(fm1, 2, one) })
            assertArrayEquals(standard.image, fm1.image)
        }
    }

    @Test
    fun theCableOutAtEveryStepLeavesTheOldProjectOrTheNewOne() {
        val whole = FakeFm1(standard.image).also { write(it, 2, vector("one")) }
        val steps = whole.said.size + 2
        for (k in 0 until steps) {
            val fm1 = FakeFm1(standard.image)
            val said = failure { write(fm1, 2, vector("one"), FakeLine(fm1).apply { outAfter = k }) }
            assertTrue("after $k: $said", said.startsWith("The FM-1 was disconnected."))
            assertTrue("after $k", fm1.image.contentEquals(standard.image) || fm1.image.contentEquals(whole.image))
            if (k < steps - 1) assertArrayEquals(standard.image, fm1.image)
        }
    }

    @Test
    fun theCardGoneAfterTheWriteIsSaid() {
        card.breaksWith = LineLostException()
        val fm1 = FakeFm1(sd.image, FakeFm1.SD_CARD)
        assertEquals(
            "Project 1 is on the FM-1, but its samples couldn't be looked up: The FM-1 was disconnected. Try again.",
            failure { write(fm1, 0, vector("oneSd")) },
        )
        assertEquals(102f, Loom8File.of(fm1.image).project(0)!!.bpm)
    }

    @Test
    fun onlyAFileOfOneProjectIsWritten() {
        val fm1 = FakeFm1(standard.image)
        assertEquals("There is no project in this file.", failure { write(fm1, 0, vector("format19")) })
        assertEquals("There is more than one project in this file.", failure { write(fm1, 0, vector("standard")) })
        assertEquals("This file is too short to be a SPOOL-8 backup.", failure { write(fm1, 0, ByteArray(3)) })
        assertEquals("This SPOOL-8 can only save and load projects 1 to 3 from here.", failure { write(fm1, 3, vector("one")) })
        assertEquals(0, fm1.heard.size)
        assertEquals(BackupVectors.files.getValue("format38").isNotEmpty(), true)
        assertNull("nor is its samples' place known", write(fm1, 1, vector("format38")))
        assertEquals(121f, Loom8File.of(fm1.image).project(1)!!.bpm)
    }
}
