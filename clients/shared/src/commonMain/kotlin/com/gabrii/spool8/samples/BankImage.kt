package com.gabrii.spool8.samples

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/**
 * A sample bank's header (app/dsp/sample.h, tools/sampleio.py user_bank). The image is the header, [SIZE] bytes, then the
 * samples' data. Offsets in it count through the FM-1's flash windows as if they lay end to end.
 */
internal class BankHeader private constructor(
    val version: Int,
    val dataLength: Long,
    val checksum: Long,
    /** The size of the bank it was made for. */
    val madeFor: Long,
    val entries: List<BankEntry>,
) {
    /** More than the bank holds: from before LOOM-8 0.19, whose bank was 16 KB larger. */
    val isTooBig: Boolean get() = dataLength > MOST_DATA

    /** The bank as the screen and the knobs have it: what the FM-1 makes of the entries (sample.c smp_user_scan). */
    fun samples(image: ByteArray? = null): List<BankSample> {
        var places = 0
        var wavetables = 0
        return entries.map { e ->
            BankSample(
                name = e.name,
                place = if (e.isUserSample) ++places else null,
                rate = if (e.isWavetable) WAVETABLE_RATE else e.rate,
                frames = e.frames.toInt(),
                wavetable = if (e.isWavetable) ++wavetables else null,
                root = if (e.isWavetable) null else e.root,
                checksum = image?.let { crc32(it, e.sound.toInt(), (e.sound + e.soundBytes).toInt()) },
            )
        }
    }

    /**
     * Whether an FM-1 plays this bank: each entry inside the data and the windows, as smp_user_scan has it. One that it
     * doesn't is only refused at the very end of writing it, when the bank before it is gone.
     */
    fun isPlayable(): Boolean = (madeFor == BANK.toLong() || madeFor == OLD_BANK) &&
        entries.all { it.fits(version, SIZE + dataLength) } && entries.count { it.isUserSample } <= PLACES

    companion object {
        const val SIZE = 2048
        const val BANK = 0x32000
        const val MOST_DATA = BANK - SIZE

        /** The most samples of the user's. LOOM-8's own, [OWN], have entries beside them. */
        const val PLACES = 32
        const val OWN = 13
        const val MOST_ENTRIES = PLACES + OWN
        const val FIRST_ENTRY = 64
        const val ENTRY = 40

        /** What an FM-1 takes of a header: every entry it can have. */
        const val USED = FIRST_ENTRY + MOST_ENTRIES * ENTRY

        private const val OLD_BANK = 0x36000L
        private const val MAGIC = 0x504D534CL // "LSMP"
        private const val VERSION = 3
        private const val WAVETABLE_RATE = 22050

        /** Where each window ends, the third one only in a bank from before 0.19. */
        val WINDOW_ENDS = longArrayOf(0x1B000, BANK.toLong(), OLD_BANK)

        /** Of an image, or of the start of one. Null when it isn't a bank's. */
        fun of(bytes: ByteArray): BankHeader? {
            if (bytes.size < FIRST_ENTRY || bytes.u32(0) != MAGIC || bytes.u16(4) !in 2..VERSION) return null
            val count = bytes.u8(6)
            if (count > MOST_ENTRIES || bytes.size < FIRST_ENTRY + count * ENTRY) return null
            return BankHeader(
                version = bytes.u16(4),
                dataLength = bytes.u32(8),
                checksum = bytes.u32(12),
                madeFor = bytes.u32(16),
                entries = List(count) { BankEntry.at(bytes, FIRST_ENTRY + it * ENTRY) },
            )
        }

        /** A bank with no samples: a header alone. */
        fun empty(): ByteArray {
            val out = ByteArray(SIZE)
            le32(MAGIC).copyInto(out)
            out[4] = VERSION.toByte()
            le32(BANK.toLong()).copyInto(out, 16)
            return out
        }

        /**
         * The header of an image that holds together, or a [SamplesException]. One with more than the bank holds is one too
         * ([isTooBig]): its samples can still be told.
         */
        fun checked(image: ByteArray): BankHeader {
            val h = of(image)
            if (h == null || image.size.toLong() != SIZE + h.dataLength || !h.isPlayable()) {
                throw SamplesException("The samples in this backup are damaged.")
            }
            if (crc32(image, SIZE) != h.checksum) {
                throw SamplesException("The samples in this backup are damaged (a byte changed).")
            }
            return h
        }

        /**
         * "AT" where an update's record begins with it, in a sector of the second window: an update would take the sector for
         * its own and erase it (app/samples.c sb_record_mark). The samples page leaves those bytes free.
         */
        fun hasUpdateMark(image: ByteArray): Boolean =
            (WINDOW_ENDS[0].toInt() + 0xF06 until minOf(image.size - 1, BANK) step 0x1000)
                .any { image[it] == 'A'.code.toByte() && image[it + 1] == 'T'.code.toByte() }
    }
}

/** A sample in a bank's header. */
internal class BankEntry(
    val name: String,
    /** Where its sound is: ADPCM, two frames a byte, or a wavetable's bytes. */
    val sound: Long,
    val checkpoints: Long,
    val frames: Long,
    val loopStart: Long,
    val loopEnd: Long,
    val root: Int,
    private val flags: Int,
    val rate: Int,
) {
    val isOwn: Boolean get() = flags and 1 != 0
    val isWavetable: Boolean get() = flags and 2 != 0
    val isUserSample: Boolean get() = !isOwn && !isWavetable
    val soundBytes: Long get() = if (isWavetable) frames else (frames + 1) / 2

    fun fits(version: Int, end: Long): Boolean {
        val isInside = sound >= BankHeader.SIZE && sound <= end && soundBytes <= end - sound
        if (isWavetable) {
            return isInside && frames % CYCLE == 0L && frames in 2 * CYCLE..32 * CYCLE && soundBytes <= roomAt(sound)
        }
        val each = if (version == 2) 64 else 128
        val checkpointBytes = (frames + each - 1) / each * 4
        return isInside && frames > 0 && checkpoints % 4 == 0L && checkpoints >= BankHeader.SIZE && checkpoints <= end &&
            checkpointBytes <= end - checkpoints && checkpointBytes <= roomAt(checkpoints) &&
            loopStart <= loopEnd && loopEnd <= frames && root <= 127 && rate in 4000..48000 &&
            // (on into the next window, once)
            soundBytes <= roomAt(sound) + roomAt(sound + roomAt(sound))
    }

    private fun roomAt(offset: Long): Long = (BankHeader.WINDOW_ENDS.firstOrNull { offset < it } ?: offset) - offset

    companion object {
        private const val CYCLE = 128L
        private const val NAME = 11

        fun at(header: ByteArray, at: Int): BankEntry {
            val flags = header.u8(at + 33)
            val length = (0 until NAME).firstOrNull { header.u8(at + it) !in 32..126 } ?: NAME
            return BankEntry(
                name = header.decodeToString(at, at + length).ifEmpty { if (flags and 2 != 0) "" else "?" },
                sound = header.u32(at + 12),
                checkpoints = header.u32(at + 16),
                frames = header.u32(at + 20),
                loopStart = header.u32(at + 24),
                loopEnd = header.u32(at + 28),
                root = header.u8(at + 32),
                flags = flags,
                rate = header.u16(at + 36),
            )
        }
    }
}
