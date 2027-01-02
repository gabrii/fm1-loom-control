package com.gabrii.spool8.update

import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.Fm1OnCable
import com.gabrii.spool8.hub.HubFm1
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.fullbackup.FullBackup
import com.gabrii.spool8.update.fullbackup.FullBackupNotice
import com.gabrii.spool8.update.fullbackup.FullBackupProblem
import com.gabrii.spool8.update.fullbackup.FullCopy
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.ReadRequest
import com.gabrii.spool8.update.install.WRITTEN
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * From the offer to the end with nothing made up but the site, the disk and the FM-1: the session's own line as the hub has it, the
 * real full backup and the real installer.
 */
class InstallFromOfferTest {
    private val rig = SessionRig().start()
    private val cable = Fm1OnCable(rig, runs = "FM-1_10004800")
    private val fm1 = cable.fm1
    private val site = ReleaseSite(isRealSize = true)
    private val store = MemoryStore()
    private val library = FileLibrary(store, now = { 0 }, sum = { sha256Hex(it) })
    private val backup = FakeBackup()
    private val scope = CoroutineScope(SupervisorJob() + LoopDispatcher(rig.loop))
    private val hubs = HubFm1(scope).also { it.onSession(rig.session) }
    private val updater = Updater(
        scope, hubs, hubs.says, ReleaseFeed(site, store, ReleaseSite.AT, emptyList()), library, store, FakeExchange(), backup,
        FakeSounds(), FullCopy { hubs.transport.value }, InstallTools(), EmptyCoroutineContext, { rig.loop.sleep(it) },
    )

    private fun install(ms: Long) {
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        rig.loop.run(ms)
    }

    @Test
    fun fromTheOfferToTheEnd() {
        rig.loop.run(10_000)
        assertEquals("SPOOL-8" to "0.48", updater.state.value.fm1?.let { it.name to it.version })
        assertEquals("0.49", updater.state.value.offer?.version)
        install(300_000)
        val work = updater.state.value.work!!
        assertEquals("${work.error}", UpdateStep.DONE, work.step)
        assertNull(work.error)
        assertEquals("FM-1_10004900", fm1.runs)
        assertNull(fm1.loader)
        assertEquals("SPOOL-8 0.49", library.entries.value.single().what.savedBefore)
        assertEquals("0.49", updater.state.value.fm1?.version)
        assertNull("it has the newest", updater.state.value.offer)
        assertFalse(rig.session.fm1.isTaken.value)
    }

    /** M-VAVE's firmware gives nothing by itself, and LOOM-8 its projects too. */
    @Test
    fun aFirstInstallBeginsWithAFullBackup() {
        for (runs in listOf("FM-1_015", "FM-1_10004700")) InstallFromOfferTest().apply {
            cable.plugInOneWith(runs)
            rig.loop.run(10_000)
            val state = updater.state.value
            assertEquals(runs, state.fm1?.identity)
            assertTrue("$runs: ${state.fm1} ${state.whyNot} ${state.aboutFullBackup}", FullBackupNotice.PAUSES.text in state.aboutFullBackup)
            assertTrue(FullBackupNotice.PRIVATE.text in state.aboutFullBackup)
            install(600_000)
            val work = updater.state.value.work!!
            assertEquals("$runs: ${work.error}", UpdateStep.DONE, work.step)
            assertNull(work.notSaved)
            val kinds = if (runs == "FM-1_015") listOf(EntryKind.FULL_BACKUP) else listOf(EntryKind.BACKUP, EntryKind.FULL_BACKUP)
            assertEquals(kinds, work.backups.map { it.what.kind })
            val copy = work.backups.last()
            assertTrue(store.files.values.any { it.contentEquals(fm1.memory) })
            assertEquals("SPOOL-8 0.49", copy.what.savedBefore)
            assertEquals("0102030405060708", copy.what.unitId?.hex)
            assertEquals("FM-1_10004900", fm1.runs)
            assertFalse(hubs.isTaken.value)
        }
    }

    /** It's in the helper when the cable goes: nobody can do anything with it until it's back. */
    @Test
    fun aCableThatIsPulledInTheFullBackup() {
        cable.plugInOneWith("FM-1_015")
        rig.loop.run(10_000)
        var left = 1_000
        fm1.cable = { _, message -> if (fm1.isHelper && --left == 0) null.also { fm1.unplug() } else message }
        install(60_000)
        val work = updater.state.value.work!!
        assertEquals("${FullBackupProblem.LOST.text} ${FullBackup.AWAY}", work.error)
        assertNull(work.leaves)
        assertEquals("FM-1_015", fm1.runs)
        assertTrue(library.entries.value.isEmpty())
        assertFalse(hubs.isTaken.value)
    }

    @Test
    fun andWhenTheCableIsPulledWhileItWrites() {
        fm1.isLoaderFast = false
        rig.loop.run(10_000)
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        val before = fm1.flash.copyOf()
        while (fm1.flash.contentEquals(before)) rig.loop.run(10)
        assertEquals("Writing", updater.state.value.work?.detail)
        fm1.unplug()
        rig.loop.run(6_000)
        val work = updater.state.value.work!!
        assertEquals(InstallProblem.LOST.text, work.error)
        assertEquals(Updater.WAITS, work.leaves)
        assertFalse(rig.session.fm1.isTaken.value)

        fm1.plug()
        // (an older loader takes longer to say where it ends)
        rig.loop.run(20_000)
        assertEquals(UpdateSign.CUT_OFF, updater.state.value.sign)
        assertEquals(listOf(MirrorEdition.STANDARD), updater.state.value.editions)
        install(300_000)
        assertEquals(UpdateStep.DONE, updater.state.value.work?.step)
        assertEquals("FM-1_10004900", fm1.runs)
    }

    /** All was written, and the cable went before the FM-1 heard that it's done: it asks that for a minute. */
    @Test
    fun andWhenOnlyItsLastQuestionIsLeft() {
        rig.loop.run(10_000)
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        fm1.cable = { _, message -> if (ReadRequest.of(message)?.at == WRITTEN) null.also { fm1.pullOut() } else message }
        while (fm1.transport == ActiveFm1Transport.USB || fm1.loader == null || fm1.written.isEmpty()) rig.loop.run(10)
        rig.loop.run(8_000)
        assertEquals(InstallProblem.LOST.text, updater.state.value.work?.error)
        assertTrue(store.files.keys.containsAll(listOf("begun-install.json", CutOffInstalls.FILE)))
        fm1.cable = { _, message -> message }
        fm1.plugIn()
        rig.loop.run(30_000)
        val state = updater.state.value
        assertEquals("${state.work?.error}", UpdateStep.DONE, state.work?.step)
        assertEquals("0.49", state.fm1?.version)
        assertEquals("FM-1_10004900", fm1.runs)
        assertTrue("${store.files.keys}", store.files.keys.none { it == "begun-install.json" || it == CutOffInstalls.FILE })
    }

    /** It answers nothing else meanwhile. A page that is opened then doesn't begin it again. */
    @Test
    fun anOlderLoaderIsLookedAtForAsLongAsItTakes() {
        fm1.loader = "ota-FM-1_900"
        fm1.loadersEnd = STANDARD_ENDS
        fm1.isLoaderFast = false
        cable.follow()
        val from = rig.loop.nowMs()
        var isOpened = false
        while (updater.state.value.sign != UpdateSign.CUT_OFF) {
            rig.loop.run(50)
            val (state, at) = updater.state.value to rig.loop.nowMs() - from
            assertTrue("$at ms", at < 15_000)
            if (state.sign == UpdateSign.CUT_OFF) break
            assertNull("$at ms: it isn't known yet", state.fm1)
            assertFalse(state.mustSayEdition)
            assertTrue("$at ms: it says that it's looking", state.isLooking || at < 1_000)
            if (!isOpened && at > 5_000) {
                isOpened = true
                rig.loop.post { updater.check() }
            }
        }
        assertTrue("that took long enough to be told: ${rig.loop.nowMs() - from} ms", rig.loop.nowMs() - from > 5_000)
        assertEquals(listOf(MirrorEdition.STANDARD), updater.state.value.editions)
    }

    /** What another phone began: the FM-1 tells which edition it was, and is given no other. */
    @Test
    fun andWhenAnotherPhoneBeganIt() {
        fm1.loader = "ota-FM-1_900"
        fm1.loadersEnd = CARD_ENDS
        cable.follow()
        rig.loop.run(20_000)
        val state = updater.state.value
        assertEquals(listOf(MirrorEdition.SD_CARD), state.editions)
        assertFalse(state.mustSayEdition)
        assertNull(state.whyNot)
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        rig.loop.run(30_000)
        assertEquals(Updater.OTHER_EDITION, updater.state.value.work?.error)
        assertEquals("ota-FM-1_900", fm1.loader)
        rig.loop.post { updater.install(MirrorEdition.SD_CARD) }
        rig.loop.run(600_000)
        assertEquals("${updater.state.value.work?.error}", UpdateStep.DONE, updater.state.value.work?.step)
        assertEquals("FM-1_16004900", fm1.runs)
        assertNull(fm1.loader)
    }
}
