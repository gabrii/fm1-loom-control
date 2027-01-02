package com.gabrii.spool8.update.install

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** An install over the session's own USB side, where the FM-1 is another device after each restart. */
class InstallOverSessionTest {
    private val rig = SessionRig().start()
    private val fm1 = FakeFm1(rig.loop, runs = "FM-1_10004700")
    private val plugged = mutableMapOf<FakeFm1, MidiDeviceDesc>()
    private var id = 10

    private fun plug(fm1: FakeFm1) {
        id++
        val device = if (fm1.loader == null) FakeUsb.FM1.copy(id = id) else FakeUsb.FM1.copy(id = id, name = "Felucca Update", productId = 2)
        plugged[fm1] = device
        rig.usb.plug(device)
    }

    private fun connect(fm1: FakeFm1) {
        fm1.onSaid = { message -> plugged[fm1]?.let { rig.usb.says(it, 0, message) } }
        fm1.onLinkChanged = {
            if (fm1.transport == ActiveFm1Transport.USB) plug(fm1) else plugged.remove(fm1)?.let(rig.usb::unplug)
        }
        plug(fm1)
    }

    init {
        rig.usb.onSent = { device, message -> plugged.entries.firstOrNull { it.value == device }?.key?.hear(message) }
        connect(fm1)
    }

    @Test
    fun theFm1IsFoundAgainAfterEachRestartAndTheSessionGoesOn() {
        val wavetables = TestPackage.resourcesOf(seed = 5)
        val new = TestPackage("FM-1_10004800", resources = wavetables)
        var before: Fm1Firmware? = null
        var ended: Result<Installed>? = null
        CoroutineScope(LoopDispatcher(rig.loop)).launch {
            ended = runCatching {
                rig.session.fm1.use(LineUse.ALONE) {
                    before = identify(this)
                    Installer(FirmwarePackage.of(new.file), FirmwareResources.of(wavetables), canSendLong = true).run(this)
                }
            }
        }
        rig.loop.run(300_000)
        assertEquals("FM-1_10004700", before?.identity)
        assertEquals("FM-1_10004800", ended!!.getOrThrow().identity)
        assertNull(ended.getOrThrow().missing)
        assertEquals("FM-1_10004800", fm1.runs)
        assertEquals("two restarts", 13, id)
        assertEquals(false, rig.session.fm1.isTaken.value)
        rig.wire.log.clear()
        rig.loop.run(5_000)
        assertTrue("the session looks for its own FM-1 again", rig.wire.log.any { (_, m) -> m.size > 5 && m[5].toInt() == LcpConstants.CMD_HELLO })
    }

    /** One that waits for the rest of another install is plugged in while the first is away, for longer than is usual. */
    @Test
    fun anotherFm1ThatAnswersInsteadIsLeftAsItIs() {
        val longer = TestPackage("FM-1_16004800", flash = TestPackage.flashOf("FM-1_16004800", sectors = 11))
        for (isFast in listOf(true, false)) for (awayMs in listOf(2_000L, 4_000L, 8_000L)) {
            plugged.keys.toList().forEach { it.unplug() }
            val first = FakeFm1(rig.loop, runs = "FM-1_10004700").apply { this.awayMs = awayMs }
            val other = FakeFm1(rig.loop, runs = "FM-1_10004700").apply {
                loader = "ota-FM-1_900"
                isLoaderFast = isFast
            }
            val before = other.flash
            connect(first)
            rig.loop.run(3_000)
            var isRestarting = false
            var ended: Result<Installed>? = null
            CoroutineScope(LoopDispatcher(rig.loop)).launch {
                ended = runCatching {
                    rig.session.fm1.use(LineUse.ALONE) {
                        Installer(FirmwarePackage.of(longer.file), canSendLong = true) {
                            if (it.step == InstallStep.RESTARTING_TO_UPDATE) isRestarting = true
                        }.run(this)
                    }
                }
            }
            while (!isRestarting || first.transport == ActiveFm1Transport.USB) rig.loop.run(5)
            connect(other)
            rig.loop.run(300_000)
            val problem = (ended!!.exceptionOrNull() as InstallException).problem
            assertTrue("$problem", problem == InstallProblem.ANOTHER_FM1 || problem == InstallProblem.MORE_THAN_ONE)
            assertTrue("fast $isFast, $awayMs ms away", other.flash === before)
            assertEquals("ota-FM-1_900", other.loader)
            assertEquals("ota-FM-1_900", first.loader)
        }
    }
}
