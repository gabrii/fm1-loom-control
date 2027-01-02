package com.gabrii.spool8.projects

import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/**
 * Which of the card's files a project's samples and instruments are (SD edition). Over the link it is the project's last part: only
 * what is in use. On the card, and in a `.loom8` file's section LTAB, it is two tables of a fixed size (base/lib/cards/clib.c,
 * app/lmulti.c). Paths stay the bytes they are.
 */
internal class SampleNames private constructor(private val all: List<Entry>) {
    /** [where]: a sample's number from 0, or [INSTRUMENT] and an instrument's. */
    private class Entry(val where: Int, val size: Long, val date: Long, val path: ByteArray)

    val paths: List<String> get() = all.map { it.path.decodeToString() }

    fun toPart(): ByteArray = all.map {
        byteArrayOf(it.where.toByte()) + le32(it.size) + le32(it.date) + it.path.size.toByte() + it.path
    }.fold(EMPTY, ByteArray::plus)

    /** The samples' table: its length, it, and the instruments' one. Nothing for a table with nothing in it. */
    fun toSection(): ByteArray {
        val (instruments, samples) = all.partition { it.where >= INSTRUMENT }
        val tab = ByteArray(if (samples.isEmpty()) 0 else SAMPLES * SAMPLE)
        for (it in samples) {
            val at = it.where * SAMPLE
            it.path.copyInto(tab, at)
            // (the four bytes before stay 0: LOOM-8 finds the file by its path, and a renamed one by its size and date)
            le32(it.size).copyInto(tab, at + SIZE_AT)
            le32(it.date).copyInto(tab, at + SIZE_AT + 4)
        }
        val inst = ByteArray(if (instruments.isEmpty()) 0 else INSTRUMENTS * INSTRUMENT_PATH)
        for (it in instruments) it.path.copyInto(inst, (it.where - INSTRUMENT) * INSTRUMENT_PATH)
        return le32(tab.size.toLong()) + tab + inst
    }

    companion object {
        private const val INSTRUMENT = 128
        private const val SAMPLES = 32
        private const val SAMPLE = 256
        private const val SAMPLE_PATH = 240
        private const val SIZE_AT = 244
        private const val INSTRUMENTS = 8
        private const val INSTRUMENT_PATH = 232
        private const val HEAD = 10

        /** What makes no sense in it is left out: the project is whole without. */
        fun ofPart(part: ByteArray): SampleNames = SampleNames(
            buildList {
                var at = 0
                while (at + HEAD <= part.size) {
                    val n = part.u8(at + 9)
                    val where = part.u8(at)
                    val isPlace = where < SAMPLES || where - INSTRUMENT in 0 until INSTRUMENTS
                    if (n == 0 || at + HEAD + n > part.size) break
                    if (isPlace) add(Entry(where, part.u32(at + 1), part.u32(at + 5), part.copyOfRange(at + HEAD, at + HEAD + n)))
                    at += HEAD + n
                }
            },
        )

        /** Of no files for a section that is cut short. */
        fun ofSection(section: ByteArray): SampleNames {
            if (section.size < 4 || section.u32(0) > section.size - 4) return SampleNames(emptyList())
            val end = 4 + section.u32(0).toInt()
            return ofTables(section.copyOfRange(4, end), section.copyOfRange(end, section.size))
        }

        private fun ofTables(tab: ByteArray, inst: ByteArray): SampleNames {
            val samples = (0 until minOf(SAMPLES, tab.size / SAMPLE)).mapNotNull { n ->
                val at = n * SAMPLE
                tab.pathAt(at, SAMPLE_PATH)?.let { Entry(n, tab.u32(at + SIZE_AT), tab.u32(at + SIZE_AT + 4), it) }
            }
            val instruments = (0 until minOf(INSTRUMENTS, inst.size / INSTRUMENT_PATH)).mapNotNull { n ->
                inst.pathAt(n * INSTRUMENT_PATH, INSTRUMENT_PATH)?.let { Entry(INSTRUMENT + n, 0, 0, it) }
            }
            return SampleNames(samples + instruments)
        }

        /** Null for none, and for one without an end: the FM-1 takes no such path. */
        private fun ByteArray.pathAt(at: Int, most: Int): ByteArray? {
            val end = (at until at + most).find { this[it] == 0.toByte() } ?: return null
            return if (end == at) null else copyOfRange(at, end)
        }
    }
}
