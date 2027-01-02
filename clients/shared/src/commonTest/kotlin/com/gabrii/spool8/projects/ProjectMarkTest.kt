package com.gabrii.spool8.projects

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import kotlin.test.Test

/** Against the values that the firmware's side is tested with. */
class ProjectMarkTest {
    private val settings = bytes(
        "4c4f4d382800000054494e590000000000000000fb0432000001000100010000230401400900000002030000000000000000000000000000" +
        "00000000000000000000001500000074bdc04062162b467e6bcd0febf9e8c7fd62ce2df8",
    )
    private val patterns = bytes(
        "0200000090010000cdab3412c4000000770a88d0f2c23a843120c5c1371dad782cfe6a482013fa634be9e392b6da455131a0b6fd659e4cb6" +
        "912470b07c0697af708811d882c098d559ca3b550d6752993b06c2af57df7647d1e4d0d529239330112b36b84ef94c20610847aec53d99b3" +
        "a6bb01ff6b1f10585bacdce23d2a6672fef24fc33e37e740e12ef1c9b8e9731a6519e439376c020bbadd2f6675a5c46403949728a4ce7297" +
        "28d6bda49ab6973764f8bdc19f6994cbc4b6b9da64fa29895323ff8ad63b8c958c898dd27db97d7eea7f7764",
    )
    private val none = ByteArray(0)
    private val project = listOf(settings, patterns) + List(6) { none }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun settingsWith(at: Int, bits: Int) = settings.copyOf().also { it[at] = (it[at].toInt() xor bits).toByte() }

    private fun markWith(at: Int, bits: Int) = projectMark(listOf(settingsWith(at, bits)) + project.drop(1))

    @Test
    fun itIsTheFirmwares() {
        assertEquals(0xFEE5F49C, crc32(settings))
        assertEquals(0x4BDB75A7L, crc32(patterns))
        assertEquals(0xE81DA259, projectMark(project))
    }

    @Test
    fun theCardsFilesCountAsAPart() {
        val tab = ByteArray(32 * 256)
        "/samples/909 long.wav".encodeToByteArray().copyInto(tab, 3 * 256)
        (le32(0x12345678) + le32(48213) + le32(0x5A214C10) + le32(7)).copyInto(tab, 3 * 256 + 240)
        val inst = "/samples/upright.sfz".encodeToByteArray().copyOf(8 * 232)
        val names = CardTables(tab, inst).toPart()
        assertEquals(61, names.size)
        assertEquals(0x561FCF6FL, projectMark(project.dropLast(1).plusElement(names)))
        assertEquals("none in use", 0, CardTables(ByteArray(32 * 256), ByteArray(8 * 232)).toPart().size)
    }

    /**
     * The card's table has room for 239 bytes of a sample's path, and 231 of an instrument's. All of them count, as the
     * specification says. The FM-1's own number decides, and its first draft cut a sample's at 231 too: if it stays so, this
     * is what has to change.
     */
    @Test
    fun theLongestPathsCountWhole() {
        fun path(size: Int, end: Char) = ("/samples/" + "n".repeat(size - 14) + "$end.wav").encodeToByteArray()
        fun markWithSample(path: ByteArray) =
            projectMark(project.dropLast(1).plusElement(CardTables(path.copyOf(256), ByteArray(0)).toPart()))
        fun partWithInstrument(path: ByteArray) = CardTables(ByteArray(0), path.copyOf(232)).toPart()
        assertEquals(1 + 8 + 1 + 239, CardTables(path(239, 'a').copyOf(256), ByteArray(0)).toPart().size)
        assertTrue("its end counts", markWithSample(path(239, 'a')) != markWithSample(path(239, 'b')))
        assertEquals(1 + 8 + 1 + 231, partWithInstrument(path(231, 'a')).size)
    }

    @Test
    fun anEmptySlotIsNothing() {
        assertEquals(0L, projectMark(List(8) { none }))
    }

    @Test
    fun whatIsTheFm1sDoesNotCount() {
        for (at in listOf(25, 26, 27, 29, 33, 36, 37, 38, 39, 41)) assertEquals("byte $at", 0xE81DA259, markWith(at, 0xFF))
        for ((at, own) in listOf(32 to 0xF0, 34 to 0xFC, 35 to 0x87)) {
            assertEquals("byte $at", 0xE81DA259, markWith(at, own))
            assertTrue("byte $at", markWith(at, own.inv() and 0xFF) != 0xE81DA259)
        }
        for (at in listOf(20, 28, 40, 67)) assertTrue("byte $at", markWith(at, 1) != 0xE81DA259)
    }
}
