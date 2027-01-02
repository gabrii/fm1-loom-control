package com.gabrii.spool8.projects

import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.hub.SPOOL8
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.MutableStateFlow

/** [fm1], and between its answers all else that it says: its meters and its screen. */
private class ChattyFm1(private val fm1: ProjFm1) : FarEnd {
    /** One message waits while it's busy, and no more (base's device/ble_sysex.h). */
    private var waits: ByteArray? = null
    private var quietFor = 0L

    override fun onLink(isUp: Boolean) {
        waits = null
    }

    override fun take(message: ByteArray) {
        if (ProjFrame.isOne(message) && waits == null) waits = message
    }

    override fun says(ms: Long, waiting: Int): List<ByteArray> {
        val answer = waits?.let(fm1::take)
        waits = null
        quietFor += ms
        if (quietFor < 67 || waiting >= 8) return listOfNotNull(answer)
        quietFor = 0
        return listOfNotNull(answer, lcp(0x42, 40), lcp(0x57, 89))
    }

    private fun lcp(type: Int, n: Int) =
        byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 1, type.toByte()) + ByteArray(n) { (it * 7 and 127).toByte() } + 0xF7.toByte()
}

/** The projects page over Bluetooth as it really is: small packets that get lost, a slow link that goes, and the FM-1's other messages. */
class OverBluetoothTest {
    private class Rig(mtu: Int, turnMs: Long) {
        private val rig = SessionRig().start()
        val fm1 = ProjFm1(isSd = false) { rig.loop.nowMs() }
        val far = FarLink(rig, ChattyFm1(fm1), mtu, turnMs)
        private val its = FarPage(rig, far, MutableStateFlow(SPOOL8))
        val page = its.page
        val state get() = its.state

        fun finish() = its.finish()
        fun settle() = its.settle()

        fun open() {
            fm1.save(0, ProjParts.tiny)
            fm1.save(2, ProjParts.simA)
            its.open()
        }

        /** As far as the question whether simB may replace what is in the third place. */
        fun ask() = its.ask(its.take("New", ProjParts.simB), 2)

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
