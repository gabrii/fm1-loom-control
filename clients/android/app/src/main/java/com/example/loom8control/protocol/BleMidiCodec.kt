package com.example.loom8control.protocol

import java.io.ByteArrayOutputStream

/**
 * MMA / Apple BLE-MIDI 1.0 packet encoder and decoder matching FM-1's base/bt/ble/ble_midi.c.
 *
 * Packet structure:
 * - Byte 0: header byte `0x80 | ((tMs >> 7) & 0x3F)`
 * - Before every status byte (including F0 and F7): timestamp low byte `0x80 | (tMs & 0x7F)`
 * - Multi-packet SysEx continuation packets begin with the header byte followed directly by data bytes,
 *   ending with `[timestampLow, 0xF7]` in the final packet.
 */
object BleMidiEncoder {
    /**
     * Encodes a single complete MIDI message (channel, system common, realtime, or SysEx F0..F7)
     * into one or more BLE-MIDI ATT characteristic payloads bounded by [maxPayloadBytes] (MTU - 3).
     */
    fun encode(midiMessage: ByteArray, timestampMs: Long, maxPayloadBytes: Int = 20): List<ByteArray> {
        if (midiMessage.isEmpty()) return emptyList()
        val mtu = maxPayloadBytes.coerceAtLeast(6)
        val ts13 = (timestampMs and 0x1FFFL).toInt()
        val header = (0x80 or ((ts13 ushr 7) and 0x3F)).toByte()
        val tsLow = (0x80 or (ts13 and 0x7F)).toByte()

        val first = midiMessage[0].toInt() and 0xFF
        if (first != 0xF0) {
            // Non-SysEx message (1..3 bytes): [header, tsLow, status, data...]
            val out = ByteArray(2 + midiMessage.size)
            out[0] = header
            out[1] = tsLow
            midiMessage.copyInto(out, destinationOffset = 2)
            return listOf(out)
        }

        // SysEx message: F0 <data...> F7
        // Fast path: fits inside one BLE-MIDI packet: [header, tsLow, F0, data..., tsLow, F7]
        val hasEnd = midiMessage.size >= 2 && (midiMessage.last().toInt() and 0xFF) == 0xF7
        val dataEndExclusive = if (hasEnd) midiMessage.size - 1 else midiMessage.size
        val singlePacketSize = 1 + 1 + 1 + (dataEndExclusive - 1) + (if (hasEnd) 2 else 0)
        if (singlePacketSize <= mtu) {
            val out = ByteArray(singlePacketSize)
            var p = 0
            out[p++] = header
            out[p++] = tsLow
            out[p++] = 0xF0.toByte()
            for (i in 1 until dataEndExclusive) {
                out[p++] = midiMessage[i]
            }
            if (hasEnd) {
                out[p++] = tsLow
                out[p] = 0xF7.toByte()
            }
            return listOf(out)
        }

        // Multi-packet SysEx fragmentation
        val packets = ArrayList<ByteArray>()
        var idx = 1
        var isFirstPacket = true
        while (idx < dataEndExclusive || isFirstPacket) {
            val chunk = ByteArrayOutputStream(mtu)
            chunk.write(header.toInt())
            if (isFirstPacket) {
                chunk.write(tsLow.toInt())
                chunk.write(0xF0)
                isFirstPacket = false
            }
            while (idx < dataEndExclusive && chunk.size() < mtu) {
                chunk.write(midiMessage[idx++].toInt() and 0x7F)
            }
            if (idx >= dataEndExclusive && hasEnd && chunk.size() + 2 <= mtu) {
                chunk.write(tsLow.toInt())
                chunk.write(0xF7)
                packets.add(chunk.toByteArray())
                return packets
            }
            packets.add(chunk.toByteArray())
        }

        if (hasEnd) {
            packets.add(byteArrayOf(header, tsLow, 0xF7.toByte()))
        }
        return packets
    }
}

/**
 * Stateful BLE-MIDI 1.0 notification decoder that reassembles complete MIDI messages and
 * multi-packet SysEx frames, matching FM-1's ble_midi_dec semantics.
 */
class BleMidiDecoder(
    private val maxSysExBytes: Int = 256,
) {
    private var runningStatus: Int = 0
    private var currentStatus: Int = 0
    private var neededData: Int = 0
    private var gotData: Int = 0
    private val dataBuf = IntArray(2)
    private var inSysEx: Boolean = false
    private val sysExBuf = ByteArrayOutputStream(128)

    fun reset() {
        runningStatus = 0
        currentStatus = 0
        neededData = 0
        gotData = 0
        inSysEx = false
        sysExBuf.reset()
    }

    fun decode(packet: ByteArray, onMessage: (ByteArray) -> Unit) {
        if (packet.isEmpty()) return
        val header = packet[0].toInt() and 0xFF
        if ((header and 0xC0) != 0x80) return

        var afterTs = false
        for (i in 1 until packet.size) {
            val b = packet[i].toInt() and 0xFF
            if ((b and 0x80) == 0) {
                handleData(b, onMessage)
                afterTs = false
            } else if (!afterTs) {
                // Timestamp low byte (1xxxxxxx)
                afterTs = true
            } else {
                // Status byte following a timestamp low byte
                handleStatus(b, onMessage)
                afterTs = false
            }
        }
        if (!inSysEx) {
            currentStatus = 0
            gotData = 0
        }
    }

    private fun handleStatus(b: Int, onMessage: (ByteArray) -> Unit) {
        if (b >= 0xF8) {
            // System Realtime: can interleave anywhere without altering SysEx or running status
            onMessage(byteArrayOf(b.toByte()))
            return
        }
        if (inSysEx) {
            if (b == 0xF7) {
                if (sysExBuf.size() < maxSysExBytes) {
                    sysExBuf.write(0xF7)
                    onMessage(sysExBuf.toByteArray())
                }
                sysExBuf.reset()
                inSysEx = false
                return
            }
            // Any non-realtime status aborts an unfinished SysEx
            sysExBuf.reset()
            inSysEx = false
        }
        gotData = 0
        if (b == 0xF0) {
            runningStatus = 0
            currentStatus = 0
            sysExBuf.reset()
            sysExBuf.write(0xF0)
            inSysEx = true
            return
        }
        if (b == 0xF7 || b == 0xF4 || b == 0xF5) {
            runningStatus = 0
            currentStatus = 0
            return
        }
        currentStatus = b
        neededData = dataLengthForStatus(b)
        runningStatus = if (b < 0xF0) b else 0
        if (neededData == 0) {
            onMessage(byteArrayOf(b.toByte()))
            currentStatus = 0
        }
    }

    private fun handleData(b: Int, onMessage: (ByteArray) -> Unit) {
        if (inSysEx) {
            if (sysExBuf.size() < maxSysExBytes - 1) {
                sysExBuf.write(b)
            } else {
                // Overflow: abort frame cleanly
                sysExBuf.reset()
                inSysEx = false
            }
            return
        }
        if (currentStatus == 0) {
            if (runningStatus == 0) return
            currentStatus = runningStatus
            neededData = dataLengthForStatus(runningStatus)
            gotData = 0
        }
        dataBuf[gotData++] = b
        if (gotData == neededData) {
            val msg = when (neededData) {
                1 -> byteArrayOf(currentStatus.toByte(), dataBuf[0].toByte())
                else -> byteArrayOf(currentStatus.toByte(), dataBuf[0].toByte(), dataBuf[1].toByte())
            }
            gotData = 0
            if (currentStatus >= 0xF0) {
                currentStatus = 0
            }
            onMessage(msg)
        }
    }

    companion object {
        fun dataLengthForStatus(status: Int): Int {
            if (status < 0xF0) {
                return if ((status and 0xE0) == 0xC0) 1 else 2
            }
            return when (status) {
                0xF2 -> 2
                0xF1, 0xF3 -> 1
                else -> 0
            }
        }
    }
}
