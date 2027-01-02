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
import com.gabrii.spool8.link.le32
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

/** The projects page over the FM-1's own messages for projects, with an FM-1 that answers them as they are specified. */
class PageOverLinkTest {
    private class Rig(scope: CoroutineScope, isSd: Boolean, private val on: ActiveFm1Transport, knowsProjects: Boolean) {
        val clock = ProjClock()
        val fm1 = ProjFm1(isSd) { clock.now }

        /** The link goes at this message of the next write, and only comes back with [plugIn]. */
        var cutAt = Int.MAX_VALUE

        /** Only its answer doesn't come any more. */
        var isHeard = false
        private val access: FakeAccess = FakeAccess { use ->
            // (one that is for reads doesn't wait for a link that went)
            val line = ProjLine(fm1.takeIf { knowsProjects }, clock, on, if (cutAt < Int.MAX_VALUE) LineUse.BESIDE else use)
            if (use == LineUse.ALONE) line.cutAt = cutAt
            line.isHeard = isHeard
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

        suspend fun plugIn() {
            cutAt = Int.MAX_VALUE
            access.plugIn(runs, on)
            settle()
        }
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
        assertEquals("\"New\" replaced project 1 on the FM-1.", state.note)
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
        plugIn()
        page.tryAgain()
        settle()
        assertEquals("\"New\" replaced project 3 on the FM-1.", state.note)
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
        assertContains(state.error!!, "Move one here first")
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

    /** The link goes at each message of a move, before it is heard or before its answer is: the project is never nowhere. */
    @Test
    fun aMoveThatIsCutOffAnywhereIsGoneOnFrom() {
        for (heard in listOf(false, true)) {
            var at = 0
            var isWhole = false
            while (!isWhole) {
                at++
                run {
                    fm1.save(2, ProjParts.simA)
                    fm1.open = 0
                    open()
                    cutAt = at
                    isHeard = heard
                    page.moveHere(2)
                    settle()
                    isWhole = state.error == null
                    val isThere = projectMark(fm1.slots[2]) == projectMark(ProjParts.simA)
                    val kept = library.entries.value
                    assertTrue(isThere || kept.single().what.checksum == projectMark(ProjParts.simA), "$at")
                    if (!isWhole) {
                        plugIn()
                        page.tryAgain()
                        settle()
                    }
                    assertContains(state.note!!, "Its place on the FM-1 is empty", message = "$at")
                    assertEquals(0L, projectMark(fm1.slots[2]))
                    assertEquals(bodyOf(ProjParts.simA), bodyOf(partsIn(library.read(library.entries.value.single().id))))
                }
            }
            assertTrue(at > 20, "$at")
        }
    }

    @Test
    fun noRoomIsMadeByMovingOne() = run {
        fun big(n: Int): List<ByteArray> {
            val patterns = le32(2) + le32(9) + le32(9) + le32((3_840L - 4) * (n - 1) - 12) + ByteArray(3_840 - 16)
            return listOf(ProjParts.simB[0], patterns) + List(n - 2) { le32(2) + ByteArray(3_836) } + List(8 - n) { ByteArray(0) }
        }
        fm1.save(0, big(7))
        fm1.save(1, big(6))
        fm1.save(2, big(4))
        open()
        val entry = take("Big", oneProjectFile(0, big(7), isSd = false))
        put(entry, 1)
        yes()
        assertContains(state.error!!, "The FM-1 has no room for this project. Move one here first")
        assertEquals(bodyOf(big(6)), bodyOf(fm1.slots[1]))
        page.moveHere(1)
        settle()
        assertEquals(projectMark(big(6)), library.entries.value.first { it.id != entry.id }.what.checksum)
        assertEquals(0L, projectMark(fm1.slots[1]))
        put(entry, 1)
        assertNull(assertNotNull(state.question).replaces)
        yes()
        assertEquals("\"Big\" is on the FM-1 as project 2 now.", state.note)
        assertEquals(bodyOf(big(7)), bodyOf(fm1.slots[1]))
    }

    private val CHANGED =
        "Project 3 was opened or saved again on the FM-1 in the meantime. It stays there, and the copy here was made before that."

    /** The same word from the FM-1, and the copy here is as good as it was. */
    @Test
    fun whatIsOpenedOnTheFm1BetweenTheCopyAndTheRemovalStays() = run {
        fm1.save(2, ProjParts.simA)
        fm1.open = 0
        open()
        fm1.beforeEnd = { fm1.open = 2 }
        page.moveHere(2)
        settle()
        assertEquals(CHANGED, state.error)
        assertEquals(bodyOf(ProjParts.simA), bodyOf(fm1.slots[2]))
        assertEquals(projectMark(ProjParts.simA), library.entries.value.single().what.checksum)
        page.tryAgain()
        settle()
        assertContains(state.error!!, LinkProjects.isOpen(2))
        assertEquals(bodyOf(ProjParts.simA), bodyOf(fm1.slots[2]))
    }

    @Test
    fun whatIsSavedOnTheFm1BetweenTheCopyAndTheRemovalStays() = run {
        fm1.save(2, ProjParts.simA)
        fm1.open = 0
        open()
        page.moveHere(2)
        while (library.entries.value.isEmpty()) yield()
        fm1.save(2, ProjParts.simB)
        settle()
        assertEquals(CHANGED, state.error)
        assertEquals(bodyOf(ProjParts.simB), bodyOf(fm1.slots[2]))
        fm1.isPlaying = true
        page.tryAgain()
        settle()
        assertContains(state.error!!, "Stop the music on the FM-1 first. Project 3 is saved here, and still on the FM-1 too.")
        fm1.isPlaying = false
        page.tryAgain()
        settle()
        assertEquals(0L, projectMark(fm1.slots[2]))
        assertEquals(setOf(projectMark(ProjParts.simA), projectMark(ProjParts.simB)), library.entries.value.map { it.what.checksum }.toSet())
    }

    @Test
    fun theOneThatWasOpenedMeanwhileStays() = run {
        fm1.save(2, ProjParts.simA)
        open()
        fm1.open = 2
        page.moveHere(2)
        settle()
        assertContains(state.error!!, "Project 3 is open. Open another one on the FM-1 first.")
        assertEquals(bodyOf(ProjParts.simA), bodyOf(fm1.slots[2]))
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
