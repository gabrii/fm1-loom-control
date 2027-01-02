package com.gabrii.spool8.samples

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.u32

/** LOOM-8's sample bank as app/samples.c answers for it. [kb]: its size, 216 before 0.19. */
internal class FakeBank(image: ByteArray? = null, private val name: String = "LOOM-8 DEV", private val kb: Int = 200) {
    val flash = ByteArray(0x32000) { -1 }
    private var staged = ByteArray(2048)
    private var isOpen = false

    /** A command refused, by its number: the code it answers. */
    val refuses = mutableMapOf<Int, Int>()

    init {
        image?.copyInto(flash)
    }

    val image: ByteArray get() = flash.copyOf(2048 + flash.u32(8).toInt())
    val count: Int get() = if (isOpen || flash.u32(0) != 0x504D534CL) 0 else flash[6].toInt()

    /** Off and on. */
    fun restart() {
        isOpen = false
    }

    fun answer(message: ByteArray): List<ByteArray> {
        if (message.size < 6 || message[1] != 0x7D.toByte() || message[2] != 0x46.toByte() || message[3] != 0x4C.toByte()) return emptyList()
        val a = message.copyOfRange(5, message.size - 1)
        fun at() = a[1].toInt() or (a[2].toInt() shl 7) or (a[3].toInt() shl 14)
        val place = if (a.size > 3) a.copyOfRange(1, 4) else ByteArray(3)
        refuses[message[4].toInt()]?.let { return said(message[4], byteArrayOf(0) + (if (message[4].toInt() == 12) place else ByteArray(0)) + it.toByte()) }
        return said(
            message[4],
            when (message[4].toInt()) {
                1 -> "$name\u0000\u0000\u0000".encodeToByteArray()
                15 -> byteArrayOf(2, (kb and 0x7F).toByte(), (kb shr 7).toByte(), 0, 0, count.toByte(), 0, 0)
                11 -> {
                    isOpen = true
                    flash.fill(-1, 0, 4096)
                    byteArrayOf(0, 0)
                }
                12 -> {
                    val bytes = unpacked(a, 4)
                    val rc = if (!isOpen) 4 else if (at() % 256 != 0 || at() < 2048 || bytes.size > 256 || at() + bytes.size > flash.size) 1 else 0
                    if (rc == 0) bytes.copyInto(flash, at())
                    byteArrayOf(0) + place + rc.toByte()
                }
                16 -> {
                    if (a[1].toInt() == 0) staged = ByteArray(2048)
                    unpacked(a, 2).copyInto(staged, a[1] * 320)
                    byteArrayOf(0, a[1], 0)
                }
                13 -> byteArrayOf(0, end())
                14 -> {
                    flash.fill(-1)
                    isOpen = false
                    byteArrayOf(0, 0)
                }
                17 -> {
                    val n = a[4].toInt() or (a[5].toInt() shl 7)
                    if (isOpen) byteArrayOf(0) + place + 4
                    else byteArrayOf(0) + place + 0 + packed(flash.copyOfRange(at(), at() + n))
                }
                else -> return emptyList()
            },
        )
    }

    private fun end(): Byte {
        if (!isOpen) return 4
        val length = staged.u32(8).toInt()
        if (staged.u32(0) != 0x504D534CL || length > flash.size - 2048 || staged.u32(16) != kb * 1024L) return 5
        if (crc32(flash, 2048, 2048 + length) != staged.u32(12)) return 6
        staged.copyInto(flash, 0, 0, 64 + 40 * staged[6])
        isOpen = false
        return 0
    }

    private fun said(command: Byte, values: ByteArray) =
        listOf(byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, command) + values + 0xF7.toByte())

    private fun packed(bytes: ByteArray): ByteArray = bytes.toList().chunked(7).flatMap { run ->
        listOf(run.foldIndexed(0) { i, top, b -> top or ((b.toInt() shr 7 and 1) shl i) }.toByte()) + run.map { (it.toInt() and 0x7F).toByte() }
    }.toByteArray()

    private fun unpacked(values: ByteArray, from: Int): ByteArray = values.drop(from).chunked(8).flatMap { run ->
        run.drop(1).mapIndexed { i, b -> (b.toInt() or ((run[0].toInt() shr i and 1) shl 7)).toByte() }
    }.toByteArray()
}
