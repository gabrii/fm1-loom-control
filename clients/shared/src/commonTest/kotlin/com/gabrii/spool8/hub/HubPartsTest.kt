package com.gabrii.spool8.hub

import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.backup.Fm1Backup
import com.gabrii.spool8.backup.NO_FULL_RESTORE
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.backup.whyNotRemoved
import com.gabrii.spool8.backup.whyNotRestored
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition.STANDARD
import com.gabrii.spool8.projects.ProjFm1
import com.gabrii.spool8.projects.ProjFrame
import com.gabrii.spool8.projects.ProjParts
import com.gabrii.spool8.projects.projectMark
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.ReleaseSite
import com.gabrii.spool8.update.UpdateStep
import com.gabrii.spool8.update.fullbackup.TestFlash
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.UPGRADE
import com.gabrii.spool8.update.sleep
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/** The app's hub as the platforms make it, with a session whose FM-1 answers an install and the messages for projects. */
class HubPartsTest {
    private val rig = SessionRig().start()
    private val cable = Fm1OnCable(rig, runs = "FM-1_10004800")
    private val fm1 = cable.fm1
    private val its = ProjFm1(isSd = false) { rig.loop.nowMs() }.apply {
        save(0, ProjParts.simA)
        save(1, ProjParts.simB)
    }

    /** When it was asked something for its projects. */
    private val asked = mutableListOf<Long>()
    private val exchange = FakeExchange()
    private val store = MemoryStore()
    private var now = 1_798_900_000_000L

    /** A whole backup takes a second. */
    private class Saves(val real: Fm1Backup) : Fm1Backup by real {
        override suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
            line.pause(1_000)
            return vector("standard")
        }
    }

    private val parts = HubParts(
        HubPlatform(ReleaseSite(isRealSize = true), store, exchange, now = { now++ }),
        CoroutineScope(SupervisorJob() + LoopDispatcher(rig.loop)),
        ReleaseFeed(ReleaseSite(isRealSize = true), store, ReleaseSite.AT, emptyList()),
        FileLibrary(store, { now++ }, { sha256Hex(it) }),
        ::Saves, EmptyCoroutineContext, { rig.loop.sleep(it) },
    )
    private val hub = parts.hub
    private val update get() = hub.update.state.value
    private val projects get() = hub.projects.state.value
    private val backups get() = hub.backups.state.value

    init {
        // (each of its answers takes a while, as over a real cable)
        cable.firmware = { message ->
            if (!ProjFrame.isOne(message)) false else {
                asked += rig.loop.nowMs()
                rig.loop.postDelayed(LoopTask { cable.say(its.take(message)!!) }, 100)
                true
            }
        }
        parts.onSession(rig.session)
        rig.loop.run(10_000)
    }

    private fun tap(ms: Long = 0, what: SpoolHub.() -> Unit) {
        rig.loop.post { hub.what() }
        rig.loop.run(ms)
    }

    private fun runUntil(what: String, isSo: () -> Boolean) {
        repeat(60_000) {
            if (isSo()) return
            rig.loop.run(10)
        }
        throw AssertionError("never: $what")
    }

    private fun sentAnInstall() = fm1.toFm1.any { it.contentEquals(UPGRADE) }

    @Test
    fun anInstallWhileAProjectIsCopiedWaitsForThePersonToAskAgain() {
        tap(5_000) { projects.setShown(true) }
        assertEquals(listOf(projectMark(ProjParts.simA), projectMark(ProjParts.simB), null), projects.onFm1?.map { it.project?.checksum })
        tap(100) { projects.saveHere(0) }
        assertEquals(0, projects.work?.slot)
        tap(1_000) { update.install(STANDARD) }
        assertEquals(InstallProblem.BUSY.text, update.work?.error)
        assertTrue(!sentAnInstall())

        runUntil("the copy is done") { projects.work == null }
        assertEquals("Project 1 is saved here.", projects.note)
        assertNull(projects.error)
        tap { update.install(STANDARD) }
        runUntil("the install ends") { update.work?.isRunning == false }
        assertEquals("${update.work?.error}", UpdateStep.DONE, update.work?.step)
        assertEquals("FM-1_10004900", fm1.runs)
    }

    /** At every step of it, and between two uses of the FM-1 too: whatever the pages are asked for, none of it goes to the FM-1. */
    @Test
    fun nothingOfThePagesGoesToTheFm1WhileAnInstallIsOnItsWay() {
        tap(5_000) { projects.setShown(true) }
        val before = asked.size
        tap { update.install(STANDARD) }
        val steps = mutableSetOf<UpdateStep>()
        runUntil("the install ends") {
            update.work?.let { steps += it.step }
            if (update.work?.isRunning == true) {
                assertEquals(BUSY_ELSEWHERE, backups.cannotSave)
                tap { projects.saveHere(0) }
                assertEquals("${update.work?.step}", 0, library().count { it.what.kind == EntryKind.PROJECT })
                tap { projects.look() }
                tap { backups.save() }
            }
            update.work?.isRunning == false
        }
        assertEquals("${update.work?.error}", UpdateStep.DONE, update.work?.step)
        assertTrue("$steps", steps.containsAll(listOf(UpdateStep.DOWNLOADING, UpdateStep.SAVING, UpdateStep.INSTALLING, UpdateStep.RESTARTING)))
        val end = rig.loop.nowMs()
        assertEquals("asked for its projects", 0, asked.drop(before).count { it < end })
        assertEquals("the install's own backup", 1, library().size)

        // and then they have it again
        rig.loop.run(10_000)
        assertNull(backups.cannotSave)
        tap(20_000) { projects.saveHere(1) }
        assertEquals("${projects.error}", "Project 2 is saved here.", projects.note)
    }

    /** The updater knows which ones they are, and the page's model asks it. */
    @Test
    fun whatAnInstallSavedCannotBeDeletedBeforeItIsDone() {
        tap { backups.save() }
        runUntil("a backup is there") { backups.work == null && backups.entries.size == 1 }
        val other = backups.entries.single()
        tap { update.install(STANDARD) }
        runUntil("the install saved its own") { backups.entries.size == 2 }
        val its = backups.entries.single { it.id != other.id }
        fun assertRefused(why: String) {
            tap(100) { backups.remove(its.id) }
            assertEquals(why, backups.error)
            assertEquals(why, backups.whyNotRemoved(its.id))
            assertTrue(its in backups.entries)
        }
        while (fm1.loader == null) {
            assertRefused("An install needs this backup now. Delete it when that is done.")
            rig.loop.run(1_000)
        }
        fm1.unplug()
        runUntil("the install is cut off") { update.work?.error != null }
        assertRefused("The FM-1 still needs this backup. Finish the install first.")
        assertNull(backups.whyNotRemoved(other.id))
        tap(100) { backups.remove(other.id) }
        assertEquals("another one can go", listOf(its), backups.entries)

        fm1.plug()
        rig.loop.run(20_000)
        assertRefused("The FM-1 still needs this backup. Finish the install first.")
        tap { update.install(STANDARD) }
        runUntil("the install ends") { update.work?.isRunning == false }
        assertEquals("${update.work?.error}", UpdateStep.DONE, update.work?.step)
        tap(100) { backups.remove(its.id) }
        assertEquals(0, backups.entries.size)
    }

    private fun library() = projects.here + backups.entries

    /** It looks by itself, whenever the link comes back: also right after work of the pages. */
    @Test
    fun aLookOfTheUpdaterFailsNoneOfThePagesWork() {
        tap(5_000) { projects.setShown(true) }
        for (slot in 0..1) {
            tap(310) { update.check() }
            tap(20_000) { projects.saveHere(slot) }
            assertNull(projects.error)
        }
        for (after in 0L..900L step 50) {
            tap { backups.save() }
            runUntil("the backup is there") { backups.work == null }
            assertNull(backups.error)
            tap(after) { update.check() }
        }
        assertEquals("one a round", 19, backups.entries.size)
        assertEquals("0.48", update.fm1?.version)
    }

    @Test
    fun aFullBackupFromAFileIsKnown() {
        fun take(name: String, file: ByteArray) {
            exchange.toTake = TakenFile(name, file)
            tap(100) { backups.take() }
        }
        take("fm1-20270102-113200.bin", TestFlash.of("FM-1_015\u0000", bootloader = "2.4"))
        val full = backups.entries.single()
        assertEquals(EntryKind.FULL_BACKUP, full.what.kind)
        assertEquals("fm1-20270102-113200", full.what.name)
        assertEquals("M-VAVE's firmware" to "V15", full.what.firmware to full.what.version)
        assertEquals("m-bootloader 2.4", full.what.bootloader)
        assertNull("it isn't in the file", full.what.unitId)
        assertEquals("the page has no button that does nothing", NO_FULL_RESTORE, backups.whyNotRestored(full))

        // as large, and nothing that an FM-1 could start
        take("holiday.bin", ByteArray(0x100000) { (it * 7).toByte() })
        assertEquals(1, backups.entries.size)
        assertTrue(!backups.error.isNullOrEmpty())
        take("short.bin", TestFlash.of("FM-1_015\u0000").copyOf(0xFFFFF))
        assertEquals(1, backups.entries.size)
    }
}
