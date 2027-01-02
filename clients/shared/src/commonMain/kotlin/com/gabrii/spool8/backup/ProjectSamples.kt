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
    val paths: List<String> get() = pathsIn(tab, 256, 240) + pathsIn(inst, 232, 232)

    fun toSection(): ByteArray = le32(tab.size.toLong()) + tab + inst

    companion object {
        /** Null for a damaged one. */
        fun read(section: ByteArray): CardTables? {
            if (section.size < 4 || section.u32(0) > section.size - 4) return null
            val at = 4 + section.u32(0).toInt()
            return CardTables(section.copyOfRange(4, at), section.copyOfRange(at, section.size))
        }

        private fun pathsIn(table: ByteArray, record: Int, most: Int): List<String> =
            (0..table.size - most step record).mapNotNull { at ->
                val end = (at until at + most).find { table[it] == 0.toByte() } ?: (at + most)
                if (end == at) null else table.decodeToString(at, end)
            }
    }
}
