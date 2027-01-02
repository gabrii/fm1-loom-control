package com.gabrii.spool8.projects

import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.hub.FakeExchange
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.Loom8Files
import com.gabrii.spool8.hub.SPOOL8
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.protocol.BleMidiDecoder
import com.gabrii.spool8.protocol.BleMidiEncoder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * [fm1] at the other end of Bluetooth: each message in packets of [mtu] - 3 bytes, a few of them at each turn of the link, every
 * [turnMs], and between its answers all else that it says: its meters and its screen.
 */
private class FarFm1(private val rig: SessionRig, val fm1: ProjFm1, private val mtu: Int, private val turnMs: Long) {
    private val toFm1 = ArrayDeque<ByteArray>()
    private val toApp = ArrayDeque<ByteArray>()
    private val heard = BleMidiDecoder()
    private val said = BleMidiDecoder()

    /** One message waits while it's busy, and no more (base's chip/usb.c). */
    private var waits: ByteArray? = null
    private var isUp = false
    private val turn = LoopTask(::onTurn)
    private val work = LoopTask(::answer)
    private var chatterAt = 0L

    /** Those so far, both ways. */
    var packets = 0
        private set
    var longest = 0
        private set
    var isLost: (n: Int) -> Boolean = { false }

    /** At this packet the link goes, and comes back after [awayMs], if the app reaches for it then. Null: it stays away. */
    var cutAt = Int.MAX_VALUE
    var awayMs: Long? = null

    fun link() {
        listOf(toFm1, toApp).forEach { it.clear() }
        heard.reset()
        said.reset()
        waits = null
        rig.ble.onSent = { if (isUp) toFm1 += BleMidiEncoder.encode(it, rig.loop.nowMs(), mtu - 3) }
        isUp = true
        rig.linkBle()
        rig.loop.postDelayed(turn, turnMs)
    }

    private fun onTurn() {
        repeat(4) { toFm1.pass { heard.decode(it, ::take) } }
        repeat(2) { toApp.pass { said.decode(it, rig.ble::says) } }
        if (!isUp) return
        if (rig.loop.nowMs() >= chatterAt && toApp.size < 8) {
            chatterAt = rig.loop.nowMs() + 67
            say(lcp(0x42, 40))
            say(lcp(0x57, 89))
        }
        rig.loop.postDelayed(turn, turnMs)
    }

    private fun ArrayDeque<ByteArray>.pass(arrives: (ByteArray) -> Unit) {
        val packet = (if (isUp) removeFirstOrNull() else null) ?: return
        longest = maxOf(longest, packet.size)
        if (++packets == cutAt) return cut()
        if (!isLost(packets)) arrives(packet)
    }

    private fun cut() {
        isUp = false
        rig.loop.cancel(work)
        rig.ble.lose()
        awayMs?.let { rig.loop.postDelayed(LoopTask { if (rig.ble.reconnects) rig.loop.post(::link) }, it) }
    }

    private fun take(message: ByteArray) {
        if (!ProjFrame.isOne(message) || waits != null) return
        waits = message
        rig.loop.postDelayed(work, 8)
    }

    private fun answer() {
        val answer = fm1.take(waits ?: return)
        waits = null
        answer?.let(::say)
    }

    private fun say(message: ByteArray) {
        toApp += BleMidiEncoder.encode(message, rig.loop.nowMs(), mtu - 3)
    }

    private fun lcp(type: Int, n: Int) =
        byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 1, type.toByte()) + ByteArray(n) { (it * 7 and 127).toByte() } + 0xF7.toByte()
}

/** The projects page over Bluetooth as it really is: small packets that get lost, a slow link that goes, and the FM-1's other messages. */
class OverBluetoothTest {
    private class Rig(mtu: Int, turnMs: Long) {
        private val rig = SessionRig().start()
        val fm1 = ProjFm1(isSd = false) { rig.loop.nowMs() }
        val far = FarFm1(rig, fm1, mtu, turnMs)
        private val scope = CoroutineScope(LoopDispatcher(rig.loop))
        private val exchange = FakeExchange()
        private val bank = PlainBank()
        private val card = PlainCard()
        private val library = FileLibrary(MemoryStore(), { rig.loop.nowMs() }, { sha256Hex(it) })
        private val link = LinkProjects(bank::names)
        private val usb = UsbProjects(bank, card)
        val page = ProjectMover(
            scope, Fm1Work(rig.session.fm1, MutableStateFlow(SPOOL8), scope), library, exchange, Loom8Files(UsbBackup(bank, card), bank, card),
            { ProjectsLink.on(it, link, usb) }, { rig.loop.nowMs() },
        )
        val state get() = page.state.value
        private val now get() = rig.loop.nowMs()

        /** Until what is being written is, or isn't. */
        fun finish() {
            while (state.work != null) rig.loop.run(20)
        }

        /** Until the page has nothing more to do, and how long that took. */
        fun settle(): Long {
            val from = now
            var still = 0
            while (still < 3) {
                rig.loop.run(20)
                still = if (state.work != null || state.isLooking) 0 else still + 1
                check(now - from < 600_000) { "It never ends" }
            }
            return now - from - 60
        }

        fun open() {
            fm1.save(0, ProjParts.tiny)
            fm1.save(2, ProjParts.simA)
            far.link()
            page.setShown(true)
            settle()
        }

        /** As far as the question whether simB may replace what is in the third place. */
        fun ask(): LibraryEntry {
            exchange.toTake = TakenFile("New.loom8", oneProjectFile(0, ProjParts.simB, isSd = false))
            page.take()
            settle()
            val entry = library.entries.value.single { it.what.name == "New" }
            page.putOnFm1(entry.id, 2)
            settle()
            assertNotNull(state.question)
            return entry
        }

        val isOld get() = bodyOf(fm1.slots[2]) == bodyOf(ProjParts.simA)
        val isNew get() = bodyOf(fm1.slots[2]) == bodyOf(ProjParts.simB)

        /** The page shows what the FM-1 has, or nothing. */
        fun assertTruth(at: String) {
            assertTrue("$at: half of a project", isOld || isNew)
            state.onFm1?.let { assertEquals(at, projectMark(fm1.slots[2]), it[2].project?.checksum) }
        }
    }

    private val links = listOf(23 to 11L, 23 to 45L, 128 to 15L, 185 to 30L, 247 to 11L, 247 to 45L)

    @Test
    fun aProjectIsReplacedInPacketsOfEverySize() {
        for ((mtu, turnMs) in links) {
            Rig(mtu, turnMs).run {
                open()
                assertEquals(listOf(ProjParts.tiny, null, ProjParts.simA).map { it?.let(::projectMark) }, state.onFm1?.map { it.project?.checksum })
                ask()
                page.answer(true)
                val took = settle()
                assertEquals("\"New\" replaced project 3 on the FM-1.", state.note)
                assertTrue("in packets of $mtu", isNew)
                assertTruth("in packets of $mtu")
                // (a message with 192 bytes of a project is one of 236 as it goes: in one packet, where the FM-1 gets what it asks for)
                assertEquals("the longest packet of $mtu", minOf(mtu - 3, 236), far.longest)
                assertTrue("$took ms in packets of $mtu, a turn every $turnMs", took < if (mtu < 128) 60_000 else 20_000)
            }
        }
    }

    /** What gets lost is asked for again. */
    @Test
    fun noLostPacketHarmsAProject() {
        for (mtu in listOf(23, 128, 247)) {
            for (every in listOf(7, 23, 50).filter { mtu > 23 || it > 7 }) {
                for (first in 0 until 5) {
                    Rig(mtu, 15).run {
                        open()
                        ask()
                        far.isLost = { it % every == first }
                        page.answer(true)
                        settle()
                        far.isLost = { false }
                        val at = "one in $every of $mtu bytes, from $first"
                        // (with tiny packets, each message is so many that none gets through)
                        if (mtu > 23 || every > 23) assertNull(at, state.error)
                        if (state.error == null) assertTrue(at, isNew)
                        page.look()
                        settle()
                        assertTruth(at)
                    }
                }
            }
        }
    }

    /** At each packet of a replacement the link goes and comes back by itself: it goes on where it was. */
    @Test
    fun aLinkThatComesBackGoesOnWithIt() = atEachCut(247, step = 1) { at ->
        far.awayMs = 2_000
        page.answer(true)
        settle()
        assertEquals(at, "\"New\" replaced project 3 on the FM-1.", state.note)
        assertTrue(at, isNew)
        assertTruth(at)
    }

    /** And if it stays away, the FM-1 has the old one or the new one, the page says which as soon as it can, and a new try does it. */
    @Test
    fun aLinkThatStaysAwayLeavesOneOfTheTwo() {
        for ((mtu, step) in listOf(247 to 1, 23 to 31)) {
            atEachCut(mtu, step) { at ->
                far.awayMs = null
                page.answer(true)
                settle()
                // (the last ones come when it has said that it's done)
                if (state.error == null) return@atEachCut assertTrue(at, isNew)
                assertContains(state.error!!, "try again", ignoreCase = true)
                assertNull(at, state.onFm1)
                assertTruth(at)
                far.link()
                settle()
                assertNotNull(state.onFm1, at)
                assertTruth(at)
                assertTrue(at, state.canTryAgain)
                page.tryAgain()
                settle()
                assertEquals(at, "\"New\" replaced project 3 on the FM-1.", state.note)
                assertTrue(at, isNew)
                assertTruth(at)
            }
        }
    }

    /** It stands, and nothing gets through any more: nobody knows whether the last message was heard, until the FM-1 is asked. */
    @Test
    fun aLinkThatOnlyFallsSilentIsAskedAgain() {
        for (isDone in listOf(false, true)) {
            Rig(247, 15).run {
                open()
                ask()
                fm1.beforeEnd = { far.isLost = { true } }
                if (!isDone) fm1.refuses[ProjOp.END] = ProjCode.BUSY.ordinal
                page.answer(true)
                finish()
                assertNotNull(state.error)
                far.isLost = { false }
                fm1.refuses.clear()
                settle()
                assertEquals(isDone, isNew)
                assertNotNull(state.onFm1)
                assertTruth("done: $isDone")
            }
        }
    }

    private fun atEachCut(mtu: Int, step: Int, test: Rig.(at: String) -> Unit) {
        fun asked() = Rig(mtu, 15).apply {
            open()
            ask()
        }
        val all = asked().run {
            val before = far.packets
            page.answer(true)
            finish()
            far.packets - before
        }
        assertTrue("$all packets", all > 100)
        for (at in 1..all step step) {
            asked().run {
                far.cutAt = far.packets + at
                test("cut at packet $at of $all, of $mtu bytes")
            }
        }
    }
}
