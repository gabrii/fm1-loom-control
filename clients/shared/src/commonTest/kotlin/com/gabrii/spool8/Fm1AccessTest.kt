package com.gabrii.spool8

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.Fm1TransportPreference
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.SessionLine
import com.gabrii.spool8.protocol.LcpConstants
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The line that installs, backups and projects have to the FM-1, and what the session does meanwhile. */
class Fm1AccessTest {
    private val rig = SessionRig().start()
    private val question = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 15, 0, 0xF7.toByte())
    private val answer = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 15, 1, 2, 3, 0xF7.toByte())

    /** What the last work ended with. */
    private var ended: Result<Any?>? = null

    private fun work(use: LineUse, block: suspend Fm1Line.() -> Any?): Job {
        ended = null
        val job = CoroutineScope(LoopDispatcher(rig.loop)).launch {
            ended = runCatching { rig.session.fm1.use(use, block) }
        }
        rig.loop.run()
        return job
    }

    private fun sentOnUsb(): List<List<Byte>> = rig.wire.log.filter { it.first == "usb" }.map { it.second.toList() }

    @Test
    fun aQuestionGetsItsAnswerBesideTheSession() {
        rig.usb.plug(FakeUsb.FM1)
        rig.wire.log.clear()
        work(LineUse.BESIDE) {
            send(question)
            next(1_000)
        }
        assertTrue(question.toList() in sentOnUsb())
        rig.loop.run(300)
        assertTrue("the session talks on", rig.wire.lcp("usb").isNotEmpty())
        // (the session's own messages aren't the work's)
        rig.usb.says(FakeUsb.FM1, 0, byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 1, 0x41, 0, 0, 0xF7.toByte()))
        assertNull(ended)
        rig.usb.says(FakeUsb.FM1, 0, answer)
        assertEquals(answer.toList(), (ended!!.getOrThrow() as ByteArray).toList())
        assertEquals(false, rig.session.fm1.isTaken.value)
    }

    @Test
    fun anAnswerInPiecesAndLongerThanASampleIsHeardWhole() {
        rig.usb.plug(FakeUsb.FM1)
        val long = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C) + ByteArray(600) { (it % 100).toByte() } + 0xF7.toByte()
        work(LineUse.BESIDE) { next(1_000) }
        for (piece in long.toList().chunked(48)) rig.usb.says(FakeUsb.FM1, 0, piece.toByteArray())
        assertEquals(long.toList(), (ended!!.getOrThrow() as ByteArray).toList())
    }

    @Test
    fun noAnswerIsNullWhenTheTimeIsUp() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.BESIDE) { next(1_000) }
        rig.loop.run(999)
        assertNull(ended)
        rig.loop.run(1)
        assertEquals(Result.success(null), ended)
    }

    @Test
    fun workAloneSilencesTheSessionAndLinksItAgainAfter() {
        rig.usb.plug(FakeUsb.FM1)
        rig.wire.log.clear()
        work(LineUse.ALONE) { pause(20_000) }
        assertEquals(listOf(LcpConstants.CMD_BYE), rig.wire.lcp("usb"))
        assertTrue(rig.session.fm1.isTaken.value)
        rig.wire.log.clear()
        rig.session.selectTrack(3)
        rig.loop.run(19_999)
        assertEquals(emptyList<Int>(), rig.wire.lcp("usb"))
        assertEquals(LinkStatus.OFFLINE, rig.session.dashboardState.value.linkStatus)
        rig.loop.run(1)
        assertTrue(ended!!.isSuccess)
        assertEquals(LcpConstants.CMD_HELLO, rig.wire.lcp("usb").first())
        assertEquals(false, rig.session.fm1.isTaken.value)
    }

    @Test
    fun aRestartIsWaitedForAndTheLineGoesOn() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.ALONE) {
            val isBack = awaitRestart(30_000)
            send(question)
            isBack to next(1_000)?.toList()
        }
        rig.loop.run(2_000)
        rig.usb.unplug(FakeUsb.FM1)
        rig.loop.run(5_000)
        rig.wire.log.clear()
        assertNull(ended)
        rig.usb.plug(FakeUsb.FM1)
        assertEquals("nothing of the session's", listOf(question.toList()), sentOnUsb())
        rig.wire.log.clear()
        rig.usb.says(FakeUsb.FM1, 0, answer)
        assertEquals(true to answer.toList(), ended!!.getOrThrow())
        assertEquals(LcpConstants.CMD_HELLO, rig.wire.lcp("usb").first())
    }

    @Test
    fun aRestartThatDoesNotComeIsSaid() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.ALONE) { awaitRestart(30_000) }
        rig.usb.unplug(FakeUsb.FM1)
        rig.loop.run(30_000)
        assertEquals(Result.success(false), ended)
        assertEquals(ActiveFm1Transport.NONE, rig.session.fm1.transport.value)
    }

    @Test
    fun whileItIsAwayItIsLookedForEverySecond() {
        var transport = ActiveFm1Transport.USB
        var looks = 0
        val line = SessionLine(rig.loop, LineUse.ALONE, { transport }, {}, { looks++ })
        var isBack: Boolean? = null
        CoroutineScope(LoopDispatcher(rig.loop)).launch { isBack = line.awaitRestart(30_000) }
        rig.loop.run(5_000)
        assertEquals("not before it went", 0, looks)
        transport = ActiveFm1Transport.NONE
        line.onLinkChanged()
        rig.loop.run(4_500)
        assertTrue(looks in 4..5)
        assertNull(isBack)
        transport = ActiveFm1Transport.USB
        line.onLinkChanged()
        rig.loop.run()
        assertEquals(true, isBack)
    }

    @Test
    fun theCablePulledOutEndsTheWork() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.BESIDE) { next(60_000) }
        rig.usb.unplug(FakeUsb.FM1)
        assertTrue(ended!!.exceptionOrNull() is LineLostException)
        work(LineUse.BESIDE) { next(1_000) }
        assertTrue("and there is none to begin with", ended!!.exceptionOrNull() is LineLostException)
    }

    @Test
    fun aCablePutInEndsTheWorkOverBluetooth() {
        rig.linkBle()
        assertEquals(ActiveFm1Transport.BLUETOOTH, rig.session.fm1.transport.value)
        work(LineUse.BESIDE) { next(60_000) }
        rig.usb.plug(FakeUsb.FM1)
        assertTrue(ended!!.exceptionOrNull() is LineLostException)
    }

    /** Over the cable an answer is there at once, and every question waits for the last one's. */
    @Test
    fun onlyOverBluetoothMayAQuestionGoAhead() {
        rig.linkBle()
        work(LineUse.BESIDE) { asksAhead }
        assertEquals(Result.success(true), ended)
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.BESIDE) { asksAhead }
        assertEquals(Result.success(false), ended)
    }

    /** Bluetooth goes by itself: what has the FM-1 to itself waits for it, also where the person wants no reconnecting. */
    @Test
    fun bluetoothThatGoesIsOpenedAgainForTheWorkAlone() {
        rig.session.updateConfig { it.copy(autoReconnectBle = false) }
        rig.linkBle()
        assertEquals(false, rig.ble.reconnects)
        work(LineUse.ALONE) {
            val isBack = awaitRestart(30_000)
            send(question)
            isBack
        }
        rig.session.updateConfig { it.copy(keepScreenOn = false) }
        rig.loop.run()
        assertEquals("another setting leaves it to the work", true, rig.ble.reconnects)
        rig.loop.post { rig.ble.lose() }
        rig.loop.run(2_500)
        assertNull(ended)
        assertEquals(true, rig.ble.reconnects)
        rig.linkBle()
        assertEquals(Result.success(true), ended)
        assertTrue(question.toList() in rig.wire.log.filter { it.first == "ble" }.map { it.second.toList() })
        assertEquals("as it was set", false, rig.ble.reconnects)
    }

    @Test
    fun aCablePutInWaitsForTheWorkAloneOverBluetooth() {
        rig.linkBle()
        work(LineUse.ALONE) {
            pause(5_000)
            transport
        }
        rig.usb.plug(FakeUsb.FM1)
        rig.loop.run(4_999)
        assertNull(ended)
        assertEquals(ActiveFm1Transport.BLUETOOTH, rig.session.fm1.transport.value)
        rig.loop.run(1)
        assertEquals(Result.success(ActiveFm1Transport.BLUETOOTH), ended)
        assertEquals("then it is the FM-1's link", ActiveFm1Transport.USB, rig.session.fm1.transport.value)
    }

    /** Whoever reaches for the cable because Bluetooth is poor doesn't wait for a minute. */
    @Test
    fun aCableInThePlaceOfBluetoothThatWentEndsTheWorkAtOnce() {
        rig.linkBle()
        work(LineUse.ALONE) { awaitRestart(60_000) }
        rig.loop.post { rig.ble.lose() }
        rig.loop.run(1_000)
        assertNull(ended)
        rig.usb.plug(FakeUsb.FM1)
        assertEquals(Result.success(false), ended)
        assertEquals(ActiveFm1Transport.USB, rig.session.fm1.transport.value)
    }

    @Test
    fun oneWorkAtATime() {
        rig.usb.plug(FakeUsb.FM1)
        val first = work(LineUse.BESIDE) { next(60_000) }
        work(LineUse.ALONE) { Unit }
        assertTrue(ended!!.exceptionOrNull() is LineBusyException)
        assertEquals(false, rig.session.fm1.isTaken.value)
        first.cancel()
        rig.loop.run()
        work(LineUse.ALONE) { transport }
        assertEquals(Result.success(ActiveFm1Transport.USB), ended)
    }

    @Test
    fun theBridgeStoppedEndsTheWork() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.BESIDE) { next(60_000) }
        assertTrue(rig.session.stopBridge())
        rig.loop.run()
        assertTrue(ended!!.exceptionOrNull() is LineLostException)
        rig.session.startOrRestartBridge()
        rig.wire.log.clear()
        rig.loop.run()
        assertEquals(LcpConstants.CMD_HELLO, rig.wire.lcp("usb").first())
    }

    /** An install cut off there leaves an FM-1 that plays nothing until it's finished. */
    @Test
    fun nothingTappedMeanwhileEndsTheWorkAlone() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.ALONE) {
            val isBack = awaitRestart(30_000)
            pause(1_000)
            isBack
        }
        fun tapEverything() {
            assertEquals(false, rig.session.stopBridge())
            rig.session.connectBle(FakeBle.ADDRESS, "FM-1")
            rig.session.disconnectBle()
            rig.session.disconnectUsbFm1()
            rig.session.setFm1TransportPreference(Fm1TransportPreference.BLUETOOTH)
            rig.session.updateConfig { it.copy(fm1TransportPreference = Fm1TransportPreference.BLUETOOTH) }
            rig.session.startOrRestartBridge()
            rig.loop.run()
        }
        tapEverything()
        assertEquals(ActiveFm1Transport.USB, rig.session.fm1.transport.value)
        rig.usb.unplug(FakeUsb.FM1)
        assertEquals("kept awake until it's back", true, rig.linked)
        tapEverything()
        rig.usb.plug(FakeUsb.FM1)
        assertEquals("opened again, though the setting says Bluetooth now", ActiveFm1Transport.USB, rig.session.fm1.transport.value)
        rig.loop.run(1_000)
        assertEquals(Result.success(true), ended)
        assertTrue(rig.session.stopBridge())
    }

    @Test
    fun aSecondFm1IsCounted() {
        rig.usb.plug(FakeUsb.FM1)
        work(LineUse.ALONE) { fm1s }
        assertEquals(Result.success(1), ended)
        rig.usb.plug(FakeUsb.FM1.copy(id = 7))
        work(LineUse.ALONE) { fm1s }
        assertEquals(Result.success(2), ended)
    }
}
