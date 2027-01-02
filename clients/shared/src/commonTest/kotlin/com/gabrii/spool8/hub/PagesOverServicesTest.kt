package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupKeeper
import com.gabrii.spool8.backup.FakeFm1
import com.gabrii.spool8.backup.FakeLine
import com.gabrii.spool8.backup.Fm1FullRestore
import com.gabrii.spool8.backup.FullRestoreLook
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.projects.LinkProjects
import com.gabrii.spool8.projects.ProjectMover
import com.gabrii.spool8.projects.ProjectsLink
import com.gabrii.spool8.projects.UsbProjects
import com.gabrii.spool8.projects.oneProjectFile
import com.gabrii.spool8.projects.oneProjectIn
import com.gabrii.spool8.projects.partsFor
import com.gabrii.spool8.projects.whyNotMoved
import com.gabrii.spool8.samples.MissingSample
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope

/** The two pages as the app has them today: over the backup protocol, with an FM-1 that answers it, and the website's own files. */
class PagesOverServicesTest {
    private val standard = Loom8File.of(vector("standard"))
    private val sd = Loom8File.of(vector("sd"))

    private class Rig(scope: CoroutineScope, val fm1: FakeFm1, runs: Fm1Firmware, val bank: PlainBank, val card: PlainCard) {
        var outAfter = Int.MAX_VALUE
        private var nowMs = 1_798_900_000_000L
        private val access = FakeAccess { FakeLine(fm1).also { it.outAfter = outAfter } }.apply { firmware.value = runs }
        val exchange = FakeExchange()
        private val store = MemoryStore()
        private val work = Fm1Work(access, access.firmware, scope)
        val library = FileLibrary(store, { nowMs++ }, { sha256Hex(it) })
        private val backup = UsbBackup(bank, card)
        private val files = Loom8Files(backup, bank, card)
        private val link = LinkProjects(bank::names)
        private val usb = UsbProjects(bank, card)
        val projects = ProjectMover(scope, work, library, exchange, files, { ProjectsLink.on(it, link, usb) }, { nowMs })
        val backups = BackupKeeper(scope, work, library, exchange, files, backup, { _, _ -> error("Not asked") }, NoFullRestore, store, { nowMs })

        suspend fun take(name: String, file: ByteArray) {
            exchange.toTake = TakenFile(name, file)
            projects.take()
            settle()
        }

        suspend fun open() {
            projects.setShown(true)
            settle()
        }

        val kept: List<LibraryEntry> get() = library.entries.value
        fun tempos() = projects.state.value.onFm1?.map { it.project?.bpm }
    }

    private object NoFullRestore : Fm1FullRestore {
        override suspend fun look(line: Fm1Line, entry: LibraryEntry, file: ByteArray): FullRestoreLook = error("Not asked")
        override suspend fun restore(line: Fm1Line, entry: LibraryEntry, file: ByteArray, onProgress: (Float) -> Unit) =
            error("Not asked")
    }

    private fun onStandard(
        image: ByteArray = standard.image,
        runs: Fm1Firmware = SPOOL8,
        test: suspend Rig.() -> Unit,
    ) = inTurns {
        val rig = Rig(this, FakeFm1(image), runs, PlainBank(standard.section(Loom8File.BANK)!!), PlainCard())
        settle()
        rig.test()
    }

    private fun onSd(card: PlainCard, test: suspend Rig.() -> Unit) = inTurns {
        val rig = Rig(this, FakeFm1(sd.image, FakeFm1.SD_CARD), SPOOL8_SD, PlainBank(), card)
        settle()
        rig.test()
    }

    @Test
    fun aProjectGoesHereAndIntoAnotherPlace() = onStandard {
        open()
        assertEquals(listOf(91f, null, 122.5f), tempos())
        projects.saveHere(0)
        settle()
        val entry = kept.single()
        assertEquals("Project 1 is saved here.", projects.state.value.note)
        assertEquals("91 BPM", entry.what.contents.first())
        assertContentEquals(vector("one"), library.read(entry.id))

        projects.putOnFm1(entry.id, 2)
        settle()
        val question = assertNotNull(projects.state.value.question)
        assertEquals(122.5f, question.replaces?.bpm)
        assertTrue(question.losesChanges && question.asksOnFm1)
        assertEquals(emptyList(), question.missingSamples)
        assertEquals(setOf("91 BPM", "122.5 BPM"), kept.map { it.what.contents.first() }.toSet())
        assertEquals(0, fm1.asked)
        projects.answer(true)
        settle()
        assertEquals(1, fm1.asked)
        assertEquals(listOf(91f, null, 91f), tempos())
        assertEquals("\"Project 1\" replaced project 3 on the FM-1.", projects.state.value.note)
        projects.look()
        settle()
        assertEquals(listOf(91f, null, 91f), tempos())
        projects.putOnFm1(entry.id, 2)
        settle()
        assertEquals("\"Project 1\" is on the FM-1 as project 3 already.", projects.state.value.note)
    }

    /** A backup's restore could empty a place, but nobody could say that it's the open one's. */
    @Test
    fun nothingIsMovedOverTheBackupProtocol() = onStandard {
        open()
        assertEquals("To move projects, update SPOOL-8 on the FM-1: press FIRMWARE at the top.", projects.state.value.whyNotMoved(setOf(0)))
        projects.moveHere(0)
        settle()
        assertContains(projects.state.value.error!!, "update SPOOL-8")
        assertEquals(0, fm1.asked)
        assertContentEquals(standard.image, fm1.image)
        assertEquals(emptyList(), kept)
    }

    @Test
    fun theSameProjectIsToldFromAnotherOne() = inTurns {
        val files = Loom8Files(UsbBackup(PlainBank(), PlainCard()), PlainBank(), PlainCard())
        for ((file, isSd) in listOf(vector("one") to false, vector("oneSd") to true)) {
            val parts = oneProjectIn(file).partsFor(isSd)
            val samples = if (isSd) emptyList() else PlainBank().namesIn(standard.section(Loom8File.BANK)!!)
            fun fileOf(slot: Int, parts: List<ByteArray>) = oneProjectFile(slot, parts, isSd, bank = samples)
            val from = fileOf(0, parts)
            assertTrue(files.isSameProject(from, fileOf(1, parts)), "from another place")
            val later = parts.mapIndexed { i, part -> if (i > 0) part else part.copyOf().also { it[36] = 77 } }
            assertTrue(files.isSameProject(from, fileOf(0, later)), "saved once more as it was")
            for (i in parts.indices.filter { parts[it].size > 42 }) {
                val other = parts.mapIndexed { at, part -> if (at != i) part else part.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() } }
                assertEquals(false, files.isSameProject(from, fileOf(0, other)), "another part $i")
            }
        }
        assertEquals(false, files.isSameProject(vector("one"), vector("oneSd")))
    }

    @Test
    fun anFm1ThatPlaysOrLosesItsCableKeepsWhatItHas() = onStandard {
        open()
        projects.saveHere(0)
        settle()
        val entry = kept.single()
        for (plays in listOf(true, false)) {
            fm1.isPlaying = plays
            projects.putOnFm1(entry.id, 1)
            settle()
            if (!plays) outAfter = 3
            projects.answer(true)
            settle()
            assertContains(projects.state.value.error!!, if (plays) "STOP FIRST" else "disconnected")
            assertNull(projects.state.value.work)
            assertContentEquals(standard.image, fm1.image)
            projects.dismiss()
        }
    }

    @Test
    fun theProjectsOfAWholeBackupComeInAsThePageSavesThem() = onStandard(Loom8File.imageOf(List(24) { ByteArray(0) })) {
        open()
        take("Gig.loom8", vector("standard"))
        assertEquals(listOf(0, 2), projects.state.value.offer?.projects?.map { it.slot })
        projects.bring(setOf(0))
        settle()
        val entry = kept.single()
        assertEquals("Project 1 of Gig", entry.what.name)
        assertContentEquals(vector("one"), library.read(entry.id))
        bank.image = PlainBank().image
        projects.putOnFm1(entry.id, 0)
        settle()
        val question = assertNotNull(projects.state.value.question)
        assertNull(question.replaces)
        assertEquals(listOf("piano", "a.b-c d"), question.missingSamples?.map { it.sample.name })
        projects.answer(true)
        settle()
        assertEquals(listOf(91f, null, null), tempos())
        assertContains(projects.state.value.note!!, "samples that aren't in the same place")
    }

    @Test
    fun theCardsSamplesAreLookedForByTheirFiles() = onSd(PlainCard("/samples/a.wav" to ByteArray(1))) {
        val one = Loom8File.of(vector("oneSd"))
        val tables = CardTables.ofSection(one.section(Loom8File.CARD_TABLES)!!)!!
        val samples = tables.samples.copyOf().also { le32(5).copyInto(it, 256 + 244) } // (the file's size when it was picked)
        val sections = one.sections.map { s ->
            if (s.tag == Loom8File.CARD_TABLES) Loom8File.Section(s.tag, CardTables(samples, tables.instruments).toSection()) else s
        }
        take("Two.loom8", Loom8File.join(one.image, sections))
        open()
        projects.putOnFm1(kept.single().id, 2)
        settle()
        val missing = assertNotNull(projects.state.value.question).missingSamples
        assertEquals(
            listOf("a.wav" to MissingSample.Why.CHANGED, "gone.wav" to MissingSample.Why.GONE, "keys.sfz" to MissingSample.Why.GONE),
            missing?.map { it.sample.name to it.why },
        )
        projects.answer(true)
        settle()
        assertContains(projects.state.value.note!!, "The card has others with these names: a.wav")
    }

    @Test
    fun theOtherEditionsSamplesAreAllMissing() = onStandard {
        take("Two.loom8", vector("oneSd"))
        open()
        projects.putOnFm1(kept.single().id, 1)
        settle()
        assertEquals(listOf("a.wav", "gone.wav", "keys.sfz"), projects.state.value.question?.missingSamples?.map { it.sample.name })
    }

    @Test
    fun anEditionThatIsNotKnownIsAskedFor() = onStandard(runs = SPOOL8.copy(edition = null)) {
        take("Two.loom8", vector("oneSd"))
        open()
        projects.putOnFm1(kept.single().id, 1)
        settle()
        assertEquals(3, projects.state.value.question?.missingSamples?.size)
    }

    @Test
    fun aBackupIsMadeAndPutBack() = onStandard {
        backups.save()
        settle()
        val entry = kept.single()
        assertEquals(EntryKind.BACKUP, entry.what.kind)
        assertEquals("2 projects", entry.what.contents.first())
        assertContentEquals(vector("standard"), library.read(entry.id))
        fm1.image = Loom8File.imageOf(List(24) { ByteArray(0) })
        backups.restore(entry.id)
        settle()
        assertEquals(entry.id, backups.state.value.question?.id)
        backups.answer(true)
        settle()
        assertContentEquals(standard.image, fm1.image)
        assertEquals("\"${entry.what.name}\" is back on the FM-1.", backups.state.value.note)
    }

    /** A backup's restore would put it into the first place: only the projects page lets the person pick one. */
    /** Also where its bytes look like a damaged backup's, as a long text's do. A damaged one of ours is still called that. */
    @Test
    fun anotherKindOfFileIsNotCalledABackup() = onStandard {
        for (file in listOf("a letter", "a letter that says a little more ".repeat(40))) {
            take("Letter.txt", file.encodeToByteArray())
            assertEquals("This file isn't a project or a backup of SPOOL-8.", projects.state.value.error)
        }
        take("Gig.loom8", vector("standard").copyOf(vector("standard").size - 1))
        assertContains(projects.state.value.error!!, "This backup is damaged")
        assertEquals(emptyList(), kept)
    }

    @Test
    fun aFileWithOneProjectIsNeverRestoredAsABackup() = onStandard {
        val one = Loom8File.of(vector("one")).projects.single()
        exchange.toTake = TakenFile("Encore.loom8", oneProjectFile(11, one.parts + ByteArray(0), isSd = false))
        backups.take()
        settle()
        val entry = kept.single()
        assertEquals(EntryKind.PROJECT, entry.what.kind)
        assertEquals("\"Encore\" is one project. It's on the Projects tab now.", backups.state.value.note)
        assertEquals(emptyList(), backups.state.value.entries)
        backups.restore(entry.id)
        settle()
        assertNull(backups.state.value.question)
        assertEquals(0, fm1.asked)
    }

    @Test
    fun theCableComesOutWhileABackupGoesBack() = onStandard {
        backups.save()
        settle()
        outAfter = 8
        backups.restore(kept.single().id)
        settle()
        backups.answer(true)
        settle()
        assertContains(backups.state.value.error!!, "disconnected")
        assertContentEquals(standard.image, fm1.image)
        assertNull(backups.state.value.work)
    }
}
