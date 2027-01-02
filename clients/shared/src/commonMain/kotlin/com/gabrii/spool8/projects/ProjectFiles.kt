package com.gabrii.spool8.projects

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One project, with what its file says besides. */
class FiledProject(
    /** Where it is or was on its FM-1, from 0. */
    val slot: Int,
    /** The 8 that go over the link: its settings, six of patterns, and the SD edition's names of its samples' files. */
    val parts: List<ByteArray>,
    val isFromSd: Boolean,
    /** Saved while the FM-1 played. */
    val wasPlaying: Boolean = false,
    /** What it plays from the FM-1's samples. Null when its file doesn't say. */
    val samples: List<String>? = null,
) {
    val summary: ProjectSummary
        get() = ProjectSummary(
            slot = slot,
            bpm = parts[0].u16(TEMPO) / 10f,
            scenes = parts[0].u8(SCENES).takeIf { it > 0 },
            bytes = Proj.STORED.sumOf { parts[it].size },
            checksum = projectMark(parts),
            samples = samples.orEmpty(),
        )

    internal val format: Long get() = parts[0].u32(FORMAT)

    internal companion object {
        private const val MAGIC = 0x384D4F4CL
        private const val FORMAT = 4
        private const val TEMPO = 20
        private const val SLOT = 32
        private const val SCENES = 40
        private const val LEAST_SETTINGS = 71
        private const val LEAST_PATTERNS = 16

        fun isProject(parts: List<ByteArray>): Boolean =
            parts[0].size >= LEAST_SETTINGS && parts[0].u32(0) == MAGIC && parts[1].size >= LEAST_PATTERNS

        /** The settings without the SD edition's note of the slot they are in, which every slot takes. */
        fun withoutSlot(settings: ByteArray): ByteArray = settings.copyOf().also { it[SLOT] = (it.u8(SLOT) and 0x0F).toByte() }
    }
}

/** A project as a `.loom8` file with that project alone in it, and back. */
interface ProjectFiles {
    fun fileOf(project: FiledProject): ByteArray

    /** Throws [ProjectException] ([ProjectProblem.NOT_A_PROJECT]) for a file that isn't one, is damaged, or holds more than one. */
    fun projectIn(file: ByteArray): FiledProject
}

/** A sample that a project of the standard edition plays: its place among the user's, from 0, and its name there. */
data class PlacedSample(val place: Int, val name: String)

/**
 * The website's own files of one project (app/web/backup/parts.js and card_parts.js). [placed] says what a standard edition's
 * project plays; the SD edition's says it itself.
 */
class OneProjectFiles(private val placed: (parts: List<ByteArray>) -> List<PlacedSample> = { emptyList() }) : ProjectFiles {
    override fun fileOf(project: FiledProject): ByteArray {
        val (slot, parts) = project.slot to project.parts
        // (slots 4 to 16 share the place of slot 1, where settings that note another slot would open as an empty project)
        val place = if (slot < PLACES) slot else 0
        val own = if (slot < PLACES) parts else listOf(FiledProject.withoutSlot(parts[0])) + parts.drop(1)
        val image = imageOf(List(OBJECTS) { own.take(PLACE).getOrNull(it - FIRST - place * PLACE) }, project.wasPlaying)
        val samples = if (project.isFromSd) {
            SampleNames.ofPart(parts[Proj.NAMES]).paths.map(::JsonPrimitive)
        } else {
            placed(parts).map { JsonArray(listOf(JsonPrimitive(it.place), JsonPrimitive(it.name))) }
        }
        val said = JsonObject(mapOf("from" to JsonPrimitive(slot + 1), "samples" to JsonArray(samples)))
        return image + section(ONE_PROJECT, said.toString().encodeToByteArray()) + if (project.isFromSd) {
            section(CARD_TABLES, SampleNames.ofPart(parts[Proj.NAMES]).toSection()) + section(FROM_SD, byteArrayOf(1))
        } else {
            EMPTY
        }
    }

    override fun projectIn(file: ByteArray): FiledProject {
        val (objects, end) = objectsIn(file)
        val sections = sectionsIn(file, end)
        val places = (0 until PLACES).filter { objects[FIRST + it * PLACE]?.isNotEmpty() == true }
        if (places.size > 1) throw notOne("There is more than one project in this file.")
        val place = places.firstOrNull() ?: throw notOne("There is no project in this file.")
        val names = sections[CARD_TABLES]?.let { SampleNames.ofSection(it).toPart() } ?: EMPTY
        val parts = Proj.STORED.map { objects[FIRST + place * PLACE + it] ?: EMPTY } + names
        if (!FiledProject.isProject(parts)) throw damaged()
        val said = sections[ONE_PROJECT]?.let(::saidIn)
        return FiledProject(
            slot = (said?.get("from") as? JsonPrimitive)?.intOrNull?.minus(1)?.takeIf { it >= 0 } ?: place,
            parts = parts,
            isFromSd = FROM_SD in sections,
            wasPlaying = file.u32(8) and 1L != 0L,
            samples = (said?.get("samples") as? JsonArray)?.mapNotNull {
                ((if (it is JsonArray) it.getOrNull(1) else it) as? JsonPrimitive)?.contentOrNull
            },
        )
    }

    private fun saidIn(section: ByteArray): JsonObject? = try {
        Json.parseToJsonElement(section.decodeToString()) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    /** What the FM-1 stores, by its place in the file from 0, without what is left out; and where the sections begin. */
    private fun objectsIn(file: ByteArray): Pair<Map<Int, ByteArray>, Int> {
        if (file.size < HEAD + 4 || MAGIC.indices.any { file[it] != MAGIC[it].code.toByte() }) {
            throw notOne("This file is not a SPOOL-8 backup.")
        }
        if (file.u32(12) != crc32(file, 0, 12)) throw damaged()
        if (file.u16(4) > VERSION) throw notOne("This file is from a newer SPOOL-8. Update the app first.")
        val objects = HashMap<Int, ByteArray>()
        var at = HEAD
        repeat(file.u16(6)) { i ->
            if (at + RECORD + 4 > file.size) throw damaged()
            val n = file.u16(at + 2)
            val sum = file.u32(at + 4)
            at += RECORD
            if (n == LEFT_OUT && sum == 0L) return@repeat
            if (at + n + 4 > file.size || crc32(file, at, at + n) != sum) throw damaged()
            objects[i] = file.copyOfRange(at, at + n)
            at += n
        }
        if (file.u32(at) != crc32(file, 0, at)) throw damaged()
        return objects to at + 4
    }

    private fun sectionsIn(file: ByteArray, from: Int): Map<String, ByteArray> = buildMap {
        var at = from
        while (at < file.size) {
            val n = if (at + RECORD <= file.size) file.u32(at + 4) else Long.MAX_VALUE
            if (n > file.size - at - RECORD - 4) throw damaged()
            val end = at + RECORD + n.toInt()
            if (file.u32(end) != crc32(file, at + RECORD, end)) throw damaged()
            put(file.decodeToString(at, at + 4), file.copyOfRange(at + RECORD, end))
            at = end + 4
        }
    }

    private fun section(tag: String, data: ByteArray): ByteArray =
        tag.encodeToByteArray() + le32(data.size.toLong()) + data + le32(crc32(data))

    internal companion object {
        private const val MAGIC = "LM8B"
        private const val VERSION = 2
        private const val HEAD = 16
        private const val RECORD = 8
        private const val LEFT_OUT = 0xFFFF

        /** The presets and kits, seven for each of three projects, and the user presets in two (app/app.h APP_BACKUP_OBJS). */
        const val OBJECTS = 24
        private const val FIRST = 1
        const val PLACES = 3
        private const val PLACE = 7

        private const val ONE_PROJECT = "LPRJ"
        private const val CARD_TABLES = "LTAB"
        private const val FROM_SD = "LSD1"

        private fun notOne(message: String) = ProjectException(message, ProjectProblem.NOT_A_PROJECT)
        private fun damaged() = notOne(ProjCode.BAD.say(0))

        /** A `.loom8` file without sections: [objects] in the firmware's order, null for one that is left out. */
        fun imageOf(objects: List<ByteArray?>, wasPlaying: Boolean): ByteArray {
            val head = MAGIC.encodeToByteArray() + le16(VERSION) + le16(objects.size) + le32(if (wasPlaying) 1 else 0)
            val records = objects.mapIndexed { i, data ->
                le16(i + 1) + le16(data?.size ?: LEFT_OUT) + le32(if (data == null) 0 else crc32(data)) + (data ?: EMPTY)
            }
            val image = records.fold(head + le32(crc32(head)), ByteArray::plus)
            return image + le32(crc32(image))
        }
    }
}
