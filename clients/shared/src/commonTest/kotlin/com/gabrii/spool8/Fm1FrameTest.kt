package com.gabrii.spool8

import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.pack7
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.link.unpack7
import kotlin.test.Test

class Fm1FrameTest {
    private fun hex(s: String): ByteArray = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun framesAreTheSiteToolsOwn() {
        assertArrayEquals(
            hex("f0 00 32 05 02 00 00 40 7f f7"),
            Fm1Frame(0x41, ByteArray(0)).toSysEx(),
        )
        assertArrayEquals(
            hex("f0 00 32 49 4b 00 00 00 00 01 00 00 00 25 6a 13 25 00 06 03 f7"),
            Fm1Frame(0x72, hex("00 01 00 00 50 52 4f 4a 00")).toSysEx(),
        )
        assertArrayEquals(
            hex("f0 00 32 0d 22 01 00 00 00 1d 74 5c 22 17 52 6b 65 68 0b 08 79 43 2b 1e 4b 33 21 37 57 70 24 1e f7"),
            Fm1Frame(0x43, hex("00 1d 3a 57 74 91 ae cb e8 05 22 3f 5c 79 96 b3 d0 ed 0a 27")).toSysEx(),
        )
    }

    @Test
    fun aDamagedMessageIsNone() {
        val good = Fm1Frame(0x42, ByteArray(132) { (it * 7).toByte() }).toSysEx()
        assertEquals(0x42, Fm1Frame.of(good)?.cmd)
        for (i in 1 until good.size - 1) {
            val bad = good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            val read = Fm1Frame.of(bad)
            // (the command isn't in the checksum, and the last bits of the packing mean nothing)
            assertTrue("byte $i", read == null || read.cmd != 0x42 || i == good.size - 2)
        }
        assertNull(Fm1Frame.of(good.copyOf(good.size - 1)))
        assertNull(Fm1Frame.of(byteArrayOf(0xF0.toByte(), 0xF7.toByte())))
    }

    @Test
    fun whatIsPackedComesBack() {
        for (n in 0..40) {
            val bytes = ByteArray(n) { (it * 37 + n).toByte() }
            assertArrayEquals(bytes, unpack7(pack7(bytes)))
        }
    }

    @Test
    fun sums() {
        assertEquals(0xCBF43926L, crc32("123456789".encodeToByteArray()))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc".encodeToByteArray()))
        // (lengths around where the padding takes one more block)
        val lengths = mapOf(
            55 to "463eb28e72f82e0a96c0a4cc53690c571281131f672aa229e0d45ae59b598b59",
            56 to "da2ae4d6b36748f2a318f23e7ab1dfdf45acdc9d049bd80e59de82a60895f562",
            63 to "29af2686fd53374a36b0846694cc342177e428d1647515f078784d69cdb9e488",
            64 to "fdeab9acf3710362bd2658cdc9a29e8f9c757fcf9811603a8c447cd1d9151108",
            65 to "4bfd2c8b6f1eec7a2afeb48b934ee4b2694182027e6d0fc075074f2fabb31781",
            119 to "da18797ed7c3a777f0847f429724a2d8cd5138e6ed2895c3fa1a6d39d18f7ec6",
            120 to "f52b23db1fbb6ded89ef42a23ce0c8922c45f25c50b568a93bf1c075420bbb7c",
            1000 to "a8af099bf2e878609558dbf69d8f88f4a31040a8cf84b549a0cfa912f12ffc3f",
        )
        for ((n, sum) in lengths) assertEquals("$n bytes", sum, sha256Hex(ByteArray(n) { it.toByte() }))
    }
}
