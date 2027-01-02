package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.backup.FakeFm1
import com.gabrii.spool8.backup.FakeLine
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.card.CardException
import com.gabrii.spool8.card.CardProblem
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.samples.BankHeader
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Projects one by one over the backup protocol. The files are the website's own (tests/host/app_backup.sh). */
class UsbProjectsTest {
    private val standard = Loom8File.of(vector("standard"))
    private val sd = Loom8File.of(vector("sd"))
    private val bank = PlainBank(standard.section(Loom8File.BANK)!!)

    private fun table(record: Int, vararg paths: String): ByteArray =
        paths.map { it.encodeToByteArray().copyOf(record) }.reduce(ByteArray::plus)

    /** What slot 2 plays, as the vectors were made with. */
    private val card = PlainCard(
        "/FM1/FM-1_16/TAB/PROJ2" to table(256, "", "/samples/a.wav", "/samples/gone.wav", "/samples/idle.wav"),
        "/FM1/FM-1_16/INST/PROJ2" to table(232, "/samples/keys/keys.sfz"),
        "/samples/a.wav" to ByteArray(1),
        "/samples/keys/keys.sfz" to ByteArray(1),
    )
    private val projects = UsbProjects(bank, card)
    private var asked = 0

    private fun list(fm1: FakeFm1) = atOnce { projects.list(FakeLine(fm1)) }
    private fun read(fm1: FakeFm1, slot: Int) = atOnce { projects.read(FakeLine(fm1), slot) {} }
    private fun checksumIn(fm1: FakeFm1, slot: Int) = list(fm1).find { it.slot == slot }?.project?.checksum ?: 0

    private fun write(
        fm1: FakeFm1,
        slot: Int,
        file: ByteArray,
        expected: Long = checksumIn(fm1, slot),
        loseChanges: Boolean = true,
        line: FakeLine = FakeLine(fm1),
    ) = atOnce { projects.write(line, slot, file, expected, loseChanges, { asked++ }) { progress += it } }

    private val progress = mutableListOf<Float>()

    private fun failure(problem: ProjectProblem, work: () -> Unit): String {
        val e = assertFailsWith<ProjectException> { work() }
        assertEquals(e.message!!, problem, e.problem)
        return e.message!!
    }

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
        assertEquals("Project 2 is empty, so there is nothing to save.", failure(ProjectProblem.OTHER) { read(FakeFm1(standard.image), 1) })
        assertEquals(
            "Project 1 is empty or out of reach, so there is nothing to save.",
            failure(ProjectProblem.OTHER) { read(FakeFm1(Loom8File.of(vector("noCard")).image, FakeFm1.SD_CARD), 0) },
        )
        assertEquals("This SPOOL-8 can only save and load projects 1 to 3 from here.", failure(ProjectProblem.OTHER) { read(FakeFm1(sd.image), 3) })
        card.breaksWith = CardException(CardProblem.NO_CARD, "There's no card in the FM-1.")
        assertEquals("There's no card in the FM-1.", failure(ProjectProblem.CARD) { read(FakeFm1(sd.image, FakeFm1.SD_CARD), 1) })
        assertEquals("SPOOL-8 stopped sending. Try again.", failure(ProjectProblem.LINK) { read(FakeFm1(standard.image).apply { lost = (5..200).toSet() }, 0) })
    }

    @Test
    fun oneIsWrittenInAnySlotAndTheRestStays() {
        for (slot in 0..2) {
            val fm1 = FakeFm1(standard.image)
            progress.clear()
            val written = write(fm1, slot, vector("one"))
            assertNull(written.note)
            assertEquals(standard.project(0)!!.checksum, written.checksum)
            assertEquals(progress.sorted(), progress.toList())
            assertEquals(1f, progress.last())
            val now = Loom8File.of(fm1.image)
            assertEquals(written.checksum, now.project(slot)!!.checksum)
            val own = 1 + 7 * slot until 8 + 7 * slot
            for (i in (0 until 24) - own) assertArrayEquals(standard.parts[i].data, now.parts[i].data)
        }
        assertEquals(3, asked)
    }

    @Test
    fun samplesThatAreNotThereAreNamed() {
        bank.image = BankHeader.empty()
        val said = write(FakeFm1(standard.image), 1, vector("one")).note
        assertEquals(
            "It plays samples that aren't in the same place on this FM-1: piano and a.b-c d. " +
                "Choose them again on its tracks, or add them on the samples page first.",
            said,
        )
        assertNull("one that plays none", write(FakeFm1(standard.image), 1, sd.imageOf(0)).note)
    }

    @Test
    fun anSdEditionsTablesGoWithIt() {
        val fm1 = FakeFm1(sd.image, FakeFm1.SD_CARD)
        val written = write(fm1, 0, vector("oneSd"))
        val said = written.note
        assertEquals(checksumIn(fm1, 0), written.checksum)
        assertEquals("the same project in both", checksumIn(fm1, 1), written.checksum)
        assertEquals("Turn the FM-1 off and on to load its samples. These aren't on the card: gone.wav.", said)
        assertArrayEquals(card.files.getValue("/FM1/FM-1_16/TAB/PROJ2"), card.files.getValue("/FM1/FM-1_16/TAB/PROJ1"))
        assertArrayEquals(card.files.getValue("/FM1/FM-1_16/INST/PROJ2"), card.files.getValue("/FM1/FM-1_16/INST/PROJ1"))
        // (slot 1 takes no project that says it's another slot's)
        assertEquals(0, Loom8File.of(fm1.image).project(0)!!.parts[0].u8(32))
        assertEquals(102f, Loom8File.of(fm1.image).project(0)!!.bpm)
    }

    @Test
    fun anotherFileOfTheSameNameIsSaid() {
        val one = Loom8File.of(vector("oneSd"))
        val tables = CardTables.ofSection(one.section(Loom8File.CARD_TABLES)!!)!!
        val samples = tables.samples.copyOf().also { le32(5).copyInto(it, 256 + 244) } // (the file's size when it was picked)
        val sections = one.sections.map { s ->
            if (s.tag == Loom8File.CARD_TABLES) Loom8File.Section(s.tag, CardTables(samples, tables.instruments).toSection()) else s
        }
        assertEquals(
            "Turn the FM-1 off and on to load its samples. These aren't on the card: gone.wav. The card has others with these " +
                "names: a.wav.",
            write(FakeFm1(sd.image, FakeFm1.SD_CARD), 0, Loom8File.join(one.image, sections)).note,
        )
    }

    @Test
    fun aProjectOfTheOtherEditionSaysWhatItLacks() {
        val toSd = write(FakeFm1(sd.image, FakeFm1.SD_CARD), 2, vector("one")).note
        assertEquals("Its samples aren't in the file. If its tracks play the wrong ones, choose them again.", toSd)
        val toStandard = write(FakeFm1(standard.image), 1, vector("oneSd")).note
        assertEquals("It comes from SPOOL-8 SD, whose samples are files on its card. Choose samples for its tracks again.", toStandard)
    }

    @Test
    fun whatIsNotWrittenLeavesWhatWasThere() {
        val one = vector("one")
        for ((setUp, said, problem) in listOf<Triple<FakeFm1.() -> Unit, String, ProjectProblem>>(
            Triple({ answer = 11 }, "Not restored. HOME was pressed on the FM-1. Nothing changed.", ProjectProblem.OTHER),
            Triple({ answer = 13 }, "Not restored. Nobody answered on the FM-1 within a minute. Nothing changed. Try again, then press SEL on the FM-1.", ProjectProblem.OTHER),
            Triple({ isPlaying = true }, "STOP FIRST. SPOOL-8 is playing. Press PLAY on the FM-1 to stop it, then try again. Nothing changed.", ProjectProblem.PLAYING),
            Triple({ isOld = true }, "Not restored. This SPOOL-8 can't take a backup that leaves parts out. Update it on the Install page, then restore again. Nothing changed.", ProjectProblem.OTHER),
        )) {
            val fm1 = FakeFm1(standard.image).apply(setUp)
            assertEquals(said, failure(problem) { write(fm1, 2, one) })
            assertArrayEquals(standard.image, fm1.image)
        }
    }

    @Test
    fun aSlotThatWasSavedAgainIsNotReplaced() {
        val fm1 = FakeFm1(standard.image)
        val said = "Project 3 was saved again on the FM-1 in the meantime. Nothing was replaced. Save a copy of it as it is now, " +
            "then try again."
        for (expected in listOf(0L, standard.project(0)!!.checksum)) {
            assertEquals(said, failure(ProjectProblem.CHANGED) { write(fm1, 2, vector("one"), expected) })
        }
        // one that was empty, and one that is now
        failure(ProjectProblem.CHANGED) { write(fm1, 1, vector("one"), 5L) }
        failure(ProjectProblem.CHANGED) { write(fm1, 0, vector("one"), 0L) }
        assertArrayEquals(standard.image, fm1.image)
        assertEquals("nobody is asked", 0, asked)
    }

    /** On the SD edition, other samples on the same numbers are another project. */
    @Test
    fun otherSamplesOnTheCardAreAChangeToo() {
        val fm1 = FakeFm1(sd.image, FakeFm1.SD_CARD)
        val before = checksumIn(fm1, 1)
        card.files["/FM1/FM-1_16/TAB/PROJ2"] = table(256, "", "/samples/b.wav", "/samples/gone.wav", "/samples/idle.wav")
        failure(ProjectProblem.CHANGED) { write(fm1, 1, vector("oneSd"), before) }
        assertArrayEquals(sd.image, fm1.image)
    }

    /** What a screen saved of a slot is what it may replace. */
    @Test
    fun theFilesChecksumIsTheSlots() {
        for ((fm1, slot) in listOf(FakeFm1(standard.image) to 0, FakeFm1(sd.image, FakeFm1.SD_CARD) to 1)) {
            val file = UsbBackup(bank, card).contentsOf(read(fm1, slot))
            assertEquals(checksumIn(fm1, slot), file.projects.single().checksum)
        }
    }

    @Test
    fun changesThatMayBeLostAreAskedAboutFirst() {
        val fm1 = FakeFm1(standard.image)
        val said = failure(ProjectProblem.UNSAVED) { write(fm1, 2, vector("one"), expected = 0, loseChanges = false) }
        assertTrue(said, said.startsWith("This SPOOL-8 can't tell whether the open project has changes that aren't saved."))
        assertEquals(0, fm1.heard.size)
    }

    @Test
    fun theChecksumIsWhatTheFm1MadeOfIt() {
        val fm1 = FakeFm1(standard.image)
        fm1.tidies = { image ->
            val file = Loom8File.of(image)
            Loom8File.imageOf(file.parts.mapIndexed { i, part -> if (i == 15) part.data.copyOf().also { it[60]++ } else part.data })
        }
        val written = write(fm1, 2, vector("one"))
        assertTrue("another", written.checksum != standard.project(0)!!.checksum)
        assertEquals(checksumIn(fm1, 2), written.checksum)
    }

    @Test
    fun withTheCardOutNothingIsReplaced() {
        val image = Loom8File.of(vector("noCard")).image
        val fm1 = FakeFm1(image, FakeFm1.SD_CARD)
        assertTrue(failure(ProjectProblem.CARD) { write(fm1, 1, vector("oneSd"), 0) }.startsWith("The card isn't in the FM-1"))
        card.breaksWith = CardException(CardProblem.NO_CARD, "There's no card in the FM-1.")
        assertEquals("the list doesn't need it", 1, list(fm1).count { it.project != null })
        failure(ProjectProblem.CARD) { write(fm1, 1, vector("oneSd"), 0) }
        assertArrayEquals(image, fm1.image)
    }

    @Test
    fun theCableOutAtEveryStepLeavesTheOldProjectOrTheNewOne() {
        val before = standard.project(2)!!.checksum
        val whole = FakeFm1(standard.image)
        val line = FakeLine(whole)
        val written = write(whole, 2, vector("one"), before, line = line)
        var isThere = false
        for (k in 0..line.heard) {
            val fm1 = FakeFm1(standard.image)
            try {
                assertEquals(written, write(fm1, 2, vector("one"), before, line = FakeLine(fm1).apply { outAfter = k }))
                assertArrayEquals(whole.image, fm1.image)
                isThere = true
            } catch (e: ProjectException) {
                assertEquals(ProjectProblem.LINK, e.problem)
                assertTrue("after $k: ${e.message}", e.message!!.startsWith("The FM-1 was disconnected."))
                assertTrue("after $k", fm1.image.contentEquals(standard.image) || e.message!!.contains("unless SPOOL-8 said RESTORED"))
                assertTrue("once it says that it's there, it stays so", !isThere)
            }
        }
        assertTrue(isThere)
    }

    @Test
    fun theCardGoneAfterTheWriteIsSaid() {
        val fm1 = FakeFm1(sd.image, FakeFm1.SD_CARD)
        val expected = checksumIn(fm1, 0)
        card.breaksWritesWith = LineLostException()
        assertEquals(
            "Project 1 is on the FM-1, but its samples couldn't be looked up: The FM-1 was disconnected. Try again.",
            failure(ProjectProblem.LINK) { write(fm1, 0, vector("oneSd"), expected) },
        )
        assertEquals(102f, Loom8File.of(fm1.image).project(0)!!.bpm)
    }

    @Test
    fun onlyAFileOfOneProjectIsWritten() {
        val fm1 = FakeFm1(standard.image)
        assertEquals("There is no project in this file.", failure(ProjectProblem.NOT_A_PROJECT) { write(fm1, 0, vector("format19"), 0) })
        assertEquals("There is more than one project in this file.", failure(ProjectProblem.NOT_A_PROJECT) { write(fm1, 0, vector("standard"), 0) })
        assertEquals("This file is too short to be a SPOOL-8 backup.", failure(ProjectProblem.NOT_A_PROJECT) { write(fm1, 0, ByteArray(3), 0) })
        assertEquals("This SPOOL-8 can only save and load projects 1 to 3 from here.", failure(ProjectProblem.OTHER) { write(fm1, 3, vector("one"), 0) })
        assertEquals(0, fm1.heard.size)
        assertNull("nor is its samples' place known", write(fm1, 1, vector("format38")).note)
        assertEquals(121f, Loom8File.of(fm1.image).project(1)!!.bpm)
    }
}
