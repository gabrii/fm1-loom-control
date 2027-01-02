package com.gabrii.spool8.projects

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.BUSY_ELSEWHERE
import com.gabrii.spool8.hub.FELUCCA
import com.gabrii.spool8.hub.FULL
import com.gabrii.spool8.hub.FakeAccess
import com.gabrii.spool8.hub.FakeExchange
import com.gabrii.spool8.hub.FakeFiles
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.NO_FM1
import com.gabrii.spool8.hub.SPOOL8
import com.gabrii.spool8.hub.SPOOL8_SD
import com.gabrii.spool8.hub.fileOf
import com.gabrii.spool8.hub.project
import com.gabrii.spool8.hub.settle
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.sha256Hex
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield

class ProjectMoverTest {
    /** The FM-1's side: its projects by slot, and what goes wrong with them. */
    private class FakeProjects(val access: FakeAccess, val slots: MutableList<ProjectSummary?>) : Fm1Projects {
        var open = 0
        var isChanged = false
        var lists = 0
        val reads = ArrayList<Int>()
        val written = ArrayList<Pair<Int, Long>>()

        /** What the next call throws. */
        var problem: ProjectProblem? = null

        /** The cable comes out once this many steps of a read or a write are done. */
        var unplugsAfter: Int? = null
        var onStep: () -> Unit = {}

        private fun failing() = problem?.let {
            problem = null
            throw ProjectException("It's $it.", it)
        }

        override suspend fun list(line: Fm1Line): List<ProjectSlot> {
            access.talk()
            lists++
            failing()
            return slots.mapIndexed { i, project -> ProjectSlot(i, project, isOpen = i == open, isChanged = i == open && isChanged) }
        }

        private suspend fun steps(onProgress: (Float) -> Unit) = repeat(4) {
            if (unplugsAfter == it) access.unplug()
            access.talk()
            onProgress((it + 1) / 4f)
            onStep()
            yield()
        }

        override suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit): ByteArray {
            reads += slot
            failing()
            steps(onProgress)
            return fileOf(slots[slot] ?: error("empty"))
        }

        override suspend fun write(
            line: Fm1Line, slot: Int, file: ByteArray, expected: Long, loseChanges: Boolean, onAsked: () -> Unit, onProgress: (Float) -> Unit,
        ): WrittenProject {
            failing()
            if (slot == open && isChanged && !loseChanges) throw ProjectException("unsaved", ProjectProblem.UNSAVED)
            if ((slots[slot]?.checksum ?: 0) != expected) throw ProjectException("changed", ProjectProblem.CHANGED)
            onAsked()
            onStep()
            steps(onProgress)
            val new = FakeFiles().contentsOf(file).projects.single()
            slots[slot] = new.copy(slot = slot)
            written += slot to new.checksum
            return WrittenProject(new.checksum, "Mind the gap.".takeIf { new.bpm == 99f })
        }
    }

    private class Rig(scope: CoroutineScope, slots: List<ProjectSummary?>, isSlow: Boolean = false) {
        var nowMs = 1_000_000L
        val access = FakeAccess()
        val files = FakeFiles()
        val exchange = FakeExchange()
        val store = MemoryStore()
        val library = FileLibrary(store, { nowMs }, { sha256Hex(it) })
        val fm1 = FakeProjects(access, slots.toMutableList())
        var hasNoWay = false
        var asked = 0
        val link = ProjectsLink(
            fm1, placesOnSd = slots.size, reads = if (isSlow) LineUse.ALONE else LineUse.BESIDE, writes = LineUse.ALONE,
            asksOnFm1 = isSlow, tellsChanges = !isSlow, isSlow = isSlow,
        )
        val model = ProjectMover(scope, Fm1Work(access, access.firmware, scope), library, exchange, files, { asked++; link.takeUnless { hasNoWay } }, { nowMs })
        val state get() = model.state.value
        val here get() = library.entries.value.filter { it.what.kind == EntryKind.PROJECT }

        suspend fun keep(project: ProjectSummary, name: String = "Kept"): LibraryEntry {
            exchange.toTake = TakenFile("$name.loom8", fileOf(project))
            model.take()
            settle()
            model.dismiss()
            return here.single { it.what.name == name }
        }
    }

    private fun run(vararg slots: ProjectSummary?, isSlow: Boolean = false, test: suspend Rig.() -> Unit) = inTurns {
        val rig = Rig(this, slots.toList(), isSlow)
        settle()
        rig.test()
    }

    private suspend fun Rig.open() {
        model.setShown(true)
        settle()
    }

    @Test
    fun theFm1IsAskedOnlyWhileThePageIsOpen() = run(project(0, 11), null, null) {
        assertEquals(0, fm1.lists)
        open()
        assertEquals(1, fm1.lists)
        assertEquals(listOf(11L, null, null), state.onFm1?.map { it.project?.checksum })
        model.setShown(false)
        access.unplug()
        settle()
        access.plugIn()
        settle()
        assertEquals(1, fm1.lists)
        open()
        assertEquals(2, fm1.lists)
        settle()
        assertEquals(2, fm1.lists) // (nobody polls)
    }

    @Test
    fun aSlowListIsNotAskedForAgainWithinAMinute() = run(project(0, 11), null, null, isSlow = true) {
        open()
        model.setShown(false)
        nowMs += 30_000
        open()
        assertEquals(1, fm1.lists)
        model.setShown(false)
        nowMs += 31_000
        open()
        assertEquals(2, fm1.lists)
        model.look()
        settle()
        assertEquals(3, fm1.lists)
    }

    @Test
    fun theSameFm1InOtherWordsIsNotAskedAgain() = run(project(0, 11), isSlow = true) {
        open()
        for (told in listOf(SPOOL8.copy(identity = "FM-1_10004800"), null, SPOOL8)) {
            access.firmware.value = told
            settle()
        }
        assertEquals(1, fm1.lists)
        assertNotNull(state.onFm1)
    }

    @Test
    fun whatCannotBeDoneSaysWhyAndWhatToDo() = run(project(0, 11), isSlow = true) {
        open()
        access.unplug()
        settle()
        assertEquals(NO_FM1, state.fm1Says)
        assertNull(state.onFm1)
        access.plugIn(FELUCCA)
        settle()
        assertContains(state.fm1Says!!, "This FM-1 runs Felucca")
        access.unplug()
        settle()
        access.plugIn(null)
        settle()
        assertContains(state.fm1Says!!, "Waiting for the FM-1")
        access.plugIn(SPOOL8.copy(isUpdating = true))
        settle()
        assertContains(state.fm1Says!!, "cut off")
        assertFalse(state.canLook)
    }

    @Test
    fun theFm1IsAskedOnceForEachLinkWhichWayItHas() = run(project(0, 11)) {
        assertEquals(0, asked)
        open()
        model.saveHere(0)
        settle()
        model.look()
        settle()
        assertEquals(1, asked)
        access.unplug()
        settle()
        access.plugIn(on = ActiveFm1Transport.BLUETOOTH)
        settle()
        assertEquals(2, asked)
        access.isTaken.value = true // (an install, which may bring another firmware)
        settle()
        access.isTaken.value = false
        settle()
        model.look()
        settle()
        assertEquals(3, asked)
    }

    @Test
    fun whatTheLastLinkSaidIsNotTheNextOnes() = run(project(0, 11)) {
        hasNoWay = true
        access.plugIn(on = ActiveFm1Transport.BLUETOOTH)
        settle()
        model.setShown(true)
        while (asked == 0) yield()
        access.plugIn() // (the cable, while the answer is on its way)
        hasNoWay = false
        settle()
        assertNull(state.fm1Says)
        assertEquals(1, state.onFm1?.size)
    }

    @Test
    fun anOlderFirmwareOverBluetoothSaysWhatToDo() = run(project(0, 11)) {
        hasNoWay = true
        access.plugIn(on = ActiveFm1Transport.BLUETOOTH)
        settle()
        open()
        assertEquals("Update SPOOL-8 on the FM-1 to copy single projects over Bluetooth. Or connect it with the USB cable.", state.fm1Says)
        assertNull(state.onFm1)
        model.setShown(false)
        open()
        assertEquals(1, asked)
        assertContains(state.fm1Says!!, "Update SPOOL-8")
        hasNoWay = false // (its answer had only got lost)
        assertTrue(state.canLook)
        model.look()
        settle()
        assertEquals(listOf(11L), state.onFm1?.map { it.project?.checksum })
    }

    @Test
    fun aFailedListIsTriedAgainOnlyWhenAsked() = run(project(0, 11)) {
        fm1.problem = ProjectProblem.PLAYING
        open()
        assertEquals("It's PLAYING.", state.fm1Says)
        assertTrue(state.canLook)
        settle()
        assertEquals(1, fm1.lists)
        model.look()
        settle()
        assertNull(state.fm1Says)
        assertEquals(1, state.onFm1?.size)
    }

    @Test
    fun theCardsOtherProjectsAreExplained() = run(project(0, 11), null, null, isSlow = true) {
        access.firmware.value = SPOOL8_SD
        open()
        assertContains(state.fm1Lacks!!, "projects 1 to 3 only")
    }

    @Test
    fun severalAreSavedOneAfterTheOther() = run(project(0, 11), project(1, 22), project(2, 33)) {
        open()
        val seen = LinkedHashSet<Pair<Int, Int>>()
        fm1.onStep = { state.work?.let { seen += it.number to it.of } }
        for (slot in 0..2) model.saveHere(slot)
        model.saveHere(1) // (asked for twice)
        settle()
        assertEquals(listOf(0, 1, 2), fm1.reads)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), seen.toList())
        assertEquals(setOf(11L, 22L, 33L), here.map { it.what.checksum }.toSet())
        assertEquals("3 projects are saved here.", state.note)
        assertNull(state.work)
        val entry = here.single { it.what.checksum == 22L }
        assertEquals("Project 2", entry.what.name)
        assertEquals("0.48", entry.what.version)
        assertEquals(listOf("120 BPM", "4 scenes"), entry.what.contents)
    }

    @Test
    fun whatIsHereAlreadyIsNotKeptTwice() = run(project(0, 11)) {
        open()
        model.saveHere(0)
        settle()
        model.rename(here.single().id, "  Live set ")
        settle()
        model.saveHere(0)
        settle()
        assertEquals("Live set", here.single().what.name)
        assertEquals("Project 1 is here already: \"Live set\".", state.note)
    }

    @Test
    fun theCableComesOutWhileSeveralAreSaved() = run(project(0, 11), project(1, 22), project(2, 33)) {
        open()
        fm1.onStep = { if (fm1.reads.size == 2) access.unplug() }
        for (slot in 0..2) model.saveHere(slot)
        settle()
        assertEquals(listOf(11L), here.map { it.what.checksum })
        assertEquals(listOf(0, 1), fm1.reads)
        assertEquals("The FM-1 was disconnected. Connect it and try again. Project 2 and what comes after it aren't saved here. The one before it is.", state.error)
        assertNull(state.work)
        assertEquals(NO_FM1, state.fm1Says)
        fm1.onStep = {}
        model.tryAgain()
        settle()
        assertContains(state.error!!, NO_FM1)
        access.plugIn()
        settle()
        model.tryAgain()
        settle()
        assertEquals("2 projects are saved here.", state.note)
        assertEquals(setOf(11L, 22L, 33L), here.map { it.what.checksum }.toSet())
    }

    @Test
    fun whatIsInThePlaceIsSavedHereBeforeTheQuestion() = run(project(0, 11), null, null) {
        val entry = keep(project(0, 77, samples = listOf("kick", "vox")))
        open()
        var wasPreparing = false
        fm1.onStep = { wasPreparing = wasPreparing || state.work?.isPreparing == true }
        model.putOnFm1(entry.id, 0)
        settle()
        assertTrue(wasPreparing)
        val question = assertNotNull(state.question)
        assertEquals(11L, question.replaces?.checksum)
        assertEquals(listOf("vox"), question.missingSamples?.map { it.sample.name })
        assertFalse(question.losesChanges)
        assertNull(state.work)
        assertEquals("\"Kept\" went in its place", here.single { it.what.checksum == 11L }.what.savedBefore)
        assertEquals(emptyList(), fm1.written)
        model.answer(true)
        settle()
        assertEquals(listOf(0 to 77L), fm1.written)
        assertEquals("\"Kept\" is on the FM-1 as project 1 now.", state.note)
        assertEquals(77L, state.onFm1?.first()?.project?.checksum)
        assertNull(state.work)
    }

    @Test
    fun anEmptyPlaceOrASavedOneIsNotReadFirst() = run(project(0, 11), null) {
        open()
        model.saveHere(0)
        settle()
        fm1.reads.clear()
        val entry = keep(project(0, 77, bpm = 99f))
        model.putOnFm1(entry.id, 1)
        settle()
        assertNull(state.question?.replaces)
        model.answer(false)
        settle()
        assertNull(state.question)
        assertEquals(emptyList(), fm1.written)
        model.putOnFm1(entry.id, 0)
        settle()
        assertEquals(11L, state.question?.replaces?.checksum)
        assertEquals(emptyList(), fm1.reads)
        model.answer(true)
        settle()
        assertEquals("\"Kept\" is on the FM-1 as project 1 now. Mind the gap.", state.note)
        model.putOnFm1(entry.id, 0)
        settle()
        assertEquals("\"Kept\" is on the FM-1 as project 1 already.", state.note)
        assertEquals(1, fm1.written.size)
    }

    @Test
    fun whenTheCopyCannotBeKeptNothingIsWritten() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        open()
        store.failsAfter = 2 // (the entry and its file are the two before)
        store.endsThere = true
        model.putOnFm1(entry.id, 0)
        settle()
        assertNull(state.question)
        assertNotNull(state.error)
        assertEquals(emptyList(), fm1.written)
    }

    @Test
    fun unsavedChangesAreAskedAbout() = run(project(0, 11), null) {
        val entry = keep(project(0, 77))
        fm1.isChanged = true
        open()
        model.putOnFm1(entry.id, 0)
        settle()
        assertEquals(true, state.question?.losesChanges)
        model.answer(false)
        fm1.isChanged = false
        model.look()
        settle()
        model.putOnFm1(entry.id, 0)
        settle()
        assertEquals(false, state.question?.losesChanges)
        fm1.isChanged = true // (while the question is open)
        model.answer(true)
        settle()
        assertEquals(true, state.question?.losesChanges)
        assertEquals(emptyList(), fm1.written)
        model.answer(true)
        settle()
        assertEquals(listOf(0 to 77L), fm1.written)
    }

    @Test
    fun aWayThatCannotTellChangesAsksOnceAndWaitsForTheFm1() = run(project(0, 11), isSlow = true) {
        val entry = keep(project(0, 77))
        open()
        model.putOnFm1(entry.id, 0)
        settle()
        val question = assertNotNull(state.question)
        assertTrue(question.losesChanges && question.asksOnFm1)
        var wasAsking = false
        fm1.onStep = { wasAsking = wasAsking || state.work?.isAsking == true }
        model.answer(true)
        settle()
        assertTrue(wasAsking)
        assertEquals(listOf(0 to 77L), fm1.written)
        assertEquals(77L, state.onFm1?.single()?.project?.checksum)
        assertEquals(1, fm1.lists) // (what it holds is known without another)
    }

    @Test
    fun aPlaceThatChangedMeanwhileIsSavedAndAskedAboutAgain() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        open()
        model.putOnFm1(entry.id, 0)
        settle()
        fm1.slots[0] = project(0, 12)
        model.answer(true)
        settle()
        val question = assertNotNull(state.question)
        assertTrue(question.hasChanged)
        assertEquals(12L, question.replaces?.checksum)
        assertEquals(setOf(11L, 12L, 77L), here.map { it.what.checksum }.toSet())
        assertEquals(emptyList(), fm1.written)
        model.answer(true)
        settle()
        assertEquals(listOf(0 to 77L), fm1.written)
    }

    @Test
    fun eachProblemIsSaidAndLeavesThePageFree() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        open()
        for (problem in ProjectProblem.entries - ProjectProblem.UNSAVED - ProjectProblem.CHANGED) {
            model.putOnFm1(entry.id, 0)
            settle()
            fm1.problem = problem
            model.answer(true)
            settle()
            assertEquals("It's $problem.", state.error)
            assertNull(state.work)
            assertEquals(problem in listOf(ProjectProblem.PLAYING, ProjectProblem.BUSY, ProjectProblem.CARD, ProjectProblem.LINK), state.canTryAgain)
            model.dismiss()
            assertNull(state.error)
            assertFalse(state.canTryAgain)
            model.tryAgain()
            settle()
        }
        assertEquals(emptyList(), fm1.written)
    }

    @Test
    fun theSameIsTriedAgainWithoutAskingTwice() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        open()
        fm1.problem = ProjectProblem.PLAYING
        model.putOnFm1(entry.id, 0) // (as its copy is made)
        settle()
        assertTrue(state.canTryAgain)
        model.tryAgain()
        settle()
        assertNotNull(state.question)
        fm1.problem = ProjectProblem.PLAYING
        model.answer(true)
        settle()
        assertTrue(state.canTryAgain)
        model.tryAgain()
        settle()
        assertNull(state.question)
        assertEquals(listOf(0 to 77L), fm1.written)
        assertEquals("\"Kept\" is on the FM-1 as project 1 now.", state.note)
    }

    @Test
    fun samplesThatCannotBeSeenAreNotCalledMissing() = run(null) {
        val entry = keep(project(0, 77, samples = listOf("vox")))
        files.seesSamples = false
        open()
        model.putOnFm1(entry.id, 0)
        settle()
        assertNull(assertNotNull(state.question).missingSamples)
    }

    @Test
    fun theCableComesOutWhileItIsWritten() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        open()
        model.putOnFm1(entry.id, 0)
        settle()
        fm1.unplugsAfter = 2
        model.answer(true)
        settle()
        assertContains(state.error!!, "disconnected")
        assertNull(state.work)
        assertEquals(setOf(11L, 77L), here.map { it.what.checksum }.toSet())
    }

    @Test
    fun anotherWorkHasTheFm1() = run(project(0, 11)) {
        open()
        access.isTaken.value = true
        settle()
        assertNotNull(state.onFm1)
        model.saveHere(0)
        settle()
        assertEquals(BUSY_ELSEWHERE, state.error)
    }

    @Test
    fun aWholeBackupOffersItsProjects() = run(null) {
        exchange.toTake = TakenFile("Gig.loom8", fileOf(project(0, 1), project(2, 3)))
        model.take()
        settle()
        assertEquals(ProjectOffer("Gig", state.offer!!.projects), state.offer)
        assertEquals(listOf(0, 2), state.offer!!.projects.map { it.slot })
        model.bring(setOf(2))
        settle()
        assertNull(state.offer)
        assertEquals("Project 3 of Gig", here.single().what.name)
        assertEquals("Project 3 is here now.", state.note)
        model.take()
        settle()
        model.bring(emptySet())
        settle()
        assertEquals(1, here.size)
    }

    @Test
    fun otherFilesAreTakenOrRefused() = run(null) {
        exchange.toTake = TakenFile("Backup.bin", FULL)
        model.take()
        settle()
        assertEquals("\"Backup\" is a full backup. It's on the Backups tab now.", state.note)
        assertEquals(emptyList(), state.here)
        exchange.toTake = TakenFile("x.loom8", "junk".encodeToByteArray())
        model.take()
        settle()
        assertEquals("This isn't a backup.", state.error)
        exchange.toTake = TakenFile("x.loom8", fileOf(isOne = false))
        model.take()
        settle()
        assertEquals("There is no project in this file.", state.error)
        exchange.toTake = null
        model.dismiss()
        model.take()
        settle()
        assertNull(state.error)
    }

    @Test
    fun keptOnesAreGivenAndRemoved() = run(null) {
        val entry = keep(project(0, 77), "Live set")
        model.give(entry.id)
        settle()
        assertEquals(1, exchange.given.size)
        assertContains(exchange.given.single(), ".loom8")
        model.rename(entry.id, "   ")
        settle()
        assertEquals("Live set", here.single().what.name)
        model.remove(entry.id)
        settle()
        assertEquals(emptyList(), state.here)
    }
}
