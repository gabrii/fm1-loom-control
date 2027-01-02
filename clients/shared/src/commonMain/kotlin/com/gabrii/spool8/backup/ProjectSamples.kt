package com.gabrii.spool8.backup

import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.samples.BankSample
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What one project plays from the FM-1's samples, as its own file says it (section LPRJ, app/web/backup/parts.js): the bank's
 * by their places from 0, or the card's files by their paths.
 */
internal class ProjectSamples private constructor(private val all: List<Pair<Int?, String>>) {
    val names: List<String> get() = all.map { it.second }

    /** Those of the bank that [here], another bank, doesn't have in the same place. */
    fun missingIn(here: List<BankSample>): List<String> =
        all.filter { (place, name) -> place != null && here.none { it.place == place + 1 && it.name == name } }.map { it.second }

    /** The section's contents, for the project of slot [from]. */
    fun toSection(from: Int): ByteArray {
        val samples = all.map { (place, name) ->
            if (place == null) JsonPrimitive(name) else JsonArray(listOf(JsonPrimitive(place), JsonPrimitive(name)))
        }
        val said = JsonObject(mapOf("from" to JsonPrimitive(from + 1), "samples" to JsonArray(samples)))
        return said.toString().encodeToByteArray()
    }

    companion object {
        /** What [project] plays, by the names in [bank]. */
        fun of(project: Loom8Project, bank: List<BankSample>) = ProjectSamples(
            project.samples.orEmpty().mapNotNull { place -> bank.find { it.place == place + 1 }?.let { place to it.name } },
        )

        fun ofFiles(paths: List<String>) = ProjectSamples(paths.map { null to it })

        /** Null for one that can't be read: what the project plays isn't known then. */
        fun read(section: ByteArray): ProjectSamples? {
            val said = try {
                Json.parseToJsonElement(section.decodeToString()) as? JsonObject
            } catch (_: SerializationException) {
                null
            }
            return (said?.get("samples") as? JsonArray)?.let { all -> ProjectSamples(all.mapNotNull(::one)) }
        }

        private fun one(said: JsonElement): Pair<Int?, String>? = when (said) {
            is JsonPrimitive -> said.contentOrNull?.let { null to it }
            is JsonArray -> {
                val place = (said.getOrNull(0) as? JsonPrimitive)?.intOrNull
                val name = (said.getOrNull(1) as? JsonPrimitive)?.contentOrNull
                if (place != null && name != null) place to name else null
            }
            else -> null
        }
    }
}

/** The card's files that say which samples ([tab]) and instruments ([inst]) a slot of the SD edition plays (section LTAB). */
internal class CardTables(val tab: ByteArray, val inst: ByteArray) {
    val paths: List<String> get() = (samples + instruments).map { it.path.decodeToString() }

    private val samples get() = filesIn(tab, 256, 239)
    private val instruments get() = filesIn(inst, 232, 231)

    fun toSection(): ByteArray = le32(tab.size.toLong()) + tab + inst

    /**
     * As one of the project's parts: the numbers in use only, each with its file's size and date (an instrument has none), and
     * its path after the path's length.
     */
    fun toPart(): ByteArray {
        val records = samples.map { it.toRecord(0, tab.copyOfRange(it.at + 244, it.at + 252)) } +
            instruments.map { it.toRecord(0x80, ByteArray(8)) }
        return records.fold(ByteArray(0), ByteArray::plus)
    }

    /** The file of [number], from 0, whose record begins at [at]. */
    private class CardFile(val number: Int, val at: Int, val path: ByteArray) {
        fun toRecord(kind: Int, sizeAndDate: ByteArray): ByteArray =
            byteArrayOf((kind or number).toByte()) + sizeAndDate + path.size.toByte() + path
    }

    companion object {
        /** Null for a damaged one. */
        fun read(section: ByteArray): CardTables? {
            if (section.size < 4 || section.u32(0) > section.size - 4) return null
            val at = 4 + section.u32(0).toInt()
            return CardTables(section.copyOfRange(4, at), section.copyOfRange(at, section.size))
        }

        private fun filesIn(table: ByteArray, record: Int, most: Int): List<CardFile> =
            (0 until table.size / record).mapNotNull { number ->
                val at = number * record
                val end = (at until at + most).find { table[it] == 0.toByte() } ?: (at + most)
                if (end == at) null else CardFile(number, at, table.copyOfRange(at, end))
            }
    }
}
