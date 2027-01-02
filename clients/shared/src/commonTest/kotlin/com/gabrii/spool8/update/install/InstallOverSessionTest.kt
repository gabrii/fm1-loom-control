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
    private var plugged: MidiDeviceDesc? = null
    private var id = 10

    private fun plug() {
        id++
        val device = if (fm1.loader == null) FakeUsb.FM1.copy(id = id) else FakeUsb.FM1.copy(id = id, name = "Felucca Update", productId = 2)
        plugged = device
        rig.usb.plug(device)
    }

    init {
        rig.usb.onSent = { device, message -> if (device == plugged) fm1.hear(message) }
        fm1.onSaid = { message -> plugged?.let { rig.usb.says(it, 0, message) } }
        fm1.onLinkChanged = {
            if (fm1.transport == ActiveFm1Transport.USB) {
                plug()
            } else {
                plugged?.let(rig.usb::unplug)
                plugged = null
            }
        }
        plug()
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
}
