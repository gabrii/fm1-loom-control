package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.backup.summaries
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.FakeAccess
import com.gabrii.spool8.hub.FakeExchange
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.Loom8Files
import com.gabrii.spool8.hub.SPOOL8
import com.gabrii.spool8.hub.SPOOL8_SD
import com.gabrii.spool8.hub.settle
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.library.inTurns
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

/** The projects page over the FM-1's own messages for projects, with an FM-1 that answers them as they are specified. */
class PageOverLinkTest {
    private class Rig(scope: CoroutineScope, isSd: Boolean, private val on: ActiveFm1Transport, knowsProjects: Boolean) {
        val clock = ProjClock()
        val fm1 = ProjFm1(isSd) { clock.now }

        /** The link goes at this message of the next write, and only comes back with [plugIn]. */
        var cutAt = Int.MAX_VALUE
        private val access: FakeAccess = FakeAccess { use ->
            // (one that is for reads doesn't wait for a link that went)
            val line = ProjLine(fm1.takeIf { knowsProjects }, clock, on, if (cutAt < Int.MAX_VALUE) LineUse.BESIDE else use)
            if (use == LineUse.ALONE) line.cutAt = cutAt
            line.also { it.onCut = { unplug() } }
        }
        private val exchange = FakeExchange()
        private val bank = PlainBank()
        private val card = PlainCard()
        private var nowMs = 1_798_900_000_000L
        val library = FileLibrary(MemoryStore(), { nowMs++ }, { sha256Hex(it) })
        private val link = LinkProjects(bank::names)
        private val usb = UsbProjects(bank, card)
        private val runs = if (isSd) SPOOL8_SD else SPOOL8
        val page = ProjectMover(
            scope, Fm1Work(access, access.firmware, scope), library, exchange, Loom8Files(UsbBackup(bank, card), bank, card),
            { ProjectsLink.on(it, link, usb) }, { clock.now },
        )
        val state get() = page.state.value
        val uses get() = access.uses

        init {
            access.plugIn(runs, on)
        }

        fun plugIn() = access.plugIn(runs, on)
        private fun unplug(): Unit = access.unplug()

        suspend fun open() {
            page.setShown(true)
            settle()
        }

        suspend fun take(name: String, file: ByteArray): LibraryEntry {
            exchange.toTake = TakenFile("$name.loom8", file)
            page.take()
            settle()
            return library.entries.value.single { it.what.name == name }
        }

        suspend fun put(entry: LibraryEntry, slot: Int) {
            page.putOnFm1(entry.id, slot)
            settle()
        }

        suspend fun yes() {
            page.answer(true)
            settle()
        }
    }

    private fun run(
        isSd: Boolean = false,
        on: ActiveFm1Transport = ActiveFm1Transport.BLUETOOTH,
        knowsProjects: Boolean = true,
        test: suspend Rig.() -> Unit,
    ) = inTurns {
        val rig = Rig(this, isSd, on, knowsProjects)
        settle()
        rig.test()
    }

    private val fileB = oneProjectFile(0, ProjParts.simB, isSd = false)

    @Test
    fun aProjectGoesHereAndOneComesInItsPlaceOverBluetooth() = run {
        fm1.save(0, ProjParts.simA)
        fm1.open = 1
        open()
        assertEquals(listOf(projectMark(ProjParts.simA), null, null), state.onFm1?.map { it.project?.checksum })
        page.saveHere(0)
        settle()
        assertEquals(projectMark(ProjParts.simA), library.entries.value.single().what.checksum)
        put(take("New", fileB), 0)
        val question = assertNotNull(state.question)
        assertFalse(question.asksOnFm1 || question.losesChanges)
        yes()
        assertEquals("\"New\" is on the FM-1 as project 1 now.", state.note)
        assertEquals(bodyOf(ProjParts.simB), bodyOf(fm1.slots[0]))
        assertEquals(projectMark(ProjParts.simB), state.onFm1?.first()?.project?.checksum)
        assertEquals(1, uses.count { it == LineUse.ALONE })
    }

    @Test
    fun allSixteenOfTheCardAreReached() = run(isSd = true) {
        val parts = partsIn(vector("oneSd"), isSd = true)
        fm1.save(11, parts)
        open()
        assertEquals(16, state.onFm1?.size)
        assertNull(state.fm1Lacks)
        page.saveHere(11)
        settle()
        val entry = library.entries.value.single()
        assertEquals("Project 12", entry.what.name)
        put(entry, 4)
        // (what is on the card is told over USB only)
        assertNull(assertNotNull(state.question).missingSamples)
        yes()
        assertEquals(bodyOf(parts), bodyOf(fm1.slots[4]))
        fm1.isCardIn = false
        page.look()
        settle()
        assertContains(state.fm1Lacks!!, "card isn't in")
    }

    @Test
    fun overUsbTheCardsSamplesAreLookedFor() = run(isSd = true, on = ActiveFm1Transport.USB) {
        open()
        put(take("Encore", vector("oneSd")), 4)
        assertEquals(listOf("a.wav", "gone.wav", "keys.sfz"), state.question?.missingSamples?.map { it.sample.name })
    }

    @Test
    fun aWriteThatWasCutOffGoesOnWhereItWas() = run {
        fm1.save(2, ProjParts.simA)
        fm1.open = 0
        open()
        val entry = take("New", fileB)
        put(entry, 2)
        cutAt = 30
        yes()
        assertContains(state.error!!, "disconnected")
        assertTrue(state.canTryAgain)
        assertEquals(projectMark(ProjParts.simA), projectMark(fm1.slots[2]))
        val sent = fm1.asked.count { it == ProjOp.DATA }
        assertTrue(sent > 10)
        cutAt = Int.MAX_VALUE
        plugIn()
        settle()
        page.tryAgain()
        settle()
        assertEquals("\"New\" is on the FM-1 as project 3 now.", state.note)
        assertEquals(bodyOf(ProjParts.simB), bodyOf(fm1.slots[2]))
        assertEquals(ProjParts.simB.sumOf { (it.size + 191) / 192 }, fm1.asked.count { it == ProjOp.DATA })
    }

    @Test
    fun eachRefusalIsSaidAndWhatPassesIsTriedAgain() = run {
        fm1.save(2, ProjParts.simA)
        fm1.open = 0
        open()
        val entry = take("New", fileB)
        put(entry, 2)
        fm1.isPlaying = true
        yes()
        assertContains(state.error!!, "Stop the music")
        fm1.isPlaying = false
        fm1.refuses[ProjOp.BEGIN] = ProjCode.ROOM.ordinal
        page.tryAgain()
        settle()
        assertContains(state.error!!, "memory is full")
        assertFalse(state.canTryAgain)
        assertEquals(projectMark(ProjParts.simA), projectMark(fm1.slots[2]))
        fm1.refuses.clear()
        fm1.save(2, ProjParts.tiny) // (somebody else, on the FM-1)
        put(entry, 2)
        yes()
        val question = assertNotNull(state.question)
        assertTrue(question.hasChanged)
        assertEquals(projectMark(ProjParts.tiny), question.replaces?.checksum)
        assertTrue(library.entries.value.any { it.what.checksum == projectMark(ProjParts.tiny) })
        fm1.open = 2
        fm1.isUnsaved = true
        yes()
        assertEquals(true, state.question?.losesChanges)
        yes()
        assertEquals(bodyOf(ProjParts.simB), bodyOf(fm1.slots[2]))
    }

    @Test
    fun anOlderFirmwareSaysSoOverBluetooth() = run(knowsProjects = false) {
        open()
        assertContains(state.fm1Says!!, LinkProjects.OLDER_OVER_BLUETOOTH)
        assertEquals(listOf(LineUse.BESIDE), uses)
    }

    @Test
    fun aFilesPlaceIsNotWhereItGoes() = run {
        open()
        val entry = take("Encore", oneProjectFile(11, ProjParts.simB, isSd = false))
        assertEquals(11, Loom8File.of(library.read(entry.id)).summaries(emptyList()).single().slot)
        put(entry, 1)
        yes()
        assertEquals(listOf(false, true, false), fm1.slots.map { it[0].isNotEmpty() })
    }
}
