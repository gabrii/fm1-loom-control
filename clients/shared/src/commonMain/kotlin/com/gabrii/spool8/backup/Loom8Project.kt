package com.gabrii.spool8.backup

import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.projects.projectMark
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.ProjectSample
import com.gabrii.spool8.samples.ProjectSounds
import com.gabrii.spool8.samples.SoundKind

/**
 * One project as a backup holds it: [parts] are its settings and its six parts of patterns, as the firmware saves them. What is
 * read from them is what the website reads (app/web/backup/parts.js; app/app.h's settings_t). [tables]: which of the card's files
 * it plays. The SD edition keeps them beside it, and a whole backup doesn't have them.
 */
class Loom8Project(val slot: Int, val parts: List<ByteArray>, private val tables: CardTables? = null) {
    private val settings get() = parts[0]

    val bpm: Float get() = settings.u16(TEMPO) / 10f

    /** Null for one saved before the firmware counted them (0.15). */
    val scenes: Int? get() = settings.u8(SCENES).takeIf { it > 0 }

    val bytes: Int get() = parts.sumOf { it.size }

    /** How it is written: a firmware reads those up to its own, and opens nothing for a later one. Null for what is no project. */
    val format: Int? get() = settings.u32(FORMAT).toInt().takeIf { settings.u32(0) == PROJ_MAGIC }

    /** The same for the same project, wherever it is and however often it was saved ([projectMark]). */
    val checksum: Long get() = projectMark(parts.plusElement(tables?.toPart() ?: ByteArray(0)))

    /** What it plays from outside itself. Null when a newer version saved it, or when it is damaged. */
    val sounds: ProjectSounds? by lazy { ProjectSounds.of(parts) }

    internal fun with(tables: CardTables?) = Loom8Project(slot, parts, tables)

    /**
     * What somebody has to put on an FM-1 for it: LOOM-8's own sounds are left out. Named by [bank], that of the FM-1 it comes
     * from, or by its [tables].
     */
    internal fun needs(bank: List<BankSample>): List<ProjectSample> {
        val all = if (tables != null) (sounds ?: ProjectSounds.ALL_ON_CARD).onCard(tables) else sounds?.inBank(bank).orEmpty()
        return all.filter { it.kind != SoundKind.OWN }
    }

    internal fun summary(needs: List<ProjectSample>) =
        ProjectSummary(slot, bpm, scenes, bytes, checksum, needs.map { it.path ?: it.name })

    companion object {
        /** The settings' first bytes, as they are. The tracks follow, packed. */
        internal const val LEAST_SETTINGS = 67

        /** The newest format that the SPOOL-8 of this app's own time reads (app/app.h PROJ_FORMAT). */
        const val NEWEST_FORMAT = 40

        private const val PROJ_MAGIC = 0x384D4F4CL // ("LOM8")
        private const val FORMAT = 4
        private const val TEMPO = 20
        private const val SLOT = 32
        private const val NOT_THE_SLOT = 0x0F
        private const val SCENES = 40

        /**
         * A project's settings for another slot. The SD edition notes the slot in them (app/app.h PROJ_TAG), and doesn't take a
         * project with another's in slot 1: it would open as an empty one. None (0) is taken in every slot.
         */
        internal fun settingsFor(settings: ByteArray, from: Int, to: Int): ByteArray {
            if (settings.size <= SLOT || (from == to && to != 0)) return settings
            return settings.copyOf().also { it[SLOT] = (it.u8(SLOT) and NOT_THE_SLOT).toByte() }
        }
    }
}
