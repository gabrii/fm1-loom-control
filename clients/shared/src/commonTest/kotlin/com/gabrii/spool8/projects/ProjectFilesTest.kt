package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.samples.BankSample
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Files with one project, against the ones that the website's page makes of the same. */
class ProjectFilesTest {
    private val ofName = mapOf("tiny" to ProjParts.tiny, "simA" to ProjParts.simA, "simB" to ProjParts.simB)
    private val backups = UsbBackup(PlainBank(), PlainCard())

    @Test
    fun aProjectOfEverySlotIsThePagesFileAndComesBack() {
        for (line in ProjVectors.PAGE_FILES) {
            val (name, sd, at, length, sha256) = line.split(" ")
            val slot = at.toInt()
            val isSd = sd == "1"
            val settings = ofName.getValue(name)[0].copyOf()
            if (isSd) settings[32] = (settings.u8(32) and 15 or (slot shl 4)).toByte()
            val names = if (isSd && name == "tiny") ProjParts.names else EMPTY
            val parts = listOf(settings) + ofName.getValue(name).slice(1..6) + names
            val file = oneProjectFile(slot, parts, isSd)
            assertEquals(line, length.toInt(), file.size)
            assertEquals(line, sha256, sha256Hex(file))

            assertEquals(line, bodyOf(parts), bodyOf(partsIn(file, isSd)))
            val said = backups.contentsOf(file)
            assertEquals(line, if (isSd) MirrorEdition.SD_CARD else MirrorEdition.STANDARD, said.edition)
            assertEquals(line, listOf(slot to projectMark(parts)), said.projects.map { it.slot to it.checksum })
        }
    }

    @Test
    fun theSamplesThatItPlaysAreNamed() {
        val page = Base64.decode(ProjVectors.PAGE_FILE_WITH_A_SAMPLE)
        val parts = Loom8File.of(page).project(1)!!.parts + EMPTY
        val bank = listOf("piano", "a kick").mapIndexed { i, name -> BankSample(name, i + 1, 22_050, 200) }
        assertArrayEquals(page, oneProjectFile(1, parts, isSd = false, bank = bank))
        val summary = ProjectSummary(1, 127.5f, 2, parts.sumOf { it.size }, projectMark(parts), listOf("a kick"))
        assertEquals(summary, backups.contentsOf(page).projects.single())
    }

    @Test
    fun theNamesOfItsFilesAreTheCardsTables() {
        val section = CardTables.ofPart(ProjParts.names).toSection()
        assertEquals(4 + 32 * 256 + 8 * 232, section.size)
        assertEquals(8192L, section.u32(0))
        assertEquals("/samples/909 long.wav", section.decodeToString(4 + 3 * 256, 4 + 3 * 256 + 21))
        assertEquals(listOf(0L, 48213L, 0x5A214C10L, 0L), List(4) { section.u32(4 + 3 * 256 + 240 + 4 * it) })
        assertEquals("/samples/upright.sfz", section.decodeToString(4 + 8192, 4 + 8192 + 20))
        assertArrayEquals(ProjParts.names, CardTables.ofSection(section)!!.toPart())
        assertArrayEquals(ByteArray(4), CardTables.ofPart(EMPTY).toSection())
        assertEquals("cut short", 31, CardTables.ofPart(ProjParts.names.copyOf(50)).toPart().size)
    }

    /** As long as the card's tables have room for. They go into a file and out of it as they are, and so does the mark. */
    @Test
    fun theLongestPathsOfFilesComeBackWhole() {
        fun name(number: Int, size: Int): ByteArray {
            val path = ("/samples/" + "é".repeat((size - 13) / 2) + ".wav").encodeToByteArray()
            assertEquals(size, path.size)
            return byteArrayOf(number.toByte()) + le32(if (number < 0x80) 48_213 else 0) + le32(0) + size.toByte() + path
        }
        val names = name(0, 239) + name(31, 239) + name(0x80, 231) + name(0x87, 231)
        val parts = ProjParts.tiny.take(7) + names
        val back = partsIn(oneProjectFile(5, parts, isSd = true), isSd = true)
        assertArrayEquals(names, back[Proj.NAMES])
        assertEquals(projectMark(parts), projectMark(back))
        // (what no table has room for is left out, and what follows it isn't)
        for (odd in listOf(name(1, 241), name(32, 21), name(0x81, 233), name(0x88, 21))) {
            assertArrayEquals(names, CardTables.ofPart(odd + names).toPart())
        }
    }

    @Test
    fun whatIsNoFileOfOneProjectIsRefused() {
        fun refusal(file: ByteArray) = assertFailsWith<ProjectException> { oneProjectIn(file) }
            .also { assertEquals(ProjectProblem.NOT_A_PROJECT, it.problem) }.message
        val one = oneProjectFile(1, ProjParts.tiny, isSd = false)
        val said = one.size - 12 - "{\"from\":2,\"samples\":[]}".length // (its one section: a tag, a length, that, a sum)
        for (n in one.indices) if (n != said) refusal(one.copyOf(n))
        for (i in one.indices) if (i !in said until said + 4) refusal(one.copyOf().also { it[i] = (it[i].toInt() xor 4).toByte() })
        assertEquals("This file is not a SPOOL-8 backup.", refusal("a text, and no backup of anything".encodeToByteArray()))
        val objects = List(24) { if (it == 0) ByteArray(9) else null }
        assertEquals("There is no project in this file.", refusal(Loom8File.imageOf(objects)))
        val two = List(24) { ProjParts.tiny.getOrNull((it - 1).mod(7)).takeIf { _ -> it in 1..14 } }
        assertEquals("There is more than one project in this file.", refusal(Loom8File.imageOf(two)))
        val bare = Loom8File.imageOf(two.take(8) + List(16) { null }, wasPlaying = true)
        assertEquals(bodyOf(ProjParts.tiny), bodyOf(partsIn(bare)))
        val newer = (le32(0x42384D4C) + byteArrayOf(3, 0, 24, 0) + ByteArray(4)).let { it + le32(crc32(it)) + ByteArray(4) }
        assertEquals("This is a backup from a newer SPOOL-8 (version 3). Update this SPOOL-8 first, then restore it.", refusal(newer))
    }
}
