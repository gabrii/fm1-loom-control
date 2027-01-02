package com.gabrii.spool8.projects

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.protocol.BleMidiDecoder
import com.gabrii.spool8.protocol.BleMidiEncoder
import com.gabrii.spool8.protocol.LcpConstants
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Projects over the session's own line, and their messages through the Bluetooth codec. */
class SessionProjectsTest {
    private val rig = SessionRig().start()
    private val fm1 = ProjFm1(isSd = false) { rig.loop.nowMs() }.apply { save(2, ProjParts.simA) }
    private val file = OneProjectFiles().fileOf(FiledProject(0, ProjParts.simB, isFromSd = false))
    private var ended: Result<WrittenProject>? = null
    private var answered = 0

    private fun write(projects: LinkProjects, use: LineUse) {
        ended = null
        CoroutineScope(LoopDispatcher(rig.loop)).launch {
            ended = runCatching {
                rig.session.fm1.use(use) { projects.write(this, 2, file, projectMark(ProjParts.simA), false, {}, {}) }
            }
        }
        rig.loop.run()
    }

    /** The FM-1 answers what came over the cable, [n] messages at most. */
    private fun answer(n: Int = Int.MAX_VALUE) {
        var left = n
        while (left > 0) {
            val message = rig.wire.log.drop(answered).firstOrNull { ProjFrame.isOne(it.second) } ?: return
            answered = rig.wire.log.indexOfFirst { it === message || it.second === message.second } + 1
            rig.usb.says(FakeUsb.FM1, 0, fm1.take(message.second)!!)
            rig.loop.run(5)
            left--
        }
    }

    @Test
    fun itGoesOnWhereItWasWhenTheCableIsBack() {
        rig.usb.plug(FakeUsb.FM1)
        write(LinkProjects(), LineUse.ALONE)
        answer(20)
        rig.usb.unplug(FakeUsb.FM1)
        rig.loop.run(8_000)
        assertEquals(null, ended)
        rig.usb.plug(FakeUsb.FM1)
        answer()
        assertEquals(Result.success(WrittenProject(projectMark(ProjParts.simB))), ended)
        assertEquals(bodyOf(ProjParts.simB), bodyOf(fm1.slots[2]))
        assertEquals("no piece came twice", 60, fm1.asked.count { it == ProjOp.DATA })
    }

    @Test
    fun besideTheSessionTheSameCallGoesOnWithIt() {
        rig.usb.plug(FakeUsb.FM1)
        val projects = LinkProjects()
        write(projects, LineUse.BESIDE)
        answer(20)
        rig.usb.unplug(FakeUsb.FM1)
        rig.loop.run(8_000)
        assertEquals(ProjectProblem.LINK, (ended!!.exceptionOrNull() as ProjectException).problem)
        rig.usb.plug(FakeUsb.FM1)
        write(projects, LineUse.BESIDE)
        answer()
        assertEquals(projectMark(ProjParts.simB), ended!!.getOrThrow().checksum)
        assertEquals(1, fm1.asked.count { it == ProjOp.END })
        assertTrue("the session talked on", LcpConstants.CMD_HELLO in rig.wire.lcp("usb"))
    }

    /** The longest there is, both ways, for what a link takes at once: at 20 bytes, at Android's smallest ask, at the FM-1's most. */
    @Test
    fun theLongestMessageGoesOverBluetoothWhole() {
        val longest = ProjParts.simFrames.maxBy { it.size }
        assertEquals(233, longest.size)
        for ((room, writes) in listOf(20 to 13, 125 to 2, 244 to 1)) {
            val packets = BleMidiEncoder.encode(longest, 4_095, room)
            assertEquals("$room", writes, packets.size)
            val heard = mutableListOf<ByteArray>()
            val decoder = BleMidiDecoder()
            for (packet in packets) decoder.decode(packet) { heard += it }
            assertEquals("$room", listOf(longest.toList()), heard.map { it.toList() })
        }
        assertEquals(236, BleMidiEncoder.encode(longest, 0, 244).single().size)
    }
}
