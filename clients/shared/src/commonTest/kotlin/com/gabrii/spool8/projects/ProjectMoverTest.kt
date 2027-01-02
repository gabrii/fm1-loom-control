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

        /** The place that is removed from gets this before: what happens between the copy and the removal. */
        var beforeClear: (Int) -> Unit = {}

        /** The place is emptied, and its answer gets lost with the link. */
        var losesAnswer = false
        val cleared = ArrayList<Int>()

        /** As many projects as it has the room for. */
        var room = Int.MAX_VALUE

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
            if (slots.indices.count { it != slot && slots[it] != null } >= room) throw ProjectException("No room.", ProjectProblem.ROOM)
            onAsked()
            onStep()
            steps(onProgress)
            val new = FakeFiles().contentsOf(file).projects.single()
            slots[slot] = new.copy(slot = slot)
            written += slot to new.checksum
            return WrittenProject(new.checksum, "Mind the gap.".takeIf { new.bpm == 99f })
        }

        override suspend fun clear(line: Fm1Line, slot: Int, expected: Long) {
            beforeClear(slot)
            access.talk()
            failing()
            if (slots[slot] == null) return
            if (slots[slot]?.checksum != expected) throw ProjectException("changed", ProjectProblem.CHANGED)
            check(slot != open) { "the open one" }
            slots[slot] = null
            cleared += slot
            if (losesAnswer) {
                losesAnswer = false
                access.unplug()
                access.talk()
            }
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
            asksOnFm1 = isSlow, tellsChanges = !isSlow, cannotMove = "It's too old.".takeIf { isSlow }, isSlow = isSlow,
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
        assertEquals("\"Kept\" replaced project 1 on the FM-1.", state.note)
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
        assertEquals("\"Kept\" replaced project 1 on the FM-1. Mind the gap.", state.note)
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
        for (problem in ProjectProblem.entries - ProjectProblem.UNSAVED - ProjectProblem.CHANGED - ProjectProblem.ROOM) {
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
        assertEquals("\"Kept\" replaced project 1 on the FM-1.", state.note)
    }

    @Test
    fun aMovedProjectIsHereBeforeItGoes() = run(project(0, 11), project(1, 22), null) {
        open()
        var hereThen: List<Long?>? = null
        var work: CopyWork? = null
        fm1.beforeClear = { hereThen = here.map { it.what.checksum }; work = state.work }
        model.moveHere(1)
        settle()
        assertEquals(listOf<Long?>(22L), hereThen)
        assertTrue(work!!.isMove && work!!.isRemoving)
        assertEquals(listOf(1), fm1.cleared)
        assertEquals(listOf(11L, null, null), state.onFm1?.map { it.project?.checksum })
        assertEquals("Project 2 is here now. Its place on the FM-1 is empty.", state.note)
        assertNull(state.question)
        assertNull(state.work)
    }

    @Test
    fun oneThatIsHereAlreadyCountsOnlyIfItIsTheSame() = run(null, project(1, 22), project(2, 33)) {
        keep(project(1, 22), "Live set")
        open()
        model.moveHere(1)
        settle()
        assertEquals("Project 2 is here: it's \"Live set\". Its place on the FM-1 is empty now.", state.note)
        assertEquals(1, here.size)
        val old = keep(project(2, 33), "Old one")
        store.files.entries.single { it.value.contentEquals(fileOf(project(2, 33))) }.setValue("damaged".encodeToByteArray())
        model.moveHere(2)
        settle()
        assertEquals("Project 3 is here now. Its place on the FM-1 is empty.", state.note)
        val new = here.single { it.what.checksum == 33L && it.id != old.id }
        assertEquals(fileOf(project(2, 33)).toList(), library.read(new.id).toList())
    }

    @Test
    fun aCopyThatDiffersOrCannotBeKeptRemovesNothing() = run(null, project(1, 22)) {
        open()
        files.badCopy = "22"
        model.moveHere(1)
        settle()
        assertEquals("The copy here didn't come out right. Try again. Project 2 stays on the FM-1.", state.error)
        assertEquals(emptyList(), here)
        files.badCopy = null
        store.failsAfter = 4 // (two files were written, and removed again)
        store.endsThere = true
        model.moveHere(1)
        settle()
        assertContains(state.error!!, "Project 2 stays on the FM-1.")
        assertEquals(emptyList(), fm1.cleared)
        assertEquals(22L, state.onFm1?.last()?.project?.checksum)
    }

    @Test
    fun whatIsReplacedHasACopyThatCanBeRead() = run(project(0, 11)) {
        val entry = keep(project(0, 77))
        keep(project(0, 11), "Old one")
        store.files.entries.single { it.value.contentEquals(fileOf(project(0, 11))) }.setValue("damaged".encodeToByteArray())
        open()
        files.badCopy = "11"
        model.putOnFm1(entry.id, 0)
        settle()
        assertContains(state.error!!, "The copy here didn't come out right.")
        assertNull(state.question)
        files.badCopy = null
        model.putOnFm1(entry.id, 0)
        settle()
        assertNotNull(state.question)
        val saved = here.single { it.what.checksum == 11L && it.what.name != "Old one" }
        assertEquals(fileOf(project(0, 11)).toList(), library.read(saved.id).toList())
    }

    /** Not the project that goes there, nor the only copy of one that goes from there. */
    @Test
    fun nothingHereIsDeletedWhileTheFm1IsWrittenOrAskedAbout() = run(project(0, 11), project(1, 22)) {
        val entry = keep(project(0, 77))
        open()
        var tries = 0
        val tryAll: () -> Unit = {
            tries++
            here.forEach { model.remove(it.id) }
            assertEquals("The FM-1 is being written now. Delete it when that is done.", state.error)
        }
        fm1.onStep = tryAll
        model.putOnFm1(entry.id, 1) // (reads the one there first)
        settle()
        assertNotNull(state.question)
        tryAll()
        settle()
        assertEquals(setOf<Long?>(77L, 22L), here.map { it.what.checksum }.toSet())
        model.answer(true)
        settle()
        assertEquals(listOf(1 to 77L), fm1.written)
        fm1.beforeClear = { tryAll() }
        model.moveHere(1)
        settle()
        assertEquals(listOf(1), fm1.cleared)
        assertTrue(tries >= 12, "$tries")
        assertEquals(setOf<Long?>(77L, 22L), here.map { it.what.checksum }.toSet())
        here.forEach { model.remove(it.id) }
        settle()
        assertEquals(emptyList(), here)
    }

    @Test
    fun onePutThereBetweenTheCopyAndTheRemovalStays() = run(null, project(1, 22)) {
        open()
        fm1.beforeClear = { fm1.slots[1] = project(1, 23) }
        model.moveHere(1)
        settle()
        assertEquals(
            "Project 2 was opened or saved again on the FM-1 in the meantime. It stays there, and the copy here was made before that.",
            state.error,
        )
        assertEquals(emptyList(), fm1.cleared)
        assertEquals(23L, state.onFm1?.last()?.project?.checksum)
        fm1.beforeClear = {}
        model.tryAgain() // (from the beginning: what is there now is read)
        settle()
        assertEquals(listOf(1), fm1.cleared)
        assertEquals(setOf(22L, 23L), here.map { it.what.checksum }.toSet())
    }

    @Test
    fun theCableComesOutBetweenTheCopyAndTheRemoval() = run(null, project(1, 22)) {
        open()
        fm1.beforeClear = { access.unplug() }
        model.moveHere(1)
        settle()
        assertEquals(
            "The FM-1 was disconnected. Connect it and try again. Project 2 is saved here, and may still be on the FM-1 too.", state.error,
        )
        assertEquals(22L, fm1.slots[1]?.checksum)
        fm1.beforeClear = {}
        access.plugIn()
        settle()
        assertTrue(state.canTryAgain)
        fm1.reads.clear()
        model.tryAgain()
        settle()
        assertEquals(emptyList(), fm1.reads)
        assertEquals(listOf(1), fm1.cleared)
        assertEquals(1, here.size)
        assertContains(state.note!!, "Its place on the FM-1 is empty")
    }

    @Test
    fun theRemovalsAnswerGetsLost() = run(null, project(1, 22)) {
        open()
        fm1.losesAnswer = true
        model.moveHere(1)
        settle()
        assertContains(state.error!!, "may still be on the FM-1")
        access.plugIn()
        settle()
        assertNull(state.onFm1?.last()?.project)
        model.remove(here.single().id) // (meanwhile: the only copy there is)
        settle()
        model.tryAgain()
        settle()
        assertEquals(listOf(1), fm1.cleared)
        assertEquals(listOf<Long?>(22L), here.map { it.what.checksum })
        assertContains(state.note!!, "Its place on the FM-1 is empty")
    }

    @Test
    fun ofSeveralEachIsDoneBeforeTheNextAndTheRestStay() = run(null, project(1, 22), project(2, 33), project(3, 44)) {
        open()
        val order = ArrayList<String>()
        fm1.onStep = { if (order.lastOrNull() != "read ${fm1.reads.last()}") order += "read ${fm1.reads.last()}" }
        fm1.beforeClear = {
            order += "clear $it"
            if (it == 2) fm1.problem = ProjectProblem.PLAYING
        }
        for (slot in 1..3) model.moveHere(slot)
        settle()
        assertEquals(listOf("read 1", "clear 1", "read 2", "clear 2"), order)
        assertEquals("It's PLAYING. Project 3 is saved here, and still on the FM-1 too. Project 4 wasn't touched. Project 2 was moved.", state.error)
        assertEquals(listOf(null, null, 33L, 44L), state.onFm1?.map { it.project?.checksum })
        fm1.beforeClear = {}
        model.tryAgain()
        settle()
        assertEquals(listOf(1, 2, 3), fm1.cleared)
        assertEquals("2 projects are here now. Their places on the FM-1 are empty.", state.note)
        assertEquals(3, here.size)
    }

    @Test
    fun theOpenOneStays() = run(project(0, 11), project(1, 22)) {
        open()
        assertEquals("Project 1 is open. Open another one on the FM-1 first.", state.whyNotMoved(setOf(0, 1)))
        assertNull(state.whyNotMoved(setOf(1)))
        model.moveHere(0)
        settle()
        assertContains(state.error!!, "Project 1 is open.")
        assertEquals(emptyList(), fm1.reads)
        assertEquals(11L, fm1.slots[0]?.checksum)
    }

    @Test
    fun withoutRoomOneIsMovedFirstAndThenItGoesThere() = run(project(0, 11), project(1, 22), project(2, 33)) {
        val entry = keep(project(0, 77))
        fm1.room = 2
        open()
        model.putOnFm1(entry.id, 1)
        settle()
        model.answer(true)
        settle()
        assertEquals("The FM-1 has no room for this project. Move one here first: pick it on the left and press Move.", state.error)
        assertFalse(state.canTryAgain)
        assertEquals(emptyList(), fm1.cleared)
        for (slot in 1..2) model.moveHere(slot)
        settle()
        assertEquals(listOf(1, 2), fm1.cleared)
        model.putOnFm1(entry.id, 1)
        settle()
        assertNull(assertNotNull(state.question).replaces)
        model.answer(true)
        settle()
        assertEquals("\"Kept\" is on the FM-1 as project 2 now.", state.note)
        assertEquals(listOf(11L, 77L, null), state.onFm1?.map { it.project?.checksum })
    }

    @Test
    fun anOlderFirmwareLetsNothingBeMoved() = run(project(0, 11), isSlow = true) {
        open()
        assertEquals("It's too old.", state.whyNotMoved(setOf(0)))
        model.moveHere(0)
        settle()
        assertContains(state.error!!, "It's too old.")
        assertEquals(emptyList(), fm1.reads)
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
