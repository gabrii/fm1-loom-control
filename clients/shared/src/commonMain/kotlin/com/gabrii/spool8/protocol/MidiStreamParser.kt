package com.gabrii.spool8.protocol

/** More than any message of an FM-1's: a piece of a sample is 256 bytes and its heading. */
const val LONGEST_SYSEX = 2048

/**
 * Stateful raw MIDI byte-stream parser for Android MidiManager callbacks (USB MIDI, etc.).
 * Handles multiple messages packed in a single callback buffer, running status, interleaved
 * System Realtime bytes (0xF8..0xFF), and multi-chunk SysEx frames (0xF0..0xF7).
 */
class MidiStreamParser(
    private val maxSysExBytes: Int = LONGEST_SYSEX,
) {
    private var runningStatus: Int = 0
    private var currentStatus: Int = 0
    private var neededData: Int = 0
    private var gotData: Int = 0
    private val dataBuf = IntArray(2)
    private var inSysEx: Boolean = false
    private val sysExBuf = ByteSink(128)

    fun reset() {
        runningStatus = 0
        currentStatus = 0
        neededData = 0
        gotData = 0
        inSysEx = false
        sysExBuf.reset()
    }

    fun feed(data: ByteArray, offset: Int = 0, count: Int = data.size, onMessage: (ByteArray) -> Unit) {
        val end = (offset + count).coerceAtMost(data.size)
        for (i in offset until end) {
            val b = data[i].toInt() and 0xFF
            if ((b and 0x80) != 0) {
                handleStatus(b, onMessage)
            } else {
                handleData(b, onMessage)
            }
        }
    }

    private fun handleStatus(b: Int, onMessage: (ByteArray) -> Unit) {
        if (b >= 0xF8) {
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
        neededData = BleMidiDecoder.dataLengthForStatus(b)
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
                sysExBuf.reset()
                inSysEx = false
            }
            return
        }
        if (currentStatus == 0) {
            if (runningStatus == 0) return
            currentStatus = runningStatus
            neededData = BleMidiDecoder.dataLengthForStatus(runningStatus)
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
}
