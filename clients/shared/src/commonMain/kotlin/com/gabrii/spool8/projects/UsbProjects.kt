package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.BackupExchange
import com.gabrii.spool8.backup.BankToCard
import com.gabrii.spool8.backup.CardTables
import com.gabrii.spool8.backup.ExchangeException
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.Loom8Project
import com.gabrii.spool8.backup.NAME
import com.gabrii.spool8.backup.ProjectSamples
import com.gabrii.spool8.backup.summary
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.SampleBank
import kotlinx.coroutines.CancellationException

/**
 * Projects one by one over the backup protocol, for firmware that has nothing better. It is made for whole backups, and it
 * shows:
 * - It works over USB only, and with projects 1 to 3 only: the SD edition's others stay on its card.
 * - Every list and every read is a whole backup, and the FM-1 plays on meanwhile.
 * - A write is a restore that leaves the rest out, with a whole backup before it and one after. The FM-1 must be stopped, asks the
 *   person on its screen each time, for up to a minute, and reloads everything after: what the open project hadn't saved is gone,
 *   whichever slot is written. It doesn't restart. Nothing else gets an answer meanwhile, so the line has to be for this alone.
 * - Firmware from before 2026-12-12 doesn't take a write: it refuses what leaves parts out, and nothing changes.
 * - Which project is open, and whether it has changes, isn't told. So a write always asks for `loseChanges`.
 */
class UsbProjects(private val bank: SampleBank, private val card: CardFiles) : Fm1Projects {
    /** Without the slots that the FM-1 couldn't reach, its card being out. */
    override suspend fun list(line: Fm1Line): List<ProjectSlot> = inItsWords {
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        val saved = exchange.save {}
        val projects = (0 until Loom8File.PROJECTS).filter(saved::isProjectKnown).associateWith(saved::project)
        val here = if (edition == MirrorEdition.STANDARD) bankFor(line, projects.values.filterNotNull()) else emptyList()
        projects.map { (slot, project) ->
            // (with its card out, the FM-1 doesn't know them either)
            val isOnCard = edition == MirrorEdition.SD_CARD && project != null && !saved.isMissingParts
            val tables = if (isOnCard) tablesOf(line, slot) else NO_TABLES
            val samples = when {
                project == null -> emptyList()
                edition == MirrorEdition.STANDARD -> ProjectSamples.of(project, here).names
                else -> tables.paths
            }
            ProjectSlot(slot, project?.with(tables)?.summary(samples))
        }
    }

    override suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit): ByteArray = inItsWords {
        requireSlot(slot)
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        val saved = exchange.save(onProgress)
        val project = saved.project(slot) ?: throw ProjectException(
            "Project ${slot + 1} is empty${if (saved.isMissingParts) " or out of reach" else ""}, so there is nothing to save.",
        )
        val sections = if (edition == MirrorEdition.STANDARD) {
            val samples = ProjectSamples.of(project, bankFor(line, listOf(project)))
            listOf(Loom8File.Section(Loom8File.ONE_PROJECT, samples.toSection(slot)))
        } else {
            val tables = tablesOf(line, slot)
            listOf(
                Loom8File.Section(Loom8File.ONE_PROJECT, ProjectSamples.ofFiles(tables.paths).toSection(slot)),
                Loom8File.Section(Loom8File.CARD_TABLES, tables.toSection()),
                Loom8File.Section(Loom8File.FROM_SD, byteArrayOf(1)),
            )
        }
        onProgress(1f)
        Loom8File.join(saved.imageOf(slot), sections)
    }

    override suspend fun write(
        line: Fm1Line,
        slot: Int,
        file: ByteArray,
        expected: Long,
        loseChanges: Boolean,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): WrittenProject = inItsWords {
        requireSlot(slot)
        val from = projectIn(file)
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        if (!loseChanges) {
            throw ProjectException(
                "This $NAME can't tell whether the open project has changes that aren't saved. They would be lost, whichever " +
                    "project is replaced. Save it on the FM-1 first, or go on without them.",
                ProjectProblem.UNSAVED,
            )
        }
        val was = markOf(line, exchange, edition, slot) { onProgress(it * BEFORE) }
        if (was != expected) {
            throw ProjectException(
                "Project ${slot + 1} was saved again on the FM-1 in the meantime. Nothing was replaced. Save a copy of it as it " +
                    "is now, then try again.",
                ProjectProblem.CHANGED,
            )
        }
        val note = put(line, exchange, edition, slot, from, onAsked) { onProgress(BEFORE + it * (1 - 2 * BEFORE)) }
        // (it is there now, so nothing that goes wrong with a last look may say that it isn't: an older checksum only makes the
        // next write ask for a new copy first)
        val checksum = try {
            markOf(line, exchange, edition, slot) { onProgress(1 - BEFORE + it * BEFORE) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            from.projects.single().checksum
        }
        onProgress(1f)
        WrittenProject(checksum, note)
    }

    /** As [write], in the place of whatever is there. Gives back its note. */
    internal suspend fun replace(
        line: Fm1Line,
        slot: Int,
        file: ByteArray,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): String? = inItsWords {
        requireSlot(slot)
        val from = projectIn(file)
        val exchange = BackupExchange(line, WORDS)
        put(line, exchange, exchange.edition(), slot, from, onAsked, onProgress)
    }

    private fun projectIn(file: ByteArray): Loom8File {
        val from = try {
            Loom8File.of(file)
        } catch (e: BackupException) {
            throw ProjectException(e.message.orEmpty(), ProjectProblem.NOT_A_PROJECT, e)
        }
        if (from.projects.size == 1) return from
        throw ProjectException(
            if (from.projects.isEmpty()) "There is no project in this file." else "There is more than one project in this file.",
            ProjectProblem.NOT_A_PROJECT,
        )
    }

    /**
     * The checksum of what [slot] holds, 0 for nothing. The FM-1 saves nothing while it sends a backup, so the card's tables are
     * read before it: what is then asked of the FM-1 right after this finds the slot as it was here.
     */
    private suspend fun markOf(
        line: Fm1Line,
        exchange: BackupExchange,
        edition: MirrorEdition,
        slot: Int,
        onProgress: (Float) -> Unit,
    ): Long {
        val tables = if (edition == MirrorEdition.SD_CARD) tablesOf(line, slot) else NO_TABLES
        val saved = exchange.save(onProgress)
        if (saved.isMissingParts) {
            throw ProjectException(
                "The card isn't in the FM-1, so its projects are out of reach. Put it in, turn the FM-1 off and on, and try again. " +
                    "Nothing was replaced.",
                ProjectProblem.CARD,
            )
        }
        return saved.project(slot)?.with(tables)?.checksum ?: 0
    }

    private suspend fun put(
        line: Fm1Line,
        exchange: BackupExchange,
        edition: MirrorEdition,
        slot: Int,
        from: Loom8File,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): String? {
        val project = from.projects.single()
        exchange.restore(Loom8File.of(from.imageOf(project.slot, slot)), onAsked, onProgress)
        return try {
            if (edition == MirrorEdition.STANDARD) lookInTheBank(line, project, from) else putTables(line, slot, project, from)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val isGone = e is LineLostException
            throw ProjectException(
                "Project ${slot + 1} is on the FM-1, but its samples couldn't be looked up: " +
                    "${if (isGone) "The FM-1 was disconnected." else e.message ?: "$NAME didn't answer."} Try again.",
                if (isGone) ProjectProblem.LINK else (e as? ProjectException)?.problem ?: ProjectProblem.OTHER,
                e,
            )
        }
    }

    private suspend fun lookInTheBank(line: Fm1Line, project: Loom8Project, from: Loom8File): String? {
        if (from.section(Loom8File.FROM_SD) != null) {
            return "It comes from $NAME SD, whose samples are files on its card. Choose samples for its tracks again."
        }
        val samples = from.section(Loom8File.ONE_PROJECT)?.let(ProjectSamples::read)
            ?: ProjectSamples.of(project, from.section(Loom8File.BANK)?.let(bank::namesIn).orEmpty())
        if (samples.names.isEmpty()) return null
        val missing = samples.missingIn(bank.names(line))
        if (missing.isEmpty()) return null
        return "It plays samples that aren't in the same place on this FM-1: ${listed(missing)}. " +
            "Choose them again on its tracks, or add them on the samples page first."
    }

    private suspend fun putTables(line: Fm1Line, slot: Int, project: Loom8Project, from: Loom8File): String? {
        val tables = from.section(Loom8File.CARD_TABLES)?.let(CardTables::read)
        if (tables == null) {
            return "Its samples aren't in the file. If its tracks play the wrong ones, choose them again."
                .takeIf { project.samples?.isEmpty() != true }
        }
        card.makeFolder(line, "${BankToCard.CARD_FOLDER}/$TAB")
        card.write(line, tablePath(TAB, slot), tables.tab) {}
        card.makeFolder(line, "${BankToCard.CARD_FOLDER}/$INST")
        card.write(line, tablePath(INST, slot), tables.inst) {}
        val missing = tables.paths.filter { card.stat(line, it) == null }
        return "Turn the FM-1 off and on to load its samples." +
            if (missing.isEmpty()) "" else " These aren't on the card: ${listed(missing.map { it.substringAfterLast('/') })}."
    }

    private suspend fun tablesOf(line: Fm1Line, slot: Int): CardTables {
        suspend fun file(what: String): ByteArray {
            val path = tablePath(what, slot)
            return if (card.stat(line, path) == null) ByteArray(0) else card.read(line, path) {}
        }
        return try {
            CardTables(file(TAB), file(INST))
        } catch (e: CancellationException) {
            throw e
        } catch (e: LineLostException) {
            throw e
        } catch (e: Exception) {
            throw ProjectException(e.message ?: "$NAME couldn't read its card. Try again.", ProjectProblem.CARD, e)
        }
    }

    /** The samples on the FM-1, when any of [projects] plays one. */
    private suspend fun bankFor(line: Fm1Line, projects: List<Loom8Project>): List<BankSample> =
        if (projects.any { !it.samples.isNullOrEmpty() }) bank.names(line) else emptyList()

    private fun requireSlot(slot: Int) {
        if (slot !in 0 until Loom8File.PROJECTS) {
            throw ProjectException("This $NAME can only save and load projects 1 to ${Loom8File.PROJECTS} from here.")
        }
    }

    private companion object {
        val WORDS = BackupExchange.Words(saveAgain = "try again", restoreAgain = "try again")

        /** How much of a write is the look at what is there, and the one after it. */
        const val BEFORE = 0.2f

        val NO_TABLES = CardTables(ByteArray(0), ByteArray(0))

        const val TAB = "TAB"
        const val INST = "INST"

        fun tablePath(what: String, slot: Int) = "${BankToCard.CARD_FOLDER}/$what/PROJ${slot + 1}"

        fun listed(names: List<String>): String =
            if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()

        suspend fun <T> inItsWords(work: suspend () -> T): T = try {
            work()
        } catch (e: BackupException) {
            throw ProjectException(e.message.orEmpty(), (e as? ExchangeException)?.problem ?: ProjectProblem.OTHER, e)
        } catch (e: LineLostException) {
            throw ProjectException("The FM-1 was disconnected. Plug it in and try again.", ProjectProblem.LINK, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProjectException) {
            throw e
        } catch (e: Exception) { // (the samples' and the card's own)
            throw ProjectException(e.message ?: "$NAME couldn't read its samples. Try again.", cause = e)
        }
    }
}
