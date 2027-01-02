package com.gabrii.spool8.backup

import com.gabrii.spool8.samples.ProjectSample
import com.gabrii.spool8.samples.SoundKind
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What a file with one project says of it (section LPRJ, app/web/backup/parts.js): the slot it was in, and which samples it
 * plays: the card's files by their paths, or the bank's by their places, which are from 0 there.
 */
internal object ProjectSection {
    fun of(slot: Int, samples: List<ProjectSample>): ByteArray {
        val said = samples.mapNotNull { sample ->
            when {
                sample.path != null -> JsonPrimitive(sample.path)
                // (nothing says what kind one is, and the page takes them all for samples)
                sample.kind == SoundKind.USER -> JsonArray(listOf(JsonPrimitive(sample.place - 1), JsonPrimitive(sample.name)))
                else -> null
            }
        }
        return JsonObject(mapOf("from" to JsonPrimitive(slot + 1), "samples" to JsonArray(said))).toString().encodeToByteArray()
    }

    /**
     * The bank's samples that it names. Null for a section that can't be read: what the project plays isn't known then. The
     * card's files are in the file's tables, with the numbers they are for.
     */
    fun samplesIn(section: ByteArray): List<ProjectSample>? = (saidIn(section)?.get("samples") as? JsonArray)?.mapNotNull { one ->
        val place = ((one as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.intOrNull
        val name = ((one as? JsonArray)?.getOrNull(1) as? JsonPrimitive)?.contentOrNull
        if (place != null && name != null) ProjectSample(SoundKind.USER, place + 1, name) else null
    }

    /** The slot it was in, from 0: the file has no place of their own for slots 4 to 16. Null when it doesn't say. */
    fun slotIn(section: ByteArray): Int? =
        (saidIn(section)?.get("from") as? JsonPrimitive)?.intOrNull?.minus(1)?.takeIf { it >= 0 }

    private fun saidIn(section: ByteArray): JsonObject? = try {
        Json.parseToJsonElement(section.decodeToString()) as? JsonObject
    } catch (_: SerializationException) {
        null
    }
}
