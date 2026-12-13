package com.example.loom8control

import com.example.loom8control.protocol.BleMidiDecoder
import com.example.loom8control.protocol.BleMidiEncoder
import com.example.loom8control.protocol.LcpConstants
import com.example.loom8control.protocol.MidiStreamParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleMidiCodecTest {

    @Test
    fun shortChannelMessagesRoundTripThroughBleMidi() {
        val noteOn = byteArrayOf(0x91.toByte(), 60, 100)
        val packets = BleMidiEncoder.encode(noteOn, timestampMs = 1234L, maxPayloadBytes = 20)
        assertEquals(1, packets.size)
        assertEquals(5, packets[0].size)

        val decoded = mutableListOf<ByteArray>()
        val decoder = BleMidiDecoder()
        decoder.decode(packets[0]) { decoded.add(it) }

        assertEquals(1, decoded.size)
        assertArrayEquals(noteOn, decoded[0])
    }

    @Test
    fun largeLcpSysExFragmentsAcrossBleMtuAndReassemblesLosslessly() {
        // 46-byte DRUM_STEPS all-11-drums SysEx frame fragmented across default 20-byte BLE MTU
        val frame = ByteArray(46)
        frame[0] = LcpConstants.SYSEX_START.toByte()
        frame[1] = LcpConstants.H0.toByte()
        frame[2] = LcpConstants.H1.toByte()
        frame[3] = LcpConstants.H2.toByte()
        frame[4] = LcpConstants.VER.toByte()
        frame[5] = LcpConstants.MSG_DRUM_STEPS.toByte()
        for (i in 6 until 45) frame[i] = (i and 0x7F).toByte()
        frame[45] = LcpConstants.SYSEX_END.toByte()

        val packets = BleMidiEncoder.encode(frame, timestampMs = 4095L, maxPayloadBytes = 20)
        assertTrue("Expected multi-packet fragmentation", packets.size >= 3)
        for (pkt in packets) {
            assertTrue("Packet exceeded MTU payload: ${pkt.size}", pkt.size <= 20)
        }

        val decoded = mutableListOf<ByteArray>()
        val decoder = BleMidiDecoder()
        for (pkt in packets) {
            decoder.decode(pkt) { decoded.add(it) }
        }

        assertEquals(1, decoded.size)
        assertArrayEquals(frame, decoded[0])
    }

    @Test
    fun bleDecoderHandlesRealtimeInterleavedInsideSysExAndRunningStatus() {
        val decoder = BleMidiDecoder()
        val out = mutableListOf<ByteArray>()

        // Packet 1: start of SysEx + interleaved MIDI clock 0xF8 + continuation data
        val pkt1 = byteArrayOf(
            0x80.toByte(), // header
            0x81.toByte(), 0xF0.toByte(), 0x7D, 0x4C,
            0x82.toByte(), 0xF8.toByte(), // realtime clock inside SysEx
            0x50, 0x01,
        )
        // Packet 2: end of SysEx + two running-status Note Ons
        val pkt2 = byteArrayOf(
            0x80.toByte(),
            0x40, 0x83.toByte(), 0xF7.toByte(),
            0x84.toByte(), 0x90.toByte(), 60, 100,
            0x85.toByte(), 64, 90,
        )

        decoder.decode(pkt1) { out.add(it) }
        decoder.decode(pkt2) { out.add(it) }

        assertEquals(4, out.size)
        assertArrayEquals(byteArrayOf(0xF8.toByte()), out[0])
        assertArrayEquals(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 0x01, 0x40, 0xF7.toByte()), out[1])
        assertArrayEquals(byteArrayOf(0x90.toByte(), 60, 100), out[2])
        assertArrayEquals(byteArrayOf(0x90.toByte(), 64, 90), out[3])
    }

    @Test
    fun rawUsbMidiStreamParserHandlesConcatenatedAndSplitMessages() {
        val parser = MidiStreamParser()
        val out = mutableListOf<ByteArray>()

        // Concatenated Note On + CC + first half of SysEx
        parser.feed(
            byteArrayOf(
                0x90.toByte(), 36, 127,
                0xB0.toByte(), 48, 1,
                0xF0.toByte(), 0x7D, 0x4C,
            ),
        ) { out.add(it) }

        // Second half of SysEx + running-status-less Note Off
        parser.feed(
            byteArrayOf(
                0x50, 0x01, 0x41, 0xF7.toByte(),
                0x80.toByte(), 36, 0,
            ),
        ) { out.add(it) }

        assertEquals(4, out.size)
        assertArrayEquals(byteArrayOf(0x90.toByte(), 36, 127), out[0])
        assertArrayEquals(byteArrayOf(0xB0.toByte(), 48, 1), out[1])
        assertArrayEquals(byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 0x01, 0x41, 0xF7.toByte()), out[2])
        assertArrayEquals(byteArrayOf(0x80.toByte(), 36, 0), out[3])
    }
}
