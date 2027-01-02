package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.link.crc32
import kotlin.test.Test

/** The messages against the firmware's vectors, both ways. */
class ProjMessagesTest {
    private fun hex(text: String) = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun numbersPackingAndSums() {
        assertArrayEquals(hex("2C 02"), septets(300, 2))
        assertArrayEquals(hex("6F 1B 2F 4D 08"), septets(0x89ABCDEF, 5))
        assertEquals(0x89ABCDEF, hex("6F 1B 2F 4D 08").septets(0, 5))
        val bytes = hex("00 7F 80 FF 01 02 83 84 05")
        assertArrayEquals(hex("4C 00 7F 00 7F 01 02 03 01 04 05"), packed(bytes))
        for (n in 0..bytes.size) assertArrayEquals(bytes.copyOf(n), unpacked(packed(bytes.copyOf(n))))
        assertArrayEquals(hex("F0 7D 46 4C 2A 00 01 7F F7"), ProjFrame(0, 1, EMPTY).toSysEx())
        assertEquals(0xCBF43926, crc32("123456789".encodeToByteArray()))
    }

    @Test
    fun theMarksOfProjects() {
        assertEquals(0xE81DA259, projectMark(ProjParts.tiny))
        assertEquals(0xE0423EDF, projectMark(ProjParts.simA))
        assertEquals(0xA7C05016, projectMark(ProjParts.simB))
        assertEquals(0L, projectMark(List(8) { EMPTY }))
        // (the same project in another slot, saved more often, on an FM-1 with other lights)
        val moved = ProjParts.tiny[0].copyOf().also {
            it[32] = (it[32].toInt() xor 0x50).toByte()
            it[36] = 9
            it[25] = 3
        }
        assertEquals(0xE81DA259, projectMark(listOf(moved) + ProjParts.tiny.drop(1)))
    }

    /** Each request put together from what it says, and each answer read. */
    @Test
    fun theVectorsFramesAreTheApps() {
        for (frames in listOf(ProjParts.tinyFrames, ProjParts.simFrames, ProjParts.sdFrames)) {
            for ((request, answer) in frames.chunked(2)) {
                val frame = ProjFrame.of(request) ?: continue // (one is damaged on purpose)
                val op = ProjOp.entries.getOrNull(frame.op) ?: continue // (and one asks for what there isn't)
                val a = frame.body
                val args = when (op) {
                    ProjOp.HELLO -> EMPTY
                    ProjOp.STAT, ProjOp.DROP -> byteArrayOf(a[0])
                    ProjOp.GET -> Proj.get(a[0].toInt(), a[1].toInt(), a.septets(2, 2).toInt(), a.septets(4, 2).toInt())
                    ProjOp.BEGIN -> Proj.begin(
                        a[0].toInt(), a.septets(1, 5), List(8) { PartSum(a.septets(6 + 7 * it, 2).toInt(), a.septets(8 + 7 * it, 5)) },
                    )
                    ProjOp.DATA -> Proj.data(a[0].toInt(), a.septets(1, 3).toInt(), unpacked(a, 4))
                    ProjOp.END -> Proj.end(a[0].toInt(), a[1].toInt() == 1)
                }
                assertArrayEquals(request, ProjFrame(op.ordinal, frame.tag, args).toSysEx())
                val data = if (op == ProjOp.GET) a.septets(4, 2).toInt() else 0
                val read = Proj.answer(answer, op, frame.tag, data)!!
                assertTrue(read.code != null)
                assertNull("another tag", Proj.answer(answer, op, frame.tag xor 1, data))
                assertNull("three bytes lost", Proj.answer(answer.copyOf(6) + answer.copyOfRange(9, answer.size), op, frame.tag, data))
            }
        }
    }

    /** The fake FM-1 of the other tests answers as the vectors say, byte for byte. */
    @Test
    fun theFakeFm1IsTheVectors() {
        val standard = { ProjFm1(isSd = false).apply { save(0, ProjParts.simA); save(1, ProjParts.simB); open = 1 } }
        val sd = ProjFm1(isSd = true).apply { save(0, ProjParts.simA) }
        for ((frames, fm1) in listOf(ProjParts.tinyFrames to standard(), ProjParts.simFrames to standard(), ProjParts.sdFrames to sd)) {
            frames.chunked(2).forEachIndexed { i, (request, answer) ->
                assertEquals("request $i", answer.toList(), fm1.take(request)!!.toList())
            }
        }
    }

    @Test
    fun whatAnswersSay() {
        val hello = ProjHello.of(Proj.answer(ProjParts.sdFrames[1], ProjOp.HELLO, 1)!!)
        assertEquals(
            listOf(1, true, 16, 0, false, true, 192, 40),
            with(hello) { listOf(version, isSd, slots, open, isPlaying, canWrite, most, newestFormat) },
        )
        val stat = ProjStat.of(Proj.answer(ProjParts.tinyFrames[15], ProjOp.STAT, 8)!!)
        assertEquals(
            listOf(2, true, false, false, false, 127.5f, 2, 0xE81DA259),
            with(stat) { listOf(slot, isThere, isOpen, isUnsaved, isAway, bpm, scenes, mark) },
        )
        assertEquals(listOf(92, 212, 0, 0, 0, 0, 0, 0), stat.sums.map { it.length })
        assertEquals(PartSum.of(ProjParts.tiny[1]), stat.sums[1])
    }

    @Test
    fun aCodeNotKnownIsAnAnswer() {
        val answer = Proj.answer(ProjFrame(0x41, 5, byteArrayOf(77)).toSysEx(), ProjOp.STAT, 5)
        assertTrue(answer != null && answer.code == null)
    }
}
