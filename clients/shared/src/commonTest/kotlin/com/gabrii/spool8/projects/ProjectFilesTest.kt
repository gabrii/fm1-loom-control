package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.samples.ProjectSounds
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Files with one project, against the ones that the website's page makes of the same. */
class ProjectFilesTest {
    private val files = OneProjectFiles()
    private val ofName = mapOf("tiny" to ProjParts.tiny, "simA" to ProjParts.simA, "simB" to ProjParts.simB)

    @Test
    fun aProjectOfEverySlotIsThePagesFileAndComesBack() {
        for (line in ProjVectors.PAGE_FILES) {
            val (name, sd, at, length, sha256) = line.split(" ")
            val slot = at.toInt()
            val isSd = sd == "1"
            val settings = ofName.getValue(name)[0].copyOf()
            if (isSd) settings[32] = (settings.u8(32) and 15 or (slot shl 4)).toByte()
            val names = if (isSd && name == "tiny") ProjParts.names else EMPTY
            val project = FiledProject(slot, listOf(settings) + ofName.getValue(name).slice(1..6) + names, isSd)
            val file = files.fileOf(project)
            assertEquals(line, length.toInt(), file.size)
            assertEquals(line, sha256, sha256Hex(file))

            val back = files.projectIn(file)
            assertEquals(line, listOf(slot, isSd, false), listOf(back.slot, back.isFromSd, back.wasPlaying))
            assertEquals(line, bodyOf(project.parts), bodyOf(back.parts))
            assertEquals(line, projectMark(project.parts), back.summary.checksum)
            assertEquals(line, if (names.isEmpty()) emptyList() else listOf("/samples/909 long.wav", "/samples/upright.sfz"), back.samples)
        }
    }

    @Test
    fun theSamplesThatItPlaysAreNamed() {
        val page = Base64.decode(ProjVectors.PAGE_FILE_WITH_A_SAMPLE)
        val project = files.projectIn(page)
        assertEquals(1, project.slot)
        assertEquals(listOf("a kick"), project.samples)
        val own = OneProjectFiles { parts -> ProjectSounds.of(parts)!!.samples.map { PlacedSample(it - 1, "a kick") } }
        assertArrayEquals(page, own.fileOf(project))
        val bytes = project.parts.sumOf { it.size }
        assertEquals(ProjectSummary(1, 127.5f, 2, bytes, projectMark(project.parts), project.samples!!), project.summary)
        // (what the list has of a project, its settings, is enough for that)
        assertEquals(setOf(2), ProjectSounds.of(listOf(project.parts[0]) + List(7) { EMPTY })!!.samples)
    }

    @Test
    fun sampleNamesAreTheCardsTablesAndBack() {
        val names = SampleNames.ofPart(ProjParts.names)
        val section = names.toSection()
        assertEquals(4 + 32 * 256 + 8 * 232, section.size)
        assertEquals(8192L, section.u32(0))
        assertEquals("/samples/909 long.wav", section.decodeToString(4 + 3 * 256, 4 + 3 * 256 + 21))
        assertEquals(listOf(0L, 48213L, 0x5A214C10L, 0L), List(4) { section.u32(4 + 3 * 256 + 240 + 4 * it) })
        assertEquals("/samples/upright.sfz", section.decodeToString(4 + 8192, 4 + 8192 + 20))
        assertArrayEquals(ProjParts.names, SampleNames.ofSection(section).toPart())
        assertArrayEquals(ByteArray(4), SampleNames.ofPart(EMPTY).toSection())
        assertEquals(0, SampleNames.ofSection(ByteArray(4)).toPart().size)
        assertEquals("cut short", 0, SampleNames.ofSection(section.copyOf(100)).toPart().size)
        assertEquals("cut short", 1, SampleNames.ofPart(ProjParts.names.copyOf(50)).paths.size)
    }

    @Test
    fun whatIsNoFileOfOneProjectIsRefused() {
        fun refusal(file: ByteArray) = assertFailsWith<ProjectException> { files.projectIn(file) }
            .also { assertEquals(ProjectProblem.NOT_A_PROJECT, it.problem) }.message
        val one = files.fileOf(FiledProject(1, ProjParts.tiny, isFromSd = false))
        val said = one.size - 12 - "{\"from\":2,\"samples\":[]}".length // (its one section: a tag, a length, that, a sum)
        for (n in one.indices) if (n != said) refusal(one.copyOf(n))
        for (i in one.indices) if (i !in said until said + 4) refusal(one.copyOf().also { it[i] = (it[i].toInt() xor 4).toByte() })
        assertEquals("This file is not a SPOOL-8 backup.", refusal("a text, and no backup of anything".encodeToByteArray()))
        val objects = List(24) { if (it == 0) ByteArray(9) else null }
        assertEquals("There is no project in this file.", refusal(OneProjectFiles.imageOf(objects, false)))
        val two = List(24) { ProjParts.tiny.getOrNull((it - 1).mod(7)).takeIf { _ -> it in 1..14 } }
        assertEquals("There is more than one project in this file.", refusal(OneProjectFiles.imageOf(two, false)))
        val bare = files.projectIn(OneProjectFiles.imageOf(two.take(8) + List(16) { null }, true))
        assertEquals(listOf(0, true, null), listOf(bare.slot, bare.wasPlaying, bare.samples))
        assertNull(bare.samples)
        val newer = (le32(0x42384D4C) + byteArrayOf(3, 0, 24, 0) + ByteArray(4)).let { it + le32(crc32(it)) + ByteArray(4) }
        assertEquals("This file is from a newer SPOOL-8. Update the app first.", refusal(newer))
    }
}
