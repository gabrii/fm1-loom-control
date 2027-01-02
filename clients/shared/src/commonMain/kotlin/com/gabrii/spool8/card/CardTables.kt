package com.gabrii.spool8.card

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u32

/** Where LOOM-8 SD keeps its own on the card (base/lib/cards/clib.c, app/lmulti.c). Slots from 0. */
object CardPaths {
    const val LOOM = "/FM1/FM-1_16"
    const val OWN_SAMPLES = "$LOOM/FACTORY"

    fun samplesOf(slot: Int): String = "$LOOM/TAB/PROJ${slot + 1}"
    fun instrumentsOf(slot: Int): String = "$LOOM/INST/PROJ${slot + 1}"
}

/**
 * Which files on the card a project's samples and instruments are. The project has numbers only; LOOM-8 SD keeps these two
 * tables beside it for each slot, and a file with one project carries them (section LTAB, app/web/backup/card_parts.js).
 */
class CardTables(val samples: ByteArray, val instruments: ByteArray) {
    /** The user's sample at [place], from 1. Null for none. */
    fun sample(place: Int): CardFile? {
        val at = (place - 1) * SAMPLE
        val path = pathAt(samples, at, SAMPLE_PATH) ?: return null
        return CardFile(path, if (at + SAMPLE > samples.size) null else samples.u32(at + SAMPLE_PATH + 4).takeIf { it != 0L })
    }

    /** The project's instrument at [place], from 1. Null for none. */
    fun instrument(place: Int): String? = pathAt(instruments, (place - 1) * INSTRUMENT, INSTRUMENT)

    val isEmpty: Boolean get() = (1..samples.size / SAMPLE).none { sample(it) != null } &&
        (1..instruments.size / INSTRUMENT).none { instrument(it) != null }

    /** As section LTAB has it. */
    fun toSection(): ByteArray = le32(samples.size.toLong()) + samples + instruments

    companion object {
        private const val SAMPLE = 256
        private const val SAMPLE_PATH = 240
        private const val INSTRUMENT = 232

        /** Null for a section cut short. */
        fun ofSection(section: ByteArray): CardTables? {
            if (section.size < 4 || section.u32(0) > section.size - 4) return null
            val end = 4 + section.u32(0).toInt()
            return CardTables(section.copyOfRange(4, end), section.copyOfRange(end, section.size))
        }

        /** Of the project in [slot]. Empty ones where the card has none: no sample was picked there yet. */
        suspend fun read(line: Fm1Line, card: CardFiles, slot: Int): CardTables = CardTables(
            card.readIfThere(line, CardPaths.samplesOf(slot)),
            card.readIfThere(line, CardPaths.instrumentsOf(slot)),
        )

        private suspend fun CardFiles.readIfThere(line: Fm1Line, path: String): ByteArray = try {
            read(line, path) {}
        } catch (e: CardException) {
            if (e.problem == CardProblem.NOT_THERE) ByteArray(0) else throw e
        }

        private fun pathAt(table: ByteArray, at: Int, most: Int): String? {
            if (at < 0 || at + most > table.size) return null
            val length = (0 until most).firstOrNull { table[at + it] == 0.toByte() } ?: most
            return if (length == 0) null else table.decodeToString(at, at + length)
        }
    }
}

/** A sample's file as a project's table has it, with the size it had when it was picked. */
data class CardFile(val path: String, val size: Long?)

/**
 * Whether LOOM-8 SD has samples in use on this card, in the project as it plays or in the first three slots: then a standard
 * edition's samples can't take their numbers (app/web/card_migrate.js tablesEmpty).
 */
suspend fun CardFiles.hasSamplesInUse(line: Fm1Line): Boolean =
    listOf("CUR", "PROJ1", "PROJ2", "PROJ3").any { name ->
        val table = try {
            read(line, "${CardPaths.LOOM}/TAB/$name") {}
        } catch (e: CardException) {
            if (e.problem == CardProblem.NOT_THERE) ByteArray(0) else throw e
        }
        !CardTables(table, ByteArray(0)).isEmpty
    }
