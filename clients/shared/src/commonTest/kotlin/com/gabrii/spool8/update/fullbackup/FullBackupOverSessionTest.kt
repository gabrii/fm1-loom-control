package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.install.FakeFm1
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A full backup over the session's own USB side: the helper is another device, and the session has to leave it alone. */
class FullBackupOverSessionTest {
    private val rig = SessionRig().start()
    private val fm1 = FakeFm1(rig.loop, runs = "FM-1_10004704")
    private var plugged: MidiDeviceDesc? = null
    private var id = 10

    private fun plug(helpersName: String) {
        id++
        plugged = (if (fm1.isHelper) FakeUsb.FM1.copy(id = id, name = helpersName, productId = 2) else FakeUsb.FM1.copy(id = id)).also(rig.usb::plug)
    }

    /** (macOS goes on showing the name it saw first at that product number: that of fm1-base's update loader.) */
    @Test
    fun theHelperIsFoundByEitherNameAndTheSessionLeavesItAlone() {
        for (name in listOf("FM-1 Update", "Felucca Update")) {
            rig.usb.onSent = { device, message -> if (device == plugged) fm1.hear(message) }
            fm1.onSaid = { message -> plugged?.let { rig.usb.says(it, 0, message) } }
            fm1.onLinkChanged = {
                if (fm1.transport == ActiveFm1Transport.USB) {
                    plug(name)
                } else {
                    plugged?.let(rig.usb::unplug)
                    plugged = null
                }
            }
            if (plugged == null) plug(name)
            val before = id
            var ended: Result<FullBackupFile>? = null
            fm1.toFm1.clear()
            CoroutineScope(LoopDispatcher(rig.loop)).launch {
                ended = runCatching { rig.session.fm1.use(LineUse.ALONE) { FullBackup().run(this) } }
            }
            rig.loop.run(60_000)
            assertTrue("$name: ${ended?.exceptionOrNull()}", ended!!.getOrThrow().bytes.contentEquals(fm1.memory))
            assertEquals("two restarts", before + 2, id)
            val toHelper = fm1.toFm1.dropWhile { FakeFm1.commandOf(it) != 0x12 }.takeWhile { !it.contentEquals(LEAVE) }
            assertTrue("$name: nothing of the session's own", toHelper.all { FakeFm1.commandOf(it) in setOf(0x12, 0x23, 0x24) })
            assertEquals(false, rig.session.fm1.isTaken.value)
            rig.wire.log.clear()
            rig.loop.run(5_000)
            val isLooking = rig.wire.log.any { (_, m) -> m.size > 5 && m[5].toInt() == LcpConstants.CMD_HELLO }
            assertTrue("$name: the session looks for its own FM-1 again", isLooking)
        }
    }
}
