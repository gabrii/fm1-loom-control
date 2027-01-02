package com.gabrii.spool8.update

import com.gabrii.spool8.FakeTransport
import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.OLD_CAPS
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.bootLinkedSession
import com.gabrii.spool8.engine.SpoolEngine
import com.gabrii.spool8.lcpFrame
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.install.askVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private const val CAPS = OLD_CAPS or LcpConstants.CAP_VERSION

/** MSG_VERSION, with a build that takes both its bytes. */
private fun version(
    build: Int = 200,
    edition: Int = 1,
    name: String = "SPOOL-8",
    version: String = "0.48-1",
    more: IntArray = intArrayOf(),
): ByteArray = lcpFrame(
    LcpConstants.MSG_VERSION, 5, build and 0x7F, build ushr 7, 3, edition,
    name.length, *name.map { it.code }.toIntArray(), version.length, *version.map { it.code }.toIntArray(), *more,
)

/** The FM-1's reply to [hello]. */
private fun helloReply(hello: ByteArray, caps: Int): ByteArray =
    lcpFrame(LcpConstants.MSG_HELLO_REPLY, hello[6].toInt(), 1, 0, 34, caps and 0x7F, caps ushr 7, 8, 32, 36, 1, 0, 1)

private val CARD = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48-1", 200, 3, MirrorEdition.SD_CARD)
private val EARLIER = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.34")

/** What the FM-1's message says. */
class VersionMessageTest {
    private fun read(message: ByteArray) = LinkedFirmware.firmwareIn(message.copyOfRange(6, message.size - 1))

    @Test
    fun itHasTheNameTheVersionTheBuildTheEditionAndTheInterface() {
        assertEquals(CARD, read(version()))
        assertEquals(CARD.copy(build = 48, edition = MirrorEdition.STANDARD), read(version(build = 48, edition = 0)))
        assertEquals(CARD.copy(version = "DEV"), read(version(version = "DEV")))
    }

    /** As the FM-1's own code sent it, in its simulator: what tests/host/controller_test.py looks at. */
    @Test
    fun theFirmwaresOwn() {
        val sent = "02 30 00 01 00 07 53 50 4F 4F 4C 2D 38 03 44 45 56".split(" ").map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "DEV", 48, 1, MirrorEdition.STANDARD), LinkedFirmware.firmwareIn(sent))
    }

    @Test
    fun aLaterFirmwareMaySayMore() {
        assertEquals(CARD, read(version(more = intArrayOf(1, 2, 3))))
        assertEquals(CARD.copy(edition = null), read(version(edition = 2)))
    }

    @Test
    fun aCutOneSaysNothing() {
        val body = version().let { it.copyOfRange(6, it.size - 1) }
        for (n in body.indices) assertNull(LinkedFirmware.firmwareIn(body.copyOf(n)), "$n bytes of ${body.size}")
        assertNull(read(version(version = "")))
        assertNull(read(version(name = "")))
    }

    @Test
    fun anotherNameIsAnotherFirmware() {
        assertEquals(FirmwareMaker.FM1_BASE, read(version(name = "LOOM-8"))?.maker)
    }
}

/** When it's asked, and what is known meanwhile. */
class LinkedFirmwareTest {
    private val transport = FakeTransport()
    private val engine = SpoolEngine(transport)
    private val known get() = engine.firmware.value

    private fun asks(): Int = transport.drainLcpCommands().count { it[5].toInt() == LcpConstants.CMD_VERSION }

    /** [ms] of ticks from [from] on, on a link that stays up, and how often it was asked. */
    private fun run(from: Long, ms: Long): Int {
        for (t in from until from + ms step 16) {
            engine.tick(t)
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 0, 0, 0, 0, 0, 0, 0, 0), t)
        }
        return asks()
    }

    @Test
    fun theHelloSaysThatTheAppKnowsTheQuestion() {
        engine.onFm1TransportConnected(1000L)
        val hello = transport.drainLcpCommands().single()
        assertEquals(LcpConstants.CAP_VERSION ushr 7, hello[8].toInt() and (LcpConstants.CAP_VERSION ushr 7))
    }

    @Test
    fun itsAskedOnceLinkedAndTells() {
        bootLinkedSession(engine, transport, caps = CAPS)
        assertNull(known, "not told yet")
        assertEquals(1, run(1100L, 400L))
        engine.onFm1MidiMessage(version(), 1500L)
        assertEquals(CARD, known)
        assertEquals(0, run(1516L, 3000L), "and not again")
    }

    @Test
    fun anEarlierFirmwareIsntAskedAndHasTheHellosVersion() {
        bootLinkedSession(engine, transport)
        assertEquals(EARLIER, known)
        assertEquals(0, run(1100L, 3000L))
    }

    @Test
    fun aLostAnswerIsAskedForAgainAndACutOneIsNone() {
        bootLinkedSession(engine, transport, caps = CAPS)
        assertEquals(1, run(1100L, 400L))
        engine.onFm1MidiMessage(version().let { it.copyOf(it.size - 4) + 0xF7.toByte() }, 1500L)
        assertNull(known)
        assertEquals(1, run(1500L, 500L))
        engine.onFm1MidiMessage(version(), 2000L)
        assertEquals(CARD, known)
    }

    @Test
    fun withoutAnyAnswerTheHellosVersionStands() {
        bootLinkedSession(engine, transport, caps = CAPS)
        val asked = run(1100L, 8000L)
        assertTrue(asked in 5..12, "$asked times")
        assertEquals(EARLIER, known)
        // (and a late one is as good)
        engine.onFm1MidiMessage(version(), 9200L)
        assertEquals(CARD, known)
    }

    @Test
    fun anotherLinkIsAnotherFirmware() {
        bootLinkedSession(engine, transport, caps = CAPS)
        engine.onFm1MidiMessage(version(), 1100L)
        engine.onFm1TransportDisconnected()
        assertNull(known)
        engine.onFm1MidiMessage(version(), 1200L)
        assertNull(known, "a message from before")
        transport.drainLcpCommands()
        engine.onFm1TransportConnected(5000L)
        engine.onFm1MidiMessage(helloReply(transport.drainLcpCommands().single(), OLD_CAPS), 5010L)
        assertEquals(EARLIER, known)
    }

    /** As an install does: it takes the FM-1, and another firmware comes back. */
    @Test
    fun theSessionTellsItUntilTheFm1IsTaken() {
        val r = SessionRig().start()
        fun linksAndSays(answer: ByteArray) {
            assertEquals(LcpConstants.CMD_HELLO, r.wire.lcp("usb").last())
            r.usb.says(FakeUsb.FM1, 0, helloReply(r.wire.log.last { it.first == "usb" }.second, CAPS))
            r.loop.run(100L)
            assertTrue(LcpConstants.CMD_VERSION in r.wire.lcp("usb").takeLastWhile { it != LcpConstants.CMD_HELLO })
            r.usb.says(FakeUsb.FM1, 0, answer)
        }
        r.usb.plug(FakeUsb.FM1)
        linksAndSays(version())
        assertEquals(CARD, r.session.firmware.value)

        var during: Fm1Firmware? = CARD
        CoroutineScope(Dispatchers.Unconfined).launch {
            r.session.fm1.use(LineUse.ALONE) { during = r.session.firmware.value }
        }
        r.loop.run()
        assertNull(during)
        linksAndSays(version(build = 201, version = "0.49"))
        // (asked on the line itself)
        var asked: Fm1Firmware? = null
        CoroutineScope(Dispatchers.Unconfined).launch { r.session.fm1.use(LineUse.ALONE) { asked = askVersion() } }
        r.loop.run()
        assertEquals(LcpConstants.CMD_VERSION, r.wire.lcp("usb").last())
        r.usb.says(FakeUsb.FM1, 0, version(build = 202))
        assertEquals(CARD.copy(build = 202), asked)
        linksAndSays(version(build = 201, version = "0.49"))
        assertEquals(CARD.copy(build = 201, version = "0.49"), r.session.firmware.value)
    }
}
