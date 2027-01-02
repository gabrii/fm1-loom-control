package com.gabrii.spool8.backup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.FELUCCA
import com.gabrii.spool8.hub.FULL
import com.gabrii.spool8.hub.FakeAccess
import com.gabrii.spool8.hub.FakeExchange
import com.gabrii.spool8.hub.FakeFiles
import com.gabrii.spool8.hub.Fm1Now
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.NO_FM1
import com.gabrii.spool8.hub.SPOOL8
import com.gabrii.spool8.hub.fileOf
import com.gabrii.spool8.hub.project
import com.gabrii.spool8.hub.settle
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.library.UnitId
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield

class BackupKeeperTest {
    private class FakeBackup(val access: FakeAccess) : Fm1Backup {
        val restored = ArrayList<String>()
        var problem: String? = null
        var unplugsAfter: Int? = null
        var onStep: () -> Unit = {}

        private suspend fun steps(onProgress: (Float) -> Unit) = repeat(4) {
            if (unplugsAfter == it) access.unplug()
            access.talk()
            onProgress((it + 1) / 4f)
            onStep()
            yield()
        }

        override suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
            problem?.let { throw BackupException(it) }
            steps(onProgress)
            return fileOf(project(0, 11), project(1, 22))
        }

        override suspend fun restore(line: Fm1Line, file: ByteArray, onAsked: () -> Unit, onProgress: (Float) -> Unit): String? {
            problem?.let { throw BackupException(it) }
            onAsked()
            onStep()
            steps(onProgress)
            restored += file.decodeToString()
            return "The samples stayed."
        }

        override fun contentsOf(file: ByteArray) = error("the files know that")
    }

    private class FakeFull(val access: FakeAccess) : Fm1FullRestore {
        var look = FullRestoreLook(hasBootloader = true, isItsOwn = true)
        var unplugsAfter: Int? = null
        var refusal: FullRestoreException? = null
        var more: String? = null
        var begun = 0
        var done = 0
        var onStep: () -> Unit = {}

        override suspend fun look(line: Fm1Line, entry: LibraryEntry, file: ByteArray): FullRestoreLook {
            access.talk()
            onStep()
            return look
        }

        override suspend fun restore(line: Fm1Line, entry: LibraryEntry, file: ByteArray, onProgress: (Float) -> Unit): String? {
            begun++
            refusal?.let { throw it }
            repeat(4) {
                if (unplugsAfter == it) access.unplug()
                access.talk()
                onProgress((it + 1) / 4f)
                onStep()
            }
            done++
            return more
        }
    }

    private class Rig(val scope: CoroutineScope, val store: MemoryStore = MemoryStore()) {
        val access = FakeAccess()
        val files = FakeFiles()
        val exchange = FakeExchange()
        val backup = FakeBackup(access)
        val full = FakeFull(access)
        var nowMs = 1_798_900_000_000L

        /** What the FM-1 says that it reads. */
        var reads: Int? = 40
        val library = FileLibrary(store, { nowMs }, { sha256Hex(it) })
        val model = BackupKeeper(
            scope, Fm1Work(access, access.firmware, scope), library, exchange, files, backup,
            { line, onProgress -> SavedBackup(backup.save(line, onProgress), listOf("It came without a cable.")) }, full, store, { nowMs },
            newestFormat = { reads },
        )
        val state get() = model.state.value

        suspend fun take(name: String, file: ByteArray): LibraryEntry {
            exchange.toTake = TakenFile(name, file)
            model.take()
            settle()
            model.dismiss()
            return library.entries.value.single { it.what.name == name.substringBeforeLast('.') }
        }
    }

    private fun run(test: suspend Rig.() -> Unit) = inTurns {
        val rig = Rig(this)
        settle()
        rig.test()
    }

    private val whole = fileOf(project(0, 1), project(1, 2))

    @Test
    fun aBackupIsMadeAndListed() = run {
        files.savedNotes = listOf("The card was out.")
        val seen = ArrayList<Float>()
        backup.onStep = { state.work?.let { seen += it.progress } }
        assertNull(state.cannotSave)
        model.save()
        model.save() // (one is enough)
        settle()
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f), seen)
        val entry = state.entries.single()
        assertEquals(EntryKind.BACKUP, entry.what.kind)
        assertEquals("0.48", entry.what.version)
        assertEquals(listOf("2 projects", "2 presets"), entry.what.contents)
        assertEquals("\"${entry.what.name}\" is saved here. The card was out.", state.note)
        assertNull(state.work)
    }

    @Test
    fun whyNoneCanBeMade() = run {
        access.unplug()
        settle()
        assertEquals(NO_FM1, state.cannotSave)
        access.plugIn(FELUCCA)
        settle()
        assertContains(state.cannotSave!!, "Felucca")
        model.save()
        settle()
        assertEquals(emptyList(), state.entries)
    }

    /** Made as well as over the cable. What puts a whole one back is the cable. */
    @Test
    fun overBluetoothOneIsMadeAndNotPutBack() = run {
        access.plugIn(SPOOL8, ActiveFm1Transport.BLUETOOTH)
        settle()
        assertNull(state.cannotSave)
        assertEquals(
            "Over Bluetooth, a backup with your samples takes one to two minutes. To put a backup back, connect the USB cable.",
            state.overBluetooth(),
        )
        val meanwhile = ArrayList<String>()
        backup.onStep = { meanwhile += state.meanwhile(state.work!!) }
        model.save()
        settle()
        assertEquals("Over Bluetooth, a backup with your samples takes one to two minutes. Keep the FM-1 near and switched on.", meanwhile.first())
        val entry = state.entries.single()
        assertEquals("\"${entry.what.name}\" is saved here. It came without a cable.", state.note)
        model.restore(entry.id)
        settle()
        assertContains(state.whyNotRestored(entry)!!, "one by one")
        assertNull(state.question)
        assertEquals(emptyList(), backup.restored)
    }

    /** What the page says of the way there is, and only then. */
    @Test
    fun whatIsDifferentOverBluetooth() = run {
        val far = Fm1Now(ActiveFm1Transport.BLUETOOTH, SPOOL8)
        val work = BackupWork(isRestore = false, progress = 0f, isFar = true)
        assertNull(state.overBluetooth())
        assertEquals("Keep the cable in.", state.meanwhile(BackupWork(isRestore = false, progress = 0f)))
        // (the SD edition's samples stay on its card)
        val sd = BackupsState(fm1 = far.copy(firmware = SPOOL8.copy(edition = MirrorEdition.SD_CARD)))
        assertEquals("To put a backup back, connect the USB cable.", sd.overBluetooth())
        assertEquals("Keep the FM-1 near and switched on.", sd.meanwhile(work))
        assertContains(BackupsState(fm1 = Fm1Now()).meanwhile(work), "The backup goes on when it's back")
        // a full one says that it is the cable's
        assertEquals(FULL_NEEDS_CABLE, BackupsState(fm1 = far).whyNotRestored(take("All.bin", FULL)))
    }

    @Test
    fun theCableComesOutWhileItIsMade() = run {
        backup.unplugsAfter = 2
        model.save()
        settle()
        assertEquals("The FM-1 was disconnected. Connect it and try again.", state.error)
        assertEquals(emptyList(), state.entries)
        assertNull(state.work)
    }

    @Test
    fun aRestoreAsksHereAndOnTheFm1() = run {
        val entry = take("Gig.loom8", whole)
        files.notes = listOf("It was made while it played.")
        model.restore(entry.id)
        settle()
        assertEquals(entry.id, state.question?.id)
        assertEquals(files.notes, state.questionNotes)
        model.answer(false)
        settle()
        assertEquals(emptyList(), backup.restored)
        model.restore(entry.id)
        settle()
        var wasAsking = false
        backup.onStep = { wasAsking = wasAsking || state.work?.isAsking == true }
        model.answer(true)
        settle()
        assertTrue(wasAsking)
        assertEquals(1, backup.restored.size)
        assertEquals("\"Gig\" is back on the FM-1. The samples stayed.", state.note)
    }

    @Test
    fun aRestoreThatGoesWrongIsSaid() = run {
        val entry = take("Gig.loom8", whole)
        for (problem in listOf("STOP FIRST.", null)) {
            backup.problem = problem
            backup.unplugsAfter = 2
            model.restore(entry.id)
            settle()
            model.answer(true)
            settle()
            assertEquals(problem ?: "The FM-1 was disconnected. Connect it and try again.", state.error)
            assertNull(state.work)
        }
        assertEquals(emptyList(), state.unfinished)
    }

    @Test
    fun whatDoesNotFitSaysWhy() = run {
        val other = take("Other.loom8", fileOf(project(0, 1), project(1, 2), firmware = "Felucca"))
        assertContains(state.whyNotRestored(other)!!, "made with Felucca")
        val entry = take("Gig.loom8", whole) // (0.47)
        assertNull(state.whyNotRestored(entry))
        access.firmware.value = SPOOL8.copy(version = "0.46")
        settle()
        assertContains(state.whyNotRestored(entry)!!, "Update it first")
        model.restore(entry.id)
        settle()
        assertNull(state.question)
        access.unplug()
        settle()
        assertEquals(NO_FM1, state.whyNotRestored(entry))
    }

    /** LOOM-8 and SPOOL-8 count their versions apart: LOOM-8 9.9 may write its projects as SPOOL-8 0.48 does. */
    @Test
    fun aLoom8sBackupGoesBackByHowItsProjectsAreWritten() = run {
        fun saved(format: Int?) = NewEntry(EntryKind.BACKUP, "Before", "LOOM-8", "9.9", MirrorEdition.STANDARD, format = format)
        val entry = library.add(saved(40), whole)
        settle()
        assertNull(state.whyNotRestored(entry))
        model.restore(entry.id)
        settle()
        assertEquals(entry.id, state.question?.id)
        model.answer(true)
        settle()
        assertEquals(1, backup.restored.size)

        files.format = 41
        for (says in listOf(40, null)) { // (an older SPOOL-8 doesn't say)
            reads = says
            model.restore(entry.id)
            settle()
            assertNull(state.question)
            assertContains(state.error!!, "LOOM-8 9.9 saves projects in a newer way than SPOOL-8 0.48 reads. Nothing changed.")
        }
        reads = 41
        model.restore(entry.id)
        settle()
        assertEquals(entry.id, state.question?.id)
    }

    /** A file from elsewhere doesn't say which version made it. */
    @Test
    fun aFilesOwnProjectsAreLookedAtToo() = run {
        files.format = 41
        val entry = take("Gig.loom8", whole)
        assertEquals(41, entry.what.format)
        model.restore(entry.id)
        settle()
        assertNull(state.question)
        assertContains(state.error!!, "Nothing changed.")
        // (nobody knows what a LOOM-8 reads)
        access.firmware.value = SPOOL8.copy(maker = FirmwareMaker.FM1_BASE, name = "LOOM-8", version = "0.47")
        settle()
        model.restore(entry.id)
        settle()
        assertEquals(entry.id, state.question?.id)
    }

    @Test
    fun aFullBackupNeedsTheBootloader() = run {
        val entry = take("All.bin", FULL)
        full.look = FullRestoreLook(hasBootloader = false, isItsOwn = true)
        assertNull(state.whyNotRestored(entry))
        model.restore(entry.id)
        settle()
        assertNull(state.question)
        assertNull(state.error)
        assertEquals(NEEDS_BOOTLOADER, state.whyNotRestored(entry))
        assertEquals(0, full.begun)
        access.unplug()
        settle()
        access.plugIn() // (maybe with it now)
        settle()
        assertNull(state.whyNotRestored(entry))
    }

    @Test
    fun aFullBackupOfAnotherFm1GoesBackToo() = run {
        val entry = take("All.bin", FULL)
        full.look = FullRestoreLook(hasBootloader = true, isItsOwn = false)
        model.restore(entry.id)
        settle()
        assertEquals(entry.id, state.question?.id)
        assertEquals(listOf(FROM_ANOTHER), state.questionNotes)
        model.answer(true)
        settle()
        assertEquals(1, full.done)
        assertEquals(emptyList(), state.questionNotes)
        assertEquals(emptyList(), state.unfinished)
        assertFalse("unfinished-restore" in store.files)
        assertEquals("\"All\" is back on the FM-1.", state.note)
    }

    @Test
    fun whatElseThereIsToKnowIsSaidBeforeAndAfter() = run {
        val entry = take("All.bin", FULL)
        full.look = FullRestoreLook(hasBootloader = true, isItsOwn = false, notes = listOf("The open project stays away."))
        full.more = "It doesn't answer yet."
        model.restore(entry.id)
        settle()
        assertEquals(listOf(FROM_ANOTHER, "The open project stays away."), state.questionNotes)
        model.answer(true)
        settle()
        assertEquals("\"All\" is back on the FM-1. It doesn't answer yet.", state.note)
    }

    @Test
    fun oneThatWasCutOffGoesOnAlsoAfterTheAppWasClosed() = run {
        val entry = take("All.bin", FULL)
        access.firmware.value = FELUCCA // (any firmware will do)
        full.unplugsAfter = 2
        model.restore(entry.id)
        settle()
        model.answer(true)
        settle()
        assertEquals(entry.id, state.unfinished.singleOrNull()?.entry?.id)
        assertEquals(false, state.unfinished.single().canGoOn)
        assertContains(state.error!!, "disconnected")
        model.remove(entry.id)
        settle()
        assertContains(state.error!!, "still needs this backup")
        assertEquals(1, state.entries.size)

        val later = Rig(scope, store)
        later.access.unplug()
        later.library.open()
        settle()
        assertEquals(entry.id, later.state.unfinished.singleOrNull()?.entry?.id)
        later.model.restore(entry.id)
        settle()
        assertEquals(0, later.full.begun)
        later.access.plugIn(null)
        later.full.look = FullRestoreLook(hasBootloader = true, isItsOwn = false, isWaiting = true)
        settle()
        assertEquals(true, later.state.unfinished.single().canGoOn)
        later.model.restore(entry.id)
        settle()
        assertNull(later.state.question)
        assertEquals(1, later.full.done)
        assertEquals(emptyList(), later.state.unfinished)
        assertFalse("unfinished-restore" in store.files)
    }

    @Test
    fun anFm1ThatWorksIsNeverWrittenOverWithoutAsking() = run {
        val entry = take("All.bin", FULL)
        full.unplugsAfter = 1
        model.restore(entry.id)
        settle()
        model.answer(true)
        settle()
        model.dismiss()
        full.unplugsAfter = null
        access.plugIn(null) // (another one, which hasn't said what it runs)
        settle()
        model.restore(entry.id)
        settle()
        assertNotNull(state.question)
        assertEquals(1, full.begun)
        model.answer(false)
        access.firmware.value = SPOOL8
        settle()
        assertEquals(true, state.unfinished.single().isOver)
        assertEquals(false, state.unfinished.single().canGoOn)
        model.forget(entry.id)
        settle()
        assertEquals(emptyList(), state.unfinished)
        assertFalse("unfinished-restore" in store.files)
    }

    @Test
    fun aRefusalBeforeAnythingChangedLeavesNothingToFinish() = run {
        val entry = take("All.bin", FULL)
        full.refusal = FullRestoreException("It plays. Nothing changed.", isCutOff = false)
        model.restore(entry.id)
        settle()
        model.answer(true)
        settle()
        assertEquals("It plays. Nothing changed.", state.error)
        assertEquals(emptyList(), state.unfinished)
        assertFalse("unfinished-restore" in store.files)
        full.refusal = FullRestoreException("It stopped half way.", isCutOff = true)
        model.restore(entry.id)
        settle()
        model.answer(true)
        settle()
        assertEquals(entry.id, state.unfinished.single().entry.id)
        assertTrue("unfinished-restore" in store.files)
    }

    private val first = UnitId("00112233445566ff")
    private val second = UnitId("ffeeddccbbaa9988")
    private val Rig.waiting get() = state.unfinished.map { it.entry.what.name }

    /** [name] goes on the FM-1 [on], and is cut off when [unplugsAfter] says so. */
    private suspend fun Rig.putBack(entry: LibraryEntry, on: UnitId?, unplugsAfter: Int? = null, isWaiting: Boolean = false) {
        full.look = FullRestoreLook(hasBootloader = true, isItsOwn = true, isWaiting = isWaiting, unitId = on)
        full.unplugsAfter = unplugsAfter
        access.plugIn(SPOOL8.takeUnless { isWaiting })
        settle()
        model.dismiss()
        model.restore(entry.id)
        settle()
        if (state.question != null) model.answer(true)
        settle()
    }

    /** Two FM-1s, cut off one after the other. */
    private fun withTwo(test: suspend Rig.(one: LibraryEntry, two: LibraryEntry) -> Unit) = run {
        val one = take("One.bin", FULL)
        nowMs += 60_000
        val two = take("Two.bin", FULL + 2)
        putBack(one, first, unplugsAfter = 2)
        putBack(two, second, unplugsAfter = 2)
        assertEquals(listOf("One", "Two"), waiting)
        test(one, two)
    }

    @Test
    fun eachFm1HasANoteOfItsOwn() = withTwo { one, two ->
        // (also after the app was closed)
        val later = Rig(scope, store)
        later.library.open()
        settle()
        assertEquals(listOf("One", "Two"), later.waiting)
        later.putBack(one, first, isWaiting = true)
        assertEquals(listOf("Two"), later.waiting)
        assertEquals("\"One\" is back on the FM-1.", later.state.note)
        later.putBack(two, second, isWaiting = true)
        assertEquals(emptyList(), later.waiting)
        assertEquals(2, later.full.begun)
        assertFalse("unfinished-restore" in store.files)
    }

    @Test
    fun whatFailsBeforeAnythingChangedLeavesEveryNote() = withTwo { one, _ ->
        full.refusal = FullRestoreException("It plays. Nothing changed.", isCutOff = false)
        for (on in listOf(first, second, UnitId("0123"), null)) {
            putBack(one, on)
            assertEquals("It plays. Nothing changed.", state.error)
            assertEquals(listOf("One", "Two"), waiting)
            assertEquals(listOf("One", "Two"), Rig(scope, store).also { it.library.open(); settle() }.waiting)
        }
    }

    @Test
    fun anFm1ThatHasAllOfAnotherBackupWaitsForNothing() = withTwo { one, two ->
        full.look = FullRestoreLook(hasBootloader = true, isItsOwn = true, isWaiting = true, unitId = first)
        full.unplugsAfter = null
        access.plugIn(null)
        settle()
        model.restore(two.id) // (on the one that waits for the other)
        settle()
        assertEquals(two.id, state.question?.id)
        assertEquals(listOf("This FM-1 still waits for the rest of \"One\"."), state.questionNotes)
        model.answer(true)
        settle()
        assertEquals(listOf("Two"), waiting)
        putBack(one, second, unplugsAfter = 1)
        assertEquals(listOf("One"), waiting)
    }

    @Test
    fun anFm1ThatCannotBeToldApartDropsNoOthersNote() = withTwo { one, two ->
        val three = take("Three.bin", FULL + 3)
        putBack(three, null)
        assertEquals("\"Three\" is back on the FM-1.", state.note)
        assertEquals(listOf("One", "Two"), waiting)
        putBack(three, null, unplugsAfter = 1)
        assertEquals(listOf("One", "Two", "Three"), waiting)
        putBack(one, null) // (it works, so it isn't the one that waits)
        assertEquals(listOf("One", "Two", "Three"), waiting)
        putBack(three, UnitId("0123"), isWaiting = true)
        putBack(two, null, isWaiting = true)
        assertEquals(listOf("One"), waiting)
        assertEquals(0, state.unfinished.count { it.entry.id == two.id })
    }

    @Test
    fun thePersonClosesOneNoteAtATime() = withTwo { one, _ ->
        model.forget(one.id) // (no FM-1 is there, so nobody can tell)
        settle()
        assertEquals(listOf("One", "Two"), waiting)
        access.plugIn(SPOOL8)
        settle()
        model.dismiss()
        assertEquals(listOf("One", "Two"), waiting)
        model.forget(one.id)
        settle()
        assertEquals(listOf("Two"), waiting)
        assertEquals(listOf("Two"), Rig(scope, store).also { it.library.open(); settle() }.waiting)
    }

    @Test
    fun whatIsPutBackOrAskedAboutIsNotDeleted() = run {
        val all = take("All.bin", FULL)
        val gig = take("Gig.loom8", whole)
        for (entry in listOf(all, gig)) {
            var tries = 0
            val tryIt: () -> Unit = {
                tries++
                model.remove(entry.id)
                assertContains(state.error!!, "is being put back now")
                assertNotNull(state.whyNotRemoved(entry.id))
            }
            full.onStep = tryIt
            backup.onStep = tryIt
            model.restore(entry.id)
            settle()
            assertEquals(entry.id, state.question?.id)
            tryIt()
            model.answer(true)
            settle()
            assertTrue(tries > 4)
            assertEquals(2, state.entries.size)
            assertNull(state.whyNotRemoved(entry.id))
        }
        model.restore(all.id)
        settle()
        model.remove(gig.id) // (another one can go)
        model.answer(false)
        model.remove(all.id)
        settle()
        assertEquals(emptyList(), state.entries)
    }

    @Test
    fun nothingLeadsAwayOnlyWhileAFullBackupIsWritten() = run {
        val all = take("All.bin", FULL)
        val gig = take("Gig.loom8", whole)
        val held = ArrayList<Boolean>()
        val watch: () -> Unit = { held += state.work!!.mustNotStop }
        full.onStep = watch
        backup.onStep = watch
        suspend fun restore(entry: LibraryEntry): List<Boolean> {
            held.clear()
            model.restore(entry.id)
            settle()
            assertNull(state.work) // (it asks)
            model.answer(true)
            settle()
            assertNull(state.work) // (back, refused or cut off: at once)
            return held.toList()
        }
        val lookedAndWritten = listOf(false, true, true, true, true)
        assertEquals(lookedAndWritten, restore(all))
        assertFalse(true in restore(gig))
        full.refusal = FullRestoreException("No.", isCutOff = false)
        assertEquals(listOf(false), restore(all))
        full.refusal = null
        full.unplugsAfter = 2
        assertEquals(listOf(false, true, true), restore(all))
        assertEquals(1, state.unfinished.size)
    }

    @Test
    fun whenTheNoteCannotBeWrittenNothingIsBegun() = run {
        val entry = take("All.bin", FULL)
        model.restore(entry.id)
        settle()
        store.failsAfter = 2 // (the entry and its file are the two before)
        model.answer(true)
        settle()
        assertEquals(0, full.begun)
        assertNotNull(state.error)
    }

    @Test
    fun oneProjectFromOutsideGoesToTheOtherPage() = run {
        exchange.toTake = TakenFile("Song.loom8", fileOf(project(0, 5)))
        model.take()
        settle()
        assertEquals("\"Song\" is one project. It's on the Projects tab now.", state.note)
        assertEquals(emptyList(), state.entries)
        assertEquals(5L, library.entries.value.single().what.checksum)
    }
}
