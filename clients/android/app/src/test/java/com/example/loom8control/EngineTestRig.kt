package com.example.loom8control

import com.example.loom8control.engine.LoomControlEngine
import com.example.loom8control.engine.MidiTransportSink
import com.example.loom8control.protocol.LcpConstants
import org.junit.Assert.assertEquals

/** A firmware from before CLIP_PASTE, PATTERN_LEN, undo and the mirrored SEL lists. */
internal const val OLD_CAPS = LcpConstants.CAP_STATE or LcpConstants.CAP_METERS or
    LcpConstants.CAP_DRUM_HITS or LcpConstants.CAP_AUTO_SNAP or
    LcpConstants.CAP_PATSONG or LcpConstants.CAP_SHIFT_PRM

internal const val ALL_CAPS = OLD_CAPS or LcpConstants.CAP_MENU

internal class FakeTransport : MidiTransportSink {
    var fm1Ready: Boolean = true
    val txFm1 = mutableListOf<ByteArray>()
    val txApc = mutableListOf<ByteArray>()
    val apcPads = mutableMapOf<Int, Pair<Int, Int>>() // padNote -> (mode, color)
    val apcBtns = mutableMapOf<Int, Int>() // btnNote -> velocity

    override fun sendToApcControl(message: ByteArray) {
        txApc.add(message.copyOf())
        if (message.size == 3 && (message[0].toInt() and 0xF0) == 0x90) {
            val mode = message[0].toInt() and 0x0F
            val note = message[1].toInt() and 0x7F
            val vel = message[2].toInt() and 0x7F
            if (note < 40) {
                apcPads[note] = mode to vel
            } else {
                apcBtns[note] = vel
            }
        }
    }

    override fun sendToApcControlBatch(messages: ByteArray) {
        var i = 0
        while (i + 3 <= messages.size) {
            sendToApcControl(byteArrayOf(messages[i], messages[i + 1], messages[i + 2]))
            i += 3
        }
    }

    override fun sendToFm1(message: ByteArray) {
        txFm1.add(message.copyOf())
    }

    override fun isFm1TransportReady(): Boolean = fm1Ready

    fun drainLcpCommands(): List<ByteArray> {
        val cmds = txFm1.filter { it.isNotEmpty() && (it[0].toInt() and 0xFF) == 0xF0 }
        txFm1.removeAll { it.isNotEmpty() && (it[0].toInt() and 0xFF) == 0xF0 }
        return cmds
    }

    fun drainMidiNotes(): List<ByteArray> {
        val notes = txFm1.filter { it.isNotEmpty() && (it[0].toInt() and 0xFF) != 0xF0 }
        txFm1.removeAll { it.isNotEmpty() && (it[0].toInt() and 0xFF) != 0xF0 }
        return notes
    }
}

internal fun lcpFrame(mtype: Int, vararg payload: Int): ByteArray {
    val out = ByteArray(7 + payload.size)
    out[0] = 0xF0.toByte()
    out[1] = LcpConstants.H0.toByte()
    out[2] = LcpConstants.H1.toByte()
    out[3] = LcpConstants.H2.toByte()
    out[4] = LcpConstants.VER.toByte()
    out[5] = mtype.toByte()
    for (i in payload.indices) out[6 + i] = (payload[i] and 0x7F).toByte()
    out[out.lastIndex] = 0xF7.toByte()
    return out
}

internal fun bootLinkedSession(engine: LoomControlEngine, transport: FakeTransport, t0: Long = 1000L, caps: Int = OLD_CAPS) {
    engine.onFm1TransportConnected(t0)
    val hellos = transport.drainLcpCommands()
    assertEquals(1, hellos.size)
    assertEquals(LcpConstants.CMD_HELLO, hellos[0][5].toInt() and 0xFF)

    // HELLO_REPLY: req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk, nscene, kit0, gen, slot, rev
    engine.onFm1MidiMessage(
        lcpFrame(
            LcpConstants.MSG_HELLO_REPLY,
            1, 1, 0, 34, caps and 0x7F, (caps ushr 7) and 0x7F, 8, 32, 36, 1, 0, 1,
        ),
        t0 + 10,
    )
    // STATE_BOUNDARY begin
    engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1), t0 + 20)
    // SCENE_MASK: S1 exists (bit 0)
    engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_MASK, 1, 1, 0, 0, 0, 0), t0 + 25)
    // SCENE_STATE: active=0, cued=0x7F, policy=0, page=0, theme=2 (b/w)
    engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 1, 0, 0x7F, 0, 0, 2), t0 + 30)
    // TRANSPORT_STATE: stop, rec=0, bpm=120.0 (1200)
    engine.onFm1MidiMessage(
        lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 1, 0, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
        t0 + 35,
    )
    // TRACK_SELECTED: ui=0, inst=0, dsound=0, r2Page=10 (Envelope)
    engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 1, 0, 0, 0, 10), t0 + 40)
    // STATE_BOUNDARY end
    engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1), t0 + 50)
}
