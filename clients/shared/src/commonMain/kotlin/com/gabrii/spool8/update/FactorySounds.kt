package com.gabrii.spool8.update

import com.gabrii.spool8.card.CardException
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.card.CardProblem
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.samples.SampleBank
import com.gabrii.spool8.samples.SamplesException
import kotlinx.serialization.Serializable

/** What an install does with LOOM-8's own sounds, which no firmware has in it. */
@Serializable
enum class SoundsPlan {
    /** An update: they are there, or the person took them out. */
    NONE,

    /** A first install. */
    ADD,

    /** There were samples, or nobody could tell: what is there stays as it is. */
    LEAVE,
}

/**
 * Puts LOOM-8's own sounds on an FM-1 after its first install, as the site's installers do (app/web/install_app.js and
 * install_card.js): into the standard edition's sample bank, or the card's folder for them.
 */
open class FactorySounds(private val bank: SampleBank, private val card: CardFiles) {
    /** Asked while [fm1] runs what it had: afterwards nothing tells a bank that couldn't be read from an empty one. */
    open suspend fun plan(line: Fm1Line, fm1: Fm1Firmware, edition: MirrorEdition): SoundsPlan = when {
        fm1.isUpdating -> SoundsPlan.LEAVE
        fm1.maker == FirmwareMaker.SPOOL8 -> SoundsPlan.NONE
        edition == MirrorEdition.STANDARD && fm1.edition == MirrorEdition.STANDARD -> {
            if (samplesOn(line) == 0) SoundsPlan.ADD else SoundsPlan.LEAVE
        }
        else -> SoundsPlan.ADD
    }

    /** [files] by the name on the card. Null when all is well, or what to tell the person: SPOOL-8 runs without them. */
    open suspend fun putBack(
        line: Fm1Line,
        edition: MirrorEdition,
        plan: SoundsPlan,
        files: Map<String, ByteArray>,
        onProgress: (Float) -> Unit,
    ): String? = when {
        plan == SoundsPlan.NONE -> null
        edition == MirrorEdition.SD_CARD -> if (plan == SoundsPlan.ADD) toCard(line, files, onProgress) else null
        else -> toBank(line, plan, files.values.firstOrNull(), onProgress)
    }

    /** What to tell the person when [putBack] had no chance to. */
    fun stillToAdd(edition: MirrorEdition, plan: SoundsPlan): String? = when {
        plan != SoundsPlan.ADD -> null
        edition == MirrorEdition.SD_CARD -> ADD_TO_CARD
        else -> ADD_TO_BANK
    }

    private suspend fun toBank(line: Fm1Line, plan: SoundsPlan, image: ByteArray?, onProgress: (Float) -> Unit): String? {
        val count = samplesOn(line)
        if (count != null && count > 0) return null
        // (a bank that can't be read is never written: it may have the person's samples)
        if (plan == SoundsPlan.LEAVE || count == null) return BANK_LEFT
        if (image == null) return ADD_TO_BANK
        repeat(TRIES) {
            try {
                bank.write(line, image, onProgress)
                return null
            } catch (_: SamplesException) {
                // (cut off it has none at all: once more puts that right)
            } catch (_: LineLostException) {
                return ADD_TO_BANK
            }
        }
        return ADD_TO_BANK
    }

    /** Null when it doesn't say. */
    private suspend fun samplesOn(line: Fm1Line): Int? = try {
        bank.names(line).size
    } catch (_: SamplesException) {
        null
    } catch (_: LineLostException) {
        null
    }

    private suspend fun toCard(line: Fm1Line, files: Map<String, ByteArray>, onProgress: (Float) -> Unit): String? {
        if (files.isEmpty()) return ADD_TO_CARD
        return try {
            val there = sizesOn(line)
            val all = files.values.sumOf { it.size }.toFloat()
            var done = 0
            for ((name, bytes) in files) {
                if (there[name.lowercase()] != bytes.size.toLong()) {
                    card.write(line, "$CARD_FOLDER/$name", bytes) { onProgress((done + it * bytes.size) / all) }
                }
                done += bytes.size
                onProgress(done / all)
            }
            LOAD_THEM
        } catch (e: CardException) {
            if (e.problem == CardProblem.NO_CARD) NO_CARD else ADD_TO_CARD
        } catch (_: LineLostException) {
            ADD_TO_CARD
        }
    }

    /** What its folder has, which is made when it isn't there. The card may take some seconds after a restart. */
    private suspend fun sizesOn(line: Fm1Line): Map<String, Long> {
        for (again in 1..CARD_COMES) {
            try {
                card.makeFolder(line, CARD_FOLDER)
                break
            } catch (e: CardException) {
                if (again == CARD_COMES || (e.problem != CardProblem.NO_CARD && e.problem != CardProblem.SILENT)) throw e
                line.pause(1_000)
            }
        }
        return card.list(line, CARD_FOLDER).filter { !it.isFolder }.associate { it.name.lowercase() to it.size }
    }

    internal companion object {
        /** app/lcard.c */
        const val CARD_FOLDER = "/FM1/FM-1_16/FACTORY"
        private const val TRIES = 2
        private const val CARD_COMES = 5

        const val ADD_TO_BANK =
            "Its own sounds aren't on the FM-1 yet. Add them on the samples page of SPOOL-8's site, on a computer."
        const val BANK_LEFT =
            "The samples that were on the FM-1 couldn't be read, so nothing was written over them. If you hear no samples, put " +
                "your backup back, or add SPOOL-8's own on the samples page of its site, on a computer."
        const val ADD_TO_CARD =
            "Its own sounds aren't on the card yet. Add them on the card samples page of SPOOL-8's site, on a computer."
        const val NO_CARD =
            "There is no card in the FM-1 for its own sounds. Put one in, switch the FM-1 off and on, and add them on the card " +
                "samples page of SPOOL-8's site, on a computer."
        const val LOAD_THEM = "Its sounds are on the card now. Switch the FM-1 off and on once to load them."
    }
}
